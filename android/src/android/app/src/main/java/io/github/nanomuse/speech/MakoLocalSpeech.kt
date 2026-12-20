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
import com.k2fsa.sherpa.onnx.OfflineTtsPocketModelConfig
import com.k2fsa.sherpa.onnx.WaveReader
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
 * The models are not in the APK: each is downloaded once, from sherpa-onnx's releases, when it
 * is picked on Settings → Models, checked against its SHA-256 and unpacked into the app's files
 * (`files/mako_speech`). Uninstalling the app removes them. Moonshine turns the voice panel's
 * recordings into text; Pocket TTS reads replies aloud in the voice of a short sample (one of
 * the three that come with it, or one you record or pick).
 */
object MakoLocalSpeech {

    private const val TAG = "MakoLocalSpeech"
    private const val PREFS = "mako_local_speech"
    private const val KEY_VOICE = "pocket_voice"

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

    /** Bumps when the Pocket voice or its sample changes, so screens can redraw. */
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

    /** The on-phone model picked for text to speech, downloaded or not. */
    fun pickedTts(context: Context): Model? =
        MakoLocalModels.modelOfPick(runCatching { repo(context)?.voiceOutputOverrideEntryId }.getOrNull())
            ?.takeIf { it.kind == MakoLocalModels.Kind.TTS }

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

    /** As [effectiveAsr], for text to speech and Pocket TTS. */
    fun effectiveTts(context: Context): Model? {
        pickedTts(context)?.let { return it }
        if (repo(context) == null) return null
        if (io.github.nanomuse.MakoMuse.SYSTEM_SPEECH || providerServes(context, true)) return null
        return MakoLocalModels.POCKET.takeIf { isReady(context, it) }
    }

    /** Why speech to text cannot run now, or null when it can. */
    fun asrNotReady(context: Context): String? {
        effectiveAsr(context)?.let { return if (isReady(context, it)) null else ASR_MISSING }
        if (io.github.nanomuse.MakoMuse.SYSTEM_SPEECH || repo(context) == null || providerServes(context, false)) return null
        return ASR_NONE
    }

    /** Why text to speech cannot run now, or null when it can. */
    fun ttsNotReady(context: Context): String? {
        effectiveTts(context)?.let { return if (isReady(context, it)) null else TTS_MISSING }
        if (io.github.nanomuse.MakoMuse.SYSTEM_SPEECH || repo(context) == null || providerServes(context, true)) return null
        return TTS_NONE
    }

    private const val ASR_MISSING = "Moonshine is not downloaded yet. Open Settings → Models → Speech to text to download it."
    private const val TTS_MISSING = "Pocket TTS is not downloaded yet. Open Settings → Models → Text to speech to download it."
    private const val ASR_NONE = "No speech to text model. Download Moonshine, or pick a model, on Settings → Models → Speech to text."
    private const val TTS_NONE = "No text to speech model. Download Pocket TTS, or pick a model, on Settings → Models → Text to speech."

    // ── engines ────────────────────────────────────────────────────────────────────────────

    private val asrLock = Any()
    private val ttsLock = Any()
    private var recognizer: OfflineRecognizer? = null
    private var tts: OfflineTts? = null
    private var reference: Pair<String, com.k2fsa.sherpa.onnx.WaveData>? = null

    private fun threads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

    /** Lets go of [m]'s engine; it loads again on next use. */
    fun release(m: Model) = releaseFor(m)

    private fun releaseFor(m: Model) {
        when (m.kind) {
            MakoLocalModels.Kind.ASR -> synchronized(asrLock) { recognizer?.release(); recognizer = null }
            MakoLocalModels.Kind.TTS -> synchronized(ttsLock) { tts?.release(); tts = null; reference = null }
        }
    }

