package io.github.nanomuse.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class MakoCutVadTest {

    private fun frame(v: Float) = FloatArray(512) { v }

    /** The detector's own settings: 10 frames to start, 156 to end. */
    private fun panel() = MakoCutVad().apply {
        startProbability = 0.5f
        endProbability = 0.5f
        startTrueRatio = 0.5f
        endFalseRatio = 0.95f
        startFrames = 10
        endFrames = 156
    }

    @Test fun `silence never starts a take`() {
        val vad = panel()
        repeat(500) { assertNull(vad.feed(0.1f, frame(0f))) }
        assertTrue(!vad.recording)
    }

    @Test fun `speech starts a take once most of the start window is speech, with its run-up`() {
        val vad = panel()
        repeat(20) { assertNull(vad.feed(0.1f, frame(0.01f))) }
        var started = -1
        for (i in 0 until 10) {
            if (vad.feed(0.9f, frame(0.5f)) == MakoCutVad.Event.Start) {
                started = i
                break
            }
        }
        // more than half of 10 frames: the 6th speech frame
        assertEquals(5, started)
        assertTrue(vad.recording)
    }

    @Test fun `a take ends after enough quiet and carries the run-up and the speech`() {
        val vad = panel()
        repeat(30) { vad.feed(0.1f, frame(0.01f)) }
        repeat(6) { vad.feed(0.9f, frame(0.5f)) }
        assertTrue(vad.recording)
        repeat(100) { assertNull(vad.feed(0.9f, frame(0.5f))) }
        var end: MakoCutVad.Event.End? = null
        var quiet = 0
        while (end == null && quiet < 400) {
            end = vad.feed(0.05f, frame(0f)) as? MakoCutVad.Event.End
            quiet++
        }
        assertTrue(end != null)
        // 95 % of the last 156 frames quiet: 149 quiet frames close it
        assertEquals(149, quiet)
        val samples = end!!.samples
        // run-up (pre-roll from before the start) + 100 frames + the closing quiet
        assertTrue(samples.size >= (100 + 149) * 512)
        assertTrue(samples.count { it == 0.5f } >= 100 * 512)
        assertTrue(!vad.recording)
    }

    @Test fun `a stop while speaking hands over the take so far, and nothing without one`() {
        val vad = panel()
        assertNull(vad.flush())
        repeat(20) { vad.feed(0.1f, frame(0f)) }
        repeat(30) { vad.feed(0.9f, frame(0.3f)) }
        assertTrue(vad.recording)
        val take = vad.flush()!!
        assertTrue("run-up and speech: ${take.size}", take.size >= 30 * 512)
        assertTrue(!vad.recording)
        assertNull(vad.flush())
    }

    @Test fun `the run-up stays bounded however long the silence before speech`() {
        val vad = panel()
        repeat(5_000) { vad.feed(0.1f, frame(0.01f)) }
        repeat(6) { vad.feed(0.9f, frame(0.5f)) }
        repeat(160) { vad.feed(0f, frame(0f)) }
        // nothing grows without bound: the next take starts fresh
        repeat(6) { vad.feed(0.9f, frame(0.5f)) }
        assertTrue(vad.recording)
    }

    @Test fun `48 kHz goes down to 16 kHz in any frame size, keeping speech and dropping what aliases`() {
        val d = MakoDecimator(48_000)
        val n = 48_000
        fun tone(hz: Double) = FloatArray(n) { (0.5 * sin(2 * PI * hz * it / 48_000)).toFloat() }
        fun rms(x: FloatArray, from: Int) = sqrt(x.drop(from).sumOf { (it * it).toDouble() } / (x.size - from))

        val low = tone(1_000.0)
        val out = FloatList()
        var i = 0
        for (chunk in listOf(512, 100, 7, 2048)) {
            while (i + chunk <= n) {
                out.append(d.process(low.copyOfRange(i, i + chunk)))
                i += chunk
                if (out.size > 8_000) break
            }
        }
        val x = out.toArray()
        assertEquals(i / 3.0, x.size.toDouble(), 1.0)
        assertEquals(0.5 / sqrt(2.0), rms(x, 100), 0.02)

        val high = MakoDecimator(48_000).process(tone(14_000.0))
        assertTrue("14 kHz is cut, rms ${rms(high, 100)}", rms(high, 100) < 0.05)
    }

    @Test fun `equal rates pass through and other ratios interpolate`() {
        val same = MakoDecimator(16_000).process(floatArrayOf(0.1f, 0.2f, 0.3f))
        assertEquals(listOf(0.1f, 0.2f, 0.3f), same.toList())
        val up = MakoDecimator(8_000).process(FloatArray(800) { 0.25f })
        assertEquals(1_600.0, up.size.toDouble(), 2.0)
        assertTrue(up.drop(2).all { abs(it - 0.25f) < 1e-6 })
    }

    @Test fun `voice names are kept tidy`() {
        assertEquals("johnny-silverhand", MakoLocalModels.voiceKey("  Johnny Silverhand "))
        assertEquals("my_voice-2", MakoLocalModels.voiceKey("My_Voice-2!"))
        assertNull(MakoLocalModels.voiceKey("!!!"))
        assertEquals("etc", MakoLocalModels.voiceKey("../etc"))
        assertEquals(32, MakoLocalModels.voiceKey("x".repeat(50))!!.length)
        assertEquals("My voice", MakoLocalModels.voiceTitle("my-voice"))
    }
}
