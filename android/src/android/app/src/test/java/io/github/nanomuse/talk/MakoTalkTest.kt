package io.github.nanomuse.talk

import io.github.nanomuse.talk.MakoLipTrack.Mouth
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/** makoMuse: Moo's mouth and movement ([MakoLipTrack], [MakoMooMotion], [MakoMooRig]). */
class MakoTalkTest {

    /** [seconds] of a tone, and weights that name one [shape] all through it. */
    private fun track(shape: Int, seconds: Float = 1f, level: Float = 0.3f): MakoLipTrack {
        val audio = FloatArray((seconds * MakoLipTrack.RATE).toInt()) { level * sin(2 * PI * 200 * it / MakoLipTrack.RATE).toFloat() }
        val frames = audio.size / MakoLipTrack.STEP
        val weights = FloatArray(frames * MakoLipTrack.SHAPES) { if (it % MakoLipTrack.SHAPES == shape) 1f else 0f }
        return MakoLipTrack.of(weights, audio)
    }

    private fun mouth(t: MakoLipTrack, at: Float) = FloatArray(Mouth.SIZE).also { t.mouthAt(at, it) }

    @Test
    fun `lips meet for p b and m and open wide for ah`() {
        assertEquals(0f, mouth(track(1), 0.5f)[Mouth.OPEN], 0.01f)
        assertTrue(mouth(track(10), 0.5f)[Mouth.OPEN] > 25f)
        assertTrue(mouth(track(14), 0.5f)[Mouth.HALF_WIDTH] < mouth(track(12), 0.5f)[Mouth.HALF_WIDTH])
    }

    @Test
    fun `outside the audio the mouth rests`() {
        val t = track(10)
        assertArrayEquals(MakoLipTrack.REST, mouth(t, -0.2f), 0f)
        assertArrayEquals(MakoLipTrack.REST, mouth(t, 1.5f), 0f)
        assertEquals(0f, t.nodAt(3f), 0f)
        assertFalse(t.voicedAt(3f))
        assertTrue(t.voicedAt(0.5f))
    }

    @Test
    fun `no audio and silence give a mouth at rest and no nods`() {
        assertArrayEquals(MakoLipTrack.REST, mouth(MakoLipTrack.of(FloatArray(0), FloatArray(0)), 0f), 0f)
        val quiet = track(0, level = 0f)
        assertArrayEquals(MakoLipTrack.REST, mouth(quiet, 0.5f), 0.01f)
        assertEquals(0f, quiet.nodAt(0.5f), 0f)
    }

    @Test
    fun `32 kHz audio comes out at 16 kHz as loud as it went in, without what 16 kHz cannot hold`() {
        fun tone(hz: Int) = FloatArray(32_000) { sin(2 * PI * hz * it / 32_000).toFloat() }
        val low = MakoLipTrack.to16k(tone(500), 32_000)
        assertEquals(16_000, low.size)
        assertEquals(1f, low.drop(1000).take(14_000).maxOf { abs(it) }, 0.02f)
        assertTrue(MakoLipTrack.to16k(tone(12_000), 32_000).drop(1000).take(14_000).maxOf { abs(it) } < 0.05f)
    }

    @Test
    fun `the head moves while there is a voice, within bounds, and settles after`() {
        val m = MakoMooMotion(Random(7))
        var lean = 0f
        var turned = 0f
        var blinks = 0
        var shut = false
        repeat(60 * 20) {
            m.step(1 / 60f, voiced = it % 180 < 150)
            lean = maxOf(lean, abs(m.tilt))
            turned = maxOf(turned, abs(m.turn))
            if (m.blink > 0.9f && !shut) blinks++
            shut = m.blink > 0.9f
        }
        assertTrue("$lean", lean > 1.5f && lean <= MakoMooMotion.MAX_TILT)
        assertTrue("$turned", turned > 3f && turned <= MakoMooMotion.MAX_TURN)
        assertTrue("$blinks", blinks in 3..14)
        repeat(60 * 3) { m.step(1 / 60f, voiced = false) }
        assertEquals(0f, m.tilt, 0.05f)
        assertEquals(0f, m.turn, 0.05f)
    }

    @Test
    fun `a late frame does not throw the head`() {
        val m = MakoMooMotion(Random(1))
        repeat(200) { m.step(if (it % 10 == 0) 3f else 1 / 60f, voiced = true) }
        assertTrue(abs(m.tilt) <= MakoMooMotion.MAX_TILT)
    }

    @Test
    fun `the net lies flat at rest and its feet never move`() {
        val flat = FloatArray(MakoMooRig.VERTS).also { MakoMooRig.mesh(MakoMooRig.Pose(), it) }
        val step = MakoMooRig.PICTURE / MakoMooRig.CELLS
        assertEquals(step, flat[2], 0.001f)
        assertEquals(MakoMooRig.PICTURE, flat[flat.size - 1], 0.001f)
        val bent = FloatArray(MakoMooRig.VERTS).also { MakoMooRig.mesh(MakoMooRig.Pose(1f, 4f, 9f, 1f), it) }
        val feet = flat.size - 2 * (MakoMooRig.CELLS + 1)
        for (i in feet until flat.size) assertEquals(flat[i], bent[i], 0.1f)
    }

    @Test
    fun `the clock runs smoothly between the player's reports and follows a jump`() {
        val c = MakoSmoothClock()
        assertNull(c.tick(null, 0.016f, 1f))
        assertEquals(1f, c.tick(1f, 0.016f, 1f)!!, 0f)
        assertEquals(1.02f, c.tick(null, 0.01f, 2f)!!, 0.001f)
        val pulled = c.tick(1.06f, 0.01f, 1f)!!
        assertTrue(pulled > 1.03f && pulled < 1.06f)
        assertEquals(5f, c.tick(5f, 0.01f, 1f)!!, 0f)
    }
}
