package io.github.nanomuse.speech

import android.content.Context
import android.util.Log
import io.github.nanomuse.speech.gsv.GsvSentences
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * makoMuse: read-aloud with a voice on the phone, made ahead. Each utterance goes to one
 * background thread the moment it is queued, so while one plays the next is being made. A
 * GPT-SoVITS voice also gets its utterances cut into sentences, so a long text starts after its
 * first sentence instead of after all of it; it takes a second or two per sentence, which used
 * to be silence between sentences.
 *
 * The mood a sentence starts in is worked out here, in the order utterances are queued, the
 * same way [MakoMoods.after] carries it within one reply.
 */
class MakoSpeakAhead(context: Context) {

    private val app = context.applicationContext

    /** The audio of one utterance, a piece per sentence, in order. */
    inner class Ahead internal constructor(
        val text: String,
        val pieces: List<Future<ByteArray?>>,
        private val generation: Int,
    ) {
        /** True once [clear] dropped it: nothing of it should play. */
        val cancelled: Boolean get() = generation != this@MakoSpeakAhead.generation

        /** Piece [i]'s audio, waiting for it; null when it failed or was dropped. Blocking. */
        fun await(i: Int): ByteArray? = runCatching { pieces[i].get() }.getOrNull()
    }

    private var executor: ExecutorService? = null
    private val waiting = ArrayDeque<Ahead>()
    private var mood: String? = null

    @Volatile private var generation = 0

    private fun executor(): ExecutorService = executor ?: Executors.newSingleThreadExecutor { r ->
        Thread(r, "mako-speak-ahead").apply { isDaemon = true }
    }.also { executor = it }

    /**
     * Starts making [text] (as queued, tags and all) when a voice on the phone reads replies;
     * otherwise only keeps the mood count. Call in queue order.
     */
    @Synchronized
    fun submit(text: String) {
        val start = mood
        mood = MakoMoods.after(text, start)
        val voice = MakoLocalSpeech.effectiveVoice(app) ?: return
        if (!MakoLocalSpeech.hasVoice(app, voice)) return
        waiting.addLast(make(text, voice, start))
    }

    /**
     * The audio for [text], the next utterance the queue hands out: the one made ahead, or,
     * when nothing was (the voice changed since), one started now with [start] as its mood.
     */
    @Synchronized
    fun take(text: String, voice: String, start: String?): Ahead {
        while (waiting.isNotEmpty()) {
            val next = waiting.removeFirst()
            if (next.text == text) return next
            next.pieces.forEach { it.cancel(false) }
        }
        return make(text, voice, start)
    }

    /** Drops everything made or being made; the next utterance starts in [nextMood]. */
    @Synchronized
    fun clear(nextMood: String? = null) {
        generation++
        waiting.forEach { a -> a.pieces.forEach { it.cancel(false) } }
        waiting.clear()
        mood = nextMood
    }

    fun close() {
        clear()
        executor?.shutdown()
        executor = null
    }

    private fun make(text: String, voice: String, start: String?): Ahead {
        val gen = generation
        // a Piper voice is quick and reads a whole utterance well; a GPT-SoVITS one goes by sentence
        val split = if (MakoLocalSpeech.isGsvVoice(app, voice)) pieces(text, start) else listOf(text to start)
        val pieces = split.map { (words, pieceMood) ->
            executor().submit(
                Callable {
                    if (gen != generation) return@Callable null
                    runCatching {
                        MakoLocalSpeech.synthesize(app, words, voice, mood = pieceMood, cancelled = { gen != generation })
                    }.onFailure { Log.w(TAG, "a sentence failed: ${it.message}") }.getOrNull()
                },
            )
        }
        return Ahead(text, pieces, gen)
    }

    companion object {
        private const val TAG = "MakoSpeakAhead"

        /**
         * [text] as sentences, each with the mood it is read in (tags taken out). Empty when
         * there is nothing to say, such as only punctuation.
         */
        internal fun pieces(text: String, start: String?): List<Pair<String, String?>> =
            MakoMoods.segments(text, start).flatMap { s -> GsvSentences.split(s.text).map { it to s.mood } }
    }
}
