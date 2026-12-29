package io.github.nanomuse.speech

/**
 * makoMuse: mood tags. The agent writes `[mood: joking]` before the words it wants read in that
 * mood; a GPT-SoVITS voice with a reference clip for that mood reads them in it, from the tag
 * until the next tag (or the end of the reply). Other voices drop the tags, and the chat hides
 * them unless the person shows them ([io.github.nanomuse.ui.chat.MakoMoodTags]); the conversation
 * list and reply quotes never show them.
 */
object MakoMoods {

    /**
     * A mood's name in a tag: a word, or a few joined by spaces, hyphens or underscores
     * (`[mood: very angry]`), so no tag the agent writes is read aloud or shown by mistake; a
     * name the voice has no clip for reads in its default mood.
     */
    private const val NAME = "[A-Za-z][A-Za-z _-]{0,29}?"

    private val TAG = Regex("\\[\\s*mood\\s*:\\s*($NAME)\\s*\\]", RegexOption.IGNORE_CASE)

    /** The start of a tag still being written at the end of a streaming reply (marks before it too). */
    private val PARTIAL = Regex("[`*_]{0,3}\\[(?:\\s*m(?:o(?:o(?:d(?:\\s*:[^\\]\\n]{0,24})?)?)?)?)?\\s*$", RegexOption.IGNORE_CASE)

    /**
     * A tag wrapped in code or emphasis marks (`` `[mood: joking]` ``, `**[mood: joking]**`), as
     * the agent sometimes writes it; the marks made the chat show those tags in the link colour
     * and the rest in the text colour.
     */
    private val WRAPPED = Regex("(`+|\\*{1,3}|_{1,3})(\\[\\s*mood\\s*:\\s*$NAME\\s*\\])\\1", RegexOption.IGNORE_CASE)

    /** A tag with the spaces after it, which go with it. */
    private val TAG_GAP = Regex("\\[\\s*mood\\s*:\\s*$NAME\\s*\\][ \\t]*", RegexOption.IGNORE_CASE)

    /** One run of text and the mood written for it (null: no tag before it). */
    data class Segment(val mood: String?, val text: String)

    /** Whether [text] holds a tag at all (cheap enough for every recomposition). */
    fun hasTag(text: String): Boolean = text.contains("[") && TAG.containsMatchIn(text)

    /** [text] with each tag as plain text, without marks around it, so every tag looks the same. */
    fun plain(text: String): String =
        if (text.contains("[") && WRAPPED.containsMatchIn(text)) WRAPPED.replace(text, "\$2") else text

    /** [text] without its tags, for voices without moods and for anything shown. */
    fun strip(text: String): String {
        if (!hasTag(text)) return text
        return TAG_GAP.replace(plain(text), "").trim()
    }

    /**
     * [text] as the chat shows it: tags gone, and while [streaming], a tag still being typed
     * at the very end too, so it never flashes up.
     */
    fun hide(text: String, streaming: Boolean = false): String {
        val out = if (hasTag(text)) TAG_GAP.replace(plain(text), "") else text
        if (!streaming) return out
        val from = maxOf(0, out.length - 40)
        val partial = PARTIAL.find(out.substring(from)) ?: return out
        return out.substring(0, from + partial.range.first)
    }

    /**
     * [text] cut at its tags. The first run carries [start] (the mood still going from an
     * earlier piece of the same reply), each later run the mood of the tag before it. Runs
     * with nothing to say are dropped.
     */
    fun segments(tagged: String, start: String? = null): List<Segment> {
        val text = plain(tagged)
        val out = ArrayList<Segment>()
        var mood = start
        var at = 0
        for (m in TAG.findAll(text)) {
            text.substring(at, m.range.first).trim().takeIf { it.isNotEmpty() }?.let { out += Segment(mood, it) }
            mood = moodName(m.groupValues[1])
            at = m.range.last + 1
        }
        text.substring(at).trim().takeIf { it.isNotEmpty() }?.let { out += Segment(mood, it) }
        return out
    }

    /** The mood in effect after [text], starting from [start]: its last tag's, if it has one. */
    fun after(text: String, start: String?): String? =
        TAG.findAll(text).lastOrNull()?.groupValues?.get(1)?.let(::moodName) ?: start

    private fun moodName(raw: String): String = raw.trim().lowercase().replace(Regex("\\s+"), " ")
}
