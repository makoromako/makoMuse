package io.github.nanomuse.speech.gsv

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The English front end must turn text into the phones GPT-SoVITS's own Python produces.
 * The expected answers were recorded from GPT-SoVITS, NLTK, wordsegment and g2p_en by
 * scripts/gsv/make_en_fixtures.py.
 */
class GsvEnglishTest {

    private val assets: File = listOf("src/main/assets/makomuse/gsv_en", "app/src/main/assets/makomuse/gsv_en")
        .map { File(it) }.first { it.isDirectory }
    private val fixtures: JSONObject = JSONObject(
        listOf("src/test/resources/gsv_en_fixtures.json", "app/src/test/resources/gsv_en_fixtures.json")
            .map { File(it) }.first { it.isFile }.readText(),
    )
    private val english = GsvEnglish { name -> File(assets, name).inputStream() }
    private val symbols: Set<String> = strings(fixtures.getJSONArray("symbols")).toSet()

    private fun strings(a: JSONArray): List<String> = (0 until a.length()).map { a.getString(it) }

    private fun cases(key: String): List<Pair<Any, Any>> {
        val a = fixtures.getJSONArray(key)
        return (0 until a.length()).map { a.getJSONArray(it).let { p -> p.get(0) to p.get(1) } }
    }

    /** Checks every case and reports all the misses at once. */
    private fun check(key: String, minShare: Double = 1.0, actual: (Any) -> Any) {
        val all = cases(key)
        val misses = all.mapNotNull { (input, expected) ->
            val want = if (expected is JSONArray) strings(expected) else expected
            val got = actual(input)
            if (got == want) null else "$input\n    want $want\n    got  $got"
        }
        val share = 1.0 - misses.size.toDouble() / all.size
        assertTrue("$key: ${misses.size} of ${all.size} differ:\n" + misses.take(15).joinToString("\n"), share >= minShare)
    }

    @Test
    fun normalizesLikeGptSovits() = check("normalize") { GsvNormalize.normalize(it as String) }

    @Test
    fun tokenizesLikeNltk() = check("tokens") { english.tokens(it as String) }

    @Test
    fun tagsLikeNltk() = check("tags") { english.tags(strings(it as JSONArray)) }

    @Test
    fun segmentsLikeWordsegment() = check("segment") { english.segment(it as String) }

    // The network is computed in a different order of additions than numpy's, so a rare word
    // may tip to another phone; nearly all must agree.
    @Test
    fun predictsLikeG2pEn() = check("predict", minShare = 0.99) { english.predict(it as String) }

    @Test
    fun phonesLikeCleanText() = check("phones", minShare = 0.99) {
        english.phones(GsvNormalize.normalize(it as String), symbols)
    }

    @Test
    fun sentencesLikeInference() = check("sentence", minShare = 0.99) { english.sentencePhones(it as String, symbols) }

    @Test
    fun numbersReadAsWords() {
        assertEquals("one thousand, two hundred and thirty-four", GsvNumbers.toWords("1234"))
        assertEquals("twenty-first", GsvNumbers.toWords("21st"))
        assertEquals("nineteen ninety-nine", GsvNumbers.toWords("1999", andword = "", zero = "oh", group = 2).replace(", ", " "))
        assertEquals("1st", GsvNumbers.ordinal("1"))
        assertEquals("112th", GsvNumbers.ordinal("112"))
        assertEquals("third", GsvNumbers.ordinal("three"))
    }

    @Test
    fun hugeNumbersDoNotStopTheReply() {
        val out = GsvNormalize.normalize("Call 1234567890123456789012345678901234567890 now.")
        assertTrue(out, out.startsWith("Call one two three"))
    }

    @Test
    fun titleCaseIsPythons() {
        assertTrue(GsvEnglish.isTitle("Johnny"))
        assertTrue(!GsvEnglish.isTitle("Johnny's"))
        assertTrue(!GsvEnglish.isTitle("McDonald"))
        assertTrue(!GsvEnglish.isTitle("johnny"))
    }
}
