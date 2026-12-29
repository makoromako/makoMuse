package io.github.nanomuse.speech

/**
 * makoMuse: what a voice leaves out of a reply besides mood tags ([MakoMoods]): stage
 * directions in single asterisks, as in `*lights a cigarette* Listen.` A span in single
 * asterisks counts as one when it holds more than one word, or when it stands between sentences
 * (at the start, after a full stop, question or exclamation mark, colon, semicolon or mood tag,
 * or at the end of a line). A single word inside a sentence, `I *really* mean it`, is emphasis: it stays,
 * and the reader drops only its asterisks. Bold (`**x**`) is never touched.
 */
object MakoSpoken {

    // one span in single asterisks: not part of ** marks, no space just inside either mark
    private val SPAN = Regex("(?<![*\\w])\\*(?![\\s*])([^*\\n]{1,120}?)(?<!\\s)\\*(?![*\\w])")

    // what a sentence (or a mood tag, `[mood: joking] *smirks* Ha.`) ends with
    private const val BEFORE_SENTENCE = ".!?…:;]"

    fun withoutActions(text: String): String {
        if (text.indexOf('*') < 0) return text
        var dropped = false
        val out = SPAN.replace(text) { m ->
            val inner = m.groupValues[1]
            val before = text.substring(0, m.range.first).trimEnd(' ', '\t')
            val after = text.substring(m.range.last + 1).trimStart(' ', '\t')
            val between = before.isEmpty() || before.last() == '\n' || before.last() in BEFORE_SENTENCE ||
                after.isEmpty() || after.first() == '\n'
            if (inner.any { it.isWhitespace() } || between) {
                dropped = true
                " "
            } else {
                m.value
            }
        }
        if (!dropped) return text
        return out.replace(Regex("[ \\t]{2,}"), " ")
            .replace(Regex(" +([,.!?;:])"), "$1")
            .lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n") // a line that was only a direction goes
    }
}
