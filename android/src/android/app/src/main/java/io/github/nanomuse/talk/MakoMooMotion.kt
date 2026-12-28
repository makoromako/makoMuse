package io.github.nanomuse.talk

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/**
 * makoMuse: what of Moo's movement is not in the words. While it talks the head leans and turns
 * a little, to a new side after a pause and every couple of seconds in a long sentence; it
 * blinks, more readily in a pause; it breathes all the time. [step] moves it on by one frame.
 */
class MakoMooMotion(private val random: Random = Random.Default) {
    /** The head's lean in degrees, clockwise. */
    var tilt = 0f
        private set

    /** How far the face is turned sideways, in pixels of Moo's 1024 pixel picture. */
    var turn = 0f
        private set

    /** 0 with the eyes open, 1 with them shut. */
    var blink = 0f
        private set

    /** The breath, from -1 to 1. */
    var breath = 0f
        private set

    private var time = 0f
    private var tiltTo = 0f
    private var turnTo = 0f
    private var tiltSpeed = 0f
    private var turnSpeed = 0f
    private var side = if (random.nextBoolean()) 1f else -1f
    private var nextPose = 0f
    private var quiet = PAUSE
    private var blinkAt = 1f + random.nextFloat()
    private var lastBlink = -9f

    /** [seconds] since the last frame; [voiced] whether there is a voice in it. */
    fun step(seconds: Float, voiced: Boolean) {
        val dt = seconds.coerceIn(0f, 0.1f)
        time += dt
        if (voiced) {
            if (quiet >= PAUSE || time >= nextPose) pose()
            quiet = 0f
        } else {
            val before = quiet
            quiet += dt
            // a blink suits a pause; the next one is then a while off
            if (before < PAUSE && quiet >= PAUSE && time - lastBlink > 1.2f && random.nextFloat() < 0.6f) blinkAt = time
            if (quiet >= REST) {
                tiltTo = 0f
                turnTo = 0f
            }
        }
        // a spring that does not swing past, in small steps so a late frame cannot upset it
        var left = dt
        while (left > 0f) {
            val h = minOf(left, 0.01f)
            tiltSpeed += (STIFF * STIFF * (tiltTo - tilt) - 2 * STIFF * tiltSpeed) * h
            turnSpeed += (STIFF * STIFF * (turnTo - turn) - 2 * STIFF * turnSpeed) * h
            tilt += tiltSpeed * h
            turn += turnSpeed * h
            left -= h
        }
        if (time >= blinkAt) {
            lastBlink = time
            blinkAt = time + 2f + 3f * random.nextFloat()
        }
        val b = time - lastBlink
        blink = if (b < BLINK) minOf(b / 0.07f, 1f, (BLINK - b) / 0.10f).coerceAtLeast(0f) else 0f
        breath = sin(2 * PI * time / 3.4).toFloat()
    }

    private fun pose() {
        side = if (random.nextFloat() < 0.75f) -side else side
        tiltTo = side * (1.5f + 2.7f * random.nextFloat())
        // the face mostly turns the way the head leans, at times against it
        val way = if (random.nextFloat() < 0.65f) side else -side
        turnTo = way * (3f + 6.5f * random.nextFloat())
        nextPose = time + 1.0f + 1.3f * random.nextFloat()
    }

    companion object {
        private const val PAUSE = 0.18f
        private const val REST = 0.7f
        private const val BLINK = 0.24f
        private const val STIFF = 6.5f
        internal const val MAX_TILT = 4.3f
        internal const val MAX_TURN = 9.6f
    }
}

/**
 * makoMuse: where the sound is, frame by frame. A player reports its place in jumps, so this
 * runs on at the playing speed and leans toward each report, and jumps only when far off.
 */
class MakoSmoothClock {
    private var at = Float.NaN

    /**
     * The place in seconds, [seconds] after the last call; [reported] is the player's, or null
     * when it was not asked this time. Null until the first report.
     */
    fun tick(reported: Float?, seconds: Float, speed: Float): Float? {
        val guess = at + seconds * speed
        at = when {
            reported == null -> guess
            at.isNaN() || abs(reported - guess) > 0.12f -> reported
            else -> guess + (reported - guess) * 0.3f
        }
        return at.takeIf { !it.isNaN() }
    }
}
