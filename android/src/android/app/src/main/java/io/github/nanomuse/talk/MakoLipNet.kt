package io.github.nanomuse.talk

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer
import kotlin.math.abs

/**
 * makoMuse: VASDK's lip sync net (Apache-2.0, `assets/makomuse/lipsync`): speech in, the weights
 * of 15 mouth shapes every 20 ms out. 306 KB, runs far faster than speech on one thread, knows
 * sounds and not letters. It stays loaded once used.
 */
object MakoLipNet {
    private const val ASSET = "makomuse/lipsync/lipsync_net.onnx"

    /** Below this (-60 dBFS) it is quiet. */
    private const val QUIET = 0.001f

    private class Net(val session: OrtSession, val context: Int, val step: Int, val ahead: Int)

    private var net: Net? = null

    @Synchronized
    private fun net(context: Context): Net = net ?: run {
        val bytes = context.applicationContext.assets.open(ASSET).use { it.readBytes() }
        val session = OrtSession.SessionOptions().use { o ->
            o.setIntraOpNumThreads(1)
            o.setInterOpNumThreads(1)
            OrtEnvironment.getEnvironment().createSession(bytes, o)
        }
        val meta = session.metadata.customMetadata
        fun number(key: String) = meta[key]?.toIntOrNull()?.takeIf { it > 0 } ?: error("the lip sync net has no $key")
        val step = number("step_samples")
        check(step == MakoLipTrack.STEP) { "the lip sync net steps by $step samples" }
        Net(session, number("context_samples"), step, number("look_ahead_ms") * MakoLipTrack.RATE / 1000)
            .also { net = it }
    }

    /** Loads the net, so the first sentence does not wait for it. Blocking. */
    fun warm(context: Context) {
        net(context)
    }

    /** The weights for [audio] (16 kHz mono), [MakoLipTrack.SHAPES] for each 20 ms. Blocking. */
    fun weights(context: Context, audio: FloatArray): FloatArray {
        if (audio.isEmpty()) return FloatArray(0)
        val n = net(context)
        val frames = (audio.size + n.step - 1) / n.step
        // Each shape looks at the audio before it and a little after: silence stands in at both ends.
        val lead = n.context - n.step - n.ahead
        val heard = FloatArray(n.context + (frames - 1) * n.step)
        audio.copyInto(heard, lead, 0, minOf(audio.size, heard.size - lead))
        val out = OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), FloatBuffer.wrap(heard), longArrayOf(1, heard.size.toLong())).use { input ->
            n.session.run(mapOf("audio" to input)).use { r ->
                val buf = (r.get(0) as OnnxTensor).floatBuffer
                FloatArray(buf.remaining()).also { buf.get(it) }
            }
        }
        check(out.size == frames * MakoLipTrack.SHAPES) { "the lip sync net gave ${out.size} numbers for $frames frames" }
        // After a voice that stops dead the net goes on with its last sound: where it is quiet
        // before and after a shape, the mouth is at rest.
        val around = 2 * n.ahead + n.step
        for (i in 0 until frames) {
            val end = n.context + i * n.step
            if ((end - around until end).any { abs(heard[it]) > QUIET }) continue
            out.fill(0f, i * MakoLipTrack.SHAPES, (i + 1) * MakoLipTrack.SHAPES)
            out[i * MakoLipTrack.SHAPES] = 1f
        }
        return out
    }
}
