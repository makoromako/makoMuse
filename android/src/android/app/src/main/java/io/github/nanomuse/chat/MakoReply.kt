package io.github.nanomuse.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * makoMuse: reply to a message. Holding a message offers *Reply*; the composer shows what is
 * quoted, and the next message goes out with the quote above it as a Markdown blockquote, so the
 * model reads which message is meant and the chat shows it as a quote inside the bubble.
 */
object MakoReply {
    /** What is quoted, and whether it was the agent's words (or the person's own). */
    data class Quote(val text: String, val fromAgent: Boolean)

    /** Longer quotes are cut here: enough to say which message is meant without repeating it whole. */
    const val MAX_CHARS = 600

    private val _quote = MutableStateFlow<Quote?>(null)
    val quote: StateFlow<Quote?> = _quote.asStateFlow()

    /** Starts a reply to [text]; a quote already there is replaced. Blank text does nothing. */
    fun start(text: String, fromAgent: Boolean) {
        // the agent's mood tags are for its voice, not for the quote
        val words = if (fromAgent) io.github.nanomuse.speech.MakoMoods.strip(text) else text
        val plain = split(words).second.trim()
        if (plain.isEmpty()) return
        val cut = if (plain.length > MAX_CHARS) plain.take(MAX_CHARS).trimEnd() + "…" else plain
        _quote.value = Quote(cut, fromAgent)
    }

    private val VIDEO_EXT = setOf("mp4", "mov", "webm", "mkv", "m4v", "3gp", "avi")
    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "heic", "heif", "bmp")

    /** "Image", "Video" or "File", from a file name or URL. */
    fun kindOf(name: String): String {
        val ext = name.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return when (ext) {
            in IMAGE_EXT -> "Image"
            in VIDEO_EXT -> "Video"
            else -> "File"
        }
    }

    /**
     * Starts a reply to a picture, video or file in the chat: its kind, its name and, when the
     * chat knows it, where it lives, so the model can tell which one is meant.
     */
    fun startMedia(kind: String, name: String, ref: String?, fromAgent: Boolean) {
        val line = if (name.isBlank()) kind else "$kind: $name"
        start(listOfNotNull(line, ref?.takeIf { it.isNotBlank() && it != name }).joinToString("\n"), fromAgent)
    }

    /**
     * What a reply to one of the person's own messages quotes: its words, and the names of what
     * it carried, so a message of only a picture can be replied to as well.
     */
    fun userQuote(content: String, imageNames: List<String>, fileNames: List<String>): String {
        val attached = imageNames.map { "Image: $it" } + fileNames.map { "${kindOf(it)}: $it" }
        val words = split(content).second.trim()
        return (listOfNotNull(words.takeIf { it.isNotEmpty() }) + attached).joinToString("\n")
    }

    fun cancel() {
        _quote.value = null
    }

    /** The message as it is sent: [typed] with the pending quote above it. The quote is used up. */
    fun consume(typed: String): String {
        val q = _quote.value ?: return typed
        if (typed.isBlank()) return typed
        _quote.value = null
        return wrap(q.text, typed)
    }

    /** [quote] as a blockquote, a blank line, then [typed]. */
    fun wrap(quote: String, typed: String): String =
        quote.lines().joinToString("\n") { line -> if (line.isBlank()) ">" else "> $line" } + "\n\n" + typed

    /**
     * A message that opens with a blockquote and goes on after a blank line: the quote (without
     * its `>` marks) and the rest. A message without one comes back as (null, the message).
     */
    fun split(content: String): Pair<String?, String> {
        val lines = content.lines()
        var i = 0
        while (i < lines.size && lines[i].trimStart().startsWith(">")) i++
        if (i == 0 || i >= lines.size || lines[i].isNotBlank()) return null to content
        val rest = lines.drop(i + 1).joinToString("\n").trim()
        if (rest.isEmpty()) return null to content
        val quote = lines.take(i).joinToString("\n") { line ->
            line.trimStart().removePrefix(">").removePrefix(" ")
        }.trim()
        if (quote.isEmpty()) return null to content
        return quote to rest
    }
}
