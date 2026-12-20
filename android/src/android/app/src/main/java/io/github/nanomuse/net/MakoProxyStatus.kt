package io.github.nanomuse.net

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.openminis.app.R
import io.github.nanomuse.cloud.MakoRelayStatus
import io.github.nanomuse.cloud.RelayShade
import io.github.nanomuse.cloud.RelayShown
import io.github.nanomuse.cloud.nextShadeChange
import io.github.nanomuse.cloud.relayShade
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * makoMuse: whether the agent's proxy worked the last time *Test* on Settings → Proxy tried it,
 * with the Relay dot's rules ([relayShade]): green for 5 minutes after a good answer, yellow until
 * 30, red for 30 minutes after a failed one, grey before any test and once an answer is old.
 * Nothing is tried on its own; a change of address, kind or sign-in forgets the answer.
 */
object MakoProxyStatus {
    private val _result = MutableStateFlow(MakoRelayStatus.Result(MakoRelayStatus.State.NOT_CHECKED))
    val result: StateFlow<MakoRelayStatus.Result> = _result.asStateFlow()

    fun checking() {
        _result.value = MakoRelayStatus.Result(MakoRelayStatus.State.CHECKING, _result.value.at)
    }

    fun record(ok: Boolean) {
        val state = if (ok) MakoRelayStatus.State.ONLINE else MakoRelayStatus.State.OFFLINE
        _result.value = MakoRelayStatus.Result(state, System.currentTimeMillis())
    }

    fun reset() {
        _result.value = MakoRelayStatus.Result(MakoRelayStatus.State.NOT_CHECKED)
    }
}

/** The last test and the shade it shows now, while the proxy is switched on; null while it is off. */
@Composable
fun rememberProxyShown(): RelayShown? {
    val cfg by MakoAgentProxy.shown.collectAsState()
    val result by MakoProxyStatus.result.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) now = System.currentTimeMillis() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(result) {
        now = System.currentTimeMillis()
        while (true) {
            val next = nextShadeChange(result, now) ?: break
            delay((next - System.currentTimeMillis()).coerceAtLeast(0L) + 500L)
            now = System.currentTimeMillis()
        }
    }
    return if (cfg.enabled) RelayShown(result, relayShade(result, now)) else null
}

/** The words for the proxy's dot (TalkBack, and beside it on the Proxy page). */
fun proxyLabel(shown: RelayShown): Int = when {
    shown.result.state == MakoRelayStatus.State.CHECKING -> R.string.mk_proxy_status_checking
    shown.shade == RelayShade.GREEN -> R.string.mk_proxy_status_ok
    shown.shade == RelayShade.YELLOW -> R.string.mk_proxy_status_ok_earlier
    shown.shade == RelayShade.RED -> R.string.mk_proxy_status_failed
    shown.result.state == MakoRelayStatus.State.NOT_CHECKED -> R.string.mk_relay_not_checked
    else -> R.string.mk_relay_stale
}
