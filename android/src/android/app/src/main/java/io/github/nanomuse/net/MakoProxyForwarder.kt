package io.github.nanomuse.net

import okhttp3.Credentials
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * makoMuse: a small HTTP proxy on 127.0.0.1 that hands every connection to the proxy in
 * [MakoAgentProxy] (HTTP or SOCKS5), signing in to it on the way.
 *
 * The in-app browser and the sandbox's commands are pointed here rather than at the proxy
 * itself, for three reasons: the user name and password never reach the agent's shell (an
 * `http_proxy` with credentials in it is one `env` away), WebView cannot sign in to a SOCKS5
 * proxy, and a change of proxy needs no restart of either. Host names are passed on as names,
 * so the proxy looks them up and the phone's DNS never sees them.
 *
 * Takes `CONNECT host:port` (HTTPS and anything else tunnelled) and plain `http://` requests
 * in absolute form. When the proxy cannot be reached or refuses, the client gets a 502 with
 * the reason, never a direct connection.
 */
class MakoProxyForwarder(private val upstream: () -> MakoAgentProxy.Config) : Closeable {
    private val server = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
    private val pool: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "mako-proxy").apply { isDaemon = true }
    }

    @Volatile private var closed = false

    /** Every socket in use, so [close] ends the tunnels too and nothing keeps using the proxy. */
    private val live: MutableSet<Socket> = Collections.newSetFromMap(ConcurrentHashMap())

    /** The last reason a connection could not be handed over, for the Check row. */
    @Volatile var lastError: String? = null
        private set

    val port: Int get() = server.localPort

    fun start(): MakoProxyForwarder {
        pool.execute {
            while (!closed) {
                val client = try {
                    server.accept()
                } catch (e: IOException) {
                    if (closed) break else continue
                }
                pool.execute { handle(client) }
            }
        }
        return this
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        live.toList().forEach { runCatching { it.close() } }
        pool.shutdownNow()
    }

    private class Refused(message: String) : IOException(message)

    private fun handle(client: Socket) {
        var remote: Socket? = null
        live.add(client)
        try {
            client.soTimeout = 30_000
            val input = client.getInputStream().buffered()
            val out = client.getOutputStream()
            val head = readHead(input) ?: return
            val lines = head.split("\r\n")
            val parts = lines.first().split(' ')
            if (parts.size < 3) return fail(out, 400, "not an HTTP request")
            val method = parts[0]
            val target = parts[1]
            val cfg = upstream()
            if (!cfg.usable) return fail(out, 502, "the agent's proxy is not set up")

            if (method.equals("CONNECT", ignoreCase = true)) {
                val (host, port) = splitAuthority(target, 443) ?: return fail(out, 400, "bad CONNECT target $target")
                remote = try {
                    open(cfg, host, port)
                } catch (e: IOException) {
                    return fail(out, 502, reason(e, cfg))
                }
                out.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                out.flush()
                client.soTimeout = 0
                pipe(client, input, remote)
                return
            }

            val uri = runCatching { URI(target) }.getOrNull()
            if (uri?.scheme?.equals("http", ignoreCase = true) != true || uri.host.isNullOrBlank()) {
                return fail(out, 400, "send http:// requests in absolute form, or use CONNECT")
            }
            val headers = lines.drop(1).filter { line ->
                val name = line.substringBefore(':').trim().lowercase()
                line.isNotBlank() && name != "proxy-authorization" && name != "proxy-connection" && name != "connection" && name != "keep-alive"
            }
            val text = StringBuilder()
            remote = try {
                if (cfg.kind == MakoAgentProxy.Kind.HTTP) {
                    // the proxy takes the absolute form as it is, with our sign-in added
                    text.append(lines.first()).append("\r\n")
                    if (cfg.hasCredentials) text.append("Proxy-Authorization: ").append(Credentials.basic(cfg.user, cfg.password)).append("\r\n")
                    plain(cfg)
                } else {
                    val path = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
                    text.append(method).append(' ').append(path).append(' ').append(parts[2]).append("\r\n")
                    open(cfg, uri.host, if (uri.port > 0) uri.port else 80)
                }
            } catch (e: IOException) {
                return fail(out, 502, reason(e, cfg))
            }
            if (headers.none { it.startsWith("host:", ignoreCase = true) }) {
                text.append("Host: ").append(uri.host).append(if (uri.port > 0) ":${uri.port}" else "").append("\r\n")
            }
            headers.forEach { text.append(it).append("\r\n") }
            text.append("Connection: close\r\n\r\n")
            remote.getOutputStream().apply { write(text.toString().toByteArray(Charsets.ISO_8859_1)); flush() }
            client.soTimeout = 0
            pipe(client, input, remote)
        } catch (_: IOException) {
            // the client or the proxy hung up
        } finally {
            runCatching { remote?.close() }
            runCatching { client.close() }
            live.remove(client)
            remote?.let { live.remove(it) }
        }
    }

    /** Copies both ways until one side is done, then closes both. */
    private fun pipe(client: Socket, clientIn: InputStream, remote: Socket) {
        val upload = pool.submit {
            try {
                copy(clientIn, remote.getOutputStream())
                runCatching { remote.shutdownOutput() }
            } catch (_: IOException) {
            }
        }
        try {
            copy(remote.getInputStream(), client.getOutputStream())
        } catch (_: IOException) {
        } finally {
            runCatching { client.close() }
            runCatching { remote.close() }
            upload.cancel(true)
        }
    }

    private fun copy(from: InputStream, to: OutputStream) {
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = from.read(buf)
            if (n < 0) break
            to.write(buf, 0, n)
            to.flush()
        }
    }

    private fun reason(e: IOException, cfg: MakoAgentProxy.Config): String {
        val text = if (e is Refused) e.message.orEmpty() else "could not reach the proxy at ${cfg.address}: ${e.message ?: e.javaClass.simpleName}"
        lastError = text
        return text
    }

    private fun fail(out: OutputStream, status: Int, message: String) {
        val body = "makoMuse proxy: $message\n".toByteArray(Charsets.UTF_8)
        val word = if (status == 400) "Bad Request" else "Bad Gateway"
        val head = "HTTP/1.1 $status $word\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        runCatching {
            out.write(head.toByteArray(Charsets.ISO_8859_1))
            out.write(body)
            out.flush()
        }
    }

    // ── the way out ─────────────────────────────────────────────────────

    private fun socketTo(cfg: MakoAgentProxy.Config): Socket {
        // NO_PROXY: a plain Socket would ask the process's ProxySelector (OwnProviderProxy) first
        val s = Socket(Proxy.NO_PROXY)
        live.add(s)
        try {
            s.connect(InetSocketAddress(cfg.host.trim().removePrefix("[").removeSuffix("]"), cfg.port), 15_000)
        } catch (e: IOException) {
            runCatching { s.close() }
            live.remove(s)
            throw e
        }
        s.soTimeout = 20_000
        return s
    }

    /** A plain connection to an HTTP proxy, for `http://` requests it forwards itself. */
    private fun plain(cfg: MakoAgentProxy.Config): Socket = socketTo(cfg).also { it.soTimeout = 0 }

    /** A tunnel to [host]:[port] through the proxy, ready for bytes. */
    private fun open(cfg: MakoAgentProxy.Config, host: String, port: Int): Socket {
        val s = socketTo(cfg)
        try {
            if (cfg.kind == MakoAgentProxy.Kind.HTTP) httpConnect(s, cfg, host, port) else socks5Connect(s, cfg, host, port)
            s.soTimeout = 0
            return s
        } catch (e: IOException) {
            runCatching { s.close() }
            live.remove(s)
            throw e
        }
    }

    private fun httpConnect(s: Socket, cfg: MakoAgentProxy.Config, host: String, port: Int) {
        val authority = if (host.contains(':')) "[$host]:$port" else "$host:$port"
        val req = StringBuilder("CONNECT $authority HTTP/1.1\r\nHost: $authority\r\n")
        if (cfg.hasCredentials) req.append("Proxy-Authorization: ").append(Credentials.basic(cfg.user, cfg.password)).append("\r\n")
        req.append("\r\n")
        s.getOutputStream().apply { write(req.toString().toByteArray(Charsets.ISO_8859_1)); flush() }
        val head = readHead(s.getInputStream()) ?: throw Refused("the proxy closed the connection without answering")
        val status = head.substringBefore("\r\n").split(' ').getOrNull(1)?.toIntOrNull() ?: 0
        when {
            status == 407 -> throw Refused(
                if (cfg.hasCredentials) "the proxy refused the user name or password (HTTP 407)" else "the proxy wants a user name and password (HTTP 407)",
            )
            status !in 200..299 -> throw Refused("the proxy answered HTTP $status for $authority")
        }
    }

    private fun socks5Connect(s: Socket, cfg: MakoAgentProxy.Config, host: String, port: Int) {
        val out = s.getOutputStream()
        val input = DataInputStream(s.getInputStream())
        out.write(if (cfg.hasCredentials) byteArrayOf(5, 2, 0, 2) else byteArrayOf(5, 1, 0))
        out.flush()
        if (input.readUnsignedByte() != 5) throw Refused("${cfg.address} is not a SOCKS5 proxy")
        when (val method = input.readUnsignedByte()) {
            0 -> Unit
            2 -> {
                val u = cfg.user.toByteArray(Charsets.UTF_8)
                val p = cfg.password.toByteArray(Charsets.UTF_8)
                if (u.size > 255 || p.size > 255) throw Refused("the user name or password is too long for SOCKS5")
                out.write(byteArrayOf(1, u.size.toByte()) + u + byteArrayOf(p.size.toByte()) + p)
                out.flush()
                input.readUnsignedByte()
                if (input.readUnsignedByte() != 0) throw Refused("the SOCKS5 proxy refused the user name or password")
            }
            0xFF -> throw Refused(
                if (cfg.hasCredentials) "the SOCKS5 proxy takes none of the sign-in ways offered" else "the SOCKS5 proxy wants a user name and password",
            )
            else -> throw Refused("the SOCKS5 proxy chose an unknown sign-in way ($method)")
        }
        val address = socksAddress(host)
        out.write(byteArrayOf(5, 1, 0) + address + byteArrayOf((port shr 8).toByte(), port.toByte()))
        out.flush()
        input.readUnsignedByte()
        val rep = input.readUnsignedByte()
        input.readUnsignedByte()
        when (input.readUnsignedByte()) {
            1 -> input.skipBytes(4)
            4 -> input.skipBytes(16)
            3 -> input.skipBytes(input.readUnsignedByte())
            else -> throw Refused("the SOCKS5 proxy gave an answer that could not be read")
        }
        input.skipBytes(2)
        if (rep != 0) throw Refused("the SOCKS5 proxy could not reach $host:$port (${socksReason(rep)})")
    }

    companion object {
        private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

        /** A SOCKS5 address: an IP stays an IP, a name goes as a name for the proxy to look up. */
        fun socksAddress(host: String): ByteArray {
            val h = host.removePrefix("[").removeSuffix("]")
            return when {
                IPV4.matches(h) -> byteArrayOf(1) + h.split('.').map { it.toInt().toByte() }.toByteArray()
                h.contains(':') -> byteArrayOf(4) + InetAddress.getByName(h).address
                else -> {
                    val name = h.toByteArray(Charsets.US_ASCII)
                    if (name.size > 255) throw IOException("host name too long")
                    byteArrayOf(3, name.size.toByte()) + name
                }
            }
        }

        fun socksReason(code: Int): String = when (code) {
            1 -> "general failure"
            2 -> "not allowed by its rules"
            3 -> "network unreachable"
            4 -> "host unreachable"
            5 -> "connection refused"
            6 -> "timed out"
            7 -> "command not supported"
            8 -> "address type not supported"
            else -> "code $code"
        }

        /** `host:port` or `[v6]:port`, with [defaultPort] when there is none. */
        fun splitAuthority(text: String, defaultPort: Int): Pair<String, Int>? {
            val t = text.trim()
            if (t.isEmpty()) return null
            if (t.startsWith("[")) {
                val end = t.indexOf(']')
                if (end < 0) return null
                val port = t.substring(end + 1).removePrefix(":").ifEmpty { "$defaultPort" }.toIntOrNull() ?: return null
                return t.substring(1, end) to port
            }
            val colon = t.lastIndexOf(':')
            if (colon < 0 || t.count { it == ':' } > 1) return t to defaultPort
            val port = t.substring(colon + 1).toIntOrNull() ?: return null
            return t.substring(0, colon) to port
        }

        /** The head of an HTTP message, up to the blank line, read without taking a byte more. */
        fun readHead(input: InputStream, limit: Int = 64 * 1024): String? {
            val buf = java.io.ByteArrayOutputStream()
            var last4 = 0
            while (buf.size() < limit) {
                val b = input.read()
                if (b < 0) return null
                buf.write(b)
                last4 = (last4 shl 8) or b
                if (last4 == 0x0D0A0D0A) {
                    val bytes = buf.toByteArray()
                    return String(bytes, 0, bytes.size - 4, Charsets.ISO_8859_1)
                }
            }
            return null
        }
    }
}
