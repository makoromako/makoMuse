package io.github.nanomuse.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import com.openminis.app.sandbox.offload.OffloadArgs
import com.openminis.app.sandbox.offload.OffloadOutput
import io.github.nanomuse.sandbox.SandboxPaths
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * makoMuse: `pocket-tts`, the agent's text to speech on the phone (Kyutai Pocket TTS through
 * sherpa-onnx, English, no network). It speaks aloud or saves a .wav, in a bundled voice, a
 * saved one, or the voice of any audio sample, and keeps new voices (`clone`) for the user's
 * read-aloud to use too. Replaces android-speak when the phone's own engines are off.
 */
class PocketTtsOffloadHandler(context: Context) : NativeOffloadHandler {

    private val app = context.applicationContext
    private val playLock = Any()
    private var player: MediaPlayer? = null

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1), setOf("use", "wait", "pick", "no-keep", "help", "h"))
        val sub = args.positional.firstOrNull()
        if (args.hasFlag("h", "help") || sub == "help") return NativeOffloadResult(0, HELP)
        return try {
            when (sub) {
                "speak", "say" -> speak(args, request)
                "stop" -> stop(args)
                "voices" -> voices(args)
                "clone" -> clone(args, request)
                "use" -> use(args)
                "delete" -> delete(args)
                "status" -> status(args)
                "download" -> download(args)
                null -> NativeOffloadResult(2, "pocket-tts: missing command\n$HELP")
                else -> NativeOffloadResult(2, "pocket-tts: unknown command '$sub'\n$HELP")
            }
        } catch (e: Throwable) {
            err(args, "failed", e.message ?: e.javaClass.simpleName)
        }
    }

    private fun speak(args: OffloadArgs, req: NativeOffloadRequest): NativeOffloadResult {
        if (!MakoLocalSpeech.isReady(app, MakoLocalModels.POCKET)) {
            return err(args, "not_downloaded", "Pocket TTS is not on the phone yet. Run `pocket-tts download`, then `pocket-tts status` until it says downloaded.")
        }
        val textFile = args.get("text-file")
        val raw = if (textFile != null) {
            val f = host(textFile, req)?.takeIf { it.isFile } ?: return err(args, "bad_path", "Cannot read $textFile.")
            f.readText()
        } else {
            args.get("text") ?: args.positional.drop(1).joinToString(" ")
        }
        val text = raw.trim()
        if (text.isEmpty()) return NativeOffloadResult(2, "pocket-tts: missing <text>\n$HELP")

        val voiceArg = args.get("voice")
        var voiceName: String? = null
        var sample: File? = null
        if (voiceArg != null) {
            if (MakoLocalSpeech.voiceFile(app, voiceArg) != null) {
                voiceName = voiceArg
            } else {
                val f = host(voiceArg, req)?.takeIf { it.isFile }
                    ?: return err(args, "unknown_voice", "There is no voice or file called $voiceArg. `pocket-tts voices` lists the voices.")
                val (samples, rate) = MakoAudioDecode.decode(app, Uri.fromFile(f))
                    ?: return err(args, "bad_audio", "Cannot read $voiceArg as audio.")
                sample = File(app.cacheDir, "pocket-ref-${System.nanoTime()}.wav").apply { writeBytes(MakoLocalModels.wav16(samples, rate)) }
            }
        }
        val started = System.currentTimeMillis()
        val wav = try {
            MakoLocalSpeech.synthesize(app, text, voiceName, sample)
        } finally {
            sample?.delete()
        }
        val took = System.currentTimeMillis() - started
        val seconds = MakoLocalModels.pcm16Of(wav)?.let { (s, r) -> s.size.toDouble() / r } ?: 0.0
        val body = JSONObject()
            .put("ok", true)
            .put("voice", voiceName ?: if (voiceArg != null) "sample:$voiceArg" else MakoLocalSpeech.voice(app))
            .put("seconds", Math.round(seconds * 10) / 10.0)
            .put("took_ms", took)
            .put("characters", text.length)

        val out = args.get("out")
        if (out != null) {
            val linux = io.github.nanomuse.media.MakoSniff.fitExtension(abs(out, req.cwd), wav)
            val f = SandboxPaths.host(app, linux, req.sessionId) ?: return err(args, "bad_path", "Cannot write $linux.")
            f.parentFile?.mkdirs()
            f.writeBytes(wav)
            return ok(args, body.put("path", linux).put("bytes", wav.size))
        }
        // A copy stays in the chat's attachments, so the reply can carry it and it can be played again.
        if (!args.hasFlag("no-keep")) {
            val name = MakoKeptSpeech.nameFor()
            val named = voiceName ?: if (voiceArg == null) MakoLocalSpeech.voice(app) else null
            val alt = named?.let { "Speech, " + MakoLocalModels.voiceTitle(it) } ?: "Speech"
            SandboxPaths.host(app, "/var/minis/attachments/$name", req.sessionId)?.let { kept ->
                runCatching {
                    kept.parentFile?.mkdirs()
                    kept.writeBytes(wav)
                    body.put("kept", "minis://attachments/$name")
                        .put("embed", "![$alt](minis://attachments/$name)")
                        .put("note", "Put the embed line on its own line in your reply: the person gets a player there and can play it again for a week.")
                }
            }
            runCatching { MakoKeptSpeech.sweep(app) }
        }
        val file = File(app.cacheDir, "pocket-say-${System.nanoTime()}.wav").apply { writeBytes(wav) }
        play(file, args.hasFlag("wait"))
        // Read replies skips this turn's written reply, so the same words are not said twice.
        MakoAudioGate.agentSpoke(req.sessionId)
        return ok(args, body.put("played", true).put("waited", args.hasFlag("wait")))
    }

    private val audioManager by lazy { app.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private var focus: AudioFocusRequest? = null
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Stops what it is saying, when another sound in the app or another app takes over. */
    private fun silence() {
        synchronized(playLock) {
            val p = player ?: return
            player = null
            runCatching { p.stop() }
            runCatching { p.release() }
        }
        letGo()
    }

    private fun letGo() {
        MakoAudioGate.release(this)
        focus?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focus = null
    }

    private fun play(file: File, wait: Boolean) {
        val done = CountDownLatch(1)
        // One sound at a time: the chat's player or Read replies stops; music ducks.
        MakoAudioGate.claim(this) { silence(); done.countDown() }
        focus?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    silence()
                    done.countDown()
                }
            }
            .build()
            .also { runCatching { audioManager.requestAudioFocus(it) } }
        synchronized(playLock) {
            player?.release()
            val mp = MediaPlayer()
            player = mp
            mp.setAudioAttributes(attributes)
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener {
                done.countDown()
                finish(it, file)
            }
            mp.setOnErrorListener { m, _, _ ->
                done.countDown()
                finish(m, file)
                true
            }
            mp.prepare()
            mp.start()
        }
        if (wait) done.await(15, TimeUnit.MINUTES)
    }

    private fun finish(mp: MediaPlayer, file: File) {
        val last = synchronized(playLock) {
            val mine = player === mp
            if (mine) player = null
            mine
        }
        runCatching { mp.release() }
        file.delete()
        if (last) letGo()
    }

    private fun stop(args: OffloadArgs): NativeOffloadResult {
        val stopped = synchronized(playLock) {
            val p = player
            player = null
            p?.let { runCatching { it.stop() }; it.release() } != null
        }
        letGo()
        return ok(args, JSONObject().put("ok", true).put("stopped", stopped))
    }

    private fun voices(args: OffloadArgs): NativeOffloadResult {
        val current = MakoLocalSpeech.voice(app)
        val saved = MakoLocalSpeech.savedVoices(app).toSet()
        val list = JSONArray()
        MakoLocalSpeech.allVoices(app).forEach { v ->
            list.put(
                JSONObject()
                    .put("name", v)
                    .put("title", MakoLocalModels.voiceTitle(v))
                    .put("kind", if (v in saved) "saved" else "bundled")
                    .put("current", v == current),
            )
        }
        return ok(
            args,
            JSONObject()
                .put("voices", list)
                .put("current", current)
                .put("model_downloaded", MakoLocalSpeech.isReady(app, MakoLocalModels.POCKET)),
        )
    }

    private fun clone(args: OffloadArgs, req: NativeOffloadRequest): NativeOffloadResult {
        val path = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "pocket-tts clone: missing <audio file>\n$HELP")
        val name = args.get("name") ?: return NativeOffloadResult(2, "pocket-tts clone: missing --name\n$HELP")
        val key = MakoLocalModels.voiceKey(name)
            ?: return err(args, "bad_name", "Use letters, digits, - or _ for the name, and not one of the bundled voices (bria, loona, hibiki).")
        val f = host(path, req)?.takeIf { it.isFile } ?: return err(args, "bad_path", "Cannot read $path.")
        val (samples, rate) = MakoAudioDecode.decode(app, Uri.fromFile(f)) ?: return err(args, "bad_audio", "Cannot read $path as audio.")
        if (samples.size < rate * 3) return err(args, "too_short", "The sample is shorter than 3 seconds. 10 to 20 seconds of clear speech works best.")
        val stored = MakoLocalSpeech.saveVoice(app, key, samples, rate, use = args.hasFlag("use"))
            ?: return err(args, "bad_name", "Cannot use that name.")
        val seconds = minOf(samples.size.toDouble() / rate, MakoLocalModels.SAMPLE_MAX_SECONDS.toDouble())
        return ok(
            args,
            JSONObject()
                .put("ok", true)
                .put("name", stored)
                .put("seconds", Math.round(seconds * 10) / 10.0)
                .put("current", args.hasFlag("use"))
                .put("note", "Speak with it: pocket-tts speak \"...\" --voice $stored"),
        )
    }

    private fun use(args: OffloadArgs): NativeOffloadResult {
        val name = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "pocket-tts use: missing <name>\n$HELP")
        val key = MakoLocalModels.POCKET_VOICES.firstOrNull { it.first == name }?.first ?: MakoLocalModels.voiceKey(name)
        if (key == null || MakoLocalSpeech.voiceFile(app, key) == null) {
            return err(args, "unknown_voice", "There is no voice called $name. `pocket-tts voices` lists them.")
        }
        MakoLocalSpeech.setVoice(app, key)
        if (args.hasFlag("pick")) {
            (app as? com.openminis.app.MinisApp)?.providerRepositoryOrNull?.voiceOutputOverrideEntryId =
                MakoLocalModels.pickId(MakoLocalModels.POCKET)
        }
        val readsAloud = MakoLocalSpeech.effectiveTts(app) == MakoLocalModels.POCKET
        val body = JSONObject().put("ok", true).put("current", key).put("read_aloud_uses_pocket", readsAloud)
        if (!readsAloud) body.put("note", "Replies are read by another model. Add --pick, or pick Pocket TTS on Settings → Models → Text to speech, to hear this voice there.")
        return ok(args, body)
    }

    private fun delete(args: OffloadArgs): NativeOffloadResult {
        val name = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "pocket-tts delete: missing <name>\n$HELP")
        if (MakoLocalModels.POCKET_VOICES.any { it.first == name }) return err(args, "bundled", "$name comes with the model and stays.")
        if (!MakoLocalSpeech.deleteVoice(app, name)) return err(args, "unknown_voice", "There is no saved voice called $name.")
        return ok(args, JSONObject().put("ok", true).put("deleted", name).put("current", MakoLocalSpeech.voice(app)))
    }

    private fun status(args: OffloadArgs): NativeOffloadResult =
        ok(args, statusJson(app, MakoLocalModels.POCKET).put("voice", MakoLocalSpeech.voice(app))
            .put("voices", MakoLocalSpeech.allVoices(app).size)
            .put("read_aloud_uses_pocket", MakoLocalSpeech.effectiveTts(app) == MakoLocalModels.POCKET)
            .put(
                "read_replies",
                com.openminis.app.speech.VoiceOutputState.isEnabled.value && !com.openminis.app.speech.VoiceOutputState.isMuted.value,
            ))

    private fun download(args: OffloadArgs): NativeOffloadResult {
        val coming = MakoLocalSpeech.startDownload(app, MakoLocalModels.POCKET)
        return ok(
            args,
            statusJson(app, MakoLocalModels.POCKET).put("ok", true).put("started", coming)
                .put("note", if (coming) "Downloading in the background. Check with pocket-tts status." else "Already on the phone."),
        )
    }

    private fun host(path: String, req: NativeOffloadRequest): File? = SandboxPaths.host(app, abs(path, req.cwd), req.sessionId)

    companion object {
        internal fun abs(path: String, cwd: String): String {
            val p = when {
                path.startsWith("minis://attachments/") -> "/var/minis/attachments/" + path.removePrefix("minis://attachments/")
                else -> path
            }
            return if (p.startsWith("/")) p else cwd.trimEnd('/') + "/" + p
        }

        internal fun statusJson(app: Context, m: MakoLocalModels.Model): JSONObject {
            val state = MakoLocalSpeech.stateOf(app, m)
            val o = JSONObject().put("model", m.key).put("downloaded", state == MakoLocalSpeech.State.Ready)
            when (state) {
                is MakoLocalSpeech.State.Downloading -> o.put("state", "downloading")
                    .put("percent", ((state.done * 100) / state.total.coerceAtLeast(1)).toInt())
                MakoLocalSpeech.State.Unpacking -> o.put("state", "unpacking")
                is MakoLocalSpeech.State.Failed -> o.put("state", "failed").put("message", state.message)
                MakoLocalSpeech.State.Ready -> o.put("state", "downloaded").put("bytes_on_phone", MakoLocalSpeech.bytesOnDisk(app, m))
                MakoLocalSpeech.State.Missing -> o.put("state", "not_downloaded").put("download_bytes", m.archiveBytes)
            }
            return o
        }

        internal fun ok(args: OffloadArgs, body: JSONObject) =
            NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(2), args) + "\n")

        internal fun err(args: OffloadArgs, code: String, message: String) =
            NativeOffloadResult(1, OffloadOutput.formatBody(JSONObject().put("error", code).put("message", message).toString(2), args) + "\n")

        private const val HELP = """pocket-tts: text to speech on the phone with Kyutai Pocket TTS (offline, English).

  pocket-tts speak <text> [--voice NAME|FILE] [--out FILE.wav] [--wait] [--no-keep]
      Speak aloud on the phone, or save a .wav with --out. --wait returns when playback ends.
      Spoken aloud, a copy is kept in the chat's attachments and the answer has an "embed"
      line: put it in your reply so the person can play it again (--no-keep skips the copy).
      Kept copies are removed after a week. Speaking aloud makes Read replies skip your
      written reply for this turn, so the same words are not said twice.
      --text-file FILE reads the text from a file. --voice FILE copies the voice of any audio
      sample (mp3, m4a, wav, ...) for this one call.
  pocket-tts stop                         stop speaking
  pocket-tts voices                       the bundled and saved voices, and the current one
  pocket-tts clone <audio> --name NAME [--use]
      Keep a new voice from a sample (its first 20 seconds; 10 to 20 s of clear speech works
      best). --use also makes it the voice replies are read in.
  pocket-tts use NAME [--pick]            the voice replies are read in; --pick also makes
                                          Pocket TTS the Text to speech model
  pocket-tts delete NAME                  remove a saved voice
  pocket-tts status                       downloaded or not, the voice, whether read-aloud uses it,
                                          whether Read replies is on (read_replies)
  pocket-tts download                     download the model (about 98 MB) in the background

Only copy a voice the user owns or has permission to use.
"""
    }
}
