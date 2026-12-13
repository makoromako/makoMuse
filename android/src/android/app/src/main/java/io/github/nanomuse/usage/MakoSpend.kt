package io.github.nanomuse.usage

import com.openminis.app.data.db.UsageRecord
import com.openminis.app.provider.ModelsDevApi
import org.json.JSONObject
import java.util.Calendar

/**
 * makoMuse: the numbers behind the Usage page's trends and spend. Pure: no Android, no I/O, so
 * the arithmetic is unit tested.
 */
object MakoSpend {

    /** One reply's tokens, read from a usage row. */
    data class Use(
        val createdAt: Long,
        val modelId: String?,
        val providerType: String?,
        val input: Long,
        val output: Long,
        val cacheRead: Long,
        val cacheWrite: Long,
    )

    /** USD per million tokens. A missing cache price falls back to the input price. */
    data class Price(
        val input: Double?,
        val output: Double?,
        val cacheRead: Double? = null,
        val cacheWrite: Double? = null,
    ) {
        fun usd(u: Use): Double {
            val i = input ?: 0.0
            return (u.input * i + u.cacheRead * (cacheRead ?: i) + u.cacheWrite * (cacheWrite ?: i) +
                u.output * (output ?: 0.0)) / 1_000_000.0
        }
    }

    /** What one window (the last day, the last week, all time) adds up to. */
    data class Totals(
        val input: Long = 0,
        val output: Long = 0,
        val cacheRead: Long = 0,
        val cacheWrite: Long = 0,
        /** Estimated USD over the replies whose model has a price. */
        val usd: Double = 0.0,
        /** Replies counted in [usd]; the rest had no price. */
        val priced: Int = 0,
        val replies: Int = 0,
    ) {
        operator fun plus(o: Totals) = Totals(
            input + o.input, output + o.output, cacheRead + o.cacheRead, cacheWrite + o.cacheWrite,
            usd + o.usd, priced + o.priced, replies + o.replies,
        )
    }

    enum class Metric { INPUT, OUTPUT, CACHE, SPEND }

    fun Totals.value(m: Metric): Double = when (m) {
        Metric.INPUT -> input.toDouble()
        Metric.OUTPUT -> output.toDouble()
        Metric.CACHE -> cacheRead.toDouble()
        Metric.SPEND -> usd
    }

    /** One point of a trend: the bucket's start (ms) and what it adds up to. */
    data class Point(val start: Long, val totals: Totals)

    data class Summary(
        val day: Totals,
        val week: Totals,
        val all: Totals,
        /** 24 hourly buckets ending now, oldest first. */
        val hours: List<Point>,
        /** 7 calendar days ending today (local time), oldest first. */
        val days: List<Point>,
        /** Models seen with no price; their tokens are counted, their cost is not. */
        val unpriced: Set<String>,
    )

    /** Reads one usage row; null when its JSON is unreadable. */
    fun use(r: UsageRecord): Use? {
        val j = try { JSONObject(r.tokenUsage) } catch (_: Exception) { return null }
        return Use(
            createdAt = r.createdAt,
            modelId = r.modelId,
            providerType = r.providerType,
            input = j.optLong("inputTokens", 0),
            output = j.optLong("outputTokens", 0),
            cacheRead = j.optLong("cacheReadTokens", j.optLong("cacheReadInputTokens", 0)),
            cacheWrite = j.optLong("cacheCreationTokens", j.optLong("cacheCreationInputTokens", 0)),
        )
    }

    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR

