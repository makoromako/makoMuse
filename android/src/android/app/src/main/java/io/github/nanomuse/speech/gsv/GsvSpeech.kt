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
 * makoMuse: speaking with a GPT-SoVITS voice. The text is cut into sentences, each becomes
 * phones ([GsvEnglish]) and then audio ([GsvEngine]), with GPT-SoVITS's 0.3 s pause after
 * each. The voice stays loaded (about 1 GB) while it is used and is let go a few minutes after
 * the last sentence.
 */
object GsvSpeech {

    private const val TAG = "GsvSpeech"
    private const val IDLE_MS = 3 * 60 * 1000L

    private val lock = Any()
    private var english: GsvEnglish? = null
    private var engine: GsvEngine? = null
    private var engineDir: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var idle: Job? = null

    private fun english(context: Context): GsvEnglish = english ?: run {
        val assets = context.applicationContext.assets
        GsvEnglish { name -> assets.open("makomuse/gsv_en/$name") }.also { english = it }
    }

    /** [text] in the voice unpacked at [dir], as mono samples at the voice's sample rate. Blocking. */
    fun synthesize(context: Context, dir: File, text: String, threads: Int, cancelled: () -> Boolean = { false }): Pair<FloatArray, Int> {
        synchronized(lock) {
            idle?.cancel()
            try {
                val e = engine?.takeIf { engineDir == dir.absolutePath } ?: run {
                    release()
                    GsvEngine(dir, GsvVoice.meta(dir), threads).also {
                        engine = it
                        engineDir = dir.absolutePath
                    }
                }
                val en = english(context)
                val symbols = e.meta.symbolIds
                val pause = FloatArray((e.meta.sampleRate * e.meta.pauseSeconds).toInt())
                val pieces = ArrayList<FloatArray>()
                for (sentence in GsvSentences.split(text)) {
                    if (cancelled()) break
                    val phones = en.sentencePhones(GsvSentences.closed(sentence), symbols.keys)
                    val ids = LongArray(phones.size) { symbols[phones[it]] ?: symbols.getValue("UNK") }
                    val audio = e.synthesize(ids, cancelled)
                    if (audio.isNotEmpty()) {
                        pieces += audio
                        pieces += pause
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
                idle = scope.launch {
                    delay(IDLE_MS)
                    synchronized(lock) { release() }
                }
            }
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
