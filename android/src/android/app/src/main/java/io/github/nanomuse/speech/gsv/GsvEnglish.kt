package io.github.nanomuse.speech.gsv

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.tanh

/**
 * makoMuse: English text to GPT-SoVITS phones, the way GPT-SoVITS does it in training
 * (GPT_SoVITS/text/english.py and cleaner.py, MIT; g2p_en, Apache-2.0): normalize, tokenize,
 * tag, then for each word GPT-SoVITS's CMU dictionary, its name dictionary, letters for short
 * unknown words, the possessive rule, wordsegment, and g2p_en's network as the last guess.
 *
 * [open] reads one of the data files written by scripts/gsv/make_en_assets.py (in the app,
 * from `assets/makomuse/gsv_en`). Tables load on first use; the segmenter's only when a word
 * needs it. Thread-safe once built: every method only reads.
 */
class GsvEnglish(private val open: (String) -> InputStream) {

    private val cmu by lazy { GsvTable.read(open("cmudict.tsv")) }
    private val names by lazy { GsvTable.read(open("names.tsv")) }
    private val homographs: Map<String, Triple<List<String>, List<String>, String>> by lazy {
        GsvTable.read(open("homographs.tsv")).entries().associate { (word, v) ->
            val (a, b, pos) = v.split('\t')
            word to Triple(a.split(' '), b.split(' '), pos)
        }
    }
    private val tagger by lazy {
        GsvTagger(
            GsvTable.read(open("tagger.tsv")),
            GsvTable.read(open("tagdict.tsv")),
            open("classes.txt").use { it.readBytes().toString(Charsets.UTF_8) }.lines(),
        )
    }
    private val segmenter by lazy { GsvSegmenter(GsvTable.read(open("unigrams.tsv")), GsvTable.read(open("bigrams.tsv"))) }
    private val net by lazy { GsvG2pNet(open("g2p_en.bin").use { it.readBytes() }) }

    /** Loads everything but the segmenter, so the first sentence does not wait for it. */
    fun warmUp() {
        cmu.size; names.size; homographs.size; tagger; net
    }

    /** g2p_en's network on its own, for one lower-case word. */
    fun predict(word: String): List<String> = net.predict(word)

    fun segment(word: String): List<String> = segmenter.segment(word)

    fun tokens(normalized: String): List<String> = GsvTokens.tokenize(normalized)

    fun tags(tokens: List<String>): List<String> = tagger.tag(tokens)

    /** english.py `en_G2p.__call__`: the phones of normalized text, a " " between words. */
    fun wordPhones(normalized: String): List<String> {
        val words = GsvTokens.tokenize(normalized)
        val tags = tagger.tag(words)
        val prons = ArrayList<String>()
        for ((i, oWord) in words.withIndex()) {
            val pos = tags[i]
            val word = oWord.lowercase()
            val pron: List<String> = when {
                word.none { it in 'a'..'z' } -> listOf(word)
                word.length == 1 -> if (oWord == "A") listOf("EY1") else dict(word) ?: net.predict(word)
                word in homographs -> {
                    val (p1, p2, pos1) = homographs.getValue(word)
                    when {
                        pos.startsWith(pos1) -> p1
                        pos.length < pos1.length && pos == pos1.substring(0, pos.length) -> p1
                        else -> p2
                    }
                }
                else -> qryword(oWord)
            }
            prons += pron
            prons += " "
        }
        if (prons.isNotEmpty()) prons.removeAt(prons.size - 1)
        return prons
    }

    private fun dict(word: String): List<String>? = cmu[word]?.split(' ')

    private fun qryword(oWord: String, depth: Int = 0): List<String> {
        val word = oWord.lowercase()
        if (word.length > 1) dict(word)?.let { return it }
        if (isTitle(oWord)) names[word]?.let { return it.split(' ') }
        if (word.length <= 3) {
            val phones = ArrayList<String>()
            for (c in word) {
                when {
                    c == 'a' -> phones += "EY1"
                    !c.isLetter() -> phones += c.toString()
                    else -> phones += dict(c.toString()) ?: net.predict(c.toString())
                }
            }
            return phones
        }
        if (POSSESSIVE.matches(word)) {
            val phones = qryword(word.dropLast(2), depth + 1).toMutableList()
            when (phones.lastOrNull()) {
                null -> {}
                in VOICELESS -> phones += "S"
                in SIBILANT -> phones += listOf("AH0", "Z")
                else -> phones += "Z"
            }
            return phones
        }
        val comps = if (depth < 8) segmenter.segment(word) else listOf(word)
        if (comps.size == 1) return net.predict(word)
        return comps.flatMap { qryword(it, depth + 1) }
    }

    /** english.py `g2p` then cleaner.py `clean_text`: phones as GPT-SoVITS symbols. */
    fun phones(normalized: String, symbols: Set<String>): List<String> {
        val raw = wordPhones(normalized)
            .filter { it !in DROP }
            .map { if (it == "<unk>") "UNK" else it }
        var phones = raw.mapNotNull { ph ->
            when {
                ph in symbols -> ph
                ph == "'" -> "-"
                else -> null
            }
        }
        if (phones.size < 4) phones = listOf(",") + phones
        return phones.map { if (it in symbols) it else "UNK" }
    }

    /**
     * One piece of text as GPT-SoVITS's inference turns it into phones
     * (`get_phones_and_bert` for English): if it gives fewer than 6, it is read again with a
     * full stop in front.
     */
    fun sentencePhones(text: String, symbols: Set<String>): List<String> {
        val t = MULTI_SPACE.replace(text, " ")
        val phones = phones(GsvNormalize.normalize(t), symbols)
        if (phones.size >= 6) return phones
        return phones(GsvNormalize.normalize(".$t"), symbols)
    }

