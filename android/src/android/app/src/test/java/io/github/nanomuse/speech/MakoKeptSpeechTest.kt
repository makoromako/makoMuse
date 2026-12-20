package io.github.nanomuse.speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MakoKeptSpeechTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    @Test
    fun `only the spoken lines piper kept are named like this`() {
        assertTrue(MakoKeptSpeech.isKeptSpeech(MakoKeptSpeech.nameFor(now)))
        assertTrue(MakoKeptSpeech.isKeptSpeech("speech-20261220-114501.wav"))
        assertFalse(MakoKeptSpeech.isKeptSpeech("speech-final.wav"))
        assertFalse(MakoKeptSpeech.isKeptSpeech("my-speech-20261220-114501.wav"))
        assertFalse(MakoKeptSpeech.isKeptSpeech("speech-20261220-114501.mp3"))
    }

    @Test
    fun `a kept line goes after a week, nothing else does`() {
        val name = "speech-20261220-114501.wav"
        assertFalse(MakoKeptSpeech.expired(name, now - 6 * day, now))
        assertFalse(MakoKeptSpeech.expired(name, now - 7 * day, now))
        assertTrue(MakoKeptSpeech.expired(name, now - 7 * day - 1, now))
        assertFalse(MakoKeptSpeech.expired("song.wav", now - 30 * day, now))
        assertFalse(MakoKeptSpeech.expired(name, 0, now))
    }
}
