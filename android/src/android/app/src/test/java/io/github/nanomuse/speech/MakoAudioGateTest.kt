package io.github.nanomuse.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MakoAudioGateTest {
    private val stopped = mutableListOf<String>()
    private val a = Any()
    private val b = Any()

    @Before
    fun setUp() {
        MakoAudioGate.post = { it.run() }
        MakoAudioGate.release(a)
        MakoAudioGate.release(b)
        stopped.clear()
    }

    @Test
    fun `a new player stops the one before, but not itself`() {
        MakoAudioGate.claim(a) { stopped += "a" }
        MakoAudioGate.claim(a) { stopped += "a" }
        assertEquals(emptyList<String>(), stopped)
        MakoAudioGate.claim(b) { stopped += "b" }
        assertEquals(listOf("a"), stopped)
        assertTrue(MakoAudioGate.holds(b))
    }

    @Test
    fun `a player that let go is not stopped`() {
        MakoAudioGate.claim(a) { stopped += "a" }
        MakoAudioGate.release(a)
        MakoAudioGate.claim(b) { stopped += "b" }
        assertEquals(emptyList<String>(), stopped)
    }

    @Test
    fun `the microphone stops a player unless it pauses itself`() {
        MakoAudioGate.claim(a, stopsForMic = false) { stopped += "a" }
        MakoAudioGate.silenceForMic()
        assertEquals(emptyList<String>(), stopped)
        assertTrue(MakoAudioGate.holds(a))
        MakoAudioGate.claim(b) { stopped += "b" }
        stopped.clear()
        MakoAudioGate.silenceForMic()
        assertEquals(listOf("b"), stopped)
        assertFalse(MakoAudioGate.holds(b))
    }

    @Test
    fun `the agent speaking is noted per chat`() {
        MakoAudioGate.agentSpoke("chat-1", atMs = 1_000)
        assertTrue(MakoAudioGate.agentSpokeSince("chat-1", 900))
        assertFalse(MakoAudioGate.agentSpokeSince("chat-1", 1_100))
        assertFalse(MakoAudioGate.agentSpokeSince("chat-2", 0))
    }
}
