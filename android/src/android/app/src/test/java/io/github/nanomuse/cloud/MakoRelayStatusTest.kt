package io.github.nanomuse.cloud

import io.github.nanomuse.cloud.MakoRelayStatus.State
import org.junit.Assert.assertEquals
import org.junit.Test

/** makoMuse: the relay dot stays grey until a check is made. */
class MakoRelayStatusTest {
    @Test
    fun grey_until_checked() {
        MakoRelayStatus.reset()
        assertEquals(State.NOT_CHECKED, MakoRelayStatus.result.value.state)
        assertEquals(0L, MakoRelayStatus.result.value.at)
    }
}
