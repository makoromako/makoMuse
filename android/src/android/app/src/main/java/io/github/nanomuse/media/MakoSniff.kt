package io.github.nanomuse.media

/**
 * makoMuse: what a file is, read from its first bytes rather than from the name it was asked to
 * have. Only the common picture, clip and sound formats are recognised; anything else keeps the
 * name it was given.
 */
object MakoSniff {

    /** The extension the bytes call for, or null when they are not a format recognised here. */
    fun extensionOf(b: ByteArray): String? {
        fun at(i: Int, vararg v: Int) = b.size >= i + v.size && v.indices.all { (b[i + it].toInt() and 0xFF) == v[it] }
        fun ascii(i: Int, s: String) = b.size >= i + s.length && s.indices.all { b[i + it].toInt() == s[it].code }
        return when {
            at(0, 0x89, 0x50, 0x4E, 0x47) -> "png"
            at(0, 0xFF, 0xD8, 0xFF) -> "jpg"
            ascii(0, "GIF8") -> "gif"
            ascii(0, "RIFF") && ascii(8, "WEBP") -> "webp"
            ascii(0, "RIFF") && ascii(8, "WAVE") -> "wav"
            ascii(4, "ftyp") && (ascii(8, "qt  ")) -> "mov"
            ascii(4, "ftyp") && (ascii(8, "M4A ")) -> "m4a"
            ascii(4, "ftyp") -> "mp4"
            at(0, 0x1A, 0x45, 0xDF, 0xA3) -> "webm"
            ascii(0, "ID3") || at(0, 0xFF, 0xFB) || at(0, 0xFF, 0xF3) -> "mp3"
            ascii(0, "OggS") -> "ogg"
            else -> null
        }
    }

    private val SAME = mapOf("jpeg" to "jpg", "m4v" to "mp4", "oga" to "ogg")

    /** [path] with the extension its [bytes] call for; [path] itself when they agree or are unknown. */
    fun fitExtension(path: String, bytes: ByteArray): String {
        val wanted = extensionOf(bytes) ?: return path
        val slash = path.lastIndexOf('/')
        val dot = path.lastIndexOf('.')
        val hasExt = dot > slash + 1
        val current = if (hasExt) path.substring(dot + 1).lowercase() else ""
        if ((SAME[current] ?: current) == wanted) return path
        // a text or data name (.json, .txt, .bin) is a choice, not a mistake: keep it
        if (current.isNotEmpty() && current !in MEDIA) return path
        return (if (hasExt) path.substring(0, dot) else path) + "." + wanted
    }

    private val MEDIA = setOf(
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif",
        "mp4", "m4v", "mov", "webm", "mkv", "avi", "3gp",
        "mp3", "wav", "m4a", "aac", "ogg", "oga", "flac", "opus",
    )
}
