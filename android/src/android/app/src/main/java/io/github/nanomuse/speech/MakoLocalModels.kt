package io.github.nanomuse.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * makoMuse: the speech models that run on the phone through sherpa-onnx, and the pure helpers
 * around them (picks, archive paths, audio). Kept free of Android so it is unit tested.
 *
 * Each model is one archive from sherpa-onnx's GitHub releases, pinned by size and SHA-256 and
 * unpacked into the app's own files. A pick is a built-in voice id
 * (`__builtin_system_speech__/mako-local-<key>`), so the provider repository treats it as the
 * phone's own engine and it travels with the model layout like the other built-in picks.
 */
object MakoLocalModels {

    enum class Kind { ASR, TTS }

    data class Model(
        val key: String,
        val kind: Kind,
        val url: String,
        val sha256: String,
        val archiveBytes: Long,
        /** The folder the archive unpacks into. */
        val dir: String,
        /** Files that must be there for the model to load. */
        val files: List<String>,
    )

    private const val RELEASES = "https://github.com/k2-fsa/sherpa-onnx/releases/download"

    /** Moonshine v2 Tiny, English, 8-bit (MIT). */
    val MOONSHINE = Model(
        key = "moonshine-tiny-en",
        kind = Kind.ASR,
        url = "$RELEASES/asr-models/sherpa-onnx-moonshine-tiny-en-quantized-2026-02-27.tar.bz2",
        sha256 = "9ec31b342d8fa3240c3b81b8f82e1cf7e3ac467c93ca5a999b741d5887164f8d",
        archiveBytes = 29_858_559L,
        dir = "sherpa-onnx-moonshine-tiny-en-quantized-2026-02-27",
        files = listOf("encoder_model.ort", "decoder_model_merged.ort", "tokens.txt"),
    )

    /** Kyutai Pocket TTS, English, int8 (weights CC-BY-4.0); copies the voice of a sample. */
    val POCKET = Model(
        key = "pocket-tts",
        kind = Kind.TTS,
        url = "$RELEASES/tts-models/sherpa-onnx-pocket-tts-int8-2026-01-26.tar.bz2",
        sha256 = "f4da7c7bd465f7b91e89191487fe90504396a51d6f0bcf94d0787633e2657293",
        archiveBytes = 98_337_865L,
        dir = "sherpa-onnx-pocket-tts-int8-2026-01-26",
        files = listOf(
            "lm_flow.int8.onnx", "lm_main.int8.onnx", "encoder.onnx", "decoder.int8.onnx",
            "text_conditioner.onnx", "vocab.json", "token_scores.json",
        ),
    )

    val ALL = listOf(MOONSHINE, POCKET)

    /** Same prefix as SystemVoiceIds.BUILTIN_PROVIDER_ID (a test holds them together). */
    const val BUILTIN = "__builtin_system_speech__"
    const val PICK_PREFIX = "$BUILTIN/mako-local-"

    fun pickId(m: Model): String = PICK_PREFIX + m.key

    /** The model a voice pick names, or null when the pick is something else. */
    fun modelOfPick(id: String?): Model? = ALL.firstOrNull { id != null && pickId(it) == id }

    /** The voices that come in the Pocket archive: key and file. */
    val POCKET_VOICES = listOf(
        "bria" to "test_wavs/bria.wav",
        "loona" to "test_wavs/loona.wav",
        "hibiki" to "test_wavs/sample_fr_hibiki_crepes.wav",
    )
    const val DEFAULT_VOICE = "bria"

    /** The name a sample recorded on Settings → Models is kept under. */
    const val MY_VOICE = "my-voice"

    /**
     * The stored name for a voice called [name]: lower case, spaces as `-`, only letters, digits,
     * `-` and `_`, at most 32 characters, and not one of the bundled voices. Null when nothing
     * usable is left or it would replace a bundled voice.
     */
    fun voiceKey(name: String): String? {
        val key = name.trim().lowercase().replace(Regex("\\s+"), "-").filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            .trim('-', '_').take(32)
        if (key.isEmpty() || POCKET_VOICES.any { it.first == key }) return null
        return key
    }

