package io.github.nanomuse.media

import android.content.Context
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.provider.voice.VoiceOutputFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * makoMuse: OpenRouter's speech models. OpenRouter now has `POST /api/v1/audio/speech` (text to
 * speech, OpenAI's request) and `POST /api/v1/audio/transcriptions` (speech to text, also taking
 * OpenAI's multipart form), but neither kind of model is in its default model list: they are
 * listed with `GET /api/v1/models?output_modalities=speech` and `…=transcription`. Those lists
 * are read once a day per key for the speech pickers on Settings → Models, and kept here so the
 * voice provider knows which ids go to the transcription endpoint and which voices a speech
 * model takes ([voiceFor]).
 */
object MakoOpenRouterSpeech {
    enum class Kind(val modality: String) { TTS("speech"), ASR("transcription") }

    data class SpeechModel(val id: String, val name: String, val voices: List<String> = emptyList())

    private const val PREFS = "mako_openrouter_speech"
    private const val TTL_MS = 24 * 60 * 60_000L

    @Volatile private var ttsIndex: Map<String, List<String>> = emptyMap()
    @Volatile private var asrIds: Set<String> = emptySet()
    @Volatile private var chosenVoices: Map<String, String> = emptyMap()

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Loads what was read before, so the voice provider knows the ids from the first request. */
    fun init(context: Context) {
        val p = prefs(context)
        val tts = HashMap<String, List<String>>()
        val asr = HashSet<String>()
        p.all.forEach { (k, v) ->
            val text = v as? String ?: return@forEach
            when {
                k.startsWith("list.tts.") -> parse(text).forEach { tts[it.id] = it.voices }
                k.startsWith("list.asr.") -> parse(text).forEach { asr += it.id }
                k.startsWith("voice.") -> Unit
            }
        }
        ttsIndex = tts
        asrIds = asr
        chosenVoices = p.all.filterKeys { it.startsWith("voice.") }
            .mapNotNull { (k, v) -> (v as? String)?.let { k.removePrefix("voice.") to it } }.toMap()
    }

    /** The models of [kind] last read for [inst], or null when never read. */
    fun cached(context: Context, inst: ProviderInstance, kind: Kind): List<SpeechModel>? =
        prefs(context).getString("list.${kind.name.lowercase()}.${inst.id}", null)?.let { parse(it) }

    fun isFresh(context: Context, inst: ProviderInstance): Boolean =
        System.currentTimeMillis() - prefs(context).getLong("at.${inst.id}", 0L) < TTL_MS

    /** Reads both lists for [inst] with its [key]; keeps what was there when a list cannot be read. */
    suspend fun refresh(context: Context, inst: ProviderInstance, key: String) = withContext(Dispatchers.IO) {
        val edit = prefs(context).edit()
        var any = false
        for (kind in Kind.entries) {
            val body = runCatching { get("${MakoOpenRouterMedia.API}/models?output_modalities=${kind.modality}", key) }.getOrNull() ?: continue
            val models = parse(body)
            edit.putString("list.${kind.name.lowercase()}.${inst.id}", JSONObject().put("data", toJson(models)).toString())
            any = true
        }
        if (any) edit.putLong("at.${inst.id}", System.currentTimeMillis())
        edit.commit()
        init(context)
    }

