package io.github.nanomuse.sync

import android.content.Context
import android.content.SharedPreferences
import com.openminis.app.logging.AppLogger
import io.github.nanomuse.cloud.NanoMuseCloud
import io.github.nanomuse.hub.Hub
import io.github.nanomuse.speech.MakoLocalModels
import io.github.nanomuse.speech.MakoLocalSpeech
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * makoMuse: backs the saved Pocket TTS voices (files/mako_voices) up to the relay, with the
 * voice replies are read in: each recording with `PUT /v1/me/mako/voices/{sha256}`, the list
 * as the `mako_voices` document. The bundled voices come with the model and are not sent.
 *
 * The rules of [MakoClipsSync]: an install takes the relay's voices before it sends its own
 * (keeping any it recorded before signing in); after that a change here goes up a few seconds
 * later, and one from another device comes down when this install has not changed its voices
 * since. A relay older than this answers 404 or 400; the backup then stops until the next start.
 */
object MakoVoicesSync {
    private const val TAG = "MakoVoicesSync"
    const val DOC = "mako_voices"
    private const val PREFS = "mako_voices_sync"
    private const val KEY_ADOPTED = "adopted"
    private const val KEY_LOCAL = "local_hash"
    private const val KEY_REMOTE = "remote_sha"
    private const val KEY_UPLOADED = "uploaded"
    private const val PUSH_DELAY_MS = 5_000L

    /** One saved voice: its name and its recording's SHA-256. */
    data class Voice(val key: String, val sha256: String)

    /** What the `mako_voices` document holds. */
    data class State(val voices: List<Voice>, val pick: String?)

