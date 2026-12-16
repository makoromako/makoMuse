package io.github.nanomuse.media

import android.content.Context
import android.util.Base64
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.data.model.ProviderType
import com.openminis.app.logging.AppLogger
import io.github.nanomuse.avatar.ImageGen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * makoMuse: pictures and clips through an OpenRouter key.
 *
 * OpenRouter's `/models` lists text models unless asked otherwise, so the pickers read the
 * media lists of their own: `GET /api/v1/images/models` and `GET /api/v1/videos/models`.
 * A picture is one call, `POST /api/v1/images` (base64 back in `data[].b64_json`). A clip is a
 * job: `POST /api/v1/videos`, then the `polling_url` until `completed`, then the bytes from
 * `GET /api/v1/videos/{id}/content?index=0`. Duration, resolution and aspect ratio are fitted
 * to what the model lists; the lowest listed resolution is used, the cheapest one.
 */
object MakoOpenRouterMedia {
    private const val TAG = "MakoOpenRouterMedia"
    const val ORIGIN = "https://openrouter.ai"
    const val API = "$ORIGIN/api/v1"

    /** Used when nothing was chosen: Wan 3.0 at 480p, a start frame allowed. */
    const val DEFAULT_VIDEO_MODEL = "alibaba/wan-3.0"

    private const val PREFS = "nanomuse"
    private const val KEY_IMAGES = "mk.openrouter.images."
    private const val KEY_IMAGES_AT = "mk.openrouter.images_at."
    private const val TTL_MS = 24 * 60 * 60_000L

