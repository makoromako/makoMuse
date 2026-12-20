package io.github.nanomuse.speech

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.Normalizer

/**
 * makoMuse: Piper voices, the pure part (unit tested).
 *
 * A Piper voice is the `.onnx` and `.onnx.json` that Piper's training writes. sherpa-onnx runs it
 * once two things are added: a `tokens.txt` made from the config's phoneme map ([tokensTxt]),
 * and metadata in the model saying it is a Piper voice ([metadataBytes], appended to the model
 * as protobuf without reading the rest of it). Text becomes Piper's phonemes the way Piper does
 * it: eSpeak NG ([MakoEspeak]) clause by clause, then [codepoints].
 */
object MakoPiper {

    /** What the app needs from a voice's `.onnx.json`. */
    data class Config(
        val sampleRate: Int,
        val espeakVoice: String,
        val language: String,
        val speakers: Int,
        /** Each phoneme and its id (the first, where the config lists several). */
        val phonemeIds: Map<String, Int>,
        val dataset: String?,
        val lengthScale: Float,
        val noiseScale: Float,
        val noiseW: Float,
    )

    /** One clause from eSpeak NG: its IPA, the punctuation that ended it, and whether a sentence ended. */
    data class Clause(val phonemes: String, val terminator: String, val endOfSentence: Boolean)

    /** Reads a voice's `.onnx.json`; throws [IllegalArgumentException] saying what is wrong with it. */
    fun parseConfig(json: String): Config {
        val o = try {
            JSONObject(json)
        } catch (e: Exception) {
            throw IllegalArgumentException("the .onnx.json file is not JSON")
        }
        val type = o.optString("phoneme_type", "espeak").ifBlank { "espeak" }
        require(type == "espeak") { "this voice reads \"$type\" phonemes; only eSpeak voices work here" }
        val map = o.optJSONObject("phoneme_id_map") ?: throw IllegalArgumentException("the .onnx.json file has no phoneme_id_map")
        val ids = LinkedHashMap<String, Int>()
        for (k in map.keys()) {
            val arr = map.optJSONArray(k) ?: continue
            if (arr.length() > 0 && !k.contains('\n')) ids[k] = arr.optInt(0)
        }
        require(ids.isNotEmpty()) { "the .onnx.json file's phoneme_id_map is empty" }
        val rate = o.optJSONObject("audio")?.optInt("sample_rate", 0) ?: 0
        require(rate in 8_000..48_000) { "the .onnx.json file has no audio sample_rate" }
        val voice = o.optJSONObject("espeak")?.optString("voice", "")?.trim().orEmpty().ifBlank { "en-us" }
        val language = o.optJSONObject("language")?.let { l ->
            l.optString("name_english", "").ifBlank { l.optString("code", "") }
        }.orEmpty().ifBlank { voice }
        val inference = o.optJSONObject("inference")
        return Config(
            sampleRate = rate,
            espeakVoice = voice,
            language = language,
            speakers = o.optInt("num_speakers", 1).coerceAtLeast(1),
            phonemeIds = ids,
            dataset = o.optString("dataset", "").ifBlank { null },
            lengthScale = inference?.optDouble("length_scale", 1.0)?.toFloat() ?: 1f,
            noiseScale = inference?.optDouble("noise_scale", 0.667)?.toFloat() ?: 0.667f,
            noiseW = inference?.optDouble("noise_w", 0.8)?.toFloat() ?: 0.8f,
        )
    }

    /** sherpa-onnx's `tokens.txt` for [c]: one "phoneme id" per line. */
    fun tokensTxt(c: Config): String = buildString {
        for ((phoneme, id) in c.phonemeIds) append(phoneme).append(' ').append(id).append('\n')
    }

    /** The metadata sherpa-onnx looks for in a Piper model. */
    fun metadataFor(c: Config): Map<String, String> = linkedMapOf(
        "model_type" to "vits",
        "comment" to "piper",
        "language" to c.language,
        "voice" to c.espeakVoice,
        "has_espeak" to "1",
        "n_speakers" to c.speakers.toString(),
        "sample_rate" to c.sampleRate.toString(),
    )

    /**
     * [meta] as ONNX `metadata_props` entries (ModelProto field 14). Protobuf merges fields that
     * come later in a message, so these bytes appended to a model file add the entries.
     */
    fun metadataBytes(meta: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((k, v) in meta) {
            val entry = ByteArrayOutputStream()
            field(entry, 1, k.toByteArray(Charsets.UTF_8))
            field(entry, 2, v.toByteArray(Charsets.UTF_8))
            field(out, 14, entry.toByteArray())
        }
        return out.toByteArray()
    }