    private val worker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "mako-voices-sync").apply { isDaemon = true }
    }

    @Volatile private var app: Context? = null
    @Volatile private var unsupported = false
    @Volatile private var pending: ScheduledFuture<*>? = null

    /** Recording hashes by path, size and time, so an unchanged file is not read again. */
    private val shaCache = HashMap<String, String>()

    private fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun init(context: Context) {
        app = context.applicationContext
        MakoLocalSpeech.onVoicesChanged = { changed() }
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
            AppLogger.warning(TAG, "voice backup failed: ${e.message}")
        }
    }

    // ── The document ────────────────────────────────────────────────────────────────────

    fun toJson(state: State): JSONObject = JSONObject()
        .put("v", 1)
        .put("voices", JSONArray().apply {
            state.voices.sortedBy { it.key }.forEach { put(JSONObject().put("key", it.key).put("sha256", it.sha256)) }
        })
        .apply { state.pick?.let { put("pick", it) } }

    /** The document's voices, keeping only safe names and real hashes; null when it is not one this version reads. */
    fun fromJson(o: JSONObject): State? {
        if (o.optInt("v", 0) != 1) return null
        val arr = o.optJSONArray("voices") ?: return null
        val voices = (0 until arr.length()).mapNotNull { i ->
            val v = arr.optJSONObject(i) ?: return@mapNotNull null
            val key = v.optString("key", "")
            val sha = v.optString("sha256", "").lowercase()
            if (MakoLocalModels.voiceKey(key) != key || !sha.matches(Regex("[0-9a-f]{64}"))) null else Voice(key, sha)
        }.distinctBy { it.key }
        val pick = o.optString("pick", "").takeIf { it.isNotBlank() && it.length <= 80 }
        return State(voices, pick)
    }

    // ── This phone ──────────────────────────────────────────────────────────────────────

    private fun fileSha(f: File): String {
        val id = "${f.absolutePath}:${f.length()}:${f.lastModified()}"
        synchronized(shaCache) { shaCache[id]?.let { return it } }
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        synchronized(shaCache) { shaCache[id] = sha }
        return sha
    }

    private fun savedFiles(ctx: Context): Map<String, File> =
        MakoLocalSpeech.savedVoices(ctx).mapNotNull { k -> MakoLocalSpeech.voiceFile(ctx, k)?.let { k to it } }.toMap()

    private fun localState(ctx: Context): State =
        State(savedFiles(ctx).map { (k, f) -> Voice(k, fileSha(f)) }, MakoLocalSpeech.pickedVoice(ctx))

    private fun pushBlocking(ctx: Context) {
        val p = prefs(ctx)
        if (!p.getBoolean(KEY_ADOPTED, false)) return
        val files = savedFiles(ctx)
        val state = localState(ctx)
        val text = toJson(state).toString()
        val hash = DocsSync.sha256Hex(text)
        if (hash == p.getString(KEY_LOCAL, "")) return
        val uploaded = p.getStringSet(KEY_UPLOADED, emptySet()).orEmpty().toMutableSet()
        val shas = state.voices.map { it.sha256 }.distinct()
        try {
            for (v in state.voices) {
                if (v.sha256 in uploaded) continue
                val f = files[v.key] ?: continue
                NanoMuseCloud.mkPutVoice(ctx, v.sha256, f)
                uploaded += v.sha256
                p.edit().putStringSet(KEY_UPLOADED, uploaded.toSet()).apply()
            }
            NanoMuseCloud.mkKeepVoices(ctx, shas)
        } catch (e: NanoMuseCloud.CloudException) {
            if (e.status == 404 || e.status == 405) return stop(e)
            throw e
        }
        val saved = try {
            NanoMuseCloud.putDoc(ctx, DOC, JSONObject().put("content", text).put("device", Hub.deviceId(ctx).take(80)))
        } catch (e: NanoMuseCloud.CloudException) {
            if (e.status == 400 && e.code == "bad_request") return stop(e)
            throw e
        }
        p.edit()
            .putString(KEY_LOCAL, hash)
            .putString(KEY_REMOTE, saved.optString("sha256", "").ifBlank { hash })
            .putStringSet(KEY_UPLOADED, uploaded.intersect(shas.toSet()))
            .apply()
    }

    private fun stop(e: NanoMuseCloud.CloudException) {
        unsupported = true
        AppLogger.info(TAG, "the relay does not keep voices yet (${e.status} ${e.code}); update the relay to back them up")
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
        if (adopted && DocsSync.sha256Hex(toJson(localState(ctx)).toString()) != p.getString(KEY_LOCAL, "")) {
            pushBlocking(ctx) // both changed: this phone's voices win
            return
        }
        val item = MakoLayout.docsOf(NanoMuseCloud.docs(ctx, sinceRev = 0, meta = false))
            .firstOrNull { it.optString("name") == DOC && it.has("content") } ?: return
        val content = item.optString("content", "")
        val remote = runCatching { fromJson(JSONObject(content)) }.getOrNull()
        if (remote == null) {
            AppLogger.warning(TAG, "the relay's $DOC is not one this version reads; leaving it")
            return
        }
        val local = savedFiles(ctx)
        val uploaded = p.getStringSet(KEY_UPLOADED, emptySet()).orEmpty().toMutableSet()
        var missing = 0
        for (v in remote.voices) {
            val have = local[v.key]
            if (have != null && fileSha(have) == v.sha256) { uploaded += v.sha256; continue }
            val tmp = File(ctx.cacheDir, "mako-voice-${System.nanoTime()}.wav")
            val ok = runCatching {
                NanoMuseCloud.mkGetClip(ctx, v.sha256, tmp) && fileSha(tmp) == v.sha256 &&
                    MakoLocalSpeech.replaceSavedVoice(ctx, v.key, tmp)
            }.onFailure { AppLogger.warning(TAG, "voice ${v.key}: ${it.message}") }.getOrDefault(false)
            tmp.delete()
            if (ok) uploaded += v.sha256 else missing++
        }
        // Another device removed these; a first adoption keeps what this install recorded before.
        val extras = local.keys - remote.voices.map { it.key }.toSet()
        if (adopted) extras.forEach { MakoLocalSpeech.replaceSavedVoice(ctx, it, null) }
        remote.pick?.let { pick ->
            val known = MakoLocalModels.POCKET_VOICES.any { it.first == pick } || MakoLocalSpeech.voiceFile(ctx, pick) != null
            if (known && pick != MakoLocalSpeech.pickedVoice(ctx)) MakoLocalSpeech.pickVoiceQuietly(ctx, pick)
        }
        val edit = p.edit().putBoolean(KEY_ADOPTED, true).putStringSet(KEY_UPLOADED, uploaded)
        val mergedExtras = !adopted && extras.isNotEmpty()
        if (!mergedExtras) edit.putString(KEY_LOCAL, DocsSync.sha256Hex(toJson(localState(ctx)).toString()))
        // a voice that did not come down is fetched again at the next start
        if (missing == 0) edit.putString(KEY_REMOTE, item.optString("sha256", "").ifBlank { DocsSync.sha256Hex(content) })
        edit.apply()
        AppLogger.info(TAG, "took the relay's voices: ${remote.voices.size}" + if (missing > 0) ", $missing not downloaded yet" else "")
        if (mergedExtras) pushBlocking(ctx) // the voices recorded here before signing in go up too
    }
}
