package io.github.nanomuse.net

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.openminis.app.sandbox.ExecutionCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URLDecoder
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * makoMuse: Settings → Network → *Proxy for the agent's web traffic*. One HTTP or SOCKS5 proxy,
 * with an optional user name and password, for what the agent does on the web: the in-app
 * browser (`browser_use`, links opened in the app) and every command in the sandbox that reads
 * `http_proxy` (curl, wget, pip, git, Python). Model requests, the relay, Tailscale addresses
 * and the local network do not go through it.
 *
 * Both are pointed at [MakoProxyForwarder] on 127.0.0.1, which signs in to the proxy, so the
 * password stays out of the agent's shell. While the switch is on, traffic that cannot go
 * through the proxy fails with the reason instead of going out directly.
 *
 * Kept on this phone only: the password in its own encrypted file, the rest in plain prefs.
 */
object MakoAgentProxy {
    private const val TAG = "MakoAgentProxy"

    enum class Kind { HTTP, SOCKS5 }

    data class Config(
        val enabled: Boolean = false,
        val kind: Kind = Kind.HTTP,
        val host: String = "",
        val port: Int = 0,
        val user: String = "",
        val password: String = "",
    ) {
        val usable: Boolean get() = enabled && host.isNotBlank() && port in 1..65535
        val hasCredentials: Boolean get() = user.isNotBlank()
        val address: String get() = if (host.contains(':') && !host.startsWith("[")) "[$host]:$port" else "$host:$port"
    }

    /** What goes straight out, in the sandbox's `no_proxy` (curl's list form). */
    const val NO_PROXY = "localhost,127.0.0.1,::1,.ts.net,.local,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,100.64.0.0/10"

    /** The same for the in-app browser, in Chromium's bypass rule form. */
    private val BYPASS = listOf(
        "localhost", "127.0.0.1", "[::1]", "*.ts.net", "*.local",
        "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10",
    )

    private const val PREFS = "mako_agent_proxy"
    private const val SECRETS = "mako_agent_proxy_secrets"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_KIND = "kind"
    private const val KEY_HOST = "host"
    private const val KEY_PORT = "port"
    private const val KEY_USER = "user"
    private const val KEY_PASSWORD = "password"

    @Volatile private var current: Config = Config()

    private val _shown = kotlinx.coroutines.flow.MutableStateFlow(Config())
    /** The settings in force without the password, for Settings' Proxy row. */
    val shown: kotlinx.coroutines.flow.StateFlow<Config> = _shown
    @Volatile private var forwarder: MakoProxyForwarder? = null
    @Volatile private var secretsStore: SharedPreferences? = null
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun secrets(context: Context): SharedPreferences =
        secretsStore ?: synchronized(this) {
            secretsStore ?: com.openminis.app.util.EncryptedPrefsFactory
                .safeCreate(context.applicationContext, SECRETS)
                .also { secretsStore = it }
        }

    private fun settings(p: SharedPreferences): Config = Config(
        enabled = p.getBoolean(KEY_ENABLED, false),
        kind = runCatching { Kind.valueOf(p.getString(KEY_KIND, Kind.HTTP.name).orEmpty()) }.getOrDefault(Kind.HTTP),
        host = p.getString(KEY_HOST, "").orEmpty(),
        port = p.getInt(KEY_PORT, 0),
        user = p.getString(KEY_USER, "").orEmpty(),
    )

    /** The saved settings with the password (opens the encrypted file: not on the main thread at start). */
    fun config(context: Context): Config =
        settings(prefs(context)).copy(password = secrets(context).getString(KEY_PASSWORD, "").orEmpty())
            .also { current = it; _shown.value = it.copy(password = "") }

    fun save(context: Context, config: Config) {
        val clean = config.copy(host = config.host.trim(), user = config.user.trim())
        prefs(context).edit()
            .putBoolean(KEY_ENABLED, clean.enabled)
            .putString(KEY_KIND, clean.kind.name)
            .putString(KEY_HOST, clean.host)
            .putInt(KEY_PORT, clean.port)
            .putString(KEY_USER, clean.user)
            .apply()
        if (clean.password != current.password) {
            secrets(context).edit().apply {
                if (clean.password.isEmpty()) remove(KEY_PASSWORD) else putString(KEY_PASSWORD, clean.password)
            }.apply()
        }
        // a check of another address, kind or sign-in says nothing about this one
        if (clean.copy(enabled = false) != current.copy(enabled = false)) MakoProxyStatus.reset()
        current = clean
        _shown.value = clean.copy(password = "")
        refresh(context.applicationContext)
    }

    /** Starts the forwarder when the switch was left on. Call once, early, from `MinisApp.onCreate`. */
    fun init(context: Context) {
        val ctx = context.applicationContext
        current = settings(prefs(ctx))
        _shown.value = current
        refresh(ctx)
        scope.launch { runCatching { config(ctx) } }
    }

    /** The forwarder's address while the switch is on, for the sandbox's `http_proxy`. */
    fun localUrl(): String? = forwarder?.let { "http://127.0.0.1:${it.port}" }

    /** The sandbox's proxy variables while the switch is on (PRootKernel.systemProxyEnv). */
    fun shellEnv(keys: List<String>): Map<String, String>? {
        val url = localUrl() ?: return null
        return keys.associateWith { if (it.startsWith("no_", ignoreCase = true)) NO_PROXY else url }
    }

