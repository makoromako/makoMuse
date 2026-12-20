package io.github.nanomuse.ui.net

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R
import io.github.nanomuse.net.MakoAgentProxy
import io.github.nanomuse.ui.home.MuseTones
import io.github.nanomuse.ui.muse.MuseCaption
import io.github.nanomuse.ui.muse.MuseCard
import io.github.nanomuse.ui.muse.MuseGap
import io.github.nanomuse.ui.muse.MuseRow
import io.github.nanomuse.ui.muse.MuseRowDivider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * makoMuse: the agent's proxy on Settings → Proxy ([MakoAgentProxy]): a switch, HTTP or
 * SOCKS5, the address and sign-in (typed, or pasted as one line from the provider's page), and
 * a Test row that shows which address websites see and sets the status dot.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MakoAgentProxySection() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var cfg by remember { mutableStateOf(MakoAgentProxy.Config()) }
    var loaded by remember { mutableStateOf(false) }
    var portText by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var noteOk by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        // the password's file goes through the keystore: off the main thread
        val saved = withContext(Dispatchers.IO) { MakoAgentProxy.config(context) }
        cfg = saved
        portText = if (saved.port > 0) saved.port.toString() else ""
        loaded = true
    }

    fun persist(next: MakoAgentProxy.Config) {
        cfg = next
        if (loaded) MakoAgentProxy.save(context, next)
    }

    fun paste() {
        val text = clipboard.getText()?.text.orEmpty()
        val parsed = MakoAgentProxy.parseLine(text)
        if (parsed == null) {
            note = context.getString(R.string.mk_proxy_paste_failed)
            noteOk = false
            return
        }
        portText = parsed.port.toString()
        persist(
            cfg.copy(
                kind = parsed.kind ?: cfg.kind,
                host = parsed.host,
                port = parsed.port,
                user = parsed.user,
                password = parsed.password,
            ),
        )
        note = context.getString(R.string.mk_proxy_pasted, parsed.host, parsed.port)
        noteOk = true
    }

    fun check() {
        if (checking) return
        val probe = cfg
        if (probe.host.isBlank() || probe.port !in 1..65535) {
            note = context.getString(R.string.nm_network_invalid)
            noteOk = false
            return
        }
        checking = true
        note = null
        io.github.nanomuse.net.MakoProxyStatus.checking()
        scope.launch {
            val r = MakoAgentProxy.check(probe)
            io.github.nanomuse.net.MakoProxyStatus.record(r.ok) // the dot here and on Settings
            noteOk = r.ok
            note = if (r.ok) {
                context.getString(R.string.mk_proxy_check_ok, r.ip, r.millis)
            } else {
                context.getString(R.string.mk_proxy_check_failed, r.problem ?: "")
            }
            checking = false
        }
    }

    val shown = io.github.nanomuse.net.rememberProxyShown()
    MuseCaption(stringResource(R.string.mk_proxy_section))
    MuseCard {
        MuseRow(
            title = stringResource(R.string.nm_network_proxy_switch),
            chevron = false,
            onClick = { persist(cfg.copy(enabled = !cfg.enabled)) },
            trailing = { Switch(checked = cfg.enabled, enabled = loaded, onCheckedChange = { persist(cfg.copy(enabled = it)) }) },
        )
        MuseRowDivider(inset = 16.dp)
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                MakoAgentProxy.Kind.entries.forEachIndexed { i, kind ->
                    SegmentedButton(
                        selected = cfg.kind == kind,
                        onClick = { persist(cfg.copy(kind = kind)) },
                        shape = SegmentedButtonDefaults.itemShape(index = i, count = MakoAgentProxy.Kind.entries.size),
                    ) { Text(if (kind == MakoAgentProxy.Kind.HTTP) "HTTP" else "SOCKS5") }
                }
            }
            MuseGap(10.dp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = cfg.host,
                    onValueChange = { persist(cfg.copy(host = it.trim())) },
                    label = { Text(stringResource(R.string.nm_network_host)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                OutlinedTextField(
                    value = portText,
                    onValueChange = { t ->
                        val digits = t.filter(Char::isDigit).take(5)
                        portText = digits
                        persist(cfg.copy(port = digits.toIntOrNull() ?: 0))
                    },
                    label = { Text(stringResource(R.string.nm_network_port)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.width(104.dp),
                )
            }
            MuseGap(10.dp)
            OutlinedTextField(
                value = cfg.user,
                onValueChange = { persist(cfg.copy(user = it)) },
                label = { Text(stringResource(R.string.nm_network_user)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            MuseGap(10.dp)
            OutlinedTextField(
                value = cfg.password,
                onValueChange = { persist(cfg.copy(password = it)) },
                label = { Text(stringResource(R.string.nm_network_password)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        MuseRowDivider(inset = 16.dp)
        MuseRow(
            title = stringResource(R.string.mk_proxy_paste),
            value = stringResource(R.string.mk_proxy_paste_hint),
            chevron = false,
            titleColor = MuseTones.action,
            onClick = { paste() },
        )
        MuseRowDivider(inset = 16.dp)
        MuseRow(
            title = stringResource(R.string.nm_network_test),
            value = if (checking) null else shown?.let { stringResource(io.github.nanomuse.net.proxyLabel(it)) } ?: stringResource(R.string.mk_proxy_check_hint),
            chevron = false,
            titleColor = MuseTones.action,
            onClick = { check() },
            trailing = {
                if (checking) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else if (shown != null) {
                    // the Relay dot's rules: green, then yellow, red when it failed, grey when old
                    io.github.nanomuse.cloud.RelayStatusDot(shown, Modifier.padding(start = 2.dp, end = 6.dp), labelRes = io.github.nanomuse.net.proxyLabel(shown))
                }
            },
        )
        note?.let { n ->
            Text(
                n,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = if (noteOk) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            )
        }
    }
    MuseCaption(stringResource(R.string.mk_proxy_caption))
    MuseGap(16.dp)
}
