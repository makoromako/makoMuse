package io.github.nanomuse.speech.gsv

import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream

/**
 * makoMuse: a GPT-SoVITS voice as scripts/gsv/export_voice.py packs it (`<name>.gsv.zip`), and
 * as it sits on the phone once unpacked: `gsv.json`, the four model graphs, their weights
 * turned back from float16 to float32, and the measurements of its reference clips, one per
 * mood (format 2; a format 1 file has a single clip, kept as the mood "default").
 */
object GsvVoice {

    const val META = "gsv.json"
    const val READY = ".ready"
    const val FORMAT = "makomuse-gsv"
    const val FORMAT_VERSION = 2

    /** The mood a voice with a single reference clip has. */
    const val ONLY_MOOD = "default"

    private val ALLOWED = setOf(
        META,
        "t2s_encoder_fp32.onnx", "t2s_first_stage_decoder_fp32.onnx", "t2s_stage_decoder_fp32.onnx", "vits_fp32.onnx",
        "t2s_encoder_fp16.bin", "t2s_shared_fp16.bin", "vits_fp16.bin",
        "ssl_content.f32", "ge.f32", "ge_advanced.f32",
    )
    private val MOOD_FILE = Regex("ref_[a-z]{1,20}_(ssl|ge|geadv)\\.f32")
    private val MOOD_NAME = Regex("[a-z]{1,20}")

    private fun allowed(name: String): Boolean = name in ALLOWED || MOOD_FILE.matches(name)

    /** One reference clip's measurements: what it says (as phone ids) and how it sounds. */
    class Mood(
        val name: String,
        val refText: String,
        val refSeq: LongArray,
        val sslShape: LongArray,
        val ssl: String,
        val ge: String,
        val geAdvanced: String,
    )

    class Meta(
        val name: String,
        val sampleRate: Int,
        val pauseSeconds: Float,
        val maxSteps: Int,
        /** Every mood, in the order the export listed them. */
        val moods: Map<String, Mood>,
        /** The mood used when none is asked for, as the export set it. */
        val defaultMood: String,
        val graphs: List<String>,
        /** float32 file name → (float16 file name in the zip, bytes once float32). */
        val weights: Map<String, Pair<String, Long>>,
        val symbols: List<String>,
    ) {
        val symbolIds: Map<String, Long> by lazy { symbols.withIndex().associate { (i, s) -> s to i.toLong() } }

        /** [name] if the voice has that mood, else [fallback] if it has that, else its default. */
        fun mood(name: String?, fallback: String? = null): Mood =
            name?.let { moods[it] } ?: fallback?.let { moods[it] } ?: moods.getValue(defaultMood)
    }

    fun parse(json: String): Meta {
        val o = JSONObject(json)
        require(o.optString("format") == FORMAT) { "this is not a makoMuse voice file" }
        val version = o.optInt("formatVersion", 0)
        require(version in 1..FORMAT_VERSION) { "this voice file is from a newer makoMuse (format $version); update the app" }
        require(o.optString("modelVersion") == "v2ProPlus") { "only GPT-SoVITS v2ProPlus voices work here" }
        require(o.optString("language", "en") == "en") { "only English voices work here" }
        fun longs(j: JSONObject, key: String): LongArray = j.getJSONArray(key).let { a -> LongArray(a.length()) { a.getLong(it) } }
        fun strings(key: String): List<String> = o.getJSONArray(key).let { a -> (0 until a.length()).map { a.getString(it) } }
        val symbols = strings("symbols")
        // GPT-SoVITS's web app puts a full stop after a clip's words that end without one
        // ("prompt_text += '.'"); exports before makoMuse did the same left it out, so add its
        // sound here
        val stop = symbols.indexOf(".").toLong()
        fun closed(text: String, seq: LongArray): LongArray {
            val last = text.trimEnd().lastOrNull() ?: return seq
            return if (stop < 0 || GsvSentences.isClosedBy(last)) seq else seq + stop
        }
        val moods = LinkedHashMap<String, Mood>()
        val defaultMood: String
        if (version == 1) {
            val words = o.optString("refText")
            moods[ONLY_MOOD] = Mood(ONLY_MOOD, words, closed(words, longs(o, "refSeq")), longs(o, "sslShape"), "ssl_content.f32", "ge.f32", "ge_advanced.f32")
            defaultMood = ONLY_MOOD
        } else {
            val m = o.getJSONObject("moods")
            for (name in m.keys()) {
                require(MOOD_NAME.matches(name)) { "the voice file has a mood with a bad name" }
                val e = m.getJSONObject(name)
                val words = e.optString("refText")
                moods[name] = Mood(name, words, closed(words, longs(e, "refSeq")), longs(e, "sslShape"), e.getString("ssl"), e.getString("ge"), e.getString("geAdvanced"))
            }
            require(moods.isNotEmpty()) { "the voice file has no reference clip" }
            defaultMood = o.optString("defaultMood").takeIf { it in moods } ?: moods.keys.first()
        }
        val w = o.getJSONObject("weights")
        val weights = w.keys().asSequence().associateWith { k ->
            val e = w.getJSONObject(k)
            e.getString("fp16") to e.getLong("bytes")
        }
        val meta = Meta(
            name = o.optString("name", "Voice"),
            sampleRate = o.optInt("sampleRate", 32000),
            pauseSeconds = o.optDouble("pauseSeconds", 0.3).toFloat(),
            maxSteps = o.optInt("maxSteps", 500).coerceIn(50, 1500),
            moods = moods,
            defaultMood = defaultMood,
            graphs = strings("graphs"),
            weights = weights,
            symbols = symbols,
        )
        val moodFiles = meta.moods.values.flatMap { listOf(it.ssl, it.ge, it.geAdvanced) }
        require(meta.graphs.all { it in ALLOWED } && meta.weights.values.all { it.first in ALLOWED } && moodFiles.all { allowed(it) }) {
            "the voice file lists files it should not"
        }
        require(meta.moods.values.all { it.refSeq.isNotEmpty() && it.sslShape.size == 3 } && meta.symbols.size > 100) { "the voice file is incomplete" }
        return meta
    }

