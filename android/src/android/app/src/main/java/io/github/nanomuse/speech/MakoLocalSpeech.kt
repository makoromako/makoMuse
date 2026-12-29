package io.github.nanomuse.speech

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import io.github.nanomuse.speech.MakoLocalModels.Model
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * makoMuse: speech to text and text to speech on the phone, through sherpa-onnx.
 *
 * Moonshine turns the voice panel's recordings into text. It is not in the APK: it is downloaded
 * once, from sherpa-onnx's releases, when it is picked on Settings → Models, checked against its
 * SHA-256 and unpacked into the app's files (`files/mako_speech`).
 *
 * Replies are read aloud by voices the person adds (`files/mako_piper/<name>`). A Piper voice
 * is the `.onnx` and `.onnx.json` Piper's training writes, made ready for sherpa-onnx when
 * added ([MakoPiper]) and spoken through eSpeak NG's phonemes ([MakoEspeak]). A GPT-SoVITS
 * voice is the `.gsv.zip` scripts/gsv/export_voice.py writes, unpacked and spoken through ONNX
 * Runtime ([io.github.nanomuse.speech.gsv.GsvSpeech]). Each voice is one choice in the Text to
 * speech picker. Uninstalling the app removes the files.
 */
object MakoLocalSpeech {

    private const val TAG = "MakoLocalSpeech"
    private const val PREFS = "mako_local_speech"

    sealed interface State {
        data object Missing : State
        data class Downloading(val done: Long, val total: Long) : State
        data object Unpacking : State
        data object Ready : State
        data class Failed(val message: String) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = HashMap<String, Job>()
    private val _states = MutableStateFlow<Map<String, State>>(emptyMap())
    val states: StateFlow<Map<String, State>> = _states.asStateFlow()

    /** Bumps when a Piper voice is added, removed or replaced, so screens can redraw. */
    private val _voiceTick = MutableStateFlow(0)
    val voiceTick: StateFlow<Int> = _voiceTick.asStateFlow()

    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun root(context: Context): File = File((context.applicationContext ?: context).filesDir, "mako_speech")
    fun dirOf(context: Context, m: Model): File = File(root(context), m.dir)
    fun isReady(context: Context, m: Model): Boolean = m.files.all { File(dirOf(context, m), it).isFile }

    /** What the screen should show for [m]: a download in flight wins over what is on disk. */
    fun stateOf(context: Context, m: Model): State {
        val s = _states.value[m.key]
        if (s != null && s != State.Ready && s != State.Missing) return s
        return if (isReady(context, m)) State.Ready else State.Missing
    }

    fun bytesOnDisk(context: Context, m: Model): Long =
        dirOf(context, m).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun setState(m: Model, s: State?) {
        _states.value = if (s == null) _states.value - m.key else _states.value + (m.key to s)
    }

    /**
     * Downloads, checks and unpacks [m] in the background; [onReady] runs on success. A second
     * call while one is running cancels it instead.
     */
    fun downloadOrCancel(context: Context, m: Model, onReady: (() -> Unit)? = null) {
        val app = context.applicationContext
        synchronized(jobs) {
            jobs[m.key]?.takeIf { it.isActive }?.let { job ->
                job.cancel()
                jobs.remove(m.key)
                setState(m, null)
                return
            }
            jobs[m.key] = scope.launch {
                try {
                    install(app, m)
                    setState(m, null)
                    onReady?.let { withContext(Dispatchers.Main) { it() } }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    cleanup(app, m)
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "install ${m.key} failed: ${e.message}")
                    cleanup(app, m)
                    setState(m, State.Failed(e.message ?: e.javaClass.simpleName))
                } finally {
                    val self = coroutineContext[Job]
                    synchronized(jobs) { if (jobs[m.key] === self) jobs.remove(m.key) }
                }
            }
        }
    }

    /** Starts downloading [m] unless it is on the phone or already coming; answers whether it is coming. */
    fun startDownload(context: Context, m: Model): Boolean {
        if (isReady(context, m)) return false
        synchronized(jobs) { if (jobs[m.key]?.isActive == true) return true }
        downloadOrCancel(context, m)
        return true
    }

