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
 * makoMuse: backs the Piper voices the person added (files/mako_piper) up to the relay: each
 * voice's model and config with `PUT /v1/me/mako/voices/{sha256}`, the list (names and titles) as
 * the `mako_voices` document. The Text to speech pick travels with the model layout.
 *
 * The rules of [MakoClipsSync]: an install takes the relay's voices before it sends its own
 * (keeping any added before signing in); after that a change here goes up a few seconds later,
 * and one from another device comes down when this install has not changed its voices since. A
 * relay older than this answers 404 or 400 and the backup stops until the next start; a relay
 * whose file limit is below a voice's size (BLOB_MAX_BYTES) answers 413 and the same happens.
 */
object MakoVoicesSync {
    private const val TAG = "MakoVoicesSync"
    const val DOC = "mako_voices"
    private const val PREFS = "mako_piper_sync"
    private const val KEY_ADOPTED = "adopted"
    private const val KEY_LOCAL = "local_hash"
    private const val KEY_REMOTE = "remote_sha"
    private const val KEY_UPLOADED = "uploaded"
    private const val PUSH_DELAY_MS = 5_000L

    /** One voice: its stored name, its title, and the SHA-256 of its model and its config. */
    data class Voice(val key: String, val title: String, val model: String, val config: String)

    private val worker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "mako-voices-sync").apply { isDaemon = true }
    }

    @Volatile private var app: Context? = null
    @Volatile private var unsupported = false
    @Volatile private var pending: ScheduledFuture<*>? = null

    /** File hashes by path, size and time, so an unchanged model is not read again. */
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

    fun toJson(voices: List<Voice>): JSONObject = JSONObject()
        .put("v", 2)
        .put("voices", JSONArray().apply {
            voices.sortedBy { it.key }.forEach {
                put(JSONObject().put("key", it.key).put("title", it.title).put("model", it.model).put("config", it.config))
            }
        })

    /** The document's voices, keeping only safe names and real hashes; null when it is not one this version reads. */
    fun fromJson(o: JSONObject): List<Voice>? {
        if (o.optInt("v", 0) != 2) return null
        val arr = o.optJSONArray("voices") ?: return null
        val sha = Regex("[0-9a-f]{64}")
        return (0 until arr.length()).mapNotNull { i ->
            val v = arr.optJSONObject(i) ?: return@mapNotNull null
            val key = v.optString("key", "")
            val model = v.optString("model", "").lowercase()
            val config = v.optString("config", "").lowercase()
            val title = v.optString("title", "").trim().take(60).ifBlank { MakoLocalModels.voiceTitle(key) }
            if (MakoLocalModels.voiceKey(key) != key || !model.matches(sha) || !config.matches(sha)) null else Voice(key, title, model, config)
        }.distinctBy { it.key }
    }

    // ── This phone ──────────────────────────────────────────────────────────────────────

    private fun fileSha(f: File): String {
        val id = "${f.absolutePath}:${f.length()}:${f.lastModified()}"
        synchronized(shaCache) { shaCache[id]?.let { return it } }
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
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

    private fun modelFile(ctx: Context, key: String) = File(MakoLocalSpeech.voiceDir(ctx, key), MakoLocalSpeech.VOICE_MODEL)
    private fun configFile(ctx: Context, key: String) = File(MakoLocalSpeech.voiceDir(ctx, key), MakoLocalSpeech.VOICE_JSON)

    // GPT-SoVITS voices (about 600 MB each) stay on the phone; the backup carries Piper voices.
    private fun localVoices(ctx: Context): List<Voice> = MakoLocalSpeech.voices(ctx).filterNot { MakoLocalSpeech.isGsvVoice(ctx, it) }.map { k ->
        Voice(k, MakoLocalSpeech.title(ctx, k), fileSha(modelFile(ctx, k)), fileSha(configFile(ctx, k)))
    }

    private fun pushBlocking(ctx: Context) {
        val p = prefs(ctx)
        if (!p.getBoolean(KEY_ADOPTED, false)) return
        val voices = localVoices(ctx)
        val text = toJson(voices).toString()
        val hash = DocsSync.sha256Hex(text)
        if (hash == p.getString(KEY_LOCAL, "")) return
        val uploaded = p.getStringSet(KEY_UPLOADED, emptySet()).orEmpty().toMutableSet()
        val shas = voices.flatMap { listOf(it.model, it.config) }.distinct()
        try {
            for (v in voices) {
                for ((sha, file, mime) in listOf(
                    Triple(v.model, modelFile(ctx, v.key), "application/octet-stream"),
                    Triple(v.config, configFile(ctx, v.key), "application/json"),
                )) {
                    if (sha in uploaded) continue
                    NanoMuseCloud.mkPutVoice(ctx, sha, file, mime)
                    uploaded += sha
                    p.edit().putStringSet(KEY_UPLOADED, uploaded.toSet()).apply()
                }
            }
            NanoMuseCloud.mkKeepVoices(ctx, shas)
        } catch (e: NanoMuseCloud.CloudException) {
            if (e.status == 404 || e.status == 405 || e.status == 413 || (e.status == 400 && e.code == "bad_request")) return stop(e)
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
        val why = if (e.status == 413) "a voice is larger than the relay's BLOB_MAX_BYTES" else "the relay does not keep voices yet"
        AppLogger.info(TAG, "$why (${e.status} ${e.code}); update the relay to back them up")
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
        if (adopted && DocsSync.sha256Hex(toJson(localVoices(ctx)).toString()) != p.getString(KEY_LOCAL, "")) {
            pushBlocking(ctx) // both changed: this phone's voices win
            return
        }
        val item = MakoLayout.docsOf(NanoMuseCloud.docs(ctx, sinceRev = 0, meta = false))
            .firstOrNull { it.optString("name") == DOC && it.has("content") } ?: return
        val content = item.optString("content", "")
        val remote = runCatching { fromJson(JSONObject(content)) }.getOrNull()
        if (remote == null) {
            // the first builds kept Pocket TTS samples here (v1); a voice list replaces it
            if (!adopted) p.edit().putBoolean(KEY_ADOPTED, true).apply()
            pushBlocking(ctx)
            return
        }
        val local = localVoices(ctx).associateBy { it.key }
        val uploaded = p.getStringSet(KEY_UPLOADED, emptySet()).orEmpty().toMutableSet()
        var missing = 0
        for (v in remote) {
            val have = local[v.key]
            if (have != null && have.model == v.model && have.config == v.config) {
                uploaded += v.model
                uploaded += v.config
                continue
            }
            val tmp = File(ctx.cacheDir, "mako-piper-${System.nanoTime()}.onnx")
            val cfg = File(ctx.cacheDir, "mako-piper-${System.nanoTime()}.json")
            val ok = runCatching {
                NanoMuseCloud.mkGetClip(ctx, v.model, tmp) && fileSha(tmp) == v.model &&
                    NanoMuseCloud.mkGetClip(ctx, v.config, cfg) && fileSha(cfg) == v.config &&
                    MakoLocalSpeech.restoreVoice(ctx, v.key, v.title, tmp, cfg.readText())
            }.onFailure { AppLogger.warning(TAG, "voice ${v.key}: ${it.message}") }.getOrDefault(false)
            tmp.delete()
            cfg.delete()
            if (ok) {
                uploaded += v.model
                uploaded += v.config
            } else {
                missing++
            }
        }
        // Another device removed these; a first adoption keeps what this install added before.
        val extras = local.keys - remote.map { it.key }.toSet()
        if (adopted) extras.forEach { MakoLocalSpeech.restoreVoice(ctx, it, null, null, null) }
        val edit = p.edit().putBoolean(KEY_ADOPTED, true).putStringSet(KEY_UPLOADED, uploaded)
        val mergedExtras = !adopted && extras.isNotEmpty()
        if (!mergedExtras) edit.putString(KEY_LOCAL, DocsSync.sha256Hex(toJson(localVoices(ctx)).toString()))
        // a voice that did not come down is fetched again at the next start
        if (missing == 0) edit.putString(KEY_REMOTE, item.optString("sha256", "").ifBlank { DocsSync.sha256Hex(content) })
        edit.apply()
        AppLogger.info(TAG, "took the relay's voices: ${remote.size}" + if (missing > 0) ", $missing not downloaded yet" else "")
        if (mergedExtras) pushBlocking(ctx) // the voices added here before signing in go up too
    }
}
