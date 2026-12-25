package io.github.nanomuse.speech.gsv

/** makoMuse: how a GPT-SoVITS voice cuts text into the pieces it speaks one by one. */
object GsvSentences {

    private val ENDS = ".?!…。？！\n"
    private val SPLITS = "，。？！,.?!~:：—…".toSet()
    private val SPACES = Regex("[\\t\\u00a0\\u2000-\\u200b\\u202f\\u205f\\u3000]")
    private const val LONG = 300

    /**
     * Sentences, merged while shorter than 5 characters (GPT-SoVITS's
     * `merge_short_text_in_array`); a point between digits does not end one. Pieces with
     * nothing to say are dropped and very long ones are cut at commas, because one piece can
     * hold at most 20 seconds of speech.
     */
    fun split(text: String): List<String> {
        val clean = SPACES.replace(text.replace("\r\n", "\n"), " ")
        val raw = ArrayList<String>()
        val cur = StringBuilder()
        for ((i, ch) in clean.withIndex()) {
            cur.append(ch)
            // a point between digits is a decimal, as GPT-SoVITS's English cut keeps it: 3.5
            val decimal = ch == '.' && i > 0 && clean[i - 1].isDigit() && clean.getOrNull(i + 1)?.isDigit() == true
            if (ch in ENDS && !decimal) {
                cur.toString().trim().takeIf { it.isNotEmpty() }?.let { raw += it }
                cur.setLength(0)
            }
        }
        cur.toString().trim().takeIf { it.isNotEmpty() }?.let { raw += it }
        val merged = ArrayList<String>()
        var held = ""
        for (piece in raw) {
            held = if (held.isEmpty()) piece else "$held $piece"
            if (held.length >= 5) {
                merged += held
                held = ""
            }
        }
        if (held.isNotEmpty()) {
            if (merged.isEmpty()) merged += held else merged[merged.size - 1] = merged.last() + " " + held
        }
        return merged.filter { s -> s.any { it.isLetterOrDigit() } }.flatMap { cutLong(it) }
    }

    /** A piece ends in punctuation, as GPT-SoVITS makes sure before reading it. */
    fun closed(s: String): String = if (s.isNotEmpty() && s.last() in SPLITS) s else "$s."

    private fun cutLong(s: String): List<String> {
        if (s.length <= LONG) return listOf(s)
        val out = ArrayList<String>()
        val cur = StringBuilder()
        for (word in s.split(' ')) {
            if (cur.isNotEmpty() && cur.length + word.length + 1 > LONG) {
                out += cur.toString()
                cur.setLength(0)
            }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(word)
            val last = word.lastOrNull()
            if (cur.length >= LONG / 2 && (last == ',' || last == ';' || last == ':')) {
                out += cur.toString()
                cur.setLength(0)
            }
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }
}