    /** Cheap check for lists and pickers: the folder holds an unpacked, checked voice. */
    fun isVoice(dir: File): Boolean = File(dir, META).isFile && File(dir, READY).isFile

    fun meta(dir: File): Meta = parse(File(dir, META).readText())

    /**
     * Unpacks a voice zip from [input] into [dir] (made empty first) and checks it. Weights are
     * written as float32 while reading. [progress] gets the bytes read so far. Answers the
     * voice's metadata. Blocking.
     */
    fun unpack(input: InputStream, dir: File, progress: (Long) -> Unit = {}): Meta {
        dir.deleteRecursively()
        dir.mkdirs()
        var read = 0L
        val counting = object : InputStream() {
            override fun read(): Int = input.read().also { if (it >= 0) read++ }
            override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also { if (it > 0) read += it }
        }
        ZipInputStream(counting.buffered(256 * 1024)).use { zip ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (entry.isDirectory || '/' in name || '\\' in name || !allowed(name)) continue
                if (name.endsWith("_fp16.bin")) {
                    val out = File(dir, name.replace("_fp16.bin", "_fp32.bin"))
                    BufferedOutputStream(FileOutputStream(out), 1 shl 20).use { halfToFloat(zip, it, buf) { progress(read) } }
                } else {
                    File(dir, name).outputStream().use { out ->
                        while (true) {
                            val n = zip.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            progress(read)
                        }
                    }
                }
            }
        }
        val metaFile = File(dir, META)
        require(metaFile.isFile) { "this zip is not a makoMuse voice file (no $META in it)" }
        val meta = parse(metaFile.readText())
        for (g in meta.graphs) require(File(dir, g).isFile) { "the voice file is missing $g" }
        for ((full, info) in meta.weights) {
            val f = File(dir, full)
            require(f.isFile && f.length() == info.second) { "the voice file's ${info.first} is damaged or cut short" }
        }
        for (mood in meta.moods.values) {
            val sslBytes = mood.sslShape.fold(4L) { acc, d -> acc * d }
            require(File(dir, mood.ssl).length() == sslBytes) { "the voice file's ${mood.name} reference is damaged" }
            require(File(dir, mood.ge).length() == 1024L * 4 && File(dir, mood.geAdvanced).length() == 512L * 4) {
                "the voice file's ${mood.name} speaker measurements are damaged"
            }
        }
        File(dir, READY).writeText("1")
        return meta
    }

    private val HALF = IntArray(65536) { halfBitsToFloatBits(it) }

    /** IEEE 754 binary16 bits to binary32 bits, exactly. */
    fun halfBitsToFloatBits(h: Int): Int {
        val sign = (h and 0x8000) shl 16
        val exp = (h ushr 10) and 0x1f
        var mant = h and 0x3ff
        return when (exp) {
            0 -> {
                if (mant == 0) {
                    sign
                } else {
                    var e = 127 - 15 + 1
                    while (mant and 0x400 == 0) {
                        mant = mant shl 1
                        e--
                    }
                    sign or (e shl 23) or ((mant and 0x3ff) shl 13)
                }
            }
            31 -> sign or 0x7f800000 or (mant shl 13)
            else -> sign or ((exp + 112) shl 23) or (mant shl 13)
        }
    }

    /** Copies little-endian float16 values from [input] to [out] as little-endian float32. */
    fun halfToFloat(input: InputStream, out: OutputStream, buf: ByteArray = ByteArray(256 * 1024), tick: () -> Unit = {}) {
        val outBuf = ByteArray(buf.size * 2 + 4)
        var carry = -1
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            var i = 0
            var o = 0
            if (carry >= 0 && n > 0) {
                o = put(outBuf, o, HALF[(carry or ((buf[0].toInt() and 0xff) shl 8))])
                carry = -1
                i = 1
            }
            while (i + 1 < n) {
                o = put(outBuf, o, HALF[(buf[i].toInt() and 0xff) or ((buf[i + 1].toInt() and 0xff) shl 8)])
                i += 2
            }
            if (i < n) carry = buf[i].toInt() and 0xff
            out.write(outBuf, 0, o)
            tick()
        }
        require(carry < 0) { "a float16 weight file has an odd length" }
    }

    private fun put(b: ByteArray, at: Int, bits: Int): Int {
        b[at] = bits.toByte()
        b[at + 1] = (bits ushr 8).toByte()
        b[at + 2] = (bits ushr 16).toByte()
        b[at + 3] = (bits ushr 24).toByte()
        return at + 4
    }
}
