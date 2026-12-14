package io.github.nanomuse.cloud

import io.github.nanomuse.cloud.MakoRelayStatus.Result
import io.github.nanomuse.cloud.MakoRelayStatus.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** makoMuse: the relay dot is grey until checked, then fades by the clock. */
class MakoRelayStatusTest {
    private val min = 60_000L
    private val at = 1_000_000_000L

    @Test
    fun grey_until_checked() {
        MakoRelayStatus.reset()
        assertEquals(State.NOT_CHECKED, MakoRelayStatus.result.value.state)
        assertEquals(RelayShade.GREY, relayShade(MakoRelayStatus.result.value, at))
    }

    @Test
    fun a_good_answer_fades_green_yellow_grey() {
        val r = Result(State.ONLINE, at)
        assertEquals(RelayShade.GREEN, relayShade(r, at + 4 * min))
        assertEquals(RelayShade.YELLOW, relayShade(r, at + 5 * min))
        assertEquals(RelayShade.YELLOW, relayShade(r, at + 29 * min))
        assertEquals(RelayShade.GREY, relayShade(r, at + 30 * min))
        assertEquals(at + 5 * min, nextShadeChange(r, at))
        assertEquals(at + 30 * min, nextShadeChange(r, at + 6 * min))
        assertNull(nextShadeChange(r, at + 31 * min))
    }

    @Test
    fun a_failed_answer_is_red_for_30_minutes() {
        val r = Result(State.OFFLINE, at)
        assertEquals(RelayShade.RED, relayShade(r, at + 29 * min))
        assertEquals(RelayShade.GREY, relayShade(r, at + 30 * min))
    }
}