    private suspend fun install(app: Context, m: Model) {
        val root = root(app).apply { mkdirs() }
        val part = File(root, ".part-${m.key}.tar.bz2")
        setState(m, State.Downloading(0, m.archiveBytes))
        val digest = MessageDigest.getInstance("SHA-256")
        withContext(Dispatchers.IO) {
            http.newCall(Request.Builder().url(m.url).build()).execute().use { res ->
                if (!res.isSuccessful) error("download answered HTTP ${res.code}")
                val body = res.body ?: error("download had no body")
                val total = body.contentLength().takeIf { it > 0 } ?: m.archiveBytes
                var done = 0L
                var shown = 0L
                body.byteStream().use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            done += n
                            if (done - shown > 512 * 1024) {
                                shown = done
                                setState(m, State.Downloading(done, total))
                            }
                        }
                    }
                }
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        if (sha != m.sha256) error("the download did not match its checksum")
        setState(m, State.Unpacking)
        val tmp = File(root, ".unpack-${m.key}").apply { deleteRecursively(); mkdirs() }
        val base = tmp.canonicalFile
        TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(FileInputStream(part), 256 * 1024))).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                val rel = MakoLocalModels.safeEntry(entry.name) ?: continue
                val target = File(base, rel)
                if (!target.canonicalPath.startsWith(base.path + File.separator)) continue
                if (entry.isDirectory) {
                    target.mkdirs()
                } else if (entry.isFile) {
                    target.parentFile?.mkdirs()
                    target.outputStream().use { tar.copyTo(it) }
                }
            }
        }
        part.delete()
        val unpacked = File(tmp, m.dir)
        if (!m.files.all { File(unpacked, it).isFile }) error("the archive is missing model files")
        val dest = dirOf(app, m)
        releaseFor(m)
        dest.deleteRecursively()
        if (!unpacked.renameTo(dest)) error("could not move the model into place")
        tmp.deleteRecursively()
    }

    private fun cleanup(app: Context, m: Model) {
        val root = root(app)
        File(root, ".part-${m.key}.tar.bz2").delete()
        File(root, ".unpack-${m.key}").deleteRecursively()
    }

    /** Deletes [m]'s files and lets go of its engine. */
    fun remove(context: Context, m: Model) {
        releaseFor(m)
        dirOf(context, m).deleteRecursively()
        setState(m, null)
    }

    // ── picks ──────────────────────────────────────────────────────────────────────────────

    private fun repo(context: Context) =
        (context.applicationContext as? com.openminis.app.MinisApp)
            ?.takeIf { it.subsystemsReady() }
            ?.providerRepositoryOrNull

    /** The on-phone model picked for speech to text, downloaded or not. */
    fun pickedAsr(context: Context): Model? =
        MakoLocalModels.modelOfPick(runCatching { repo(context)?.voiceInputOverrideEntryId }.getOrNull())
            ?.takeIf { it.kind == MakoLocalModels.Kind.ASR }

    /** The Piper voice picked for text to speech, on the phone or not. */
    fun pickedVoice(context: Context): String? =
        MakoPiper.keyOfPick(runCatching { repo(context)?.voiceOutputOverrideEntryId }.getOrNull())

    /** Whether a provider model would serve speech to text (or text to speech, [output]). */
    private fun providerServes(context: Context, output: Boolean): Boolean {
        val repo = repo(context) ?: return false
        return runCatching {
            if (output) repo.resolveVoiceOutputChoice().entry != null else repo.resolveVoiceInputChoice().entry != null
        }.getOrDefault(false)
    }

    /**
     * The on-phone model that serves speech to text now: the one picked, or, when nothing else
     * can (no provider model and the phone's own engines are off), Moonshine once it is
     * downloaded. Null: a provider model serves, or nothing can.
     */
    fun effectiveAsr(context: Context): Model? {
        pickedAsr(context)?.let { return it }
        if (repo(context) == null) return null // the app is not up yet: nothing to decide with
        if (io.github.nanomuse.MakoMuse.SYSTEM_SPEECH || providerServes(context, false)) return null
        return MakoLocalModels.MOONSHINE.takeIf { isReady(context, it) }
    }

    /**
     * The Piper voice that reads replies now: the one picked, or, when nothing else can (no
     * provider model), the first voice on the phone. Null: a provider model serves, or nothing can.
     */
    fun effectiveVoice(context: Context): String? {
        pickedVoice(context)?.let { return it }
        if (repo(context) == null) return null
        if (io.github.nanomuse.MakoMuse.SYSTEM_SPEECH || providerServes(context, true)) return null
        return voices(context).firstOrNull()
    }

    /** Why speech to text cannot run now, or null when it can. */
    fun asrNotReady(context: Context): String? {
        effectiveAsr(context)?.let { return if (isReady(context, it)) null else ASR_MISSING }
        if (io.github.nanomuse.MakoMuse.SYSTEM_SPEECH || repo(context) == null || providerServes(context, false)) return null
        return ASR_NONE
    }

    /** Why text to speech cannot run now, or null when it can. */
    fun ttsNotReady(context: Context): String? {
        effectiveVoice(context)?.let { return if (hasVoice(context, it)) null else voiceMissing(it) }
        if (io.github.nanomuse.MakoMuse.SYSTEM_SPEECH || repo(context) == null || providerServes(context, true)) return null
        return TTS_NONE
    }

    private fun voiceMissing(key: String) =
        "The voice \"${MakoLocalModels.voiceTitle(key)}\" is not on this phone. Add it again, or pick another, on Settings → Models → Text to speech."

    private const val ASR_MISSING = "Moonshine is not downloaded yet. Open Settings → Models → Speech to text to download it."
    private const val ASR_NONE = "No speech to text model. Download Moonshine, or pick a model, on Settings → Models → Speech to text."
    private const val TTS_NONE = "No text to speech voice. Add a Piper or GPT-SoVITS voice, or pick a model, on Settings → Models → Text to speech."

    // ── engines ────────────────────────────────────────────────────────────────────────────

    private val asrLock = Any()
    private val ttsLock = Any()
    private var recognizer: OfflineRecognizer? = null
    private var tts: OfflineTts? = null
    private var ttsVoice: String? = null
    private var ttsConfig: MakoPiper.Config? = null

    private fun threads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

    private const val GSV_THREADS = "gsv_threads"

    /**
     * How many processor cores a GPT-SoVITS voice runs on: the person's (or the agent's) pick
     * from `piper threads`, else every core up to 8. On a OnePlus 15, 8 made speech faster than
     * it plays (realtime factor 0.86, against 1.10 on 4), and the voice needs that headroom.
     */
    fun gsvThreads(context: Context): Int =
        prefs(context).getInt(GSV_THREADS, 0).takeIf { it > 0 }?.coerceAtMost(maxThreads()) ?: defaultGsvThreads()

    private fun defaultGsvThreads(): Int = maxThreads().coerceAtMost(8)

    /** Saves [n] cores for GPT-SoVITS voices (0: back to the default); applies from the next load. */
    fun setGsvThreads(context: Context, n: Int) {
        prefs(context).edit().putInt(GSV_THREADS, n.coerceIn(0, maxThreads())).apply()
    }

    fun maxThreads(): Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

    private val warming = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Loads the GPT-SoVITS voice that reads replies, in the background, so the first sentence
     * of a reply does not wait seconds for it. Called when a turn starts with Read replies on;
     * a Piper voice loads fast enough not to need it.
     */
    fun warm(context: Context) {
        val app = context.applicationContext
        if (!warming.compareAndSet(false, true)) return
        Thread({
            try {
                val key = effectiveVoice(app)
                if (key != null && hasVoice(app, key) && isGsvVoice(app, key)) {
                    io.github.nanomuse.speech.gsv.GsvSpeech.warm(app, voiceDir(app, key), gsvThreads(app))
                }
            } catch (e: Throwable) {
                Log.w("MakoLocalSpeech", "warming the voice failed: ${e.message}")
            } finally {
                warming.set(false)
            }
        }, "mako-voice-warm").apply { isDaemon = true }.start()
    }

    /** Lets go of [m]'s engine; it loads again on next use. */
    fun release(m: Model) = releaseFor(m)

    private fun releaseFor(m: Model) {
        when (m.kind) {
            MakoLocalModels.Kind.ASR -> synchronized(asrLock) { recognizer?.release(); recognizer = null }
            MakoLocalModels.Kind.TTS -> releaseVoice()
        }
    }

    /** Lets go of the voice in memory; it loads again on next use. */
    fun releaseVoice() {
        synchronized(ttsLock) {
            tts?.release()
            tts = null
            ttsVoice = null
            ttsConfig = null
        }
        io.github.nanomuse.speech.gsv.GsvSpeech.release()
    }

    /** Lets go of both engines (their memory comes back); they load again on next use. */
    fun releaseEngines() {
        MakoLocalModels.ALL.forEach { releaseFor(it) }
        releaseVoice()
    }

    /**
     * Text from a 16-bit PCM WAV (the voice panel's recording). Long takes are cut at quiet
     * moments into pieces Moonshine handles well. Blocking: call it off the main thread.
     */
    fun transcribe(context: Context, wav: ByteArray): String {
        val (samples, rate) = MakoLocalModels.pcm16Of(wav) ?: error("the recording is not 16-bit PCM audio")
        return transcribeSamples(context, samples, rate)
    }

    /** Text from mono float samples at [rate] (Moonshine works at 16 kHz; other rates are resampled). */
    fun transcribeSamples(context: Context, samples: FloatArray, rate: Int): String {
        val m = MakoLocalModels.MOONSHINE
        if (!isReady(context, m)) error(ASR_MISSING)
        synchronized(asrLock) {
            val rec = recognizer ?: run {
                val dir = dirOf(context, m).absolutePath
                OfflineRecognizer(
                    config = OfflineRecognizerConfig(
                        featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                        modelConfig = OfflineModelConfig(
                            moonshine = OfflineMoonshineModelConfig(
                                encoder = "$dir/encoder_model.ort",
                                mergedDecoder = "$dir/decoder_model_merged.ort",
                            ),
                            tokens = "$dir/tokens.txt",
                            numThreads = threads(),
                        ),
                    ),
                ).also { recognizer = it }
            }
            return MakoLocalModels.pieces(samples, rate).joinToString(" ") { piece ->
                val stream = rec.createStream()
                try {
                    stream.acceptWaveform(piece, rate)
                    rec.decode(stream)
                    rec.getResult(stream).text.trim()
                } finally {
                    stream.release()
                }
            }.replace(Regex("\\s+"), " ").trim()
        }
    }

    /**
     * [text] spoken by voice [voiceKey] (default: the one that reads replies) as a 16-bit WAV.
     * [speed] above 1 is faster (Piper voices; a GPT-SoVITS voice keeps its own pace). [mood]
     * is the mood a GPT-SoVITS voice starts in (null: its default); `[mood: NAME]` tags in the
     * text change it, and other voices leave the tags out ([MakoMoods]). A GPT-SoVITS voice
     * stops early once [cancelled] says so.
     * Blocking: call it off the main thread.
     */
    fun synthesize(
        context: Context,
        rawText: String,
        voiceKey: String? = null,
        speed: Float = 1f,
        mood: String? = null,
        cancelled: () -> Boolean = { false },
        sampling: io.github.nanomuse.speech.gsv.GsvSampling? = null,
        gsvThreads: Int? = null,
    ): ByteArray {
        val key = voiceKey ?: effectiveVoice(context) ?: voices(context).firstOrNull() ?: error(TTS_NONE)
        if (!hasVoice(context, key)) error(voiceMissing(key))
        if (isGsvVoice(context, key)) {
            val (samples, rate) = io.github.nanomuse.speech.gsv.GsvSpeech.synthesize(
                context,
                voiceDir(context, key),
                MakoSpoken.withoutActions(rawText), // stage directions are not read; the tags stay for the moods
                (gsvThreads ?: gsvThreads(context)).coerceIn(1, maxThreads()),
                mood,
                cancelled,
                sampling,
            )
            if (samples.isEmpty()) error("there is nothing to say in that text")
            return MakoLocalModels.wav16(samples, rate)
        }
        val text = MakoSpoken.withoutActions(MakoMoods.strip(rawText))
        synchronized(ttsLock) {
            if (ttsVoice != key) {
                tts?.release()
                tts = null
                ttsVoice = null
                ttsConfig = null
            }
            val config = ttsConfig ?: MakoPiper.parseConfig(File(voiceDir(context, key), VOICE_JSON).readText()).also { ttsConfig = it }
            val engine = tts ?: run {
                val dir = voiceDir(context, key).absolutePath
                OfflineTts(
                    config = OfflineTtsConfig(
                        model = OfflineTtsModelConfig(
                            vits = OfflineTtsVitsModelConfig(
                                model = "$dir/$VOICE_MODEL",
                                tokens = "$dir/$VOICE_TOKENS",
                                noiseScale = config.noiseScale,
                                noiseScaleW = config.noiseW,
                                lengthScale = config.lengthScale,
                            ),
                            numThreads = threads(),
                        ),
                    ),
                ).also { tts = it; ttsVoice = key }
            }
            val phonemes = MakoPiper.codepoints(
                MakoEspeak.clauses(context, config.espeakVoice, text),
                MakoPiper.knownCodepoints(config),
            )
            if (phonemes.isEmpty()) error("there is nothing to say in that text")
            val audio = engine.generateWithConfig(
                text,
                GenerationConfig(sid = 0, speed = speed.coerceIn(0.5f, 2f), phonemeCodepoints = phonemes),
            )
            if (audio.samples.isEmpty()) error("the voice made no audio")
            return MakoLocalModels.wav16(audio.samples, audio.sampleRate)
        }
    }

    // ── Piper voices ───────────────────────────────────────────────────────────────────────

    const val VOICE_MODEL = "model.onnx"
    const val VOICE_TOKENS = "tokens.txt"
    const val VOICE_JSON = "voice.onnx.json"
    const val VOICE_TITLE = "title.txt"

    /** Called after a voice is added or removed here (the relay backup listens). */
    @Volatile var onVoicesChanged: (() -> Unit)? = null

    fun voicesRoot(context: Context): File = File((context.applicationContext ?: context).filesDir, "mako_piper")
    fun voiceDir(context: Context, key: String): File = File(voicesRoot(context), key)

    /** Whether voice [key] is on the phone with every file it needs. */
    fun hasVoice(context: Context, key: String): Boolean =
        MakoLocalModels.voiceKey(key) == key &&
            (listOf(VOICE_MODEL, VOICE_TOKENS, VOICE_JSON).all { File(voiceDir(context, key), it).isFile } || isGsvVoice(context, key))

    /** The moods of GPT-SoVITS voice [key], in the export's order; empty for a Piper voice. */
    fun moods(context: Context, key: String): List<String> =
        if (!isGsvVoice(context, key)) emptyList() else runCatching { io.github.nanomuse.speech.gsv.GsvVoice.meta(voiceDir(context, key)).moods.keys.toList() }.getOrDefault(emptyList())

    /** The mood GPT-SoVITS voice [key] reads in when no tag asks for another; null for a Piper voice. */
    fun defaultMood(context: Context, key: String): String? =
        if (!isGsvVoice(context, key)) null else runCatching {
            val dir = voiceDir(context, key)
            io.github.nanomuse.speech.gsv.GsvSpeech.defaultMood(dir, io.github.nanomuse.speech.gsv.GsvVoice.meta(dir))
        }.getOrNull()

    /** How GPT-SoVITS voice [key] picks its sounds (top_k, temperature); null for a Piper voice. */
    fun sampling(context: Context, key: String): io.github.nanomuse.speech.gsv.GsvSampling? =
        if (!isGsvVoice(context, key)) null else io.github.nanomuse.speech.gsv.GsvSampling.read(voiceDir(context, key))

    /** Saves [sampling] for GPT-SoVITS voice [key]; it applies from the next sentence on. */
    fun setSampling(context: Context, key: String, sampling: io.github.nanomuse.speech.gsv.GsvSampling): Boolean {
        if (!isGsvVoice(context, key)) return false
        io.github.nanomuse.speech.gsv.GsvSampling.write(voiceDir(context, key), sampling)
        _voiceTick.value++
        return true
    }

    /** Makes [mood] the one GPT-SoVITS voice [key] reads in when no tag asks for another. */
    fun setDefaultMood(context: Context, key: String, mood: String): Boolean {
        if (mood !in moods(context, key)) return false
        File(voiceDir(context, key), io.github.nanomuse.speech.gsv.GsvSpeech.MOOD_FILE).writeText(mood)
        _voiceTick.value++
        return true
    }

    /** Whether voice [key] is a GPT-SoVITS voice (rather than a Piper one). */
    fun isGsvVoice(context: Context, key: String): Boolean =
        MakoLocalModels.voiceKey(key) == key && io.github.nanomuse.speech.gsv.GsvVoice.isVoice(voiceDir(context, key))

    /** The voices on the phone, sorted by name. */
    fun voices(context: Context): List<String> =
        voicesRoot(context).listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
            ?.map { it.name }?.filter { hasVoice(context, it) }?.sortedBy { title(context, it).lowercase() }.orEmpty()

    /** Voice [key]'s name as it was given when added. */
    fun title(context: Context, key: String): String =
        runCatching { File(voiceDir(context, key), VOICE_TITLE).readText().trim() }.getOrNull()?.ifBlank { null }
            ?: MakoLocalModels.voiceTitle(key)

    /** Bytes voice [key] takes on the phone. */
    fun voiceBytes(context: Context, key: String): Long =
        voiceDir(context, key).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /**
     * Adds a Piper voice called [title] from its model ([model], the `.onnx` as written by Piper)
     * and its config ([configJson], the `.onnx.json`). The model gets sherpa-onnx's metadata
     * unless it has it, and a `tokens.txt` is made from the config. A voice of the same name is
     * replaced. Answers the stored name. Throws [IllegalArgumentException] for a voice that
     * cannot work here (another phoneme type, a language eSpeak NG here does not carry).
     * Blocking.
     */
    fun addVoice(context: Context, title: String, model: java.io.InputStream, configJson: String): String {
        val key = MakoLocalModels.voiceKey(title) ?: throw IllegalArgumentException("give the voice a name")
        val config = MakoPiper.parseConfig(configJson)
        require(MakoEspeak.hasVoice(context, config.espeakVoice)) {
            "this voice speaks ${config.language} (eSpeak voice \"${config.espeakVoice}\"); this build carries English only"
        }
        val root = voicesRoot(context).apply { mkdirs() }
        val tmp = File(root, ".add-$key").apply { deleteRecursively(); mkdirs() }
        try {
            val onnx = File(tmp, VOICE_MODEL)
            onnx.outputStream().use { out -> model.copyTo(out, 256 * 1024) }
            require(onnx.length() > 1_000_000) { "the .onnx file is too small to be a Piper voice" }
            val tail = java.io.RandomAccessFile(onnx, "r").use { f ->
                val n = minOf(f.length(), 64L * 1024).toInt()
                f.seek(f.length() - n)
                ByteArray(n).also { f.readFully(it) }
            }
            if (!MakoPiper.hasMetadata(tail)) {
                java.io.FileOutputStream(onnx, true).use { it.write(MakoPiper.metadataBytes(MakoPiper.metadataFor(config))) }
            }
            File(tmp, VOICE_TOKENS).writeText(MakoPiper.tokensTxt(config))
            File(tmp, VOICE_JSON).writeText(configJson)
            File(tmp, VOICE_TITLE).writeText(title.trim().take(60))
            installVoiceDir(context, key, tmp)
        } finally {
            tmp.deleteRecursively()
        }
        _voiceTick.value++
        onVoicesChanged?.invoke()
        return key
    }

    /**
     * Adds a GPT-SoVITS voice called [title] from the `.gsv.zip` export_voice.py writes, read
     * from [zip]. [progress] gets the bytes read so far. A voice of the same name is replaced.
     * Answers the stored name. Throws [IllegalArgumentException] for a file that is not such a
     * voice. Blocking: unpacking takes a minute and about 600 MB.
     */
    fun addGsvVoice(context: Context, title: String, zip: java.io.InputStream, progress: (Long) -> Unit = {}): String {
        val key = MakoLocalModels.voiceKey(title) ?: throw IllegalArgumentException("give the voice a name")
        val root = voicesRoot(context).apply { mkdirs() }
        val tmp = File(root, ".add-$key")
        try {
            io.github.nanomuse.speech.gsv.GsvVoice.unpack(zip, tmp, progress)
            File(tmp, VOICE_TITLE).writeText(title.trim().take(60))
            installVoiceDir(context, key, tmp)
        } finally {
            tmp.deleteRecursively()
        }
        _voiceTick.value++
        onVoicesChanged?.invoke()
        return key
    }

    /** Puts a ready voice folder in place as [key], letting go of it in memory first. */
    private fun installVoiceDir(context: Context, key: String, ready: File) {
        val dst = voiceDir(context, key)
        io.github.nanomuse.speech.gsv.GsvSpeech.release(dst)
        synchronized(ttsLock) {
            if (ttsVoice == key) {
                tts?.release()
                tts = null
                ttsVoice = null
                ttsConfig = null
            }
            dst.deleteRecursively()
            check(ready.renameTo(dst)) { "could not put the voice in place" }
        }
    }

    /** Removes voice [key]; answers false when there is none. A pick of it goes back to Automatic. */
    fun deleteVoice(context: Context, key: String): Boolean {
        if (MakoLocalModels.voiceKey(key) != key || !voiceDir(context, key).isDirectory) return false
        io.github.nanomuse.speech.gsv.GsvSpeech.release(voiceDir(context, key))
        synchronized(ttsLock) {
            if (ttsVoice == key) {
                tts?.release()
                tts = null
                ttsVoice = null
                ttsConfig = null
            }
            voiceDir(context, key).deleteRecursively()
        }
        repo(context)?.let { r -> if (MakoPiper.keyOfPick(r.voiceOutputOverrideEntryId) == key) r.voiceOutputOverrideEntryId = null }
        _voiceTick.value++
        onVoicesChanged?.invoke()
        return true
    }

    /** Makes voice [key] the Text to speech pick. */
    fun useVoice(context: Context, key: String): Boolean {
        if (!hasVoice(context, key)) return false
        val r = repo(context) ?: return false
        r.voiceOutputOverrideEntryId = MakoPiper.pickId(key)
        _voiceTick.value++
        return true
    }

    /**
     * For the relay backup: a voice from its stored files, or voice [key] removed when [model]
     * is null. No change is reported back to the backup.
     */
    internal fun restoreVoice(context: Context, key: String, title: String?, model: File?, configJson: String?): Boolean {
        if (MakoLocalModels.voiceKey(key) != key) return false
        if (isGsvVoice(context, key)) return true // GPT-SoVITS voices are not backed up: the one here stays
        if (model == null || configJson == null) {
            synchronized(ttsLock) {
                if (ttsVoice == key) { tts?.release(); tts = null; ttsVoice = null; ttsConfig = null }
                voiceDir(context, key).deleteRecursively()
            }
            _voiceTick.value++
            return true
        }
        val config = runCatching { MakoPiper.parseConfig(configJson) }.getOrNull() ?: return false
        val root = voicesRoot(context).apply { mkdirs() }
        val tmp = File(root, ".restore-$key").apply { deleteRecursively(); mkdirs() }
        return try {
            val onnx = File(tmp, VOICE_MODEL)
            if (!model.renameTo(onnx)) model.copyTo(onnx, overwrite = true)
            File(tmp, VOICE_TOKENS).writeText(MakoPiper.tokensTxt(config))
            File(tmp, VOICE_JSON).writeText(configJson)
            File(tmp, VOICE_TITLE).writeText((title ?: MakoLocalModels.voiceTitle(key)).take(60))
            installVoiceDir(context, key, tmp)
            _voiceTick.value++
            true
        } catch (e: Exception) {
            Log.w(TAG, "restore voice $key failed: ${e.message}")
            false
        } finally {
            tmp.deleteRecursively()
        }
    }

    /** Removes what Pocket TTS, gone since, left on the phone: its model, saved samples and setting. */
    fun removeOldPocket(context: Context) {
        val app = context.applicationContext ?: context
        File(root(app), MakoLocalModels.OLD_POCKET_DIR).deleteRecursively()
        File(app.filesDir, "mako_voices").deleteRecursively()
        File(app.filesDir, "mako_voice_sample.wav").delete()
        prefs(app).edit().remove("pocket_voice").apply()
        app.getSharedPreferences("mako_voices_sync", Context.MODE_PRIVATE).edit().clear().apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
