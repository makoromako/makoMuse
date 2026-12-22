package io.github.nanomuse.speech.gsv

import java.math.BigInteger
import java.text.Normalizer

/**
 * makoMuse: GPT-SoVITS's English text normalizer (GPT_SoVITS/text/english.py `text_normalize`
 * and en_normalization/expend.py `normalize`, MIT), step for step: ordinals, sums, money,
 * times, units, decimals, fractions and numbers become words, then everything but letters and
 * `' . , ? ! -` is dropped. Quirks are kept on purpose, so text reads as it did in training.
 */
object GsvNormalize {

    private val TWO: BigInteger = BigInteger.valueOf(2)

    private val MEASUREMENT = mapOf(
        "m" to listOf("meter", "meters"),
        "km" to listOf("kilometer", "kilometers"),
        "km/h" to listOf("kilometer per hour", "kilometers per hour"),
        "ft" to listOf("feet", "feet"),
        "L" to listOf("liter", "liters"),
        "tbsp" to listOf("tablespoon", "tablespoons"),
        "tsp" to listOf("teaspoon", "teaspoons"),
        "h" to listOf("hour", "hours"),
        "min" to listOf("minute", "minutes"),
        "s" to listOf("second", "seconds"),
        "°C" to listOf("degree celsius", "degrees celsius"),
        "°F" to listOf("degree fahrenheit", "degrees fahrenheit"),
    )

    private val ORDINAL_NUMBER = Regex("\\b([0-9]+)\\. ")
    private val COMMA_NUMBER = Regex("([0-9][0-9,]+[0-9])")
    private val TIME = Regex("\\b([01]?[0-9]|2[0-3]):([0-5][0-9])\\b")
    private val MEASURE = Regex("\\b([0-9]+(\\.[0-9]+)?(m|km|km/h|ft|L|tbsp|tsp|h|min|s|°C|°F))\\b")
    private val POUNDS_START = Regex("£([0-9.,]*[0-9]+)")
    private val POUNDS_END = Regex("([0-9.,]*[0-9]+)£")
    private val DOLLARS_START = Regex("\\$([0-9.,]*[0-9]+)")
    private val DOLLARS_END = Regex("([(0-9.,]*[0-9]+)\\$")
    private val DECIMAL = Regex("([0-9]+\\.\\s*[0-9]+)")
    private val FRACTION = Regex("([0-9]+/[0-9]+)")
    private val ORDINAL = Regex("[0-9]+(st|nd|rd|th)")
    private val NUMBER = Regex("[0-9]+")
    private const val SUP = "[⁰¹²³⁴⁵⁶⁷⁸⁹ˣʸⁿ]*"
    private const val OPERAND = "((-?)((\\d+)(\\.\\d+)?$SUP)|(\\.\\d+$SUP)|([A-Za-z]$SUP))"
    private val ASMD = Regex("$OPERAND\\s+([+\\-×÷=])\\s+$OPERAND")
    private val ASMD_WORDS = mapOf("+" to " plus ", "-" to " minus ", "×" to " times ", "÷" to " divided by ", "=" to " Equals ")
    private val NEGATIVE = Regex("(?:^|\\s+)(-)(\\d+)")
    private val NOT_ALLOWED = Regex("[^ A-Za-z'.,?!\\-]")
    private val IE = Regex("(?i)i\\.e\\.")
    private val EG = Regex("(?i)e\\.g\\.")
    private val CAPITAL = Regex("(?<!^)(?<!\\s)([A-Z])")
    private val CONSECUTIVE = Regex("([!?…,.\\-\\s])([!?…,.\\-])+")

    /** `text_normalize`: the text GPT-SoVITS hands to its English G2P. */
    fun normalize(input: String): String {
        var text = input
            .replace("[;:：，；]", ",") // english.py's rep_map, whose keys re.escape turns literal
            .replace("[\"’]", "'")
            .replace("。", ".")
            .replace("！", "!")
            .replace("？", "?")
        text = expand(text)
        return CONSECUTIVE.replace(text) { it.groupValues[1] }
    }

    /** expend.py `normalize`. */
    fun expand(input: String): String {
        var text = ORDINAL_NUMBER.replace(input) { GsvNumbers.ordinal(it.groupValues[1]) + ", " }
        var guard = 0
        while (ASMD.containsMatchIn(text) && guard++ < 1000) {
            text = ASMD.replace(text) { m -> m.groupValues[1] + ASMD_WORDS.getValue(m.groupValues[8]) + m.groupValues[9] }
        }
        text = NEGATIVE.replace(text) { m -> (if (m.groupValues[1].isNotEmpty()) "negative " else "") + m.groupValues[2] }
        text = COMMA_NUMBER.replace(text) { it.groupValues[1].replace(",", "") }
        text = TIME.replace(text) { expandTime(it) }
        text = MEASURE.replace(text) { expandMeasurement(it) }
        text = POUNDS_START.replace(text) { money(it.groupValues[1], "pound", "pounds", "penny", "pence") }
        text = POUNDS_END.replace(text) { money(it.groupValues[1], "pound", "pounds", "penny", "pence") }
        text = DOLLARS_START.replace(text) { money(it.groupValues[1], "dollar", "dollars", "cent", "cents") }
        text = DOLLARS_END.replace(text) { money(it.groupValues[1], "dollar", "dollars", "cent", "cents") }
        text = DECIMAL.replace(text) { expandDecimal(it.groupValues[1]) }
        text = FRACTION.replace(text) { expandFraction(it.value) }
        text = ORDINAL.replace(text) { safeWords(it.value) { GsvNumbers.toWords(it.value) } }
        text = NUMBER.replace(text) { expandNumber(it.value) }
        text = stripAccents(text)
        text = text.replace("%", " percent")
        text = NOT_ALLOWED.replace(text, "")
        text = IE.replace(text, "that is")
        text = EG.replace(text, "for example")
        text = CAPITAL.replace(text) { " " + it.groupValues[1] }
        return text
    }

