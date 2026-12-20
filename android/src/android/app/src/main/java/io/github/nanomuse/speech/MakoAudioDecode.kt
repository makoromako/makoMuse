package io.github.nanomuse.speech

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

/**
 * makoMuse: an audio file (mp3, m4a, ogg, wav, …) decoded to mono float samples with the
 * phone's own decoders: a Pocket TTS voice sample, or audio for Moonshine. Reads at most
 * [maxSeconds]; with a [targetRate] below the file's, samples are averaged down to it on the
 * way, so a long file does not sit in memory at 48 kHz.
 */
object MakoAudioDecode {

    fun decode(
        context: Context,
        uri: Uri,
        maxSeconds: Int = MakoLocalModels.SAMPLE_MAX_SECONDS,
        targetRate: Int? = null,
    ): Pair<FloatArray, Int>? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false
            val codec = MediaCodec.createDecoderByType(mime)
            val down = Downsampler(targetRate)
            down.setRate(rate)
            val out = Floats(down.outRate * minOf(maxSeconds, 60)) // grows as needed
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var limit = down.outRate * maxSeconds
                while (!outputDone && out.size < limit) {
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val buf = codec.getInputBuffer(i)!!
                            val n = extractor.readSampleData(buf, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = codec.outputFormat
                            rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                            down.setRate(rate)
                            limit = down.outRate * maxSeconds
                        }
                        o >= 0 -> {
                            val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            val ch = channels.coerceAtLeast(1)
                            if (floatPcm) {
                                val fb = buf.asFloatBuffer()
                                while (fb.remaining() >= ch) {
                                    var s = 0f
                                    repeat(ch) { s += fb.get() }
                                    down.push(s / ch, out)
                                }
                            } else {
                                val sb = buf.asShortBuffer()
                                while (sb.remaining() >= ch) {
                                    var s = 0f
                                    repeat(ch) { s += sb.get() / 32768f }
                                    down.push(s / ch, out)
                                }
                            }
                            codec.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
            if (out.isEmpty()) return null
            return out.take(down.outRate * maxSeconds) to down.outRate
        } catch (_: Exception) {
            return null
        } finally {
            extractor.release()
        }
    }

    /** Averages samples down to [target] Hz (a box filter: cheap, and enough against aliasing for speech). */
    private class Downsampler(private val target: Int?) {
        private var step = 1.0
        private var acc = 0.0
        private var sum = 0f
        private var count = 0
        var outRate = 0
            private set

        fun setRate(rate: Int) {
            outRate = if (target != null && target < rate) target else rate
            step = outRate.toDouble() / rate
            acc = 0.0
            sum = 0f
            count = 0
        }

        fun push(v: Float, out: Floats) {
            if (step >= 1.0) {
                out += v
                return
            }
            sum += v
            count++
            acc += step
            if (acc >= 1.0) {
                out += sum / count
                sum = 0f
                count = 0
                acc -= 1.0
            }
        }
    }

    /** A growing float array, so samples are not boxed one by one. */
    private class Floats(initial: Int) {
        private var a = FloatArray(initial.coerceAtLeast(4096))
        var size = 0
            private set

        operator fun plusAssign(v: Float) {
            if (size == a.size) a = a.copyOf(a.size * 2)
            a[size++] = v
        }

        fun isEmpty() = size == 0
        fun take(n: Int): FloatArray = a.copyOf(minOf(size, n))
    }
}
