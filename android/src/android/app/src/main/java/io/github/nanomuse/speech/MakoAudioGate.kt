package io.github.nanomuse.speech

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap

/**
 * makoMuse: one sound at a time inside the app. Each player (the chat's audio files, Read
 * replies, the agent's `pocket-tts speak`) claims the gate when it starts making sound; the one
 * that held it is told to stop. Audio focus does the same for other apps; this covers the app's
 * own players, some of which share focus without listening for its loss.
 *
 * It also notes when the agent spoke aloud in a chat, so Read replies does not say that turn
 * again.
 */
object MakoAudioGate {

    private class Holder(val who: Any, val yieldTo: () -> Unit, val stopsForMic: Boolean)

    private val lock = Any()
    private var holder: Holder? = null
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /** Where a stop runs: the main thread in the app; tests run it in place. */
    @Volatile var post: (Runnable) -> Unit = { mainHandler.post(it) }

    /**
     * [who] starts making sound; the player that held the gate before (if another) is stopped
     * with its own [yieldTo]. [stopsForMic] false for a player that pauses itself while the
     * microphone listens (Read replies does).
     */
    fun claim(who: Any, stopsForMic: Boolean = true, yieldTo: () -> Unit) {
        val previous = synchronized(lock) {
            val prev = holder?.takeIf { it.who !== who }
            holder = Holder(who, yieldTo, stopsForMic)
            prev
        }
        previous?.let { p -> post(Runnable { runCatching { p.yieldTo() } }) }
    }

    /** [who] went quiet. */
    fun release(who: Any) {
        synchronized(lock) { if (holder?.who === who) holder = null }
    }

    /** Whether [who] holds the gate now. */
    fun holds(who: Any): Boolean = synchronized(lock) { holder?.who === who }

    /** The microphone is about to listen: what is playing stops, so it is not recorded. */
    fun silenceForMic() {
        val previous = synchronized(lock) {
            val prev = holder?.takeIf { it.stopsForMic }
            if (prev != null) holder = null
            prev
        }
        previous?.let { p -> post(Runnable { runCatching { p.yieldTo() } }) }
    }

    private val spokeAt = ConcurrentHashMap<String, Long>()

    /** The agent spoke aloud in chat [sessionId] (null: outside a chat). */
    fun agentSpoke(sessionId: String?, atMs: Long = System.currentTimeMillis()) {
        spokeAt[sessionId.orEmpty()] = atMs
    }

    /** Whether the agent spoke aloud in chat [sessionId] at or after [sinceMs]. */
    fun agentSpokeSince(sessionId: String?, sinceMs: Long): Boolean = (spokeAt[sessionId.orEmpty()] ?: Long.MIN_VALUE) >= sinceMs
}