    fun summarize(uses: List<Use>, price: (Use) -> Price?, now: Long, calendar: Calendar = Calendar.getInstance()): Summary {
        val hourStart = now - 24 * HOUR
        calendar.timeInMillis = now
        calendar.set(Calendar.HOUR_OF_DAY, 0); calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0); calendar.set(Calendar.MILLISECOND, 0)
        val dayStarts = LongArray(7)
        for (i in 6 downTo 0) {
            dayStarts[i] = calendar.timeInMillis
            calendar.add(Calendar.DAY_OF_MONTH, -1)
        }
        val hours = Array(24) { Totals() }
        val days = Array(7) { Totals() }
        var day = Totals(); var week = Totals(); var all = Totals()
        val unpriced = linkedSetOf<String>()
        for (u in uses) {
            val p = price(u)
            if (p == null) unpriced += (u.modelId ?: "unknown")
            val t = Totals(u.input, u.output, u.cacheRead, u.cacheWrite, p?.usd(u) ?: 0.0, if (p != null) 1 else 0, 1)
            all += t
            if (u.createdAt > now) continue
            if (u.createdAt >= now - 7 * DAY) week += t
            if (u.createdAt >= hourStart) {
                day += t
                val h = ((u.createdAt - hourStart) / HOUR).toInt().coerceIn(0, 23)
                hours[h] = hours[h] + t
            }
            val d = dayStarts.indexOfLast { u.createdAt >= it }
            if (d >= 0) days[d] = days[d] + t
        }
        return Summary(
            day, week, all,
            hours = hours.mapIndexed { i, t -> Point(hourStart + i * HOUR, t) },
            days = days.mapIndexed { i, t -> Point(dayStarts[i], t) },
            unpriced = unpriced,
        )
    }

    // -- prices -----------------------------------------------------------------------------

    /** models.dev providers that list no `api` URL, by the host their API answers on. */
    private val KNOWN_HOSTS = mapOf(
        "api.openai.com" to "openai",
        "api.anthropic.com" to "anthropic",
        "generativelanguage.googleapis.com" to "google",
        "api.x.ai" to "xai",
        "api.deepinfra.com" to "deepinfra",
    )

    /** The app's provider types, as models.dev names the same provider. */
    private val TYPE_TO_CATALOGUE = mapOf(
        "openRouter" to "openrouter",
        "openAI" to "openai",
        "openAIResponses" to "openai",
        "anthropic" to "anthropic",
        "gemini" to "google",
        "xAI" to "xai",
        "kimiCode" to "kimi-for-coding",
    )

    fun host(url: String?): String? = url?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { runCatching { java.net.URI(if ("://" in it) it else "https://$it").host }.getOrNull() }
        ?.lowercase()

    /**
     * Finds a price for each reply's model: first at the provider the configured model is served
     * by (matched by API host), then at the catalogue's entry for the reply's provider type, then
     * at any provider that lists the same model id.
     *
     * @param routes model id to the API host of the provider configured for it
     */
    class PriceBook(
        private val registry: Map<String, ModelsDevApi.ProviderEntry>,
        private val routes: Map<String, String>,
    ) {
        private val byHost: Map<String, List<ModelsDevApi.ProviderEntry>> = buildMap<String, MutableList<ModelsDevApi.ProviderEntry>> {
            for (p in registry.values) host(p.api)?.let { getOrPut(it) { mutableListOf() } += p }
            for ((h, id) in KNOWN_HOSTS) registry[id]?.let { getOrPut(h) { mutableListOf() } += it }
        }
        private val cache = HashMap<Pair<String?, String?>, Price?>()

        fun price(u: Use): Price? {
            val id = u.modelId ?: return null
            return cache.getOrPut(id to u.providerType) { find(id, u.providerType) }
        }

        private fun find(id: String, type: String?): Price? {
            routes[id]?.let { h -> byHost[h]?.firstNotNullOfOrNull { priceIn(it, id) }?.let { return it } }
            TYPE_TO_CATALOGUE[type]?.let { registry[it] }?.let { p -> priceIn(p, id)?.let { return it } }
            return registry.values.firstNotNullOfOrNull { p -> p.models[id]?.let(::priceOf) }
        }

        private fun priceIn(p: ModelsDevApi.ProviderEntry, id: String): Price? {
            val m = p.models[id]
                ?: p.models[id.substringAfter('/')]
                ?: p.models.values.firstOrNull { it.id.equals(id, ignoreCase = true) }
            return m?.let(::priceOf)
        }

        private fun priceOf(m: ModelsDevApi.ModelDevEntry): Price? =
            if (m.inputCost == null && m.outputCost == null) null
            else Price(m.inputCost, m.outputCost, m.cacheReadCost, m.cacheWriteCost)
    }

    /** "$0.042", "$3.10", "$120". */
    fun usd(v: Double): String = when {
        v >= 100 -> "$" + String.format(java.util.Locale.US, "%,.0f", v)
        v >= 1 || v == 0.0 -> "$" + String.format(java.util.Locale.US, "%.2f", v)
        v < 0.001 -> "<$0.001"
        else -> "$" + String.format(java.util.Locale.US, "%.3f", v)
    }
}