    /** A voice name as shown: "my-voice" → "My voice". */
    fun voiceTitle(key: String): String = key.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }

    /** The longest sample kept for copying a voice, in seconds. */
    const val SAMPLE_MAX_SECONDS = 20

    /**
     * A tar entry's path made safe to unpack under a folder: relative, forward slashes, no `..`
     * and no empty or `.` parts. Null when it would leave the folder or names nothing.
     */
    fun safeEntry(name: String): String? {
        val parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        if (name.startsWith("/")) return null
        return parts.joinToString("/")
    }

    /**
     * Where to cut [samples] so no piece is longer than [maxSec]: each cut falls on the quietest
     * [frameSec] frame between [minSec] and [maxSec] after the previous one, so words are rarely
     * split. Answers the cut positions (sample indexes), empty when it fits in one piece.
     */
    fun splitPoints(
        samples: FloatArray,
        sampleRate: Int,
        minSec: Float = 18f,
        maxSec: Float = 28f,
        frameSec: Float = 0.1f,
    ): List<Int> {
        val max = (maxSec * sampleRate).toInt()
        val min = (minSec * sampleRate).toInt()
        val frame = (frameSec * sampleRate).toInt().coerceAtLeast(1)
        val cuts = ArrayList<Int>()
        var start = 0
        while (samples.size - start > max) {
            var best = start + max
            var bestEnergy = Double.MAX_VALUE
            var at = start + min
            while (at + frame <= start + max) {
                var e = 0.0
                for (i in at until at + frame) e += abs(samples[i]).toDouble()
                if (e < bestEnergy) {
                    bestEnergy = e
                    best = at + frame / 2
                }
                at += frame
            }
            cuts += best
            start = best
        }
        return cuts
    }

    /** Pieces of [samples] cut at [splitPoints]. */
    fun pieces(samples: FloatArray, sampleRate: Int): List<FloatArray> {
        val cuts = splitPoints(samples, sampleRate)
        if (cuts.isEmpty()) return listOf(samples)
        val out = ArrayList<FloatArray>()
        var from = 0
        for (c in cuts + samples.size) {
            out += samples.copyOfRange(from, c)
            from = c
        }
        return out
    }

    /** Float samples in [-1, 1] as a 16-bit mono WAV. */
    fun wav16(samples: FloatArray, sampleRate: Int): ByteArray {
        val data = samples.size * 2
        val buf = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + data)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
        buf.putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2).putShort(2).putShort(16)
        buf.put("data".toByteArray(Charsets.US_ASCII)).putInt(data)
        for (s in samples) buf.putShort((s.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
        return buf.array()
    }

    /**
     * A 16-bit PCM WAV (any channel count) as mono floats and its sample rate; null when it is
     * not one. Reads the chunks, so headers longer than 44 bytes are fine.
     */
    fun pcm16Of(wav: ByteArray): Pair<FloatArray, Int>? {
        if (wav.size < 12) return null
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        if (String(wav, 0, 4, Charsets.US_ASCII) != "RIFF" || String(wav, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        var pos = 12
        var channels = 0
        var rate = 0
        var bits = 0
        var format = 0
        while (pos + 8 <= wav.size) {
            val id = String(wav, pos, 4, Charsets.US_ASCII)
            val size = b.getInt(pos + 4)
            val body = pos + 8
            if (size < 0) return null
            when (id) {
                "fmt " -> {
                    if (body + 16 > wav.size) return null
                    format = b.getShort(body).toInt()
                    channels = b.getShort(body + 2).toInt()
                    rate = b.getInt(body + 4)
                    bits = b.getShort(body + 14).toInt()
                }
                "data" -> {
                    if (format != 1 || bits != 16 || channels < 1 || rate <= 0) return null
                    val end = minOf(wav.size, body + size)
                    val frames = (end - body) / (2 * channels)
                    val out = FloatArray(frames)
                    for (f in 0 until frames) {
                        var sum = 0f
                        for (c in 0 until channels) sum += b.getShort(body + (f * channels + c) * 2) / 32768f
                        out[f] = sum / channels
                    }
                    return out to rate
                }
            }
            pos = body + size + (size and 1)
        }
        return null
    }
}
