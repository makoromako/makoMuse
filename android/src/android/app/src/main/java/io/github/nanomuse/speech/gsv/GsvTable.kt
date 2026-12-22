package io.github.nanomuse.speech.gsv

import java.io.InputStream

/**
 * makoMuse: a read-only `key TAB value` table kept as the file's bytes, looked up by binary
 * search. The English data files (scripts/gsv/make_en_assets.py) are sorted by the key's UTF-8
 * bytes, so 140,000 dictionary words cost the file's size and one int per line, not a map.
 */
class GsvTable(private val bytes: ByteArray) {

    private val starts: IntArray

    init {
        var lines = 0
        for (b in bytes) if (b == NL) lines++
        if (bytes.isNotEmpty() && bytes.last() != NL) lines++
        starts = IntArray(lines)
        var line = 0
        var start = 0
        for (i in bytes.indices) {
            if (bytes[i] == NL) {
                starts[line++] = start
                start = i + 1
            }
        }
        if (line < lines) starts[line] = start
    }

    val size: Int get() = starts.size

    operator fun get(key: String): String? {
        val k = key.encodeToByteArray()
        var lo = 0
        var hi = starts.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = compare(k, starts[mid])
            when {
                c > 0 -> lo = mid + 1
                c < 0 -> hi = mid - 1
                else -> return value(starts[mid] + k.size + 1)
            }
        }
        return null
    }

    operator fun contains(key: String): Boolean = get(key) != null

    /** Every line's key and value, in file order (for small tables read whole). */
    fun entries(): Sequence<Pair<String, String>> = starts.asSequence().map { s ->
        var tab = s
        while (tab < bytes.size && bytes[tab] != TAB && bytes[tab] != NL) tab++
        String(bytes, s, tab - s, Charsets.UTF_8) to value(tab + 1)
    }

    /** Compares [k] with the key of the line starting at [start], as unsigned bytes. */
    private fun compare(k: ByteArray, start: Int): Int {
        var i = 0
        while (true) {
            val p = start + i
            val lineEnded = p >= bytes.size || bytes[p] == TAB || bytes[p] == NL
            if (i == k.size) return if (lineEnded) 0 else -1
            if (lineEnded) return 1
            val a = k[i].toInt() and 0xff
            val b = bytes[p].toInt() and 0xff
            if (a != b) return a - b
            i++
        }
    }

    private fun value(from: Int): String {
        if (from > bytes.size) return ""
        var end = from
        while (end < bytes.size && bytes[end] != NL) end++
        return String(bytes, from, end - from, Charsets.UTF_8)
    }

    companion object {
        private const val NL = '\n'.code.toByte()
        private const val TAB = '\t'.code.toByte()

        fun read(input: InputStream): GsvTable = GsvTable(input.use { it.readBytes() })
    }
}
