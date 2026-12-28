package io.github.nanomuse.talk

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * makoMuse: how Moo's mouth and head move over one piece of speech, worked out from its audio.
 * The mouth comes from the lip sync net's 15 mouth shapes, one set of weights every 20 ms
 * ([MakoLipNet]); the nods come from the loud syllables. Plain numbers, no Android in it.
 */
class MakoLipTrack internal constructor(
    private val mouth: Array<FloatArray>,
    private val nod: FloatArray,
    private val voiced: BooleanArray,
) {
    /** The mouth [seconds] into the audio, written into [out] (see [Mouth]). Resting outside it. */
    fun mouthAt(seconds: Float, out: FloatArray) {
        // a mouth moves a little before its sound
        val at = place(seconds + LEAD_SECONDS)
        if (at == null) {
            REST.copyInto(out)
            return
        }
        val (i, f) = at
        val a = mouth[i]
        val b = mouth[minOf(i + 1, mouth.size - 1)]
        for (k in out.indices) out[k] = a[k] + (b[k] - a[k]) * f
    }

    /** How far down the head is [seconds] into the audio: 0 at rest, about 1 on a loud syllable. */
    fun nodAt(seconds: Float): Float {
        val (i, f) = place(seconds) ?: return 0f
        return nod[i] + (nod[minOf(i + 1, nod.size - 1)] - nod[i]) * f
    }

    /** Whether there is a voice [seconds] into the audio, a short gap between words counted as one. */
    fun voicedAt(seconds: Float): Boolean = place(seconds)?.let { voiced[it.first] } ?: false

    private fun place(seconds: Float): Pair<Int, Float>? {
        if (mouth.isEmpty()) return null
        val x = seconds / STEP_SECONDS - 0.5f
        if (x < -0.5f || x > mouth.size - 0.5f) return null
        val i = x.toInt().coerceIn(0, mouth.size - 1)
        return i to (x - i).coerceIn(0f, 1f)
    }

    /** What the five numbers of a mouth are, in pixels of Moo's 1024 pixel picture where they are sizes. */
    object Mouth {
        const val HALF_WIDTH = 0
        const val OPEN = 1
        const val SMILE = 2
        const val TEETH = 3
        const val TONGUE = 4
        const val SIZE = 5
    }

    companion object {
        const val RATE = 16_000
        const val STEP = 320
        const val STEP_SECONDS = STEP / RATE.toFloat()
        const val SHAPES = 15
        private const val LEAD_SECONDS = 0.03f

        /** The mouth when nothing is said: Moo's smile. */
        val REST = floatArrayOf(25f, 0f, 9f, 0f, 0f)

        /** One mouth per shape, in the net's order: half width, open, smile, teeth, tongue. */
        internal val SHAPE_MOUTHS = arrayOf(
            REST, // silence
            floatArrayOf(22f, 0f, 3f, 0f, 0f), // p b m
            floatArrayOf(22f, 9f, 3f, 1f, 0f), // f v
            floatArrayOf(24f, 11f, 3f, .5f, .9f), // th
            floatArrayOf(25f, 10f, 4f, .6f, .4f), // t d
            floatArrayOf(24f, 13f, 4f, .2f, .3f), // k g
            floatArrayOf(17f, 13f, 1f, .8f, 0f), // ch j sh
            floatArrayOf(27f, 8f, 5f, 1f, 0f), // s z
            floatArrayOf(24f, 12f, 4f, .3f, .8f), // n l
            floatArrayOf(17f, 13f, 1f, .2f, .2f), // r
            floatArrayOf(29f, 34f, 4f, .4f, .7f), // ah
            floatArrayOf(30f, 22f, 6f, .5f, .5f), // eh
            floatArrayOf(33f, 13f, 8f, .8f, .2f), // ee
            floatArrayOf(19f, 29f, 1f, 0f, .4f), // oh
            floatArrayOf(12f, 16f, 0f, 0f, .1f), // oo
        )
        private const val LIPS_CLOSED = 1
        private const val VOICE = 0.004

        /**
         * The track for [audio] (16 kHz mono) and the net's [weights] for it, [SHAPES] numbers
         * for each [STEP] samples.
         */
        fun of(weights: FloatArray, audio: FloatArray): MakoLipTrack {
            val n = weights.size / SHAPES
            val rms = DoubleArray(n) { i ->
                val from = i * STEP
                if (from + STEP > audio.size) return@DoubleArray 0.0
                var s = 0.0
                for (k in from until from + STEP) s += audio[k].toDouble() * audio[k]
                sqrt(s / STEP)
            }
            val loudAll = rms.filter { it > 0.005 }.sorted()
            val full = if (loudAll.isEmpty()) 1.0 else loudAll[((loudAll.size - 1) * 0.85).toInt()]
            val loud = smooth(rms, 2.0).map { (it / full).coerceIn(0.0, 1.0) }

            val raw = Array(Mouth.SIZE) { DoubleArray(n) }
            for (i in 0 until n) {
                var sum = 1e-6
                val w = DoubleArray(SHAPES) { k ->
                    weights[i * SHAPES + k].toDouble().coerceAtLeast(0.0).pow(1.4).also { sum += it }
                }
                for (j in raw.indices) {
                    var v = 0.0
                    for (k in w.indices) v += w[k] / sum * SHAPE_MOUTHS[k][j]
                    raw[j][i] = v
                }
                // a louder voice opens wider, and p, b and m always shut
                val shut = ((weights[i * SHAPES + LIPS_CLOSED] - 0.25) * 3).coerceIn(0.0, 1.0)
                raw[Mouth.OPEN][i] *= (0.6 + 0.5 * loud[i]) * (1 - shut)
            }
            val soft = raw.map { smooth(it, 1.1) }
            val mouth = Array(n) { i -> FloatArray(Mouth.SIZE) { soft[it][i].toFloat() } }
            val near = smooth(DoubleArray(n) { if (rms[it] > VOICE) 1.0 else 0.0 }, 3.0)
            return MakoLipTrack(mouth, nods(rms), BooleanArray(n) { near[it] > 0.15 })
        }

        /** A dip on each loud syllable, and a small lift after it. */
        private fun nods(rms: DoubleArray): FloatArray {
            val s = smooth(rms, 3.0)
            val top = s.maxOrNull() ?: 0.0
            val out = DoubleArray(rms.size)
            if (top < VOICE) return FloatArray(rms.size)
            var last = -99
            for (i in 3 until s.size - 3) {
                if (s[i] <= 0.4 * top || i - last <= 22) continue
                if ((i - 3..i + 3).any { s[it] > s[i] }) continue
                last = i
                for (k in out.indices) {
                    val t = (k - i + 3) * STEP_SECONDS
                    out[k] += s[i] / top * (exp(-(t / 0.13).pow(2)) - 0.35 * exp(-((t - 0.3) / 0.17).pow(2)))
                }
            }
            return FloatArray(out.size) { out[it].toFloat() }
        }

        /** A Gaussian blur, the ends mirrored. */
        internal fun smooth(x: DoubleArray, sigma: Double): DoubleArray {
            if (x.isEmpty()) return x
            val r = (4 * sigma + 0.5).toInt()
            val g = DoubleArray(2 * r + 1) { exp(-0.5 * ((it - r) / sigma).pow(2)) }
            val sum = g.sum()
            val period = 2 * x.size
            return DoubleArray(x.size) { i ->
                var v = 0.0
                for (k in g.indices) {
                    var j = Math.floorMod(i + k - r, period)
                    if (j >= x.size) j = period - 1 - j
                    v += g[k] * x[j]
                }
                v / sum
            }
        }

        /** [x] at [rate] as 16 kHz, with what 16 kHz cannot hold filtered out first. */
        fun to16k(x: FloatArray, rate: Int): FloatArray {
            if (rate == RATE || x.isEmpty()) return x
            val ratio = rate / RATE.toDouble()
            val cut = minOf(1.0, 1 / ratio)
            val reach = ceil(8 / cut).toInt()
            return FloatArray((x.size / ratio).toInt()) { i ->
                val at = i * ratio
                val mid = at.toInt()
                var v = 0.0
                var sum = 0.0
                for (k in mid - reach..mid + reach) {
                    val d = k - at
                    if (abs(d) >= reach) continue
                    val a = PI * d * cut
                    val g = (if (abs(a) < 1e-9) 1.0 else sin(a) / a) * (0.5 + 0.5 * cos(PI * d / reach))
                    sum += g
                    if (k in x.indices) v += g * x[k]
                }
                (v / sum).toFloat()
            }
        }
    }
}
