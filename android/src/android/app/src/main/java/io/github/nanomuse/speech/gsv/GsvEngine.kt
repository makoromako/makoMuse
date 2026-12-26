package io.github.nanomuse.speech.gsv

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * makoMuse: one GPT-SoVITS v2ProPlus voice running on ONNX Runtime. The GPT part (encoder,
 * first-stage and step decoders) turns phones into semantic tokens, conditioned on a reference
 * clip's phones and HuBERT features; the SoVITS part turns those tokens into 32 kHz audio in
 * the speaker's voice. Each mood is a reference clip of its own, so it sets the tone. The step loop follows GPT-SoVITS's `infer_panel`: it stops
 * when the model says so, and the stop token is not spoken.
 */
class GsvEngine(private val dir: File, val meta: GsvVoice.Meta, threads: Int) : Closeable {

    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    private val stepOptions = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        // every step has a longer cache, so a memory plan made for one step never fits the next
        setMemoryPatternOptimization(false)
    }
    private val encoder = session("t2s_encoder_fp32.onnx", options)
    private val firstStage = session("t2s_first_stage_decoder_fp32.onnx", options)
    private val stage = session("t2s_stage_decoder_fp32.onnx", stepOptions)
    private val vits = session("vits_fp32.onnx", options)
    private val layers = stage.inputNames.count { it.startsWith("past_k_layer_") }

    // decoders exported before top_k, top_p and temperature were inputs sample with 15, 1 and 1
    private val takesSampling = listOf(firstStage, stage).all { "top_k" in it.inputNames && "temperature" in it.inputNames }
    private val takesTopP = listOf(firstStage, stage).all { "top_p" in it.inputNames }

    /** One mood's reference, as the tensors every sentence in that mood is read with. */
    private inner class Ref(m: GsvVoice.Mood) {
        val refSeq = longTensor(m.refSeq, longArrayOf(1, m.refSeq.size.toLong()))
        val refBert = floatTensor(FloatArray(m.refSeq.size * BERT), longArrayOf(m.refSeq.size.toLong(), BERT.toLong()))
        val ssl: OnnxTensor = OnnxTensor.createTensor(env, floats(File(dir, m.ssl)), m.sslShape)
        val ge: OnnxTensor = OnnxTensor.createTensor(env, floats(File(dir, m.ge)), longArrayOf(1, 1024, 1))
        val geAdvanced: OnnxTensor = OnnxTensor.createTensor(env, floats(File(dir, m.geAdvanced)), longArrayOf(1, 512, 1))
        fun close() = listOf(refSeq, refBert, ssl, ge, geAdvanced).forEach { runCatching { it.close() } }
    }

    private val refs = HashMap<String, Ref>()

    private fun ref(mood: GsvVoice.Mood): Ref = synchronized(refs) { refs.getOrPut(mood.name) { Ref(mood) } }

    /** Reads [mood]'s reference files now rather than at its first sentence. */
    fun prepare(mood: GsvVoice.Mood) {
        ref(mood)
    }

    private fun session(name: String, opts: OrtSession.SessionOptions): OrtSession =
        env.createSession(File(dir, name).absolutePath, opts)

    /**
     * Phone ids of one sentence, read in [mood], to audio samples at
     * [GsvVoice.Meta.sampleRate]; empty when nothing came out.
     */
    fun synthesize(
        phoneIds: LongArray,
        mood: GsvVoice.Mood = meta.mood(null),
        cancelled: () -> Boolean = { false },
        sampling: GsvSampling = GsvSampling.DEFAULT,
    ): FloatArray {
        val n = phoneIds.size.toLong()
        val r = ref(mood)
        longTensor(phoneIds, longArrayOf(1, n)).use { textSeq ->
            val tokens = floatTensor(FloatArray(phoneIds.size * BERT), longArrayOf(n, BERT.toLong())).use { textBert ->
                semanticTokens(r, textSeq, textBert, cancelled, sampling.clamped())
            } ?: return FloatArray(0)
            if (tokens.isEmpty()) return FloatArray(0)
            longTensor(tokens, longArrayOf(1, 1, tokens.size.toLong())).use { semantic ->
                vits.run(mapOf("text_seq" to textSeq, "pred_semantic" to semantic, "ge" to r.ge, "ge_advanced" to r.geAdvanced)).use { out ->
                    val buf = (out.get(0) as OnnxTensor).floatBuffer
                    val audio = FloatArray(buf.remaining()).also { buf.get(it) }
                    var peak = 0f
                    for (s in audio) peak = maxOf(peak, kotlin.math.abs(s))
                    if (peak > 1f) for (i in audio.indices) audio[i] /= peak
                    return audio
                }
            }
        }
    }

    private fun semanticTokens(
        r: Ref,
        textSeq: OnnxTensor,
        textBert: OnnxTensor,
        cancelled: () -> Boolean,
        sampling: GsvSampling,
    ): LongArray? {
        val samplingInputs = HashMap<String, OnnxTensor>()
        if (takesSampling) {
            samplingInputs["top_k"] = longTensor(longArrayOf(sampling.topK.toLong()), longArrayOf())
            samplingInputs["temperature"] = floatTensor(floatArrayOf(sampling.temperature), longArrayOf())
        }
        if (takesTopP) samplingInputs["top_p"] = floatTensor(floatArrayOf(sampling.topP), longArrayOf())
        try {
            return semanticTokens(r, textSeq, textBert, cancelled, samplingInputs)
        } finally {
            samplingInputs.values.forEach { it.close() }
        }
    }

    private fun semanticTokens(
        r: Ref,
        textSeq: OnnxTensor,
        textBert: OnnxTensor,
        cancelled: () -> Boolean,
        samplingInputs: Map<String, OnnxTensor>,
    ): LongArray? {
        encoder.run(
            mapOf("ref_seq" to r.refSeq, "text_seq" to textSeq, "ref_bert" to r.refBert, "text_bert" to textBert, "ssl_content" to r.ssl),
        ).use { enc ->
            val x = enc.get("x").get() as OnnxTensor
            val prompts = enc.get("prompts").get() as OnnxTensor
            val promptLen = prompts.info.getShape()[1].toInt()
            var res = firstStage.run(mapOf("x" to x, "prompts" to prompts) + samplingInputs)
            try {
                var stopped = false
                for (step in 0 until meta.maxSteps) {
                    if (cancelled()) return null
                    val inputs = HashMap<String, OnnxTensor>(2 * layers + 4)
                    inputs.putAll(samplingInputs)
                    inputs["iy"] = res.get("y").get() as OnnxTensor
                    inputs["iy_emb"] = res.get("y_emb").get() as OnnxTensor
                    for (i in 0 until layers) {
                        inputs["past_k_layer_$i"] = res.get("present_k_layer_$i").get() as OnnxTensor
                        inputs["past_v_layer_$i"] = res.get("present_v_layer_$i").get() as OnnxTensor
                    }
                    val next = stage.run(inputs)
                    res.close()
                    res = next
                    if (isTrue(res.get("stop_condition_tensor").get() as OnnxTensor)) {
                        stopped = true
                        break
                    }
                }
                val yBuf = (res.get("y").get() as OnnxTensor).longBuffer
                val y = LongArray(yBuf.remaining()).also { yBuf.get(it) }
                return cleanTokens(y, promptLen, stopped)
            } finally {
                res.close()
            }
        }
    }

    private fun isTrue(t: OnnxTensor): Boolean = when (val v = t.value) {
        is Boolean -> v
        is BooleanArray -> v.firstOrNull() ?: false
        else -> t.byteBuffer.let { it.remaining() > 0 && it.get(0).toInt() != 0 }
    }

    private fun longTensor(values: LongArray, shape: LongArray): OnnxTensor {
        val buf = ByteBuffer.allocateDirect(values.size * 8).order(ByteOrder.nativeOrder()).asLongBuffer()
        buf.put(values).rewind()
        return OnnxTensor.createTensor(env, buf, shape)
    }

    private fun floatTensor(values: FloatArray, shape: LongArray): OnnxTensor {
        val buf = ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buf.put(values).rewind()
        return OnnxTensor.createTensor(env, buf, shape)
    }

    private fun floats(f: File): FloatBuffer {
        val bytes = f.readBytes()
        val le = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val out = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).asFloatBuffer()
        out.put(le).rewind()
        return out
    }

    override fun close() {
        synchronized(refs) {
            refs.values.forEach { it.close() }
            refs.clear()
        }
        listOf(encoder, firstStage, stage, vits).forEach { runCatching { it.close() } }
        runCatching { options.close() }
        runCatching { stepOptions.close() }
    }

    companion object {
        private const val BERT = 1024
        private const val EOS = 1024L

        /**
         * The spoken tokens out of the decoder's whole sequence: drop the reference's tokens
         * in front, the stop token at the end, and anything from an out-of-range token on.
         */
        fun cleanTokens(y: LongArray, promptLen: Int, stopped: Boolean): LongArray {
            var end = y.size
            if (stopped) end--
            if (end <= promptLen) return LongArray(0)
            val gen = y.copyOfRange(promptLen, end)
            val bad = gen.indexOfFirst { it >= EOS || it < 0 }
            return if (bad >= 0) gen.copyOfRange(0, bad) else gen
        }
    }
}
