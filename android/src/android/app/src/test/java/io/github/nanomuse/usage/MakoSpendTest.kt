package io.github.nanomuse.usage

import com.openminis.app.provider.ModelsDevApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** makoMuse: the Usage page's windows, buckets and price lookup. */
class MakoSpendTest {

    private val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
    private val hour = 3_600_000L
    private val day = 24 * hour
    // a weekday, 15:30 UTC
    private val now = 1_765_639_800_000L

    private fun use(at: Long, model: String = "m", input: Long = 1000, output: Long = 100, cacheRead: Long = 0) =
        MakoSpend.Use(at, model, "openAI", input, output, cacheRead, 0)

    @Test
    fun cost_uses_input_price_for_cache_when_none_listed() {
        val p = MakoSpend.Price(input = 2.0, output = 10.0)
        val u = MakoSpend.Use(0, "m", null, input = 1_000_000, output = 500_000, cacheRead = 1_000_000, cacheWrite = 0)
        assertEquals(2.0 + 2.0 + 5.0, p.usd(u), 1e-9)
        val withCache = p.copy(cacheRead = 0.2)
        assertEquals(2.0 + 0.2 + 5.0, withCache.usd(u), 1e-9)
    }

    @Test
    fun windows_and_buckets() {
        val uses = listOf(
            use(now - hour / 2), // this hour
            use(now - 3 * hour), // today
            use(now - 2 * day), // this week
            use(now - 30 * day), // all time only
        )
        val s = MakoSpend.summarize(uses, { MakoSpend.Price(1.0, 1.0) }, now, utc)
        assertEquals(2, s.day.replies)
        assertEquals(3, s.week.replies)
        assertEquals(4, s.all.replies)
        assertEquals(24, s.hours.size)
        assertEquals(1, s.hours.last().totals.replies)
        assertEquals(7, s.days.size)
        assertEquals(2, s.days.last().totals.replies) // both today
        assertEquals(1, s.days[4].totals.replies) // two days back
        assertEquals(4 * 1100 / 1e6, s.all.usd, 1e-12)
    }

    @Test
    fun unpriced_models_are_counted_but_not_spent() {
        val s = MakoSpend.summarize(
            listOf(use(now - hour, "a"), use(now - hour, "b")),
            { if (it.modelId == "a") MakoSpend.Price(1.0, 1.0) else null },
            now, utc,
        )
        assertEquals(2, s.day.replies)
        assertEquals(1, s.day.priced)
        assertEquals(setOf("b"), s.unpriced)
    }

    private fun entry(id: String, input: Double?, output: Double?) = ModelsDevApi.ModelDevEntry(
        id, null, null, null, null, null, null, null, null, null, releaseDate = null,
        outputCost = output, inputCost = input,
    )

    @Test
    fun price_comes_from_the_provider_the_model_is_served_by() {
        val registry = mapOf(
            "deepseek" to ModelsDevApi.ProviderEntry("deepseek", "DeepSeek", "https://api.deepseek.com", mapOf("deepseek-chat" to entry("deepseek-chat", 0.27, 1.1))),
            "openrouter" to ModelsDevApi.ProviderEntry("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", mapOf("deepseek/deepseek-chat" to entry("deepseek/deepseek-chat", 0.3, 1.2))),
        )
        val book = MakoSpend.PriceBook(registry, mapOf("deepseek-chat" to "api.deepseek.com"))
        assertEquals(0.27, book.price(use(0, "deepseek-chat"))!!.input!!, 1e-9)
        // an OpenRouter reply finds its own listing by type
        val or = MakoSpend.Use(0, "deepseek/deepseek-chat", "openRouter", 1, 1, 0, 0)
        assertEquals(0.3, book.price(or)!!.input!!, 1e-9)
        assertNull(book.price(use(0, "nobody-lists-this")))
    }

    @Test
    fun usd_format() {
        assertEquals("$0.00", MakoSpend.usd(0.0))
        assertEquals("$0.042", MakoSpend.usd(0.0421))
        assertEquals("$3.10", MakoSpend.usd(3.1))
        assertEquals("$1,250", MakoSpend.usd(1250.0))
        assertTrue(MakoSpend.usd(0.0002).startsWith("<"))
    }

    @Test
    fun host_of_base_urls() {
        assertEquals("api.deepseek.com", MakoSpend.host("https://api.deepseek.com/v1"))
        assertEquals("openrouter.ai", MakoSpend.host("openrouter.ai/api/v1"))
        assertNull(MakoSpend.host(null))
        assertNull(MakoSpend.host(" "))
    }
}
