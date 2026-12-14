package io.github.nanomuse.cloud

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * makoMuse: whether your relay answered the last time you asked. Nothing is asked on its own:
 * the dot is grey until *Check* on the Relay page asks `GET <relay>/healthz`, then green or red
 * until the next check (or until the app is closed).
 */
object MakoRelayStatus {

    enum class State { NOT_CHECKED, CHECKING, ONLINE, OFFLINE }

    /** One answer: the state and when it came (ms; 0 before any check). */
    data class Result(val state: State, val at: Long = 0L)

    private val _result = MutableStateFlow(Result(State.NOT_CHECKED))
    val result: StateFlow<Result> = _result.asStateFlow()

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    /** Asks `<relay>/healthz` once and records the answer. */
    suspend fun check(baseUrl: String): State {
        _result.value = Result(State.CHECKING, _result.value.at)
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url(baseUrl.trimEnd('/') + "/healthz").get().build()
                client.newCall(req).execute().use { it.isSuccessful }
            }.getOrDefault(false)
        }
        val state = if (ok) State.ONLINE else State.OFFLINE
        _result.value = Result(state, System.currentTimeMillis())
        return state
    }

    /** Forgets the last answer (a new relay address or a sign-out makes it stale). */
    fun reset() { _result.value = Result(State.NOT_CHECKED) }
}

/** makoMuse: the last check's result while signed in; null when signed out. Asks nothing. */
@Composable
fun rememberRelayResult(): MakoRelayStatus.Result? {
    val context = LocalContext.current
    val signedIn by NanoMuseCloud.signedIn(context).collectAsState()
    val result by MakoRelayStatus.result.collectAsState()
    return if (signedIn == true) result else null
}

/** makoMuse: green when the last check reached the relay, red when it did not, grey otherwise. */
@Composable
fun RelayStatusDot(state: MakoRelayStatus.State, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    val color = when (state) {
        MakoRelayStatus.State.ONLINE -> Color(0xFF34C759)
        MakoRelayStatus.State.OFFLINE -> Color(0xFFFF3B30)
        MakoRelayStatus.State.NOT_CHECKED, MakoRelayStatus.State.CHECKING -> MaterialTheme.colorScheme.outlineVariant
    }
    val label = stringResource(relayStateLabel(state))
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(color)
            .semantics { contentDescription = label },
    )
}

fun relayStateLabel(state: MakoRelayStatus.State): Int = when (state) {
    MakoRelayStatus.State.ONLINE -> R.string.mk_relay_online
    MakoRelayStatus.State.OFFLINE -> R.string.mk_relay_offline
    MakoRelayStatus.State.CHECKING -> R.string.mk_relay_checking
    MakoRelayStatus.State.NOT_CHECKED -> R.string.mk_relay_not_checked
}
