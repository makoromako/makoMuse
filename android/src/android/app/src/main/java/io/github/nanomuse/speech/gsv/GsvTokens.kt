package io.github.nanomuse.speech.gsv

/**
 * makoMuse: NLTK's TweetTokenizer (https://github.com/nltk/nltk, Apache-2.0) as g2p_en uses it,
 * cut down to the patterns that can match normalized text. After [GsvNormalize] only letters,
 * spaces and `' . , ? ! -` are left, so the emoticon, URL, phone, handle, hashtag, e-mail,
 * emoji and number patterns can never match, except the naked-domain one ("hi.there").
 */
object GsvTokens {

    private val HANG = Regex("([^\\p{L}\\p{N}])\\1{3,}")
    private val WORD = Regex(
        listOf(
            // URLS, naked domains (the rest of the URL pattern needs ':' or '/')
            "(?<!@)[a-z0-9]+(?:[.\\-][a-z0-9]+){0,126}[.](?:[a-z]{2,13})\\b/?(?!@)",
            // words with apostrophes or dashes
            "\\p{L}(?:\\p{L}|['\\-_])+\\p{L}",
            // numbers, including fractions and decimals
            "[+\\-]?\\d+[,/.:-]\\d+[+\\-]?",
            // words without apostrophes or dashes
            "[\\w_]+",
            // ellipsis dots
            "\\.(?:[^\\S\\r\\n]*\\.)+",
            // everything else that is not whitespace
            "\\S",
        ).joinToString("|") { "(?:$it)" },
        RegexOption.IGNORE_CASE,
    )

    fun tokenize(text: String): List<String> {
        val safe = HANG.replace(text) { m -> m.groupValues[1].repeat(3) }
        return WORD.findAll(safe).map { it.value }.toList()
    }
}

/**
 * makoMuse: NLTK's averaged perceptron part-of-speech tagger, English model
 * (averaged_perceptron_tagger_eng). g2p_en asks it which reading of a homograph to use.
 */
class GsvTagger(private val weights: GsvTable, tagdict: GsvTable, classes: List<String>) {

    private val tagdict: Map<String, String> = tagdict.entries().toMap()
    private val classes = classes.filter { it.isNotBlank() }

    fun tag(tokens: List<String>): List<String> {
        var prev = START[0]
        var prev2 = START[1]
        val context = START + tokens.map { normalize(it) } + END
        val out = ArrayList<String>(tokens.size)
        for ((i, word) in tokens.withIndex()) {
            val tag = tagdict[word]?.takeIf { it.isNotEmpty() } ?: predict(features(i, word, context, prev, prev2))
            out += tag
            prev2 = prev
            prev = tag
        }
        return out
    }

    private fun normalize(word: String): String = when {
        '-' in word && word[0] != '-' -> "!HYPHEN"
        word.length == 4 && word.all { it.isDigit() } -> "!YEAR"
        word.isNotEmpty() && word[0].isDigit() -> "!DIGITS"
        else -> word.lowercase()
    }

    private fun features(iIn: Int, word: String, context: List<String>, prev: String, prev2: String): LinkedHashMap<String, Int> {
        val f = LinkedHashMap<String, Int>()
        fun add(vararg parts: String) {
            val key = parts.joinToString(" ")
            f[key] = (f[key] ?: 0) + 1
        }
        val i = iIn + START.size
        add("bias")
        add("i suffix", word.takeLast(3))
        add("i pref1", if (word.isNotEmpty()) word.substring(0, 1) else "")
        add("i-1 tag", prev)
        add("i-2 tag", prev2)
        add("i tag+i-2 tag", prev, prev2)
        add("i word", context[i])
        add("i-1 tag+i word", prev, context[i])
        add("i-1 word", context[i - 1])
        add("i-1 suffix", context[i - 1].takeLast(3))
        add("i-2 word", context[i - 2])
        add("i+1 word", context[i + 1])
        add("i+1 suffix", context[i + 1].takeLast(3))
        add("i+2 word", context[i + 2])
        return f
    }

    private fun predict(features: Map<String, Int>): String {
        val scores = HashMap<String, Double>()
        for ((feat, value) in features) {
            if (value == 0) continue
            val row = weights[feat] ?: continue
            val parts = row.split(' ')
            var k = 0
            while (k + 1 < parts.size) {
                val label = parts[k]
                val w = parts[k + 1].toDouble()
                scores[label] = (scores[label] ?: 0.0) + value * w
                k += 2
            }
        }
        // max by (score, label), as Python's tuple comparison does
        return classes.maxWithOrNull(compareBy<String>({ scores[it] ?: 0.0 }, { it })) ?: "NN"
    }

    companion object {
        private val START = listOf("-START-", "-START2-")
        private val END = listOf("-END-", "-END2-")
    }
}

/**
 * makoMuse: wordsegment (https://github.com/grantjenks/python-wordsegment, Apache-2.0), which
 * GPT-SoVITS uses to split unknown compounds ("openai" → "open ai") before guessing.
 */
class GsvSegmenter(private val unigrams: GsvTable, private val bigrams: GsvTable) {

    private class Best(val score: Double, val words: List<String>)

    private fun unigram(word: String): Double? = unigrams[word]?.toDoubleOrNull()

    private fun score(word: String, previous: String?): Double {
        if (previous == null) {
            unigram(word)?.let { return it / TOTAL }
            return 10.0 / (TOTAL * "1e${word.length}".toDouble())
        }
        val bigram = bigrams["$previous $word"]?.toDoubleOrNull()
        if (bigram != null && unigram(previous) != null) return bigram / TOTAL / score(previous, null)
        return score(word, null)
    }

    fun segment(text: String): List<String> {
        val clean = text.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }
        val memo = HashMap<Pair<String, String>, Best>()

        fun search(t: String, previous: String): Best {
            if (t.isEmpty()) return Best(0.0, emptyList())
            var best: Best? = null
            for (pos in 1..minOf(t.length, LIMIT)) {
                val prefix = t.substring(0, pos)
                val suffix = t.substring(pos)
                val prefixScore = Math.log10(score(prefix, previous))
                val key = suffix to prefix
                val rest = memo[key] ?: search(suffix, prefix).also { memo[key] = it }
                val cand = Best(prefixScore + rest.score, listOf(prefix) + rest.words)
                if (best == null || better(cand, best)) best = cand
            }
            return best!!
        }

        val out = ArrayList<String>()
        var prefix = ""
        var offset = 0
        while (offset < clean.length) {
            val chunk = clean.substring(offset, minOf(offset + SIZE, clean.length))
            val words = search(prefix + chunk, "<s>").words.toMutableList()
            val keep = maxOf(0, words.size - 5)
            prefix = words.subList(keep, words.size).joinToString("")
            out += words.subList(0, keep)
            offset += SIZE
        }
        out += search(prefix, "<s>").words
        return out
    }

    /** Python's max over (score, words) tuples: higher score, then the larger word list. */
    private fun better(a: Best, b: Best): Boolean {
        if (a.score != b.score) return a.score > b.score
        for (i in 0 until minOf(a.words.size, b.words.size)) {
            val c = a.words[i].compareTo(b.words[i])
            if (c != 0) return c > 0
        }
        return a.words.size > b.words.size
    }

    companion object {
        private const val TOTAL = 1024908267229.0
        private const val LIMIT = 24
        private const val SIZE = 250
    }
}
