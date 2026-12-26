package io.github.nanomuse.speech.gsv

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * makoMuse: speaking with a GPT-SoVITS voice. The text is cut at its mood tags
 * ([io.github.nanomuse.speech.MakoMoods]) and into sentences; each becomes phones
 * ([GsvEnglish]) and then audio ([GsvEngine]) read with that mood's reference clip, with
 * GPT-SoVITS's 0.3 s pause after each. The voice stays loaded (about 1 GB) while it is used and is let go a few minutes after
 * the last sentence.
 */
object GsvSpeech {

    private const val TAG = "GsvSpeech"
    private const val IDLE_MS = 3 * 60 * 1000L

    private val lock = Any()
    private var english: GsvEnglish? = null
    private var engine: GsvEngine? = null
    private var engineDir: String? = null
    private var engineThreads = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var idle: Job? = null

    private fun english(context: Context): GsvEnglish = english ?: run {
        val assets = context.applicationContext.assets
        GsvEnglish { name -> assets.open("makomuse/gsv_en/$name") }.also { english = it }
    }

    /** The file in a voice's folder that holds the mood the person picked as its default. */
    const val MOOD_FILE = "mood.txt"

    /** The mood [dir]'s voice reads in when no tag asks for another: the person's pick, else the export's. */
    fun defaultMood(dir: File, meta: GsvVoice.Meta): String =
        runCatching { File(dir, MOOD_FILE).readText().trim() }.getOrNull()?.takeIf { it in meta.moods } ?: meta.defaultMood

    /**
     * [text] in the voice unpacked at [dir], as mono samples at the voice's sample rate.
     * [mood] is the mood still going from an earlier piece of the same reply (null: the
     * voice's default); tags in the text change it from there on. [sampling] stands in for the
     * voice's saved top_k, top_p and temperature ([GsvSampling.read]). Blocking.
     */
    fun synthesize(
        context: Context,
        dir: File,
        text: String,
        threads: Int,
        mood: String? = null,
        cancelled: () -> Boolean = { false },
        sampling: GsvSampling? = null,
    ): Pair<FloatArray, Int> {
        synchronized(lock) {
            idle?.cancel()
            try {
                val e = loaded(context, dir, threads)
                val pick = sampling ?: GsvSampling.read(dir)
                val en = english(context)
                val symbols = e.meta.symbolIds
                val pause = FloatArray((e.meta.sampleRate * e.meta.pauseSeconds).toInt())
                val fallback = defaultMood(dir, e.meta)
                val pieces = ArrayList<FloatArray>()
                for (segment in io.github.nanomuse.speech.MakoMoods.segments(text, mood)) {
                    val ref = e.meta.mood(segment.mood, fallback)
                    for (sentence in GsvSentences.split(segment.text)) {
                        if (cancelled()) break
                        val phones = en.sentencePhones(GsvSentences.closed(sentence), symbols.keys)
                        val ids = LongArray(phones.size) { symbols[phones[it]] ?: symbols.getValue("UNK") }
                        val audio = e.synthesize(ids, ref, cancelled, pick)
                        if (audio.isNotEmpty()) {
                            pieces += audio
                            pieces += pause
                        }
                    }
                }
                val out = FloatArray(pieces.sumOf { it.size })
                var at = 0
                for (p in pieces) {
                    p.copyInto(out, at)
                    at += p.size
                }
                return out to e.meta.sampleRate
            } finally {
                letGoLater()
            }
        }
    }

    /**
     * Loads the voice at [dir] with its default mood's reference, if it is not loaded yet, so
     * the next sentence does not wait for it. Blocking.
     */
    fun warm(context: Context, dir: File, threads: Int) {
        synchronized(lock) {
            idle?.cancel()
            try {
                val e = loaded(context, dir, threads)
                english(context)
                e.prepare(e.meta.mood(defaultMood(dir, e.meta)))
            } finally {
                letGoLater()
            }
        }
    }

    /** The engine for [dir], loading it (and letting go of another voice) when needed. Under [lock]. */
    private fun loaded(context: Context, dir: File, threads: Int): GsvEngine =
        engine?.takeIf { engineDir == dir.absolutePath && engineThreads == threads } ?: run {
            release()
            val started = System.currentTimeMillis()
            // a voice exported before top_k, top_p and temperature were inputs gets the app's decoders
            runCatching { GsvGraphs.upgrade(dir) { context.assets.open(it) } }
                .onSuccess { if (it.isNotEmpty()) Log.i(TAG, "updated ${it.joinToString()} in ${dir.name}") }
                .onFailure { Log.w(TAG, "could not update the decoders of ${dir.name}: ${it.message}") }
            GsvEngine(dir, GsvVoice.meta(dir), threads).also {
                engine = it
                engineDir = dir.absolutePath
                engineThreads = threads
                lastLoadMs = System.currentTimeMillis() - started
                loads++
            }
        }

    /** How many times a voice was loaded, and how long the last load took, for `piper speak`. */
    @Volatile var loads = 0
        private set

    @Volatile var lastLoadMs = 0L
        private set

    /** Starts the idle countdown after which the voice is let go. Under [lock]. */
    private fun letGoLater() {
        idle = scope.launch {
            delay(IDLE_MS)
            synchronized(lock) { release() }
        }
    }

    /** Lets go of the loaded voice if it is the one at [dir] (or any, when null). */
    fun release(dir: File? = null) {
        synchronized(lock) {
            if (dir != null && engineDir != dir.absolutePath) return
            engine?.let { runCatching { it.close() }.onFailure { e -> Log.w(TAG, "close: ${e.message}") } }
            engine = null
            engineDir = null
        }
    }
}