    private fun get(url: String, key: String): String {
        val req = Request.Builder().url(url).header("Authorization", "Bearer $key").get().build()
        return http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException("OpenRouter HTTP ${r.code}")
            text
        }
    }

    /** A models list (`{data: [{id, name, supported_voices}]}`), voices given as names or as objects. */
    fun parse(body: String): List<SpeechModel> {
        val data = runCatching { JSONObject(body).optJSONArray("data") }.getOrNull() ?: return emptyList()
        val out = ArrayList<SpeechModel>()
        for (i in 0 until data.length()) {
            val m = data.optJSONObject(i) ?: continue
            val id = m.optString("id", "").trim()
            if (id.isEmpty() || out.any { it.id == id }) continue
            val voices = (m.optJSONArray("supported_voices") ?: m.optJSONArray("voices"))?.let { a ->
                (0 until a.length()).mapNotNull { j ->
                    when (val v = a.opt(j)) {
                        is String -> v
                        is JSONObject -> v.optString("id", "").ifEmpty { v.optString("voice_id", "").ifEmpty { v.optString("name", "") } }
                        else -> null
                    }?.trim()?.takeIf { it.isNotEmpty() }
                }.distinct()
            }.orEmpty()
            out += SpeechModel(id, m.optString("name", "").trim().ifEmpty { id }, voices)
        }
        return out
    }

    private fun toJson(models: List<SpeechModel>) = JSONArray().also { a ->
        models.forEach { m -> a.put(JSONObject().put("id", m.id).put("name", m.name).put("supported_voices", JSONArray(m.voices))) }
    }

    // ── what the voice provider asks ────────────────────────────────────

    /**
     * A model that only turns speech into text or text into speech, so not one to chat with:
     * audio in without text in, audio out without text out, or an id from OpenRouter's own
     * transcription or speech list.
     */
    fun isSpeechOnly(model: LLMModel): Boolean {
        val ins = model.inputModalities.orEmpty().map { it.lowercase() }
        val outs = model.outputModalities.orEmpty().map { it.lowercase() }
        return ("audio" in ins && "text" !in ins) || ("audio" in outs && "text" !in outs) ||
            isTranscriptionModel(model.id) || isSpeechModel(model.id)
    }

    @Volatile private var formats: Map<String, VoiceOutputFormat> = emptyMap()

    /** The audio format [modelId] asked for after refusing mp3, if it did. */
    fun formatFor(modelId: String): VoiceOutputFormat? = formats[modelId]

    fun rememberFormat(modelId: String, format: VoiceOutputFormat) {
        formats = formats + (modelId to format)
    }

    /**
     * The format to try after a refusal like `response_format "mp3" is not supported by this
     * provider. Supported: pcm, wav.`: the first of wav, mp3, opus and aac the message lists
     * (raw pcm has no header to play it by), wav when it lists none. Null for other errors.
     */
    fun formatFromRefusal(message: String?): VoiceOutputFormat? {
        val m = message ?: return null
        if (!m.contains("response_format", ignoreCase = true)) return null
        val listed = m.substringAfter("upported:", "").lowercase()
        return listOf(VoiceOutputFormat.WAV, VoiceOutputFormat.MP3, VoiceOutputFormat.OPUS, VoiceOutputFormat.AAC)
            .firstOrNull { Regex("\\b${it.wireValue}\\b").containsMatchIn(listed) } ?: VoiceOutputFormat.WAV
    }

    /** An id from OpenRouter's transcription list: it goes to /audio/transcriptions, not to chat. */
    fun isTranscriptionModel(modelId: String): Boolean = modelId in asrIds

    /** An id from OpenRouter's speech list: it goes to /audio/speech. */
    fun isSpeechModel(modelId: String): Boolean = modelId in ttsIndex

    fun voicesOf(modelId: String): List<String> = ttsIndex[modelId].orEmpty()

    /** The voice the person chose for [modelId], if any. */
    fun chosenVoice(modelId: String): String? = chosenVoices[modelId]

    fun setVoice(context: Context, modelId: String, voice: String?) {
        prefs(context).edit().apply { if (voice == null) remove("voice.$modelId") else putString("voice.$modelId", voice) }.apply()
        chosenVoices = if (voice == null) chosenVoices - modelId else chosenVoices + (modelId to voice)
    }

    /**
     * The voice to send for [modelId]: the person's choice; else [requested] when the model lists
     * it (read-aloud sends the model id, which is no voice); else the model's first listed voice;
     * else [fallback].
     */
    fun voiceFor(modelId: String, requested: String?, fallback: String): String {
        val listed = voicesOf(modelId)
        chosenVoice(modelId)?.takeIf { listed.isEmpty() || it in listed }?.let { return it }
        requested?.takeIf { it.isNotEmpty() && it != modelId && (listed.isEmpty() || it in listed) }?.let { return it }
        return listed.firstOrNull() ?: fallback
    }
}
