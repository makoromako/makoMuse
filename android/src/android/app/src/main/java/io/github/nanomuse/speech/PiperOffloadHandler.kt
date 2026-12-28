package io.github.nanomuse.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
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
 * makoMuse: `piper`, the agent's text to speech on the phone: the voices the person added, Piper
 * ones (through sherpa-onnx and eSpeak NG) and GPT-SoVITS ones (through ONNX Runtime), with no
 * network. It speaks aloud or saves a .wav, lists the voices, picks the one replies are read in,
 * and adds a voice from the `.onnx` and `.onnx.json` Piper's training writes or from the
 * `.gsv.zip` scripts/gsv/export_voice.py writes. Voices are made ahead of time; nothing is
 * cloned here.
 */
class PiperOffloadHandler(context: Context) : NativeOffloadHandler {

    private val app = context.applicationContext
    private val playLock = Any()
    private var player: MediaPlayer? = null

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1), setOf("use", "wait", "no-keep", "help", "h"))
        val sub = args.positional.firstOrNull()
        if (args.hasFlag("h", "help") || sub == "help") return NativeOffloadResult(0, HELP)
        return try {
            when (sub) {
                "speak", "say" -> speak(args, request)
                "stop" -> stop(args)
                "voices" -> voices(args)
                "use" -> use(args)
                "add" -> add(args, request)
                "delete" -> delete(args)
                "status" -> status(args)
                "threads" -> threads(args)
                null -> NativeOffloadResult(2, "piper: missing command\n$HELP")
                else -> NativeOffloadResult(2, "piper: unknown command '$sub'\n$HELP")
            }
        } catch (e: Throwable) {
            err(args, "failed", e.message ?: e.javaClass.simpleName)
        }
    }

    /** The voice [name] means: a stored name or a title, any case. */
    private fun voiceNamed(name: String): String? {
        val all = MakoLocalSpeech.voices(app)
        MakoLocalModels.voiceKey(name)?.let { k -> if (k in all) return k }
        return all.firstOrNull { MakoLocalSpeech.title(app, it).equals(name.trim(), ignoreCase = true) }
    }

    private fun speak(args: OffloadArgs, req: NativeOffloadRequest): NativeOffloadResult {
        val textFile = args.get("text-file")
        val raw = if (textFile != null) {
            val f = host(textFile, req)?.takeIf { it.isFile } ?: return err(args, "bad_path", "Cannot read $textFile.")
            f.readText()
        } else {
            args.get("text") ?: args.positional.drop(1).joinToString(" ")
        }
        val text = raw.trim()
        if (text.isEmpty()) return NativeOffloadResult(2, "piper: missing <text>\n$HELP")

        val voiceArg = args.get("voice")
        val voice = if (voiceArg != null) {
            voiceNamed(voiceArg) ?: return err(args, "unknown_voice", "There is no voice called $voiceArg. `piper voices` lists them.")
        } else {
            MakoLocalSpeech.effectiveVoice(app) ?: MakoLocalSpeech.voices(app).firstOrNull()
                ?: return err(args, "no_voice", "No Piper voice is on the phone. The person adds one on Settings → Models → Text to speech (minis://settings/models), or you can with `piper add`.")
        }
        val speed = args.get("speed")?.toFloatOrNull() ?: 1f
        val mood = args.get("mood")?.trim()?.lowercase()
        val moods = MakoLocalSpeech.moods(app, voice)
        if (mood != null && mood !in moods) {
            val have = if (moods.isEmpty()) "it has no moods" else "its moods are ${moods.joinToString(", ")}"
            return err(args, "unknown_mood", "${MakoLocalSpeech.title(app, voice)} has no mood called $mood; $have.")
        }
        // --top-k, --top-p and --temperature try other values for this speech only; the saved ones stay
        val saved = MakoLocalSpeech.sampling(app, voice)
        val tried = listOf("top-k", "top-p", "temperature").any { args.get(it) != null }
        val sampling = if (saved == null || !tried) null else {
            io.github.nanomuse.speech.gsv.GsvSampling(
                args.get("top-k")?.toIntOrNull() ?: saved.topK,
                args.get("temperature")?.toFloatOrNull() ?: saved.temperature,
                args.get("top-p")?.toFloatOrNull() ?: saved.topP,
            ).clamped()
        }
        val started = System.currentTimeMillis()
        val loadsBefore = io.github.nanomuse.speech.gsv.GsvSpeech.loads
        val threads = args.get("threads")?.toIntOrNull()
        val wav = MakoLocalSpeech.synthesize(app, text, voice, speed, mood, sampling = sampling, gsvThreads = threads)
        val took = System.currentTimeMillis() - started
        val seconds = MakoLocalModels.pcm16Of(wav)?.let { (s, r) -> s.size.toDouble() / r } ?: 0.0
        val title = MakoLocalSpeech.title(app, voice)
        val body = JSONObject()
            .put("ok", true)
            .put("voice", voice)
            .put("title", title)
            .put("seconds", Math.round(seconds * 10) / 10.0)
            .put("took_ms", took)
            .put("characters", text.length)
        if (MakoLocalSpeech.isGsvVoice(app, voice)) {
            // what loading the voice took, apart from making the speech, so its speed shows
            val load = if (io.github.nanomuse.speech.gsv.GsvSpeech.loads != loadsBefore) io.github.nanomuse.speech.gsv.GsvSpeech.lastLoadMs else 0L
            body.put("load_ms", load).put("make_ms", took - load)
                .put("threads", (threads ?: MakoLocalSpeech.gsvThreads(app)).coerceIn(1, MakoLocalSpeech.maxThreads()))
            (sampling ?: saved)?.let {
                body.put("top_k", it.topK).put("top_p", it.topP.toDouble()).put("temperature", it.temperature.toDouble())
            }
            if (seconds > 0) body.put("realtime_factor", Math.round((took - load) / 10.0 / seconds) / 100.0)
        }
        if (moods.isNotEmpty()) {
            // the mood it starts in, and every mood it was read in, [mood: NAME] tags included
            val default = MakoLocalSpeech.defaultMood(app, voice)
            val segments = MakoMoods.segments(text, mood)
            val read = segments.mapNotNull { it.mood?.takeIf { m -> m in moods } ?: default }.distinct()
            body.put("mood", mood ?: default).put("moods_read", JSONArray(read))
            segments.mapNotNull { it.mood }.filter { it !in moods }.distinct().takeIf { it.isNotEmpty() }?.let {
                body.put("unknown_moods", JSONArray(it)).put("unknown_note", "The voice has no such mood, so those words were read in $default.")
            }
        }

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
            SandboxPaths.host(app, "/var/minis/attachments/$name", req.sessionId)?.let { kept ->
                runCatching {
                    kept.parentFile?.mkdirs()
                    kept.writeBytes(wav)
                    body.put("kept", "minis://attachments/$name")
                        .put("embed", "![Speech, $title](minis://attachments/$name)")
                        .put("note", "Put the embed line on its own line in your reply: the person gets a player there and can play it again for a week.")
                }
            }
            runCatching { MakoKeptSpeech.sweep(app) }
        }
        if (MakoAudioGate.inBackground) {
            // the app is not on screen: no sound, but the kept copy can be played later
            return ok(args, body.put("played", false).put("why", "The app is in the background, so nothing was played."))
        }
        val file = File(app.cacheDir, "piper-say-${System.nanoTime()}.wav").apply { writeBytes(wav) }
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
            runCatching { io.github.nanomuse.talk.MakoTalk.start(app, mp, file.readBytes()) }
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
        val current = MakoLocalSpeech.effectiveVoice(app)
        val list = JSONArray()
        MakoLocalSpeech.voices(app).forEach { v ->
            list.put(
                JSONObject()
                    .put("name", v)
                    .put("title", MakoLocalSpeech.title(app, v))
                    .put("kind", if (MakoLocalSpeech.isGsvVoice(app, v)) "gpt-sovits" else "piper")
                    .apply {
                        val moods = MakoLocalSpeech.moods(app, v)
                        if (moods.isNotEmpty()) put("moods", JSONArray(moods)).put("default_mood", MakoLocalSpeech.defaultMood(app, v))
                        MakoLocalSpeech.sampling(app, v)?.let {
                            put("top_k", it.topK).put("top_p", it.topP.toDouble()).put("temperature", it.temperature.toDouble())
                        }
                    }
                    .put("bytes", MakoLocalSpeech.voiceBytes(app, v))
                    .put("current", v == current),
            )
        }
        return ok(args, JSONObject().put("voices", list).put("current", current ?: JSONObject.NULL))
    }

    private fun use(args: OffloadArgs): NativeOffloadResult {
        val name = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "piper use: missing NAME\n$HELP")
        val key = voiceNamed(name) ?: return err(args, "unknown_voice", "There is no voice called $name. `piper voices` lists them.")
        if (!MakoLocalSpeech.useVoice(app, key)) return err(args, "not_ready", "The app is still starting; try again in a moment.")
        return ok(args, JSONObject().put("ok", true).put("current", key).put("title", MakoLocalSpeech.title(app, key)))
    }

    private fun add(args: OffloadArgs, req: NativeOffloadRequest): NativeOffloadResult {
        val path = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "piper add: missing <voice.onnx>\n$HELP")
        val name = args.get("name") ?: return NativeOffloadResult(2, "piper add: missing --name\n$HELP")
        if (MakoLocalModels.voiceKey(name) == null) return err(args, "bad_name", "Use letters or digits in the name.")
        val model = host(path, req)?.takeIf { it.isFile } ?: return err(args, "bad_path", "Cannot read $path.")
        val key = if (path.endsWith(".zip", ignoreCase = true)) {
            try {
                model.inputStream().use { MakoLocalSpeech.addGsvVoice(app, name, it) }
            } catch (e: IllegalArgumentException) {
                return err(args, "bad_voice", e.message ?: "This is not a GPT-SoVITS voice file that works here.")
            }
        } else {
            val configPath = args.get("config") ?: "$path.json"
            val config = host(configPath, req)?.takeIf { it.isFile }
                ?: return err(args, "no_config", "Cannot read $configPath. Give the voice's .onnx.json with --config.")
            try {
                model.inputStream().use { MakoLocalSpeech.addVoice(app, name, it, config.readText()) }
            } catch (e: IllegalArgumentException) {
                return err(args, "bad_voice", e.message ?: "This is not a Piper voice that works here.")
            }
        }
        if (args.hasFlag("use")) MakoLocalSpeech.useVoice(app, key)
        return ok(
            args,
            JSONObject().put("ok", true).put("name", key).put("title", MakoLocalSpeech.title(app, key))
                .put("bytes", MakoLocalSpeech.voiceBytes(app, key)).put("current", MakoLocalSpeech.effectiveVoice(app) ?: JSONObject.NULL),
        )
    }

    private fun delete(args: OffloadArgs): NativeOffloadResult {
        val name = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "piper delete: missing NAME\n$HELP")
        val key = voiceNamed(name) ?: return err(args, "unknown_voice", "There is no voice called $name.")
        MakoLocalSpeech.deleteVoice(app, key)
        return ok(args, JSONObject().put("ok", true).put("deleted", key).put("current", MakoLocalSpeech.effectiveVoice(app) ?: JSONObject.NULL))
    }

    /** `piper threads [N|default]`: the cores a GPT-SoVITS voice runs on, shown or saved. */
    private fun threads(args: OffloadArgs): NativeOffloadResult {
        val value = args.positional.getOrNull(1)
        if (value != null) {
            val n = if (value == "default") 0 else value.toIntOrNull()
                ?: return err(args, "bad_threads", "give a number from 1 to ${MakoLocalSpeech.maxThreads()}, or default")
            MakoLocalSpeech.setGsvThreads(app, n)
        }
        return ok(args, JSONObject().put("threads", MakoLocalSpeech.gsvThreads(app)).put("cores", MakoLocalSpeech.maxThreads()))
    }

    private fun status(args: OffloadArgs): NativeOffloadResult {
        val current = MakoLocalSpeech.effectiveVoice(app)
        return ok(
            args,
            JSONObject()
                .put("voices", MakoLocalSpeech.voices(app).size)
                .put("current", current ?: JSONObject.NULL)
                .put("current_title", current?.let { MakoLocalSpeech.title(app, it) } ?: JSONObject.NULL)
                .put("read_aloud_uses_piper", current != null)
                .put("problem", MakoLocalSpeech.ttsNotReady(app) ?: JSONObject.NULL)
                .put("show_mood_tags", io.github.nanomuse.ui.chat.MakoMoodTags.shown(app))
                .put("gsv_threads", MakoLocalSpeech.gsvThreads(app))
                .put(
                    "read_replies",
                    com.openminis.app.speech.VoiceOutputState.isEnabled.value && !com.openminis.app.speech.VoiceOutputState.isMuted.value,
                ),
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

        private const val HELP = """piper: text to speech on the phone with the person's voices, Piper or GPT-SoVITS (offline, English).

  piper speak <text> [--voice NAME] [--mood MOOD] [--out FILE.wav] [--wait] [--no-keep] [--speed X]
              [--top-k N] [--top-p P] [--temperature T] [--threads N]
      Speak aloud on the phone, or save a .wav with --out. --wait returns when playback ends.
      Spoken aloud, a copy is kept in the chat's attachments and the answer has an "embed"
      line: put it in your reply so the person can play it again (--no-keep skips the copy).
      Kept copies are removed after a week. Speaking aloud makes Read replies skip your
      written reply for this turn, so the same words are not said twice.
      --text-file FILE reads the text from a file. --speed 1.2 is faster, 0.8 slower
      (Piper voices; a GPT-SoVITS voice keeps its own pace). --mood picks one of a GPT-SoVITS
      voice's moods for the start; [mood: NAME] in the text changes it from there on. The
      answer's "mood" is the start, "moods_read" every mood the text was read in. For a
      GPT-SoVITS voice it also splits took_ms into load_ms (0 when the voice was loaded
      already) and make_ms, and gives realtime_factor: seconds of making per second of speech.
      --top-k (1 to 100), --top-p (0 to 1) and --temperature (0.05 to 1) try other sampling
      on a GPT-SoVITS voice for this speech only: lower gives steadier takes, higher more
      varied ones. The person saves the voice's own on Settings → Models → Text to speech.
      --threads N runs a GPT-SoVITS voice on N processor cores for this speech (it reloads,
      so compare make_ms, not took_ms).
  piper threads [N|default]               the cores a GPT-SoVITS voice runs on (default: all
                                          of them, up to 8); N saves another number, from the
                                          next load on
  piper stop                              stop speaking
  piper voices                            the voices on the phone (kind: piper or gpt-sovits),
                                          a GPT-SoVITS voice's moods, top_k, top_p and
                                          temperature,
                                          and the one in use
  piper use NAME                          the voice replies are read in (the Text to speech pick)
  piper add <voice.onnx> --name NAME [--config voice.onnx.json] [--use]
      Add a voice from the two files Piper's training writes (--config defaults to the .onnx
      path with .json added). English voices only. --use also makes it the voice in use.
  piper add <voice.gsv.zip> --name NAME [--use]
      Add a GPT-SoVITS voice from the file makoMuse's export script writes on the PC. It
      unpacks to about 600 MB and takes a minute or two.
  piper delete NAME                       remove a voice
  piper status                            the voice in use, whether Read replies is on
                                          (read_replies), whether the chat shows mood tags
                                          (show_mood_tags, the person's switch under the
                                          default mood on Settings → Models → Text to
                                          speech), and what is missing if anything

Voices are trained ahead of time on a computer (Piper's tools, or GPT-SoVITS and
scripts/gsv/export_voice.py); nothing is cloned on the phone. A GPT-SoVITS voice takes about
1 GB of memory while it speaks and a second or two per sentence. piper speak makes all of the
text before it plays; Read replies plays each sentence as soon as it is made and makes the
next one meanwhile, and loads the voice while the model thinks.

Moods: a GPT-SoVITS voice can carry one reference clip per mood (calm, friendly, joking,
sarcastic, serious, excited, angry, soft, or the person's own names). Write [mood: NAME] before
the words to read in that mood, in a reply or in piper speak; it lasts until the next tag or
the end of the reply. Tags are hidden in the chat and dropped by voices without moods; a mood
the voice does not have reads in its default.
"""
    }
}
