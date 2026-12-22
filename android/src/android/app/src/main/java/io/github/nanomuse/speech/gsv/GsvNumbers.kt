package io.github.nanomuse.speech.gsv

/**
 * makoMuse: numbers as English words, the part of inflect's `number_to_words` and `ordinal`
 * (https://github.com/jaraco/inflect, MIT) that GPT-SoVITS's English normalizer calls, so a
 * number reads the same here as in training.
 */
object GsvNumbers {

    private val UNIT = arrayOf("", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
    private val TEEN = arrayOf(
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val TEN = arrayOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val MILL = arrayOf(
        " ", " thousand", " million", " billion", " trillion", " quadrillion", " quintillion", " sextillion",
        " septillion", " octillion", " nonillion", " decillion",
    )
    private val NTH = mapOf(
        0 to "th", 1 to "st", 2 to "nd", 3 to "rd", 4 to "th", 5 to "th", 6 to "th", 7 to "th", 8 to "th", 9 to "th",
        11 to "th", 12 to "th", 13 to "th",
    )
    private val NTH_SUFF = setOf("th", "st", "nd", "rd")
    private val ORDINAL = linkedMapOf(
        "ty" to "tieth", "one" to "first", "two" to "second", "three" to "third", "five" to "fifth",
        "eight" to "eighth", "nine" to "ninth", "twelve" to "twelfth",
    )
    private val ORDINAL_SUFF = Regex("(" + ORDINAL.keys.joinToString("|") + ")\\z")
    private val THREE_DIGITS_WORD = Regex("(\\d)(\\d)(\\d)(?=\\D*\\z)")
    private val TWO_DIGITS_WORD = Regex("(\\d)(\\d)(?=\\D*\\z)")
    private val ONE_DIGIT_WORD = Regex("(\\d)(?=\\D*\\z)")
    private val NON_DIGIT = Regex("\\D")
    private val WHITESPACES_COMMA = Regex("\\s+,")
    private val COMMA_WORD = Regex(", (\\S+)\\s+\\z")
    private val WHITESPACES = Regex("\\s+")

    /** Raised for numbers past decillions, which inflect refuses too. */
    class OutOfRange : IllegalArgumentException("number too large")

    private class Args(val andword: String, val zero: String, val one: String) {
        var millCount = 0
    }

    /** inflect's `ordinal`: "1" → "1st", "twenty-one" → "twenty-first". */
    fun ordinal(num: String): String {
        val numeric = num.firstOrNull()?.isDigit() == true || (num.startsWith("-") && num.getOrNull(1)?.isDigit() == true)
        if (!numeric) return subOrd(num)
        val n: Long = if ("." in num) {
            num.last().digitToIntOrNull()?.toLong() ?: num.dropLast(1).toLong()
        } else {
            // only the last two digits matter for the suffix
            val digits = num.trimStart('-')
            digits.takeLast(2).toLong()
        }
        val abs = kotlin.math.abs(n)
        val post = NTH[(abs % 100).toInt()] ?: NTH.getValue((abs % 10).toInt())
        return num + post
    }

    private fun subOrd(value: String): String {
        val new = ORDINAL_SUFF.find(value)?.let { m ->
            value.substring(0, m.range.first) + ORDINAL.getValue(m.groupValues[1])
        } ?: value
        return new + if (new == value) "th" else ""
    }

    /**
     * inflect's `number_to_words` for a number written as digits (optionally with a sign, a
     * decimal point or an ordinal suffix). [group] 0 reads it whole; 2 reads pairs of digits.
     */
    fun toWords(
        number: String,
        group: Int = 0,
        andword: String = "and",
        zero: String = "zero",
        one: String = "one",
        decimal: String = "point",
        comma: String = ",",
    ): String {
        val args = Args(andword, zero, one)
        var num = number
        val sign = when (num.trimStart().firstOrNull()) {
            '+' -> "plus"
            '-' -> "minus"
            else -> ""
        }
        if (num in NTH_SUFF) num = zero
        val myord = num.length >= 2 && num.takeLast(2) in NTH_SUFF || num.length < 2 && num in NTH_SUFF
        if (myord) num = num.dropLast(2)
        var chunks: MutableList<String> = if (group != 0) num.split(".").toMutableList() else num.split(".", limit = 2).toMutableList()
        val finalPoint = chunks.last() == ""
        if (finalPoint) chunks = chunks.dropLast(1).toMutableList()
        val loopStart = if (chunks.isNotEmpty() && chunks[0] == "") 1 else 0
        // Python's `first` goes True, then None; False when the number starts with a point.
        var first: Boolean? = loopStart == 0
        for (i in loopStart until chunks.size) {
            var chunk = NON_DIGIT.replace(chunks[i], "")
            if (chunk == "") chunk = "0"
            chunk = if (group == 0 && first != true) enword(chunk, 1, args) else enword(chunk, group, args)
            if (chunk.endsWith(", ")) chunk = chunk.dropLast(2)
            chunk = WHITESPACES_COMMA.replace(chunk, ",")
            if (group == 0 && first == true) {
                chunk = COMMA_WORD.find(chunk)?.let { m ->
                    chunk.substring(0, m.range.first) + " $andword " + m.groupValues[1]
                } ?: chunk
                chunk = WHITESPACES_COMMA.replace(chunk, ",")
            }
            chunk = WHITESPACES.replace(chunk, " ").trim()
            if (first == true) first = null
            chunks[i] = chunk
        }
        val numChunks = ArrayList<String>()
        if (first != false && chunks.isNotEmpty()) numChunks += chunks[0].split(", ")
        if (myord && numChunks.isNotEmpty()) numChunks[numChunks.size - 1] = subOrd(numChunks.last())
        for (chunk in chunks.drop(1)) {
            numChunks += decimal
            numChunks += chunk.split(", ")
        }
        if (finalPoint) numChunks += decimal
        val signOut = if (sign.isNotEmpty()) "$sign " else ""
        val valOut = if (group != 0) numChunks.joinToString("$comma ") else render(numChunks, decimal, comma)
        return signOut + valOut
    }

    private fun render(chunks: List<String>, decimal: String, comma: String): String {
        if (chunks.isEmpty()) return ""
        val sb = StringBuilder(chunks[0])
        var first = !chunks[0].endsWith(decimal)
        for (nc in chunks.drop(1)) {
            if (nc == decimal) first = false else if (first) sb.append(comma)
            sb.append(' ').append(nc)
        }
        return sb.toString()
    }

    private fun millfn(ind: Int): String = if (ind < MILL.size) MILL[ind] else throw OutOfRange()

    private fun unitfn(units: Int, mindex: Int): String = UNIT[units] + millfn(mindex)

    private fun tenfn(tens: Int, units: Int, mindex: Int = 0): String {
        if (tens != 1) {
            val hyphen = if (tens != 0 && units != 0) "-" else ""
            return TEN[tens] + hyphen + UNIT[units] + millfn(mindex)
        }
        return TEEN[units] + millfn(mindex)
    }

    private fun hundfn(hundreds: Int, tens: Int, units: Int, mindex: Int, a: Args): String {
        if (hundreds != 0) {
            val andword = if (tens != 0 || units != 0) " ${a.andword} " else ""
            return "${UNIT[hundreds]} hundred$andword${tenfn(tens, units)}${millfn(mindex)}, "
        }
        if (tens != 0 || units != 0) return "${tenfn(tens, units)}${millfn(mindex)}, "
        return ""
    }

    private fun group1sub(units: Int, a: Args): String = when {
        units == 1 -> " ${a.one}, "
        units != 0 -> "${UNIT[units]}, "
        else -> " ${a.zero}, "
    }

    private fun group1bsub(units: Int, a: Args): String = if (units != 0) "${UNIT[units]}, " else " ${a.zero}, "

    private fun group2sub(tens: Int, units: Int, a: Args): String = when {
        tens != 0 -> "${tenfn(tens, units)}, "
        units != 0 -> " ${a.zero} ${UNIT[units]}, "
        else -> " ${a.zero} ${a.zero}, "
    }

    private fun group3sub(h: Int, t: Int, u: Int, a: Args): String {
        val hunword = when {
            h == 1 -> " ${a.one}"
            h != 0 -> UNIT[h]
            else -> " ${a.zero}"
        }
        val tenword = when {
            t != 0 -> tenfn(t, u)
            u != 0 -> " ${a.zero} ${UNIT[u]}"
            else -> " ${a.zero} ${a.zero}"
        }
        return "$hunword $tenword, "
    }

    private fun groupedFromRight(digits: String, size: Int): List<String> {
        val head = (digits.length - 1) % size + 1
        val out = arrayListOf(digits.substring(0, head))
        var i = head
        while (i < digits.length) {
            out += digits.substring(i, minOf(i + size, digits.length))
            i += size
        }
        return out
    }

    private fun renderGroup(part: String, group: Int, a: Args): String {
        val d = part.map { it.digitToInt() }
        return when (part.length) {
            1 -> if (group == 2) group1bsub(d[0], a) else group1sub(d[0], a)
            2 -> group2sub(d[0], d[1], a)
            else -> group3sub(d[0], d[1], d[2], a)
        }
    }

    private fun enword(numIn: String, group: Int, a: Args): String {
        var num = numIn
        when {
            group == 1 -> num = num.map { c -> if (c.isDigit()) group1sub(c.digitToInt(), a) else c.toString() }.joinToString("")
            group == 2 || group == 3 -> num = groupedFromRight(num, group).joinToString("") { renderGroup(it, group, a) }
            num.all { it == '0' } -> num = a.zero
            num.trimStart('0') == "1" -> num = a.one
            else -> {
                num = num.trimStart().trimStart('0')
                a.millCount = 0
                while (true) {
                    val m = THREE_DIGITS_WORD.find(num) ?: break
                    val (h, t, u) = m.destructured
                    val words = hundfn(h.toInt(), t.toInt(), u.toInt(), a.millCount, a)
                    a.millCount++
                    num = num.substring(0, m.range.first) + words + num.substring(m.range.last + 1)
                }
                TWO_DIGITS_WORD.find(num)?.let { m ->
                    val words = "${tenfn(m.groupValues[1].toInt(), m.groupValues[2].toInt(), a.millCount)}, "
                    num = num.substring(0, m.range.first) + words + num.substring(m.range.last + 1)
                }
                ONE_DIGIT_WORD.find(num)?.let { m ->
                    val words = "${unitfn(m.groupValues[1].toInt(), a.millCount)}, "
                    num = num.substring(0, m.range.first) + words + num.substring(m.range.last + 1)
                }
            }
        }
        return num
    }
}
