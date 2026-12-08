package io.github.nanomuse.media

import android.util.Base64
import com.openminis.app.logging.AppLogger
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * makoMuse: clips through DeepInfra, for a DeepInfra provider picked as the video model.
 *
 * DeepInfra's video models do not speak Model Studio's task protocol ([VideoGen]); each is one
 * call, `POST https://api.deepinfra.com/v1/inference/{model}` with `{"prompt": …}`, answered when
 * the clip is done (minutes, not seconds) with `video_url`: a `data:video/mp4;base64,…` URI, an
 * https link or a path on DeepInfra's host. A starting picture goes as `image`, a data URI; a
 * model that takes none answers with its own error, which is passed on as it is.
 */
object MakoDeepInfraVideo {
    private const val TAG = "MakoDeepInfraVideo"
    const val HOST = "https://api.deepinfra.com"

    /** Video models DeepInfra lists, cheapest first; any other id typed in the picker works too. */
    val KNOWN_MODELS = listOf(
        "Wan-AI/Wan2.2-T2V-A14B",
        "Lightricks/LTX-2.3-Fast",
        "Lightricks/LTX-2.5-Fast",
        "Wan-AI/Wan2.6-T2V",
        "Wan-AI/Wan2.7-I2V",
        "Lightricks/LTX-2.5-Pro",
        "Wan-AI/Wan3.0-Video",
    )
    const val DEFAULT_MODEL = "Wan-AI/Wan2.2-T2V-A14B"

    /** Whether a provider's base URL is DeepInfra's. */
    fun speaks(baseUrl: String): Boolean = baseUrl.contains("deepinfra.com", ignoreCase = true)

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            // the answer comes when the clip is finished
            .readTimeout(15, TimeUnit.MINUTES)
            .callTimeout(16, TimeUnit.MINUTES)
            .build()
    }

    /** One clip from [prompt], starting from [png] when given. Returns the MP4 bytes. Blocks; call on IO. */
    suspend fun generate(
        apiKey: String,
        model: String,
        prompt: String,
        png: ByteArray?,
        onProgress: (VideoGen.Progress) -> Unit,
    ): ByteArray = coroutineScope {
        val body = JSONObject().put("prompt", prompt)
        if (png != null) body.put("image", "data:image/png;base64," + Base64.encodeToString(png, Base64.NO_WRAP))
        val req = Request.Builder()
            .url("$HOST/v1/inference/${model.trim().trimStart('/')}")
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        onProgress(VideoGen.Progress.Submitted)
        val started = System.currentTimeMillis()
        val ticker = launch {
            while (isActive) {
                delay(10_000)
                onProgress(VideoGen.Progress.Running(((System.currentTimeMillis() - started) / 1000).toInt()))
            }
        }
        val url = try {
            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    AppLogger.warning(TAG, "HTTP ${resp.code}: ${text.take(300)}")
                    throw VideoGen.VideoGenException("DeepInfra HTTP ${resp.code}" + errorMessage(text))
                }
                val json = runCatching { JSONObject(text) }.getOrElse { throw VideoGen.VideoGenException("DeepInfra: unreadable answer") }
                json.optString("video_url").ifBlank { json.optString("video") }.takeIf { it.isNotBlank() }
                    ?: throw VideoGen.VideoGenException("DeepInfra sent no video")
            }
        } catch (e: IOException) {
            if (e is VideoGen.VideoGenException) throw e
            throw VideoGen.VideoGenException("DeepInfra: ${e.message ?: "no answer"}")
        } finally {
            ticker.cancel()
        }
        onProgress(VideoGen.Progress.Downloading)
        when {
            url.startsWith("data:") -> Base64.decode(url.substringAfter(','), Base64.DEFAULT)
            url.startsWith("http://") || url.startsWith("https://") -> download(url)
            url.startsWith("/") -> download(HOST + url)
            else -> throw VideoGen.VideoGenException("DeepInfra sent an address this app cannot open")
        }.takeIf { it.isNotEmpty() } ?: throw VideoGen.VideoGenException("DeepInfra sent an empty video")
    }

    private fun download(url: String): ByteArray =
        http.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) throw VideoGen.VideoGenException("Video download failed (${resp.code})")
            resp.body?.bytes() ?: ByteArray(0)
        }

    /** DeepInfra answers errors as `{"detail": …}` or `{"error": {"message": …}}`. */
    private fun errorMessage(text: String): String = runCatching {
        val json = JSONObject(text)
        val detail = json.opt("detail")
        when {
            detail is String && detail.isNotBlank() -> detail
            detail != null && detail != JSONObject.NULL -> detail.toString()
            else -> json.optJSONObject("error")?.optString("message").orEmpty()
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }?.let { ": ${it.take(300)}" } ?: ""
}