    private fun refresh(ctx: Context) {
        val on = current.enabled
        val changed = synchronized(lock) {
            when {
                on && forwarder == null -> {
                    forwarder = try {
                        MakoProxyForwarder { current }.start()
                    } catch (e: IOException) {
                        Log.w(TAG, "could not start the local forwarder: ${e.message}")
                        null
                    }
                    forwarder != null
                }
                !on && forwarder != null -> {
                    forwarder?.close()
                    forwarder = null
                    true
                }
                else -> false
            }
        }
        if (!changed) return
        val url = localUrl()
        Log.i(TAG, if (url != null) "agent web traffic goes through the proxy" else "agent web traffic goes out directly")
        browserProxy(url)
        scope.launch {
            try {
                ExecutionCoordinator.broadcastProxyChange()
            } catch (t: Throwable) {
                Log.w(TAG, "could not update the sandbox's proxy: ${t.message}")
            }
        }
    }

    /** Points every WebView in the app at [url], or back to direct when null. */
    private fun browserProxy(url: String?) {
        Handler(Looper.getMainLooper()).post {
            try {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                    Log.w(TAG, "this WebView cannot take a proxy; the in-app browser goes out directly")
                    return@post
                }
                val direct = Executor { it.run() }
                if (url == null) {
                    ProxyController.getInstance().clearProxyOverride(direct) {}
                } else {
                    val rules = ProxyConfig.Builder().addProxyRule(url)
                    BYPASS.forEach { rules.addBypassRule(it) }
                    ProxyController.getInstance().setProxyOverride(rules.build(), direct) {}
                }
            } catch (t: Throwable) {
                Log.w(TAG, "could not set the in-app browser's proxy: ${t.message}")
            }
        }
    }

    // ── a proxy line from the provider's page ───────────────────────────

    /** The parts of a pasted proxy line; [kind] is null when the line does not say. */
    data class Parsed(val kind: Kind?, val host: String, val port: Int, val user: String, val password: String)

    /**
     * Reads the usual ways a provider writes a proxy: `http://user:pass@host:port`,
     * `socks5://…`, `user:pass@host:port`, `host:port:user:pass` and `host:port`. Also takes
     * the address out of a cURL line (`curl -x http://… https://…`, `--proxy`, `-U user:pass`).
     */
    fun parseLine(text: String): Parsed? {
        val raw = text.trim()
        if (raw.isEmpty()) return null
        val words = raw.split(Regex("\\s+"))
        if (words.size > 1) {
            val i = words.indexOfFirst { it == "-x" || it == "--proxy" }
            val proxyWord = words.getOrNull(i + 1)?.takeIf { i >= 0 }?.trim('"', '\'')
                ?: words.firstOrNull { it.startsWith("--proxy=") }?.substringAfter('=')?.trim('"', '\'')
                ?: return null
            val parsed = parseLine(proxyWord) ?: return null
            val u = words.indexOfFirst { it == "-U" || it == "--proxy-user" }
            val creds = words.getOrNull(u + 1)?.takeIf { u >= 0 }?.trim('"', '\'')
            return if (creds != null && parsed.user.isEmpty()) {
                parsed.copy(user = creds.substringBefore(':'), password = creds.substringAfter(':', ""))
            } else {
                parsed
            }
        }
        var rest = raw
        var kind: Kind? = null
        val scheme = rest.substringBefore("://", "")
        if (scheme.isNotEmpty()) {
            kind = when (scheme.lowercase()) {
                "http", "https" -> Kind.HTTP
                "socks5", "socks5h", "socks" -> Kind.SOCKS5
                else -> return null
            }
            rest = rest.substringAfter("://").substringBefore('/')
        }
        val at = rest.lastIndexOf('@')
        if (at >= 0) {
            val info = rest.substring(0, at)
            val hp = MakoProxyForwarder.splitAuthority(rest.substring(at + 1), 0) ?: return null
            if (hp.second !in 1..65535 || hp.first.isBlank()) return null
            return Parsed(kind, hp.first, hp.second, decode(info.substringBefore(':')), decode(info.substringAfter(':', "")))
        }
        if (rest.startsWith("[")) {
            val hp = MakoProxyForwarder.splitAuthority(rest, 0) ?: return null
            return if (hp.second in 1..65535) Parsed(kind, hp.first, hp.second, "", "") else null
        }
        val parts = rest.split(':', limit = 4)
        val port = parts.getOrNull(1)?.toIntOrNull() ?: return null
        if (parts[0].isBlank() || port !in 1..65535) return null
        return Parsed(kind, parts[0], port, parts.getOrNull(2).orEmpty(), parts.getOrNull(3).orEmpty())
    }

    private fun decode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    // ── the Check row ───────────────────────────────────────────────────

    data class Check(val ok: Boolean, val ip: String?, val millis: Long, val problem: String?)

    /**
     * Asks api.ipify.org which address it sees, through [config] as entered (on or not), the
     * same way the agent's traffic goes: through a forwarder of its own.
     */
    suspend fun check(config: Config): Check = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val cfg = config.copy(enabled = true)
        val f = try {
            MakoProxyForwarder { cfg }.start()
        } catch (e: IOException) {
            return@withContext Check(false, null, 0, e.message)
        }
        try {
            val client = OkHttpClient.Builder()
                .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", f.port)))
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(40, TimeUnit.SECONDS)
                .build()
            client.newCall(Request.Builder().url("https://api.ipify.org?format=json").header("User-Agent", "curl/8").build()).execute().use { r ->
                val body = r.body?.string().orEmpty()
                val ms = System.currentTimeMillis() - started
                if (!r.isSuccessful) return@use Check(false, null, ms, "api.ipify.org answered HTTP ${r.code}")
                val ip = runCatching { JSONObject(body).optString("ip") }.getOrNull()?.takeIf { it.isNotBlank() }
                Check(ip != null, ip, ms, if (ip == null) "api.ipify.org gave no address" else null)
            }
        } catch (e: IOException) {
            Check(false, null, System.currentTimeMillis() - started, f.lastError ?: e.message ?: e.javaClass.simpleName)
        } finally {
            f.close()
        }
    }
}
