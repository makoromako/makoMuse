package io.github.nanomuse.cloud

import io.github.nanomuse.cloud.MakoRelayStatus.State
import org.junit.Assert.assertEquals
import org.junit.Test

/** makoMuse: which colour the relay dot shows. */
class MakoRelayStatusTest {
    @Test
    fun an_open_hub_socket_is_enough() = assertEquals(State.ONLINE, MakoRelayStatus.state(hubConnected = true, reachable = false))

    @Test
    fun healthz_decides_without_the_hub() {
        assertEquals(State.ONLINE, MakoRelayStatus.state(hubConnected = false, reachable = true))
        assertEquals(State.OFFLINE, MakoRelayStatus.state(hubConnected = false, reachable = false))
        assertEquals(State.CHECKING, MakoRelayStatus.state(hubConnected = false, reachable = null))
    }
}
