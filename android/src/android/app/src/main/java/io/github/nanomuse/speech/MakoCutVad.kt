package io.github.nanomuse.speech

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * makoMuse: the voice panel's segmenter, pure Kotlin. It is the "real-time cut" rule of the
 * RealTimeCutVAD library it replaces, frame for frame: Silero's speech probability for each
 * 512-sample frame at 16 kHz goes in, and a take starts once more than [startTrueRatio] of the
 * last [startFrames] frames are speech (the run-up of about a second is kept), and ends once
 * more than [endFalseRatio] of the last [endFrames] frames are not.
 */
class MakoCutVad {
    var startProbability = 0.7f
    var endProbability = 0.7f
    var startTrueRatio = 0.5f
    var endFalseRatio = 0.95f
    var startFrames = 10
    var endFrames = 57

    sealed interface Event {
        data object Start : Event
        class End(val samples: FloatArray) : Event
    }

    var recording = false
        private set

    private val preVad = ArrayDeque<Boolean>()
    private val endVad = ArrayDeque<Boolean>()
    private val pre = FloatList()
    private val audio = FloatList()

    /** Feeds one frame and its speech probability; answers what happened, if anything. */
    fun feed(probability: Float, frame: FloatArray): Event? {
        if (!recording) {
            preVad.addLast(probability > startProbability)
            pre.append(frame)
            // keep about four start windows of run-up, dropping one frame's worth at a time
            if (pre.size >= frame.size * startFrames * 4) pre.dropFirst(frame.size)
            if (preVad.size >= startFrames) {
                if (preVad.count { it } / preVad.size.toFloat() > startTrueRatio) {
                    audio.clear()
                    audio.append(pre)
                    pre.clear()
                    preVad.clear()
                    recording = true
                    return Event.Start
                }
                preVad.removeFirst()
            }
            return null
        }
        endVad.addLast(probability > endProbability)
        audio.append(frame)
        if (endVad.size >= endFrames) {
            if (endVad.count { !it } / endVad.size.toFloat() > endFalseRatio) {
                val take = audio.toArray()
                reset()
                return Event.End(take)
            }
            endVad.removeFirst()
        }
        return null
    }

    /** The take in progress, handed over now (a stop while speaking); null when none is. */
    fun flush(): FloatArray? {
        if (!recording) return null
        val take = audio.toArray()
        reset()
        return take
    }

    fun reset() {
        preVad.clear()
        endVad.clear()
        pre.clear()
        audio.clear()
        recording = false
    }
}

/**
 * makoMuse: microphone audio down to 16 kHz for the VAD. A whole-number ratio (48 kHz → 16 kHz)
 * goes through a 33-tap windowed-sinc low-pass then keeps every n-th sample; any other ratio is
 * linearly interpolated. Keeps its state between calls, so frames can be any length.
 */
class MakoDecimator(private val inRate: Int, private val outRate: Int = 16_000) {
    private val factor = if (inRate % outRate == 0) inRate / outRate else 0
    private val taps: FloatArray = if (factor > 1) lowPass(33, 0.45 / factor) else FloatArray(0)
    private val ring = FloatArray(taps.size.coerceAtLeast(1))
    private var pos = 0
    private var phase = 0

    // linear interpolation state
    private var t = 0.0
    private var last = 0f

    fun process(input: FloatArray, n: Int = input.size): FloatArray {
        if (factor == 1) return input.copyOf(n)
        val out = FloatList()
        if (factor > 1) {
            val len = taps.size
            for (i in 0 until n) {
                ring[pos] = input[i]
                pos = if (pos + 1 == len) 0 else pos + 1
                if (++phase == factor) {
                    phase = 0
                    var acc = 0f
                    var idx = pos
                    for (k in 0 until len) {
                        idx = if (idx == 0) len - 1 else idx - 1
                        acc += taps[k] * ring[idx]
                    }
                    out.add(acc)
                }
            }
            return out.toArray()
        }
        val step = inRate.toDouble() / outRate
        for (i in 0 until n) {
            val x = input[i]
            while (t <= 1.0) {
                out.add(last + (x - last) * t.toFloat())
                t += step
            }
            t -= 1.0
            last = x
        }
        return out.toArray()
    }

    private companion object {
        /** A Hamming-windowed sinc low-pass of [n] taps, cutoff [fc] cycles per sample, unity gain. */
        fun lowPass(n: Int, fc: Double): FloatArray {
            val m = (n - 1) / 2.0
            val h = DoubleArray(n) { k ->
                val x = k - m
                val sinc = if (x == 0.0) 2 * fc else sin(2 * PI * fc * x) / (PI * x)
                sinc * (0.54 - 0.46 * cos(2 * PI * k / (n - 1)))
            }
            val sum = h.sum()
            return FloatArray(n) { (h[it] / sum).toFloat() }
        }
    }
}

/** A growing float array. */
internal class FloatList {
    private var a = FloatArray(1024)
    var size = 0
        private set

    private fun ensure(extra: Int) {
        if (size + extra > a.size) a = a.copyOf(maxOf(a.size * 2, size + extra))
    }

    fun add(v: Float) {
        ensure(1)
        a[size++] = v
    }

    fun append(src: FloatArray, n: Int = src.size) {
        ensure(n)
        System.arraycopy(src, 0, a, size, n)
        size += n
    }

    fun append(other: FloatList) = append(other.a, other.size)

    fun dropFirst(n: Int) {
        val k = n.coerceAtMost(size)
        System.arraycopy(a, k, a, 0, size - k)
        size -= k
    }

    fun clear() {
        size = 0
    }

    fun toArray(): FloatArray = a.copyOf(size)

    /** The first [n] samples, which then leave the list. */
    fun takeFirst(n: Int): FloatArray {
        val out = a.copyOf(n)
        dropFirst(n)
        return out
    }
}
