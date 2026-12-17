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
 * phone's own decoders, for a Pocket TTS voice sample. Reads at most [maxSeconds].
 */
object MakoAudioDecode {

    fun decode(context: Context, uri: Uri, maxSeconds: Int = MakoLocalModels.SAMPLE_MAX_SECONDS): Pair<FloatArray, Int>? {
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
            val out = Floats(rate * maxSeconds)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var limit = rate * maxSeconds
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
                            limit = rate * maxSeconds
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
                                    out += s / ch
                                }
                            } else {
                                val sb = buf.asShortBuffer()
                                while (sb.remaining() >= ch) {
                                    var s = 0f
                                    repeat(ch) { s += sb.get() / 32768f }
                                    out += s / ch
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
            return out.take(rate * maxSeconds) to rate
        } catch (_: Exception) {
            return null
        } finally {
            extractor.release()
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
