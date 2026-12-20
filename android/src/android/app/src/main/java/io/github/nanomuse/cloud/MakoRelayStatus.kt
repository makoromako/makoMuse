package io.github.nanomuse.cloud

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.openminis.app.R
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
 * makoMuse: whether your relay answered the last time you asked. Nothing is asked on its own:
 * the dot is grey until *Check* on the Relay page asks `GET <relay>/healthz`; how the answer
 * fades with time is [relayShade]. The answer lasts until the next check or until the app closes.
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

/**
 * makoMuse: what the dot shows for a check as it ages. A good answer is green for 5 minutes,
 * yellow until 30, then grey; a failed one is red until 30 minutes, then grey. Grey also before
 * any check and while one runs. A new check starts the clock again.
 */
enum class RelayShade { GREEN, YELLOW, RED, GREY }

const val RELAY_FRESH_MS = 5 * 60_000L
const val RELAY_STALE_MS = 30 * 60_000L

fun relayShade(result: MakoRelayStatus.Result, now: Long): RelayShade {
    val age = now - result.at
    return when (result.state) {
        MakoRelayStatus.State.ONLINE -> when {
            age < RELAY_FRESH_MS -> RelayShade.GREEN
            age < RELAY_STALE_MS -> RelayShade.YELLOW
            else -> RelayShade.GREY
        }
        MakoRelayStatus.State.OFFLINE -> if (age < RELAY_STALE_MS) RelayShade.RED else RelayShade.GREY
        MakoRelayStatus.State.NOT_CHECKED, MakoRelayStatus.State.CHECKING -> RelayShade.GREY
    }
}

/** When [relayShade] next changes for [result], or null when it will not change by itself. */
fun nextShadeChange(result: MakoRelayStatus.Result, now: Long): Long? {
    val edges = when (result.state) {
        MakoRelayStatus.State.ONLINE -> listOf(result.at + RELAY_FRESH_MS, result.at + RELAY_STALE_MS)
        MakoRelayStatus.State.OFFLINE -> listOf(result.at + RELAY_STALE_MS)
        else -> emptyList()
    }
    return edges.firstOrNull { it > now }
}

/** The last check and the shade it shows now. */
data class RelayShown(val result: MakoRelayStatus.Result, val shade: RelayShade)

/**
 * makoMuse: the last check's result and its shade while signed in; null when signed out. Asks
 * the relay nothing: the shade moves on its own at 5 and 30 minutes, by the clock alone.
 */
@Composable
fun rememberRelayShown(): RelayShown? {
    val context = LocalContext.current
    val signedIn by NanoMuseCloud.signedIn(context).collectAsState()
    val result by MakoRelayStatus.result.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // timers pause while the phone sleeps, so coming back to the screen reads the clock again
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
    return if (signedIn == true) RelayShown(result, relayShade(result, now)) else null
}

/** makoMuse: the dot itself, in the colour [relayShade] gives, named for TalkBack. */
@Composable
fun RelayStatusDot(shown: RelayShown, modifier: Modifier = Modifier, size: Dp = 8.dp, labelRes: Int = relayLabel(shown)) {
    val color = when (shown.shade) {
        RelayShade.GREEN -> Color(0xFF34C759)
        RelayShade.YELLOW -> Color(0xFFFFB800)
        RelayShade.RED -> Color(0xFFFF3B30)
        RelayShade.GREY -> MaterialTheme.colorScheme.outlineVariant
    }
    val label = stringResource(labelRes)
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(color)
            .semantics { contentDescription = label },
    )
}

/** The words beside the dot on the Relay page. */
fun relayLabel(shown: RelayShown): Int = when {
    shown.result.state == MakoRelayStatus.State.CHECKING -> R.string.mk_relay_checking
    shown.shade == RelayShade.GREEN -> R.string.mk_relay_online
    shown.shade == RelayShade.YELLOW -> R.string.mk_relay_online_earlier
    shown.shade == RelayShade.RED -> R.string.mk_relay_offline
    shown.result.state == MakoRelayStatus.State.NOT_CHECKED -> R.string.mk_relay_not_checked
    else -> R.string.mk_relay_stale
}
