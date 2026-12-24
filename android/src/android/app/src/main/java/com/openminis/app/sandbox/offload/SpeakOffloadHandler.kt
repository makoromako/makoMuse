package com.openminis.app.sandbox.offload

import android.content.Context
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.util.Log
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import com.openminis.app.speech.TextToSpeechManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * android-speak — speak text aloud via Android TTS.
 *
 * T60: re-aligned with iOS `apple-speak` (NativeOffloads/SpeakOffload.m).
 * Subcommand model:
 *
 *   android-speak speak <text> [--voice tag] [--rate F] [--pitch F] [--volume F]
 *   android-speak stop
 *   android-speak voices [--language prefix]
 *
 * Back-compat: the legacy positional form (`android-speak Hello world`) still
 * works because the dispatcher falls through to `speak` when the first
 * positional isn't a known subcommand keyword. The legacy `--stop` flag is
 * also still honoured so any agent prompt that learned the old form before
 * this commit doesn't regress.
 *
 * Init order: TTS initialisation is asynchronous, so the first `speak` call
 * after boot can race and silently no-op on slower devices. We wait up to 2s
 * for init, and if still unready return a structured error so the model knows
 * speech didn't actually play.
 *
 * Voice resolution: iOS treats `--voice` as a BCP-47 language tag (passed to
 * `AVSpeechSynthesisVoice voiceWithLanguage:`). Android's TTS API exposes
 * voices by identifier AND by Locale; we accept the iOS-style language tag
 * via `Locale.forLanguageTag(...)` for cross-platform parity, and additionally
 * try to match an exact voice identifier when `voices` enumeration finds one.
 */
