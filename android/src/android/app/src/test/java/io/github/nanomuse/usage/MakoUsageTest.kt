package io.github.nanomuse.usage

import io.github.nanomuse.usage.MakoUsage.value
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** makoMuse: the Usage page's windows and buckets. */
class MakoUsageTest {

    private val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
    private val hour = 3_600_000L
    private val day = 24 * hour
    // a weekday, 15:30 UTC
    private val now = 1_765_639_800_000L

    private fun use(at: Long, input: Long = 1000, output: Long = 100, cacheRead: Long = 0) =
        MakoUsage.Use(at, input, output, cacheRead, 0)

    @Test
    fun windows_and_buckets() {
        val uses = listOf(
            use(now - hour / 2), // this hour
            use(now - 3 * hour), // today
            use(now - 2 * day), // this week
            use(now - 30 * day), // all time only
        )
        val s = MakoUsage.summarize(uses, now, utc)
        assertEquals(2, s.day.replies)
        assertEquals(3, s.week.replies)
        assertEquals(4, s.all.replies)
        assertEquals(24, s.hours.size)
        assertEquals(1, s.hours.last().totals.replies)
        assertEquals(7, s.days.size)
        assertEquals(2, s.days.last().totals.replies) // both today
        assertEquals(1, s.days[4].totals.replies) // two days back
        assertEquals(400L, s.all.output)
    }

    @Test
    fun input_counts_cache_reads() {
        val s = MakoUsage.summarize(listOf(use(now - hour, input = 100, cacheRead = 900)), now, utc)
        assertEquals(1000L, s.day.value(MakoUsage.Metric.INPUT))
        assertEquals(900L, s.day.value(MakoUsage.Metric.CACHE))
    }
}
