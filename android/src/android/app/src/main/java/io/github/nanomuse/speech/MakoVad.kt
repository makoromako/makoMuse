package io.github.nanomuse.speech

import android.content.Context
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/**
 * makoMuse: the voice panel's voice activity detector, on sherpa-onnx's ONNX Runtime and the
 * Silero v5 model, in place of the RealTimeCutVAD library (which brought its own ONNX Runtime
 * and WebRTC audio processing, about 35 MB). Same surface as that library's `VADWrapper`, so
 * [com.openminis.app.speech.VoiceActivityDetector] only changes its imports: audio at the
 * capture rate goes in, [Callback.onVoiceStart] fires when a take starts and
 * [Callback.onVoiceEnd] hands over the take as a 16 kHz 16-bit mono WAV.
 *
 * The library also ran WebRTC noise suppression and gain control; the detector applies its own
 * gain control before audio reaches this class, and the speech models cope without the rest.
 */
class MakoVad(context: Context) {

    enum class SileroModelVersion { V4, V5 }

    enum class SampleRate(val hz: Int) { SAMPLERATE_8(8_000), SAMPLERATE_16(16_000), SAMPLERATE_24(24_000), SAMPLERATE_48(48_000) }

    interface Callback {
        fun onVoiceStart()
        fun onVoiceEnd(wavData: ByteArray?)
        fun onVoiceDidContinue(pcmFloatData: ByteArray?)
    }

    private var vad: Vad?
    private var callback: Callback? = null
    private val cut = MakoCutVad()
    private var decimator = MakoDecimator(48_000)
    private val pending = FloatList()
    private val input = FloatArray(CONTEXT + FRAME)

    init {
        val app = context.applicationContext
        // a missing model must fail here, as an exception, before native code sees it
        app.assets.open(MODEL_ASSET).close()
        vad = Vad(
            assetManager = app.assets,
            config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(model = MODEL_ASSET, windowSize = FRAME),
                sampleRate = RATE,
                numThreads = 1,
            ),
        )
    }

    /** The model is always Silero v5; the version only picks the library's default thresholds. */
    fun setVADModel(version: SileroModelVersion) {
        setVADThreshold(0.7f, 0.7f, if (version == SileroModelVersion.V4) 0.8f else 0.5f, 0.95f, 10, 57)
    }

    fun setVADSampleRate(rate: SampleRate) {
        decimator = MakoDecimator(rate.hz, RATE)
        pending.clear()
    }

    fun setVADThreshold(
        vadStartProb: Float,
        vadEndProb: Float,
        startTrueRatio: Float,
        endFalseRatio: Float,
        startFrameCount: Int,
        endFrameCount: Int,
    ) {
        cut.startProbability = vadStartProb
        cut.endProbability = vadEndProb
        cut.startTrueRatio = startTrueRatio
        cut.endFalseRatio = endFalseRatio
        cut.startFrames = startFrameCount
        cut.endFrames = endFrameCount
    }

    fun setVADCallback(callback: Callback?) {
        this.callback = callback
    }

    /** Audio at the capture rate, floats in [-1, 1]. Callbacks fire from inside this call. */
    fun processAudio(audio: FloatArray) {
        val model = vad ?: return
        pending.append(decimator.process(audio))
        while (pending.size >= FRAME) {
            val frame = pending.takeFirst(FRAME)
            // Silero v5 reads each frame after the last 64 samples of the one before
            System.arraycopy(input, FRAME, input, 0, CONTEXT)
            System.arraycopy(frame, 0, input, CONTEXT, FRAME)
            val probability = model.compute(input)
            when (val event = cut.feed(probability, frame)) {
                MakoCutVad.Event.Start -> callback?.onVoiceStart()
                is MakoCutVad.Event.End -> {
                    model.reset()
                    input.fill(0f)
                    callback?.onVoiceEnd(MakoLocalModels.wav16(event.samples, RATE))
                }
                null -> Unit
            }
            if (vad == null) return
        }
    }

    /**
     * Hands over the take in progress as [Callback.onVoiceEnd], as if it had ended in silence:
     * the detector calls this when the person taps stop while still speaking.
     */
    fun flush() {
        val take = cut.flush() ?: return
        vad?.reset()
        input.fill(0f)
        callback?.onVoiceEnd(MakoLocalModels.wav16(take, RATE))
    }

    fun release() {
        vad?.release()
        vad = null
        pending.clear()
        cut.reset()
    }

    companion object {
        /** Fetched, checksum pinned, by scripts/android/fetch-sherpa.sh. */
        const val MODEL_ASSET = "mako/silero_vad_v5.onnx"
        private const val RATE = 16_000
        private const val FRAME = 512
        private const val CONTEXT = 64
    }
}
