package io.github.nanomuse.sync

import android.content.Context
import android.content.SharedPreferences
import com.openminis.app.logging.AppLogger
import io.github.nanomuse.avatar.MakoClipLibrary
import io.github.nanomuse.avatar.MakoClips
import io.github.nanomuse.cloud.NanoMuseCloud
import io.github.nanomuse.hub.Hub
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * makoMuse: backs the avatar clip library ([MakoClips]) up to the relay: the videos with
 * `PUT /v1/me/mako/clips/{sha256}`, the conditions and shares as the `mako_clips` document.
 * The same rules as the model layout ([MakoLayoutSync]): an install takes the relay's library
 * before it ever sends its own; after that a change here goes up a few seconds later, and one
 * from another device comes down when this install has not changed its library since. A relay
 * older than this answers 404 or 400; the backup then stops until the next start.
 */
object MakoClipsSync {
    private const val TAG = "MakoClipsSync"
    const val DOC = "mako_clips"
    private const val PREFS = "mako_clips_sync"
    private const val KEY_ADOPTED = "adopted"
    private const val KEY_LOCAL = "local_hash"
    private const val KEY_REMOTE = "remote_sha"
    private const val KEY_UPLOADED = "uploaded"
    private const val PUSH_DELAY_MS = 5_000L