    private fun field(out: ByteArrayOutputStream, number: Int, bytes: ByteArray) {
        varint(out, (number shl 3) or 2)
        varint(out, bytes.size)
        out.write(bytes)
    }

    private fun varint(out: ByteArrayOutputStream, value: Int) {
        var v = value
        while (v and 0x7F.inv() != 0) {
            out.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
        out.write(v)
    }

    /** Whether the end of a model file ([tail]) already carries sherpa-onnx's Piper metadata. */
    fun hasMetadata(tail: ByteArray): Boolean {
        val key = byteArrayOf(0x0A, 10) + "model_type".toByteArray(Charsets.US_ASCII)
        outer@ for (i in 0..tail.size - key.size) {
            for (j in key.indices) if (tail[i + j] != key[j]) continue@outer
            return true
        }
        return false
    }

    /** The clauses in what the JNI side answers (fields split by U+001F, clauses ended by U+001E). */
    fun parseClauses(raw: String): List<Clause> =
        raw.split('\u001E').filter { it.isNotEmpty() }.mapNotNull { c ->
            val p = c.split('\u001F')
            if (p.size < 3) null else Clause(p[0], p[1], p[2] == "1")
        }

    private val LANGUAGE_SWITCH = Regex("\\([^)]+\\)")

    /**
     * Piper's phonemes for [clauses], one array of code points per sentence, as Piper's own
     * phonemizer makes them: eSpeak's language-switch marks dropped, each clause's punctuation
     * kept, a space after a clause that does not end a sentence, then split into code points
     * after NFD (so an accent is a phoneme of its own). Code points the voice has no id for are
     * left out, as Piper leaves them out; [known] null keeps everything.
     */
    fun codepoints(clauses: List<Clause>, known: Set<Int>? = null): Array<IntArray> {
        val sentences = ArrayList<IntArray>()
        val current = StringBuilder()
        fun flush() {
            val cps = current.toString().codePoints().filter { known == null || it in known }.toArray()
            if (cps.any { !Character.isWhitespace(it) }) sentences += cps
            current.setLength(0)
        }
        for (c in clauses) {
            var p = LANGUAGE_SWITCH.replace(c.phonemes, "") + c.terminator
            if (!c.endOfSentence) p += " "
            current.append(Normalizer.normalize(p, Normalizer.Form.NFD))
            if (c.endOfSentence) flush()
        }
        flush()
        return sentences.toTypedArray()
    }

    /** The code points [c] has ids for (phonemes that are one code point). */
    fun knownCodepoints(c: Config): Set<Int> =
        c.phonemeIds.keys.filter { it.codePointCount(0, it.length) == 1 }.map { it.codePointAt(0) }.toSet()

    // ── picks ────────────────────────────────────────────────────────────────────────────

    /** A Piper voice picked for text to speech: `__builtin_system_speech__/mako-local-piper/<key>`. */
    const val PICK_PREFIX = MakoLocalModels.PICK_PREFIX + "piper/"

    fun pickId(key: String): String = PICK_PREFIX + key

    /** The voice a pick names, or null when the pick is something else. */
    fun keyOfPick(id: String?): String? =
        id?.takeIf { it.startsWith(PICK_PREFIX) }?.removePrefix(PICK_PREFIX)?.takeIf { MakoLocalModels.voiceKey(it) == it }

    /** A name to suggest for a voice from its file name: "en_US-johnny-medium.onnx" → "Johnny". */
    fun suggestedName(fileName: String, c: Config?): String {
        val base = fileName.substringAfterLast('/').removeSuffix(".json").removeSuffix(".onnx")
        val parts = base.split('-', '_', ' ').filter { it.isNotBlank() }
        val qualities = setOf("x_low", "low", "medium", "high", "x", "xlow")
        val words = parts.filterIndexed { i, w ->
            w.lowercase() !in qualities && !(i <= 1 && w.length == 2 && w.all { it.isLetter() })
        }
        val name = (words.ifEmpty { listOfNotNull(c?.dataset) }).joinToString(" ")
        return name.replaceFirstChar { it.uppercase() }.ifBlank { "Voice" }
    }
}
