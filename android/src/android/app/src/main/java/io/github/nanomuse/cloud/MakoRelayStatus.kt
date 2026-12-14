package io.github.nanomuse.cloud

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import io.github.nanomuse.hub.Hub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * makoMuse: whether your relay can be reached, for the green or red dot shown while signed in.
 * The Hub's open socket already says yes; without it, `GET /healthz` is asked every 15 seconds
 * while a dot is on screen (every minute once it answers).
 */
object MakoRelayStatus {

    enum class State { CHECKING, ONLINE, OFFLINE }

    private val _reachable = MutableStateFlow<Boolean?>(null)
    /** The last answer from the relay; null before the first one. Shared by every dot. */
    val reachable: StateFlow<Boolean?> = _reachable.asStateFlow()

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    /** Asks `<relay>/healthz` and records the answer. */
    suspend fun probe(baseUrl: String): Boolean {
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url(baseUrl.trimEnd('/') + "/healthz").get().build()
                client.newCall(req).execute().use { it.isSuccessful }
            }.getOrDefault(false)
        }
        _reachable.value = ok
        return ok
    }

    fun state(hubConnected: Boolean, reachable: Boolean?): State = when {
        hubConnected || reachable == true -> State.ONLINE
        reachable == null -> State.CHECKING
        else -> State.OFFLINE
    }
}

/** makoMuse: the relay's state while signed in, kept fresh while on screen; null when signed out. */
@Composable
fun rememberRelayState(): MakoRelayStatus.State? {
    val context = LocalContext.current
    val signedIn by NanoMuseCloud.signedIn(context).collectAsState()
    val hubConnected by Hub.connected.collectAsState()
    val reachable by MakoRelayStatus.reachable.collectAsState()
    LaunchedEffect(signedIn, hubConnected) {
        if (signedIn != true || hubConnected) return@LaunchedEffect
        while (true) {
            val ok = MakoRelayStatus.probe(NanoMuseCloud.baseUrl(context))
            delay(if (ok) 60_000L else 15_000L)
        }
    }
    return if (signedIn == true) MakoRelayStatus.state(hubConnected, reachable) else null
}

/** makoMuse: green when the relay answers, red when it cannot be reached, grey while checking. */
@Composable
fun RelayStatusDot(state: MakoRelayStatus.State, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    val color = when (state) {
        MakoRelayStatus.State.ONLINE -> Color(0xFF34C759)
        MakoRelayStatus.State.OFFLINE -> Color(0xFFFF3B30)
        MakoRelayStatus.State.CHECKING -> MaterialTheme.colorScheme.outlineVariant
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
}