    private val worker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "mako-clips-sync").apply { isDaemon = true }
    }

    @Volatile private var app: Context? = null
    @Volatile private var unsupported = false
    @Volatile private var pending: ScheduledFuture<*>? = null

    private fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun init(context: Context) {
        app = context.applicationContext
        MakoClips.onChanged = { changed() }
    }

    fun forget(context: Context) {
        pending?.cancel(false)
        pending = null
        unsupported = false
        prefs(context).edit().clear().apply()
    }

    /** At start and on each sign-in (from provider sync's worker). */
    fun pullSoon(context: Context) {
        val ctx = context.applicationContext
        app = ctx
        worker.execute { guarded(ctx) { pullBlocking(ctx) } }
    }

    fun onDocsFrame(context: Context, frame: JSONObject) {
        val ctx = context.applicationContext
        val device = frame.optString("device", "")
        if (device.isNotBlank() && device == Hub.deviceId(ctx)) return
        val names = frame.optJSONArray("names")
        if (names != null && (0 until names.length()).none { names.optString(it) == DOC }) return
        worker.execute { guarded(ctx) { pullBlocking(ctx) } }
    }

    fun changed() {
        if (unsupported) return
        val ctx = app ?: return
        pending?.cancel(false)
        pending = worker.schedule({ pending = null; guarded(ctx) { pushBlocking(ctx) } }, PUSH_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    private inline fun guarded(ctx: Context, block: () -> Unit) {
        if (unsupported || !NanoMuseCloud.isSignedIn(ctx)) return
        try {
            block()
        } catch (e: Exception) {
            AppLogger.warning(TAG, "clip backup failed: ${e.message}")
        }
    }

    private fun localText(): String = MakoClipLibrary.toJson(MakoClips.library.value).toString()

    private fun pushBlocking(ctx: Context) {
        val p = prefs(ctx)
        if (!p.getBoolean(KEY_ADOPTED, false)) return
        val lib = MakoClips.library.value
        val text = MakoClipLibrary.toJson(lib).toString()
        val hash = DocsSync.sha256Hex(text)
        if (hash == p.getString(KEY_LOCAL, "")) return
        val uploaded = p.getStringSet(KEY_UPLOADED, emptySet()).orEmpty().toMutableSet()
        val files = lib.clips.filter { !it.isBuiltin }.map { it.id }.distinct()
        try {
            for (sha in files) {
                if (sha in uploaded) continue
                val f = MakoClips.file(sha)?.takeIf { it.isFile } ?: continue
                NanoMuseCloud.mkPutClip(ctx, sha, f)
                uploaded += sha
                p.edit().putStringSet(KEY_UPLOADED, uploaded.toSet()).apply()
            }
            NanoMuseCloud.mkKeepClips(ctx, files)
        } catch (e: NanoMuseCloud.CloudException) {
            if (e.status == 404 || e.status == 405) return stop(e)
            throw e
        }
        val saved = try {
            NanoMuseCloud.putDoc(ctx, DOC, JSONObject().put("content", text).put("device", Hub.deviceId(ctx).take(80)))
        } catch (e: NanoMuseCloud.CloudException) {
            // an older relay refuses the document's name
            if (e.status == 400 && e.code == "bad_request") return stop(e)
            throw e
        }
        p.edit()
            .putString(KEY_LOCAL, hash)
            .putString(KEY_REMOTE, saved.optString("sha256", "").ifBlank { hash })
            .putStringSet(KEY_UPLOADED, uploaded.intersect(files.toSet()))
            .apply()
    }

    private fun stop(e: NanoMuseCloud.CloudException) {
        unsupported = true
        AppLogger.info(TAG, "the relay does not keep the clip library yet (${e.status} ${e.code}); update the relay to back it up")
    }

    private fun pullBlocking(ctx: Context) {
        val p = prefs(ctx)
        val adopted = p.getBoolean(KEY_ADOPTED, false)
        val meta = MakoLayout.docsOf(NanoMuseCloud.docs(ctx, sinceRev = 0, meta = true))
            .firstOrNull { it.optString("name") == DOC }
        if (meta == null) {
            if (!adopted) p.edit().putBoolean(KEY_ADOPTED, true).apply()
            pushBlocking(ctx)
            return
        }
        val remoteSha = meta.optString("sha256", "")
        if (adopted && remoteSha.isNotEmpty() && remoteSha == p.getString(KEY_REMOTE, "")) {
            pushBlocking(ctx)
            return
        }
        if (adopted && DocsSync.sha256Hex(localText()) != p.getString(KEY_LOCAL, "")) {
            pushBlocking(ctx) // both changed: this phone's library wins
            return
        }
        val item = MakoLayout.docsOf(NanoMuseCloud.docs(ctx, sinceRev = 0, meta = false))
            .firstOrNull { it.optString("name") == DOC && it.has("content") } ?: return
        val content = item.optString("content", "")
        val lib = runCatching { MakoClipLibrary.fromJson(JSONObject(content)) }.getOrNull()
        if (lib == null) {
            AppLogger.warning(TAG, "the relay's $DOC is not one this version reads; leaving it")
            return
        }
        // the videos first, so the library never names a clip that is not here
        var missing = 0
        val uploaded = p.getStringSet(KEY_UPLOADED, emptySet()).orEmpty().toMutableSet()
        for (sha in lib.clips.filter { !it.isBuiltin }.map { it.id }.distinct()) {
            if (MakoClips.file(sha)?.isFile == true) { uploaded += sha; continue }
            val tmp = MakoClips.downloadTarget(sha) ?: continue
            val ok = runCatching { NanoMuseCloud.mkGetClip(ctx, sha, tmp) && MakoClips.adoptDownloaded(sha, tmp) }
                .onFailure { AppLogger.warning(TAG, "clip $sha: ${it.message}") }
                .getOrDefault(false)
            if (ok) uploaded += sha else missing++
        }
        MakoClips.replace(lib)
        val edit = p.edit()
            .putBoolean(KEY_ADOPTED, true)
            .putString(KEY_LOCAL, DocsSync.sha256Hex(localText()))
            .putStringSet(KEY_UPLOADED, uploaded)
        // a clip that did not come down is fetched again at the next start
        if (missing == 0) edit.putString(KEY_REMOTE, item.optString("sha256", "").ifBlank { DocsSync.sha256Hex(content) })
        edit.apply()
        AppLogger.info(TAG, "took the relay's clip library: ${lib.clips.size} clips" + if (missing > 0) ", $missing not downloaded yet" else "")
    }
}