    companion object {
        private val DROP = setOf(" ", "<pad>", "UW", "</s>", "<s>")
        private val POSSESSIVE = Regex("^([a-z]+)('s)$")
        private val VOICELESS = setOf("P", "T", "K", "F", "TH", "HH")
        private val SIBILANT = setOf("S", "Z", "SH", "ZH", "CH", "JH")
        private val MULTI_SPACE = Regex(" {2,}")

        /** Python's str.istitle(). */
        fun isTitle(s: String): Boolean {
            var cased = false
            var prevCased = false
            for (c in s) {
                if (c.isUpperCase() || c.isTitleCase()) {
                    if (prevCased) return false
                    prevCased = true
                    cased = true
                } else if (c.isLowerCase()) {
                    if (!prevCased) return false
                    prevCased = true
                    cased = true
                } else {
                    prevCased = false
                }
            }
            return cased
        }
    }
}

/**
 * makoMuse: g2p_en's grapheme-to-phoneme network (checkpoint20, a GRU encoder and decoder),
 * computed here as g2p_en computes it with numpy.
 */
class GsvG2pNet(bytes: ByteArray) {

    private val emb = 256
    private val hidden = 256
    private val f = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    private fun take(n: Int): FloatArray = FloatArray(n).also { f.get(it) }

    private val encEmb = take(29 * emb)
    private val encWih = take(3 * hidden * emb)
    private val encWhh = take(3 * hidden * hidden)
    private val encBih = take(3 * hidden)
    private val encBhh = take(3 * hidden)
    private val decEmb = take(74 * emb)
    private val decWih = take(3 * hidden * emb)
    private val decWhh = take(3 * hidden * hidden)
    private val decBih = take(3 * hidden)
    private val decBhh = take(3 * hidden)
    private val fcW = take(74 * hidden)
    private val fcB = take(74)

    init {
        require(!f.hasRemaining()) { "g2p_en.bin has the wrong size" }
    }

    private fun grapheme(c: Char): Int = if (c in 'a'..'z') 3 + (c - 'a') else 1 // <unk>

    fun predict(word: String): List<String> {
        var h = FloatArray(hidden)
        val chars = word.map { grapheme(it) } + 2 // </s>
        for (g in chars) h = cell(encEmb, g * emb, h, encWih, encWhh, encBih, encBhh)
        var dec = 2 // <s>
        val out = ArrayList<String>()
        repeat(20) {
            h = cell(decEmb, dec * emb, h, decWih, decWhh, decBih, decBhh)
            var best = 0
            var bestLogit = Float.NEGATIVE_INFINITY
            for (p in 0 until 74) {
                var s = fcB[p].toDouble()
                val row = p * hidden
                for (k in 0 until hidden) s += fcW[row + k].toDouble() * h[k]
                if (s.toFloat() > bestLogit) {
                    bestLogit = s.toFloat()
                    best = p
                }
            }
            if (best == 3) return out // </s>
            out += PHONEMES.getOrElse(best) { "<unk>" }
            dec = best
        }
        return out
    }

    /** One GRU step, PyTorch's layout: gates r, z, n stacked in the weight rows. */
    private fun cell(x: FloatArray, xOff: Int, h: FloatArray, wih: FloatArray, whh: FloatArray, bih: FloatArray, bhh: FloatArray): FloatArray {
        val ih = FloatArray(3 * hidden)
        val hh = FloatArray(3 * hidden)
        for (r in 0 until 3 * hidden) {
            var a = bih[r].toDouble()
            val rowI = r * emb
            for (k in 0 until emb) a += wih[rowI + k].toDouble() * x[xOff + k]
            ih[r] = a.toFloat()
            var b = bhh[r].toDouble()
            val rowH = r * hidden
            for (k in 0 until hidden) b += whh[rowH + k].toDouble() * h[k]
            hh[r] = b.toFloat()
        }
        val next = FloatArray(hidden)
        for (j in 0 until hidden) {
            val r = sigmoid(ih[j] + hh[j])
            val z = sigmoid(ih[hidden + j] + hh[hidden + j])
            val n = tanh(ih[2 * hidden + j] + r * hh[2 * hidden + j])
            next[j] = (1 - z) * n + z * h[j]
        }
        return next
    }

    private fun sigmoid(x: Float): Float = 1f / (1f + exp(-x))

    companion object {
        val PHONEMES = listOf("<pad>", "<unk>", "<s>", "</s>") + listOf(
            "AA0", "AA1", "AA2", "AE0", "AE1", "AE2", "AH0", "AH1", "AH2", "AO0",
            "AO1", "AO2", "AW0", "AW1", "AW2", "AY0", "AY1", "AY2", "B", "CH", "D", "DH",
            "EH0", "EH1", "EH2", "ER0", "ER1", "ER2", "EY0", "EY1",
            "EY2", "F", "G", "HH",
            "IH0", "IH1", "IH2", "IY0", "IY1", "IY2", "JH", "K", "L",
            "M", "N", "NG", "OW0", "OW1",
            "OW2", "OY0", "OY1", "OY2", "P", "R", "S", "SH", "T", "TH",
            "UH0", "UH1", "UH2", "UW",
            "UW0", "UW1", "UW2", "V", "W", "Y", "Z", "ZH",
        )
    }
}
