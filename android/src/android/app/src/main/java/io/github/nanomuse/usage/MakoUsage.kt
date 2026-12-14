package io.github.nanomuse.usage

import com.openminis.app.data.db.UsageRecord
import org.json.JSONObject
import java.util.Calendar

/**
 * makoMuse: the numbers behind the Usage page's periods and trend: tokens over the last
 * 24 hours, the last 7 days and all time. Pure: no Android, no I/O, so it is unit tested.
 */
object MakoUsage {

    /** One reply's tokens, read from a usage row. */
    data class Use(
        val createdAt: Long,
        val input: Long,
        val output: Long,
        val cacheRead: Long,
        val cacheWrite: Long,
    )

    /** What one window (an hour, a day, the last week, all time) adds up to. */
    data class Totals(
        val input: Long = 0,
        val output: Long = 0,
        val cacheRead: Long = 0,
        val cacheWrite: Long = 0,
        val replies: Int = 0,
    ) {
        operator fun plus(o: Totals) = Totals(
            input + o.input, output + o.output, cacheRead + o.cacheRead, cacheWrite + o.cacheWrite, replies + o.replies,
        )

        /** Input as the provider counted it: fresh tokens plus cache reads and writes. */
        val allInput: Long get() = input + cacheRead + cacheWrite
    }

    enum class Metric { INPUT, OUTPUT, CACHE }

    fun Totals.value(m: Metric): Long = when (m) {
        Metric.INPUT -> allInput
        Metric.OUTPUT -> output
        Metric.CACHE -> cacheRead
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
    )

    /** Reads one usage row; null when its JSON is unreadable. */
    fun use(r: UsageRecord): Use? {
        val j = try { JSONObject(r.tokenUsage) } catch (_: Exception) { return null }
        return Use(
            createdAt = r.createdAt,
            input = j.optLong("inputTokens", 0),
            output = j.optLong("outputTokens", 0),
            cacheRead = j.optLong("cacheReadTokens", j.optLong("cacheReadInputTokens", 0)),
            cacheWrite = j.optLong("cacheCreationTokens", j.optLong("cacheCreationInputTokens", 0)),
        )
    }

    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR

    fun summarize(uses: List<Use>, now: Long, calendar: Calendar = Calendar.getInstance()): Summary {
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
        for (u in uses) {
            val t = Totals(u.input, u.output, u.cacheRead, u.cacheWrite, 1)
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
        )
    }
}