class SpeakOffloadHandler(private val context: Context) : NativeOffloadHandler {
    private val tts = TextToSpeechManager().also { it.init(context) }

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)

        // Legacy `--stop` flag — pre-T60 callers used it as a synonym for
        // the `stop` subcommand. Honour it before the subcommand dispatch
        // so old prompts keep working.
        if (args.hasFlag("stop")) return cmdStop(args)
        // Legacy `--status` is dropped from the iOS spec but kept on
        // Android as a debug aid (no iOS analogue). Same back-compat.
        if (args.hasFlag("status")) return buildStatus(args)

        val sub = args.positional.firstOrNull()
        return try {
            when (sub) {
                // makoMuse: --out saves the speech to a file instead of playing it
                "speak" -> if (args.get("out") != null) mkSpeakToFile(args, request.cwd, dropFirstPositional = true) else cmdSpeak(args, dropFirstPositional = true)
                "stop" -> cmdStop(args)
                "voices" -> cmdVoices(args)
                null -> NativeOffloadResult(2, "android-speak: missing command\n$HELP")
                else -> {
                    // Backwards-compat: treat the whole positional list as
                    // free-form text. Mirrors the pre-T60 invocation
                    // `android-speak Hello world`.
                    if (args.get("out") != null) mkSpeakToFile(args, request.cwd, dropFirstPositional = false) // makoMuse
                    else cmdSpeak(args, dropFirstPositional = false)
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "uncaught: ${e.message}", e)
            val body = JSONObject()
                .put("error", "internal")
                .put("message", e.message ?: "unknown")
                .toString()
            NativeOffloadResult(1, OffloadOutput.formatBody(body, args) + "\n")
        }
    }

    // ── Subcommands ──────────────────────────────────────────────────────────

    private fun cmdSpeak(args: OffloadArgs, dropFirstPositional: Boolean): NativeOffloadResult {
        val textParts = if (dropFirstPositional) args.positional.drop(1) else args.positional
        val text = io.github.nanomuse.speech.MakoMoods.strip((args.get("text") ?: textParts.joinToString(" ")).trim()) // makoMuse: mood tags are not read out
        if (text.isBlank()) {
            return NativeOffloadResult(2, "android-speak: missing <text>\n$HELP")
        }
        if (!waitForInit(2_000)) {
            val body = JSONObject()
                .put("error", "tts_unavailable")
                .put(
                    "message",
                    "No usable text-to-speech engine is installed on this device " +
                        "(common on Huawei HMS-only devices and some stripped China ROMs). " +
                        "Ask the user to install a TTS engine — on most devices " +
                        "'Google Text-to-speech' from the Play Store or an OEM equivalent works.",
                )
                .put("available_engines", JSONArray(probeEngineNames()))
                .toString()
            return NativeOffloadResult(1, OffloadOutput.formatBody(body, args) + "\n")
        }

        // Voice / language: --voice takes precedence and is treated as a
        // BCP-47 language tag (matches iOS). Empty / invalid tags fall
        // through to the auto-detect path inside speak().
        val voiceTag = args.get("voice")
        if (!voiceTag.isNullOrBlank()) {
            tts.setLanguage(Locale.forLanguageTag(voiceTag))
        }

        args.getDouble("rate")?.let { tts.speechRate = it.toFloat() }
        args.getDouble("pitch")?.let { tts.speechPitch = it.toFloat() }
        args.getDouble("volume")?.let { tts.speechVolume = it.toFloat() }

        tts.speak(text)
        val preview = if (text.length > 100) text.take(100) + "..." else text
        val body = JSONObject()
            .put("text", preview)
            .put("voice", voiceTag ?: "auto")
            .put("rate", tts.speechRate.toDouble())
            .put("pitch", tts.speechPitch.toDouble())
            .put("characters", text.length)
            .put("status", "speaking")
            .toString()
        return NativeOffloadResult(0, OffloadOutput.formatBody(body, args) + "\n")
    }

    /**
     * makoMuse: `speak … --out <file>` saves the speech instead of playing it. With the Text to
     * speech model picked on Settings → Models (a provider's model) the file is what that model
     * makes (mp3 or wav); with a Piper voice on the phone, the phone's own voice, or
     * `--engine system`, it is a wav. The
     * extension follows the bytes (`note.mp3` becomes `note.wav` when wav came back).
     */
    private fun mkSpeakToFile(args: OffloadArgs, cwd: String, dropFirstPositional: Boolean): NativeOffloadResult {
        val textParts = if (dropFirstPositional) args.positional.drop(1) else args.positional
        val text = (args.get("text") ?: textParts.joinToString(" ")).trim()
        if (text.isBlank()) return NativeOffloadResult(2, "android-speak: missing <text>\n$HELP")
        val out = args.get("out")!!.trim()
        val linux = if (out.startsWith("/")) out else cwd.trimEnd('/') + "/" + out
        val engine = args.get("engine")?.lowercase()
        if (engine != null && engine != "model" && engine != "system") {
            return NativeOffloadResult(2, "android-speak: --engine is model or system\n")
        }
        val repo = (context.applicationContext as? com.openminis.app.MinisApp)?.providerRepositoryOrNull
        // makoMuse: a Piper voice on the phone, when one is the Text to speech pick.
        val local = if (engine == "system") null else io.github.nanomuse.speech.MakoLocalSpeech.pickedVoice(context)
            ?.takeIf { io.github.nanomuse.speech.MakoLocalSpeech.hasVoice(context, it) }
        val choice = if (engine == "system" || local != null) null else runCatching { repo?.resolveVoiceOutputChoice()?.entry }.getOrNull()
        if (engine == "model" && choice == null && local == null) {
            return mkError(args, "no_tts_model", "No provider model is picked for Text to speech. Pick one on Settings → Models (minis://settings/models), or use --engine system.")
        }
        val bytes: ByteArray
        val used: String
        if (local != null) {
            bytes = try {
                io.github.nanomuse.speech.MakoLocalSpeech.synthesize(context, text, local)
            } catch (e: Exception) {
                return mkError(args, "tts_failed", e.message ?: "speech failed")
            }
            used = "piper:$local"
        } else if (choice != null && repo != null) {
            val text = io.github.nanomuse.speech.MakoMoods.strip(text) // makoMuse: mood tags are for the phone's GPT-SoVITS voices
            val (inst, entry) = choice
            val key = repo.loadApiKey(inst.id) ?: return mkError(args, "no_key", "No API key for ${inst.label}.")
            val voice = com.openminis.app.provider.voice.VoiceProviderFactory.make(inst, key)
                ?.takeIf { it.supportsVoiceOutput }
                ?: return mkError(args, "no_tts_adapter", "${inst.label} cannot make speech here.")
            bytes = try {
                kotlinx.coroutines.runBlocking {
                    voice.synthesize(
                        com.openminis.app.provider.voice.VoiceOutputRequest(
                            input = text,
                            model = entry.model.id,
                            voice = args.get("voice") ?: entry.model.id,
                            responseFormat = voice.preferredOutputFormat(entry.model.id),
                        ),
                    )
                }
            } catch (e: Exception) {
                return mkError(args, "tts_failed", e.message ?: "speech failed")
            }
            used = entry.model.id
        } else {
            bytes = mkSystemToWav(io.github.nanomuse.speech.MakoMoods.strip(text), args.get("voice")) ?: return mkError(args, "tts_unavailable", "The phone's own voice could not make a file.") // makoMuse: no mood tags
            used = "system"
        }
        val fitted = io.github.nanomuse.media.MakoSniff.fitExtension(linux, bytes)
        val host = com.openminis.app.sandbox.PRootKernel.resolveHostPath(fitted)
            ?: return mkError(args, "bad_path", "Cannot write $fitted.")
        try {
            host.parentFile?.mkdirs()
            host.writeBytes(bytes)
        } catch (e: Exception) {
            return mkError(args, "write_failed", "Cannot write $fitted: ${e.message}")
        }
        val body = JSONObject()
            .put("ok", true)
            .put("path", fitted)
            .put("bytes", bytes.size)
            .put("engine", if (used == "system") "system" else "model")
            .put("model", used)
            .put("characters", text.length)
        return NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(), args) + "\n")
    }

    private fun mkError(args: OffloadArgs, code: String, message: String): NativeOffloadResult =
        NativeOffloadResult(1, OffloadOutput.formatBody(JSONObject().put("error", code).put("message", message).toString(), args) + "\n")

    /** The phone's own voice into a wav, through a TextToSpeech of its own; null when it cannot. */
    private fun mkSystemToWav(text: String, voiceTag: String?): ByteArray? {
        val ready = java.util.concurrent.CountDownLatch(1)
        var ok = false
        val engine = TextToSpeech(context.applicationContext) { status -> ok = status == TextToSpeech.SUCCESS; ready.countDown() }
        try {
            if (!ready.await(5, java.util.concurrent.TimeUnit.SECONDS) || !ok) return null
            if (!voiceTag.isNullOrBlank()) engine.setLanguage(Locale.forLanguageTag(voiceTag))
            val file = java.io.File(context.cacheDir, "speak-${System.nanoTime()}.wav")
            val done = java.util.concurrent.CountDownLatch(1)
            var failed = false
            engine.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) { done.countDown() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { failed = true; done.countDown() }
                override fun onError(utteranceId: String?, errorCode: Int) { failed = true; done.countDown() }
            })
            val id = "mk-${System.nanoTime()}"
            if (engine.synthesizeToFile(text, android.os.Bundle(), file, id) != TextToSpeech.SUCCESS) return null
            if (!done.await(120, java.util.concurrent.TimeUnit.SECONDS) || failed || !file.isFile) return null
            return file.readBytes().also { file.delete() }
        } finally {
            runCatching { engine.shutdown() }
        }
    }

    private fun cmdStop(args: OffloadArgs): NativeOffloadResult {
        tts.stop()
        val body = JSONObject().put("status", "stopped").toString()
        return NativeOffloadResult(0, OffloadOutput.formatBody(body, args) + "\n")
    }

    /**
     * List installed voices. iOS returns id/name/language/quality/gender for
     * each `AVSpeechSynthesisVoice`. Android `TextToSpeech.voices` (API 21+)
     * exposes equivalent fields:
     *   - `Voice.name`            → both id+name (Android doesn't separate)
     *   - `Voice.locale.toLanguageTag()` → language
     *   - `Voice.quality`         → mapped to default/enhanced/premium
     *   - `Voice.features`        → no gender field, marked "unspecified"
     */
    private fun cmdVoices(args: OffloadArgs): NativeOffloadResult {
        if (!waitForInit(2_000)) {
            val body = JSONObject()
                .put("error", "tts_unavailable")
                .put("voices", JSONArray())
                .put("count", 0)
                .toString()
            return NativeOffloadResult(1, OffloadOutput.formatBody(body, args) + "\n")
        }
        val languagePrefix = args.get("language")
        val items = JSONArray()
        // Pull voices through a fresh probe — the long-lived
        // [TextToSpeechManager] doesn't expose them, and a probe is cheap.
        val probe = TextToSpeech(context.applicationContext, null)
        try {
            // Voices are enumerable as soon as the engine is installed; a
            // 200ms post-construction settle is enough on every device I've
            // tested. waitForInit above already established this engine is
            // alive globally, so the probe constructor inheriting the same
            // engine binding shouldn't need a long wait.
            Thread.sleep(200)
            val voices: Set<Voice>? = probe.voices
            voices?.forEach { v ->
                val tag = v.locale?.toLanguageTag() ?: ""
                if (!languagePrefix.isNullOrBlank() && !tag.startsWith(languagePrefix)) {
                    return@forEach
                }
                val quality = when (v.quality) {
                    Voice.QUALITY_VERY_HIGH, Voice.QUALITY_HIGH -> "premium"
                    Voice.QUALITY_NORMAL -> "enhanced"
                    else -> "default"
                }
                items.put(
                    JSONObject()
                        .put("id", v.name ?: "")
                        .put("name", v.name ?: "")
                        .put("language", tag)
                        .put("quality", quality)
                        .put("gender", "unspecified"),
                )
            }
        } finally {
            try { probe.shutdown() } catch (_: Throwable) {}
        }
        val body = JSONObject()
            .put("voices", items)
            .put("count", items.length())
            .toString()
        return NativeOffloadResult(0, OffloadOutput.formatBody(body, args) + "\n")
    }

    // ── Diagnostics (Android-only, no iOS analogue) ──────────────────────────

    private fun buildStatus(args: OffloadArgs): NativeOffloadResult {
        val engines = probeEngineNames()
        val ready = waitForInit(500)
        val body = JSONObject()
            .put("ready", ready)
            .put("speaking", tts.isSpeaking.value)
            .put("rate", tts.speechRate.toDouble())
            .put("pitch", tts.speechPitch.toDouble())
            .put("available_engines", JSONArray(engines))
        return NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(2), args) + "\n")
    }

    private fun waitForInit(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!tts.isInitialized && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(50) } catch (_: InterruptedException) { break }
        }
        return tts.isInitialized
    }

    /** Best-effort: enumerate installed TTS engines via a throw-away TextToSpeech probe. */
    private fun probeEngineNames(): List<String> {
        return try {
            val probe = TextToSpeech(context.applicationContext, null)
            try {
                probe.engines.orEmpty().mapNotNull { it.name }
            } finally {
                try { probe.shutdown() } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    @Suppress("unused")
    private val androidApiLevel: Int = Build.VERSION.SDK_INT

    companion object {
        private const val TAG = "SpeakOffload"
        private const val HELP = """android-speak — speak text aloud via Android TTS

Usage:
  android-speak <command> [options]

COMMANDS:
  speak       Synthesize speech from text
  voices      List available voices
  stop        Stop current speech

COMMON OPTIONS:
  --help, -h           Show this help message
  --compact            Minimize JSON output
  -q, --quiet          Output only data field

SPEAK OPTIONS:
  --text <string>      Text to speak (positional also accepted)
  --voice <tag>        BCP-47 language tag (e.g. en-US, zh-CN)
  --rate <0.1-3.0>     Speech rate (default: 1.0)
  --pitch <0.5-2.0>    Pitch multiplier (default: 1.0)
  --volume <0.0-1.0>   Volume (default: 1.0)
  --out <file>         Save the speech to this file instead of playing it. Uses the
                       Text to speech model picked on Settings → Models, else the
                       phone's own voice (wav). The extension follows the audio.
  --engine <name>      With --out: model (the picked model) or system (the phone)

VOICES OPTIONS:
  --language <prefix>  Filter by language prefix (e.g. "en")

EXAMPLES:
  android-speak speak "Hello world"
  android-speak speak --text "Bonjour" --voice fr-FR --rate 0.5
  android-speak voices --language en
  android-speak speak --out /root/note.mp3 "Your order is ready"
  android-speak stop

Returns structured JSON on errors:
  {"error":"tts_unavailable","message":"...","available_engines":[...]}
"""
    }
}