    private fun stripAccents(text: String): String {
        val nfd = Normalizer.normalize(text, Normalizer.Form.NFD)
        val sb = StringBuilder(nfd.length)
        var i = 0
        while (i < nfd.length) {
            val cp = nfd.codePointAt(i)
            if (Character.getType(cp) != Character.NON_SPACING_MARK.toInt()) sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    /** A number past inflect's range is read digit by digit instead of stopping the reply. */
    private inline fun safeWords(digits: String, words: () -> String): String =
        try {
            words()
        } catch (e: GsvNumbers.OutOfRange) {
            digits.filter { it.isDigit() }.map { GsvNumbers.toWords(it.toString()) }.joinToString(" ")
        }

    private fun expandTime(m: MatchResult): String {
        var hours = m.groupValues[1].toInt()
        val minutes = m.groupValues[2].toInt()
        val period = if (hours < 12) "a.m." else "p.m."
        if (hours > 12) hours -= 12
        val hourWord = GsvNumbers.toWords(hours.toString())
        return if (minutes == 0) "$hourWord o'clock $period" else "$hourWord ${GsvNumbers.toWords(minutes.toString())} $period"
    }

    private fun expandMeasurement(m: MatchResult): String {
        val whole = m.groupValues[1]
        val sign = m.groupValues[3]
        val num = whole.replace(sign, "").replace(".", "").toBigIntegerOrNull() ?: return whole
        val decimalPart = m.groups[2]
        val ptr = if (decimalPart == null && num == BigInteger.ONE) 0 else 1
        return whole.replace(sign, " " + MEASUREMENT.getValue(sign)[ptr])
    }

    private fun money(match: String, one: String, many: String, smallOne: String, smallMany: String): String {
        val parts = match.split(".")
        if (parts.size > 2) return "$match $many"
        return try {
            val big = if (parts[0].isNotEmpty()) parts[0].toBigInteger() else BigInteger.ZERO
            val small = if (parts.size > 1 && parts[1].isNotEmpty()) parts[1].padEnd(2, '0').toBigInteger() else BigInteger.ZERO
            val bigUnit = if (big == BigInteger.ONE) one else many
            val smallUnit = if (small == BigInteger.ONE) smallOne else smallMany
            when {
                big.signum() != 0 && small.signum() != 0 -> "$big $bigUnit and $small $smallUnit"
                big.signum() != 0 -> "$big $bigUnit"
                small.signum() != 0 -> "$small $smallUnit"
                else -> "zero $many"
            }
        } catch (e: NumberFormatException) {
            match // Python would stop here; reading the digits is kinder
        }
    }

    private fun expandDecimal(match: String): String {
        val parts = match.split(".")
        val words = parts[1].map { if (it == '.') "point" else it.toString() }
        return parts[0] + " point " + words.joinToString(" ")
    }

    private fun expandFraction(match: String): String {
        val (n, d) = match.split("/").map { it.toBigInteger() }
        return safeWords(match) {
            val numerator = GsvNumbers.toWords(n.toString())
            when (d) {
                TWO -> "$numerator ${if (n == BigInteger.ONE) "half" else "halves"}"
                BigInteger.ONE -> numerator
                else -> {
                    var denominator = GsvNumbers.ordinal(GsvNumbers.toWords(d.toString()))
                    if (n > BigInteger.ONE) denominator += "s"
                    "$numerator $denominator"
                }
            }
        }
    }

    private fun expandNumber(digits: String): String {
        val num = digits.toBigInteger()
        return safeWords(digits) {
            if (num > BigInteger.valueOf(1000) && num < BigInteger.valueOf(3000)) {
                val n = num.toInt()
                when {
                    n == 2000 -> "two thousand"
                    n in 2001..2009 -> "two thousand " + GsvNumbers.toWords((n % 100).toString())
                    n % 100 == 0 -> GsvNumbers.toWords((n / 100).toString()) + " hundred"
                    else -> GsvNumbers.toWords(n.toString(), andword = "", zero = "oh", group = 2).replace(", ", " ")
                }
            } else {
                GsvNumbers.toWords(num.toString(), andword = "")
            }
        }
    }
}
