package io.github.nanomuse.talk

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * makoMuse: how Moo's picture bends. The picture (1024 pixels square, mouth and eyes taken out)
 * is laid on a net of [CELLS] by [CELLS] squares and the net's corners are moved: the head
 * leans and nods, fading out down the chest; the face slides in its opening, which reads as
 * turning; the ears go a little the other way; the chest breathes. All in picture pixels.
 */
object MakoMooRig {
    const val PICTURE = 1024f
    const val CELLS = 40
    const val VERTS = (CELLS + 1) * (CELLS + 1) * 2

    /** Where the drawn parts sit in the picture. */
    const val MOUTH_X = 537f
    const val MOUTH_Y = 330f
    const val LEFT_EYE_X = 452f
    const val RIGHT_EYE_X = 615f
    const val LEFT_EYE_Y = 301f
    const val RIGHT_EYE_Y = 297f

    private const val PIVOT_X = 532f
    private const val PIVOT_Y = 470f

    class Pose(@JvmField var nod: Float = 0f, @JvmField var tilt: Float = 0f, @JvmField var turn: Float = 0f, @JvmField var breath: Float = 0f)

    /** Where the picture's point ([x], [y]) goes in [pose]; [put] is given the new x and y. */
    inline fun move(x: Float, y: Float, pose: Pose, put: (Float, Float) -> Unit) {
        put(x + shiftX(x, y, pose), y + shiftY(x, y, pose))
    }

    fun shiftX(x: Float, y: Float, p: Pose): Float {
        val head = head(y)
        val lean = sin(p.tilt * PI.toFloat() / 180f * head)
        val chest = (x - PIVOT_X) * .006f * p.breath * exp(-((y - 620f) / 130f).pow(2))
        return -(y - PIVOT_Y) * lean + p.turn * (.35f * head + face(x, y) - .35f * ears(x, y)) + chest
    }

    fun shiftY(x: Float, y: Float, p: Pose): Float {
        val head = head(y)
        val lean = sin(p.tilt * PI.toFloat() / 180f * head)
        return (x - PIVOT_X) * lean + p.nod * (7f * head + 8f * face(x, y) - 4f * ears(x, y)) -
            3f * p.breath * (1 - ease(250f, 840f, y))
    }

    /** The net's corners in [pose], x and y in turn, row by row, as `Canvas.drawBitmapMesh` takes them. */
    fun mesh(pose: Pose, out: FloatArray) {
        var k = 0
        for (row in 0..CELLS) for (col in 0..CELLS) {
            move(col * PICTURE / CELLS, row * PICTURE / CELLS, pose) { x, y ->
                out[k++] = x
                out[k++] = y
            }
        }
    }

    /** 1 on the head, fading to 0 down the chest. */
    private fun head(y: Float): Float = 1 - ease(385f, 640f, y)

    /** 1 over the eyes and mouth, 0 at the edge of the face. */
    private fun face(x: Float, y: Float): Float = 1 - ease(.62f, 1f, hypot((x - 533f) / 163f, (y - 300f) / 110f))

    private fun ears(x: Float, y: Float): Float =
        maxOf(1 - ease(45f, 95f, hypot(x - 272f, y - 275f)), 1 - ease(45f, 95f, hypot(x - 790f, y - 270f)))

    private fun ease(from: Float, to: Float, v: Float): Float {
        val t = ((v - from) / (to - from)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }
}
