package io.github.nanomuse.speech

import android.content.Context
import android.util.Log
import io.github.nanomuse.speech.gsv.GsvSentences
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * makoMuse: read-aloud with a voice on the phone, made ahead. Each utterance goes to one
 * background thread as soon as it is queued, so while one plays the next is being made.
 *
 * A GPT-SoVITS voice is also fed the pieces GPT-SoVITS's web app reads ("Slice by English
 * punct"): text from one full stop or line break to the next. Read replies hands over shorter
 * units (it ends one at a question or exclamation mark too, and cuts a run over 60 characters
 * at a comma), and the model reads a clause or a lone "Fine." as if it were a whole sentence,
 * with a falling tone and a pause after it. So utterances that end in such a mark are held and
 * joined with what follows into one piece; the ones joined into an earlier piece play nothing
 * of their own. Playback waits at most [WAIT_MS] for the rest of a piece before reading what
 * is there, and the end of a reply ([seal]) reads it at once.
 *
 * The mood a piece starts in is worked out here, in the order utterances are queued, the same
 * way [MakoMoods.after] carries it within one reply.
 */
class MakoSpeakAhead(context: Context) {

    private val app = context.applicationContext

    /** One queued utterance and, once its piece is settled, the audio to play for it. */
    inner class Ahead internal constructor(val text: String, private val generation: Int) {
        internal val plan = CompletableFuture<List<Future<ByteArray?>>>()

        /** True once [clear] dropped it: nothing of it should play. */
        val cancelled: Boolean get() = generation != this@MakoSpeakAhead.generation

        /**
         * The audio pieces to play for this utterance, in order: empty when its words were
         * joined into the piece before it, or there is nothing to say. Waits at most
         * [WAIT_MS] for the words that finish its piece. Blocking.
         */
        fun pieces(): List<Future<ByteArray?>> = try {
            plan.get(WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            seal()
            runCatching { plan.get() }.getOrDefault(emptyList())
        } catch (_: Exception) {
            emptyList()
        }

        /** [piece]'s audio, waiting for it; null when it failed or was dropped. Blocking. */
        fun await(piece: Future<ByteArray?>): ByteArray? = runCatching { piece.get() }.getOrNull()
    }

    /** Utterances being joined into one GPT-SoVITS piece. */
    private class Group(val voice: String, val start: String?) {
        val members = ArrayList<Ahead>()
        val text = StringBuilder()
    }

    private var executor: ExecutorService? = null
    private val waiting = ArrayDeque<Ahead>()
    private var open: Group? = null
    private var mood: String? = null

    @Volatile private var generation = 0

    private fun executor(): ExecutorService = executor ?: Executors.newSingleThreadExecutor { r ->
        Thread(r, "mako-speak-ahead").apply { isDaemon = true }
    }.also { executor = it }

    /**
     * Takes [text] (as queued, tags and all) when a voice on the phone reads replies, and
     * starts making it, or holds it for the rest of its piece; otherwise only keeps the mood
     * count. Call in queue order.
     */
    @Synchronized
    fun submit(text: String) {
        val start = mood
        mood = MakoMoods.after(text, start)
        val voice = MakoLocalSpeech.effectiveVoice(app) ?: return
        if (!MakoLocalSpeech.hasVoice(app, voice)) return
        val ahead = Ahead(text, generation)
        waiting.addLast(ahead)
        if (!MakoLocalSpeech.isGsvVoice(app, voice)) {
            ahead.plan.complete(make(text, voice, start, gsv = false))
            return
        }
        val group = open?.takeIf { it.voice == voice } ?: run {
            seal()
            Group(voice, start).also { open = it }
        }
        group.members += ahead
        if (group.text.isNotEmpty()) group.text.append(' ')
        group.text.append(text)
        if (ends(text) || group.text.length >= LONG) seal()
    }

    /**
     * The audio for [text], the next utterance the queue hands out: the one taken by
     * [submit], or, when it was not (the voice changed since), one started now with [start]
     * as its mood.
     */
    @Synchronized
    fun take(text: String, voice: String, start: String?): Ahead {
        while (waiting.isNotEmpty()) {
            val next = waiting.removeFirst()
            if (next.text == text) return next
            next.plan.getNow(null)?.forEach { it.cancel(false) }
        }
        return Ahead(text, generation).also {
            it.plan.complete(make(text, voice, start, gsv = MakoLocalSpeech.isGsvVoice(app, voice)))
        }
    }

    /** Starts the piece being joined now, with what it has. Called at the end of a reply. */
    @Synchronized
    fun seal() {
        val group = open ?: return
        open = null
        val pieces = make(group.text.toString(), group.voice, group.start, gsv = true)
        group.members.forEachIndexed { i, m -> m.plan.complete(if (i == 0) pieces else emptyList()) }
    }

    /** Drops everything made or being made; the next utterance starts in [nextMood]. */
    @Synchronized
    fun clear(nextMood: String? = null) {
        generation++
        open = null
        waiting.forEach { a ->
            if (!a.plan.complete(emptyList())) a.plan.getNow(null)?.forEach { it.cancel(false) }
        }
        waiting.clear()
        mood = nextMood
    }

    fun close() {
        clear()
        executor?.shutdown()
        executor = null
    }

    private fun make(text: String, voice: String, start: String?, gsv: Boolean): List<Future<ByteArray?>> {
        val gen = generation
        // a Piper voice is quick and reads a whole utterance well; a GPT-SoVITS one goes by piece
        val split = if (gsv) pieces(text, start) else listOf(text to start)
        return split.map { (words, pieceMood) ->
            executor().submit(
                Callable {
                    if (gen != generation) return@Callable null
                    runCatching {
                        MakoLocalSpeech.synthesize(app, words, voice, mood = pieceMood, cancelled = { gen != generation })
                    }.onFailure { Log.w(TAG, "a sentence failed: ${it.message}") }.getOrNull()
                },
            )
        }
    }

    companion object {
        private const val TAG = "MakoSpeakAhead"

        /** How long playback waits for the rest of a piece before reading what it has. */
        const val WAIT_MS = 1000L

        // a piece this long starts without waiting for its full stop
        private const val LONG = 280

        private val GOES_ON = "?!？！,，:：;；、…".toSet()

        /** Whether an utterance ends its piece: anything but a question, exclamation or clause mark. */
        internal fun ends(text: String): Boolean {
            val last = MakoMoods.strip(text).trimEnd().lastOrNull() ?: return false
            return last !in GOES_ON
        }

        /**
         * [text] as the pieces a GPT-SoVITS voice reads, each with its mood (tags taken out).
         * Empty when there is nothing to say, such as only punctuation.
         */
        internal fun pieces(text: String, start: String?): List<Pair<String, String?>> =
            MakoMoods.segments(text, start).flatMap { s -> GsvSentences.split(s.text).map { it to s.mood } }
    }
}