    /** Whether [inst] is an OpenRouter provider. */
    fun speaks(inst: ProviderInstance): Boolean =
        inst.providerType == ProviderType.openRouter || ImageGen.baseUrlOf(inst).contains("openrouter.ai", ignoreCase = true)

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    private fun get(url: String, key: String): String {
        val req = Request.Builder().url(url).header("Authorization", "Bearer $key").get().build()
        return http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException("OpenRouter HTTP ${r.code}" + errorMessage(text))
            text
        }
    }

    private fun post(url: String, key: String, body: JSONObject): String {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $key")
            .header("Content-Type", "application/json")
            .header("X-Title", "makoMuse App")
            .post(plainJson(body).toRequestBody("application/json".toMediaType()))
            .build()
        return http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                AppLogger.warning(TAG, "POST $url HTTP ${r.code}: ${text.take(300)}")
                throw IOException("OpenRouter HTTP ${r.code}" + errorMessage(text))
            }
            text
        }
    }

    // ── pictures ─────────────────────────────────────────────────────────

    /** The picture models remembered for [inst]; null before the first look. */
    fun cachedImageModels(context: Context, inst: ProviderInstance): List<String>? {
        val raw = prefs(context).getString(KEY_IMAGES + inst.id, null) ?: return null
        return runCatching { JSONArray(raw).let { a -> List(a.length()) { a.optString(it) }.filter { it.isNotBlank() } } }.getOrNull()
    }

    fun imageListIsFresh(context: Context, inst: ProviderInstance): Boolean =
        System.currentTimeMillis() - prefs(context).getLong(KEY_IMAGES_AT + inst.id, 0L) < TTL_MS

    /** Reads OpenRouter's picture models for [key] and remembers them; null when it could not be reached. */
    suspend fun refreshImageModels(context: Context, inst: ProviderInstance, key: String): List<String>? = withContext(Dispatchers.IO) {
        val ids = runCatching { parseImageModels(get("$API/images/models", key)) }
            .onFailure { AppLogger.warning(TAG, "images/models: ${it.message}") }
            .getOrNull() ?: return@withContext null
        prefs(context).edit()
            .putString(KEY_IMAGES + inst.id, JSONArray(ids).toString())
            .putLong(KEY_IMAGES_AT + inst.id, System.currentTimeMillis())
            .apply()
        ids
    }

    /** Ids from `/images/models`, leaving out the ones that only edit or enlarge a picture. */
    fun parseImageModels(body: String): List<String> {
        val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("id") }
            .filter { it.isNotBlank() && !it.contains("edit", ignoreCase = true) && !it.contains("upscale", ignoreCase = true) }
            .distinct()
    }

    /** One picture from [prompt]; [referencePng] makes it an edit of that picture. Returns the image bytes. */
    suspend fun generateImage(key: String, model: String, prompt: String, size: String, referencePng: ByteArray? = null): ByteArray =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("model", model).put("prompt", prompt).put("n", 1)
            aspectOf(size)?.let { body.put("aspect_ratio", it) }
            if (referencePng != null) {
                body.put("input_references", JSONArray().put(imageRef(referencePng)))
            }
            val json = JSONObject(post("$API/images", key, body))
            val first = json.optJSONArray("data")?.optJSONObject(0) ?: throw IOException("OpenRouter sent no picture")
            val b64 = first.optString("b64_json")
            when {
                b64.isNotBlank() -> Base64.decode(b64.substringAfter("base64,"), Base64.DEFAULT)
                first.optString("url").startsWith("https://") -> download(first.optString("url"), null)
                else -> throw IOException("OpenRouter sent no picture")
            }
        }

    /** Whether [baseUrl] is OpenRouter's API. */
    fun isOpenRouterBase(baseUrl: String): Boolean = baseUrl.contains("openrouter.ai", ignoreCase = true)

    /**
     * The body of `POST /images` for an edit: OpenRouter has no `/images/edits`, the pictures to
     * work from go in `input_references` as data URLs ([refs] are bytes with their MIME type).
     */
    fun imagesBody(model: String, prompt: String, n: Int, size: String?, refs: List<Pair<ByteArray, String>>): JSONObject {
        val body = JSONObject().put("model", model).put("prompt", prompt).put("n", n)
        size?.let { aspectOf(it) }?.let { body.put("aspect_ratio", it) }
        if (refs.isNotEmpty()) {
            val list = JSONArray()
            refs.forEach { (bytes, mime) ->
                val type = mime.takeIf { it.startsWith("image/") } ?: "image/png"
                list.put(
                    JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:$type;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP))),
                )
            }
            body.put("input_references", list)
        }
        return body
    }

    /** "1024x1536" → "2:3"; null when it is not W×H. */
    fun aspectOf(size: String): String? {
        val (w, h) = size.lowercase().split('x', '*').mapNotNull { it.trim().toIntOrNull() }.takeIf { it.size == 2 } ?: return null
        if (w <= 0 || h <= 0) return null
        tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
        val g = gcd(w, h)
        return "${w / g}:${h / g}"
    }

    private fun imageRef(png: ByteArray) = JSONObject()
        .put("type", "image_url")
        .put("image_url", JSONObject().put("url", "data:image/png;base64," + Base64.encodeToString(png, Base64.NO_WRAP)))

    // ── clips ────────────────────────────────────────────────────────────

    /** What `/videos/models` says about one model; a null list means the model sets no limit. */
    data class VideoModel(
        val id: String,
        val durations: List<Int>?,
        val resolutions: List<String>?,
        val aspectRatios: List<String>?,
        val frameImages: List<String>?,
        val requiredInputs: List<String>?,
    ) {
        /** A model this app can drive: words, and at most a start picture, go in. */
        val usable: Boolean get() = requiredInputs.orEmpty().all { it == "text" || it == "image" }
    }

    /** The video models OpenRouter lists for [key]; null when it could not be reached. */
    suspend fun videoModels(key: String): List<VideoModel>? = withContext(Dispatchers.IO) {
        runCatching { parseVideoModels(get("$API/videos/models", key)) }
            .onFailure { AppLogger.warning(TAG, "videos/models: ${it.message}") }
            .getOrNull()
    }

    fun parseVideoModels(body: String): List<VideoModel> {
        val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).mapNotNull { i ->
            val o = data.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").ifBlank { o.optString("canonical_slug") }.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            VideoModel(
                id = id,
                durations = ints(o.opt("supported_durations")),
                resolutions = strings(o.opt("supported_resolutions")),
                aspectRatios = strings(o.opt("supported_aspect_ratios")),
                frameImages = strings(o.opt("supported_frame_images")),
                requiredInputs = strings(o.opt("required_input_modalities")),
            )
        }
    }

    private fun strings(v: Any?): List<String>? = (v as? JSONArray)?.let { a -> List(a.length()) { a.optString(it) }.filter { it.isNotBlank() } }

    /** An array of seconds, or `{min, max}`; -1 ("let the model choose") is left out. */
    private fun ints(v: Any?): List<Int>? = when (v) {
        is JSONArray -> List(v.length()) { v.optInt(it, Int.MIN_VALUE) }.filter { it > 0 }
        is JSONObject -> {
            val lo = v.optInt("min", -1); val hi = v.optInt("max", -1)
            if (lo > 0 && hi >= lo) (lo..hi).toList() else null
        }
        else -> null
    }

    /** The listed duration nearest [seconds] (the shorter on a tie); [seconds] when the model lists none. */
    fun pickDuration(wanted: Int, listed: List<Int>?): Int =
        listed?.filter { it > 0 }?.minWithOrNull(compareBy<Int>({ kotlin.math.abs(it - wanted) }, { it })) ?: wanted

    private val RES_ORDER = listOf("360p", "480p", "540p", "720p", "768p", "1080p", "1k", "2k", "4k")

    /** The cheapest listed resolution; null lets the provider use its default. */
    fun pickResolution(listed: List<String>?): String? =
        listed?.minByOrNull { r -> RES_ORDER.indexOf(r.lowercase()).let { if (it < 0) RES_ORDER.size else it } }

    /** [wanted] when listed (or nothing is listed), else 16:9 when listed, else the first. */
    fun pickAspect(wanted: String, listed: List<String>?): String? = when {
        listed.isNullOrEmpty() -> wanted
        wanted in listed -> wanted
        "16:9" in listed -> "16:9"
        else -> listed.first()
    }

    /** One clip from [prompt], starting from [png] when given. Returns the MP4 bytes. */
    suspend fun generateVideo(
        key: String,
        model: String,
        prompt: String,
        png: ByteArray?,
        seconds: Int,
        ratio: String?,
        onProgress: (VideoGen.Progress) -> Unit,
    ): ByteArray = withContext(Dispatchers.IO) {
        val meta = videoModels(key)?.firstOrNull { it.id == model }
        val body = JSONObject().put("model", model).put("prompt", prompt)
        body.put("duration", pickDuration(seconds, meta?.durations))
        pickResolution(meta?.resolutions)?.let { body.put("resolution", it) }
        if (png != null) {
            body.put(
                "frame_images",
                JSONArray().put(imageRef(png).put("frame_type", "first_frame")),
            )
        } else if (ratio != null) {
            pickAspect(ratio, meta?.aspectRatios)?.let { body.put("aspect_ratio", it) }
        }
        if (png != null) onProgress(VideoGen.Progress.Uploading)
        val submitted = try {
            JSONObject(post("$API/videos", key, body))
        } catch (e: IOException) {
            throw VideoGen.VideoGenException(e.message ?: "OpenRouter refused the clip")
        }
        val id = submitted.optString("id").takeIf { it.isNotBlank() } ?: throw VideoGen.VideoGenException("OpenRouter sent no job id")
        val pollUrl = submitted.optString("polling_url").takeIf { it.isNotBlank() }
            ?.let { if (it.startsWith("http")) it else ORIGIN + it } ?: "$API/videos/$id"
        onProgress(VideoGen.Progress.Submitted)
        val started = System.currentTimeMillis()
        var job: JSONObject
        while (true) {
            delay(5_000)
            // a poll that fails to arrive is asked again; only the job's own word ends it
            val polled = runCatching { JSONObject(get(pollUrl, key)) }.getOrNull()
            val status = polled?.optString("status").orEmpty()
            if (polled != null && status == "completed") {
                job = polled
                break
            }
            if (polled != null && status in setOf("failed", "cancelled", "expired")) {
                throw VideoGen.VideoGenException("OpenRouter: the clip $status" + (jobError(polled)?.let { ": $it" } ?: ""))
            }
            if (System.currentTimeMillis() - started > 30 * 60_000L) throw VideoGen.VideoGenException("OpenRouter: no clip after 30 minutes")
            onProgress(VideoGen.Progress.Running(((System.currentTimeMillis() - started) / 1000).toInt()))
        }
        onProgress(VideoGen.Progress.Downloading)
        val bytes = runCatching { download("$API/videos/$id/content?index=0", key) }.getOrElse {
            // the pre-signed link, when the content route is refused
            val signed = job.optJSONArray("urls")?.optString(0).orEmpty()
            if (signed.startsWith("https://")) download(signed, null) else throw VideoGen.VideoGenException("Video download failed: ${it.message}")
        }
        bytes.takeIf { it.isNotEmpty() } ?: throw VideoGen.VideoGenException("OpenRouter sent an empty video")
    }

    private fun jobError(job: JSONObject): String? {
        val e = job.opt("error") ?: return null
        return when (e) {
            is JSONObject -> e.optString("message").ifBlank { e.toString() }
            JSONObject.NULL -> null
            else -> e.toString()
        }?.take(300)
    }

    private fun download(url: String, key: String?): ByteArray {
        val b = Request.Builder().url(url).get()
        if (key != null) b.header("Authorization", "Bearer $key")
        return http.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body?.bytes() ?: ByteArray(0)
        }
    }

    /**
     * The body as JSON with its slashes left plain. Android's org.json writes every `/` as `\/`,
     * which JSON allows, but OpenRouter reads a reference picture's data URL without undoing it
     * and refuses `image\/png` (and the base64 after it holds slashes too). Escapes are read in
     * pairs, so only an escaped slash changes and a real backslash (`\\`) stays as it is.
     */
    fun plainJson(body: JSONObject): String {
        val s = body.toString()
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                val next = s[i + 1]
                if (next == '/') out.append('/') else out.append(c).append(next)
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    /** OpenRouter answers errors as `{"error": {"message": …}}`. */
    private fun errorMessage(text: String): String = runCatching {
        JSONObject(text).optJSONObject("error")?.optString("message").orEmpty()
    }.getOrNull()?.takeIf { it.isNotBlank() }?.let { ": ${it.take(300)}" } ?: ""

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