    /** Lets go of both engines (their memory comes back); they load again on next use. */
    fun releaseEngines() {
        MakoLocalModels.ALL.forEach { releaseFor(it) }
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
     * [text] spoken by Pocket TTS as a 16-bit WAV. Blocking. The voice is [voiceFile] when given
     * (any 16-bit WAV, copied for this call), else the saved or bundled voice [voiceName], else the
     * chosen one.
     */
    fun synthesize(context: Context, text: String, voiceName: String? = null, voiceFile: File? = null): ByteArray {
        val m = MakoLocalModels.POCKET
        if (!isReady(context, m)) error(TTS_MISSING)
        synchronized(ttsLock) {
            val engine = tts ?: run {
                val dir = dirOf(context, m).absolutePath
                OfflineTts(
                    config = OfflineTtsConfig(
                        model = OfflineTtsModelConfig(
                            pocket = OfflineTtsPocketModelConfig(
                                lmFlow = "$dir/lm_flow.int8.onnx",
                                lmMain = "$dir/lm_main.int8.onnx",
                                encoder = "$dir/encoder.onnx",
                                decoder = "$dir/decoder.int8.onnx",
                                textConditioner = "$dir/text_conditioner.onnx",
                                vocabJson = "$dir/vocab.json",
                                tokenScoresJson = "$dir/token_scores.json",
                            ),
                            numThreads = threads(),
                        ),
                    ),
                ).also { tts = it }
            }
            val name = voiceName ?: voice(context)
            val ref = referenceWave(context, voiceFile ?: voiceFile(context, name) ?: error("there is no voice called $name"))
            val audio = engine.generateWithConfig(
                text,
                GenerationConfig(
                    referenceAudio = ref.samples,
                    referenceSampleRate = ref.sampleRate,
                    numSteps = 5,
                    extra = mapOf("temperature" to "0.7", "chunk_size" to "15"),
                ),
            )
            if (audio.samples.isEmpty()) error("Pocket TTS made no audio")
            return MakoLocalModels.wav16(audio.samples, audio.sampleRate)
        }
    }

    // ── Pocket voices ──────────────────────────────────────────────────────────────────────

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Saved voices, one 16-bit WAV per name, kept apart from the model so removing it keeps them. */
    fun voicesDir(context: Context): File =
        File(context.applicationContext.filesDir, "mako_voices").apply { migrateOldSample(context, this) }

    /** The first build kept one sample in files/mako_voice_sample.wav; it becomes "my-voice". */
    private fun migrateOldSample(context: Context, dir: File) {
        val old = File(context.applicationContext.filesDir, "mako_voice_sample.wav")
        if (!old.isFile) return
        dir.mkdirs()
        old.renameTo(File(dir, "${MakoLocalModels.MY_VOICE}.wav"))
        if (prefs(context).getString(KEY_VOICE, null) == "sample") prefs(context).edit().putString(KEY_VOICE, MakoLocalModels.MY_VOICE).apply()
    }

    /** Names of the saved voices, sorted. */
    fun savedVoices(context: Context): List<String> =
        voicesDir(context).listFiles { f -> f.isFile && f.name.endsWith(".wav") }
            ?.map { it.name.removeSuffix(".wav") }?.sorted().orEmpty()

    /** Every voice: the bundled ones (when the model is downloaded) and the saved ones. */
    fun allVoices(context: Context): List<String> {
        val bundled = if (isReady(context, MakoLocalModels.POCKET)) MakoLocalModels.POCKET_VOICES.map { it.first } else emptyList()
        return bundled + savedVoices(context)
    }

    /** The file for voice [name], or null when there is no such voice. */
    fun voiceFile(context: Context, name: String): File? {
        MakoLocalModels.POCKET_VOICES.firstOrNull { it.first == name }?.let { (_, rel) ->
            return File(dirOf(context, MakoLocalModels.POCKET), rel).takeIf { it.isFile }
        }
        val key = MakoLocalModels.voiceKey(name) ?: return null
        return File(voicesDir(context), "$key.wav").takeIf { it.isFile }
    }

    /** The voice replies are read in. */
    fun voice(context: Context): String {
        val v = prefs(context).getString(KEY_VOICE, null) ?: return MakoLocalModels.DEFAULT_VOICE
        val saved = MakoLocalModels.POCKET_VOICES.none { it.first == v }
        if (saved && voiceFile(context, v) == null) return MakoLocalModels.DEFAULT_VOICE
        return v
    }

    fun setVoice(context: Context, name: String) {
        prefs(context).edit().putString(KEY_VOICE, name).apply()
        synchronized(ttsLock) { reference = null }
        _voiceTick.value++
        onVoicesChanged?.invoke()
    }

    /** Called after a saved voice or the voice in use changes here (the relay backup listens). */
    @Volatile var onVoicesChanged: (() -> Unit)? = null

    /** The voice in use as stored, bundled or saved, or null when none was picked. */
    fun pickedVoice(context: Context): String? = prefs(context).getString(KEY_VOICE, null)

    /**
     * For the relay backup: [tmp] becomes saved voice [key], or the saved voice [key] is
     * removed when [tmp] is null. No change is reported back to the backup.
     */
    internal fun replaceSavedVoice(context: Context, key: String, tmp: File?): Boolean {
        if (MakoLocalModels.voiceKey(key) != key) return false
        val dst = File(voicesDir(context).apply { mkdirs() }, "$key.wav")
        val ok = if (tmp == null) dst.delete() else (tmp.renameTo(dst) || runCatching { tmp.copyTo(dst, overwrite = true); tmp.delete(); true }.getOrDefault(false))
        synchronized(ttsLock) { reference = null }
        _voiceTick.value++
        return ok
    }

    /** For the relay backup: the voice in use, without reporting it back. */
    internal fun pickVoiceQuietly(context: Context, name: String) {
        prefs(context).edit().putString(KEY_VOICE, name).apply()
        synchronized(ttsLock) { reference = null }
        _voiceTick.value++
    }

    /**
     * Keeps [samples] (at most [MakoLocalModels.SAMPLE_MAX_SECONDS]) as voice [name] and, when
     * [use], makes it the voice replies are read in. Answers the stored name, or null when the
     * name cannot be used.
     */
    fun saveVoice(context: Context, name: String, samples: FloatArray, sampleRate: Int, use: Boolean = true): String? {
        val key = MakoLocalModels.voiceKey(name) ?: return null
        val max = MakoLocalModels.SAMPLE_MAX_SECONDS * sampleRate
        val kept = if (samples.size > max) samples.copyOf(max) else samples
        File(voicesDir(context).apply { mkdirs() }, "$key.wav").writeBytes(MakoLocalModels.wav16(kept, sampleRate))
        synchronized(ttsLock) { reference = null }
        if (use) setVoice(context, key) else { _voiceTick.value++; onVoicesChanged?.invoke() }
        return key
    }

    /** Removes saved voice [name]; answers false when there is none (bundled voices stay). */
    fun deleteVoice(context: Context, name: String): Boolean {
        val key = MakoLocalModels.voiceKey(name) ?: return false
        val gone = File(voicesDir(context), "$key.wav").delete()
        if (gone && prefs(context).getString(KEY_VOICE, null) == key) setVoice(context, MakoLocalModels.DEFAULT_VOICE)
        else { _voiceTick.value++; if (gone) onVoicesChanged?.invoke() }
        return gone
    }

    private fun referenceWave(context: Context, file: File?): com.k2fsa.sherpa.onnx.WaveData {
        val f = file ?: voiceFile(context, MakoLocalModels.DEFAULT_VOICE) ?: error("no voice sample to speak with")
        val key = f.absolutePath + ":" + f.lastModified()
        reference?.let { (k, w) -> if (k == key) return w }
        val wave = MakoLocalModels.pcm16Of(f.readBytes())?.let { (samples, rate) -> com.k2fsa.sherpa.onnx.WaveData(samples, rate) }
            ?: WaveReader.readWave(f.absolutePath)
        reference = key to wave
        return wave
    }
}
