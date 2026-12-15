package io.github.nanomuse.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class MakoProxyForwarderTest {
    private fun cfg(kind: MakoAgentProxy.Kind, port: Int, user: String = "u", pass: String = "p") =
        MakoAgentProxy.Config(enabled = true, kind = kind, host = "127.0.0.1", port = port, user = user, password = pass)

    /** A stand-in proxy that runs [script] on its first connection. */
    private fun upstream(done: CountDownLatch, script: (Socket) -> Unit): ServerSocket {
        val ss = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            try {
                ss.accept().use { s ->
                    s.soTimeout = 5_000
                    script(s)
                }
            } finally {
                done.countDown()
            }
        }
        return ss
    }

    private fun readN(s: Socket, n: Int): ByteArray = ByteArray(n).also { DataInputStream(s.getInputStream()).readFully(it) }

    private fun echo4(s: Socket) {
        val b = readN(s, 4)
        s.getOutputStream().apply { write(b); flush() }
    }

    private fun client(port: Int): Socket = Socket("127.0.0.1", port).apply { soTimeout = 5_000 }

    @Test
    fun anHttpProxyGetsTheTunnelWithTheSignIn() {
        val seen = AtomicReference("")
        val done = CountDownLatch(1)
        val up = upstream(done) { s ->
            seen.set(MakoProxyForwarder.readHead(s.getInputStream()).orEmpty())
            s.getOutputStream().apply { write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray()); flush() }
            echo4(s)
        }
        MakoProxyForwarder { cfg(MakoAgentProxy.Kind.HTTP, up.localPort) }.start().use { f ->
            client(f.port).use { c ->
                c.getOutputStream().write("CONNECT example.com:443 HTTP/1.1\r\nHost: example.com:443\r\n\r\n".toByteArray())
                assertTrue(MakoProxyForwarder.readHead(c.getInputStream())!!.startsWith("HTTP/1.1 200"))
                c.getOutputStream().write("ping".toByteArray())
                assertEquals("ping", String(readN(c, 4)))
            }
        }
        done.await(5, TimeUnit.SECONDS)
        assertTrue(seen.get(), seen.get().startsWith("CONNECT example.com:443 HTTP/1.1"))
        assertTrue(seen.get(), seen.get().contains("Proxy-Authorization: Basic dTpw"))
    }

    @Test
    fun aSocks5ProxyGetsTheSignInAndTheNameNotAnAddress() {
        val got = AtomicReference("")
        val done = CountDownLatch(1)
        val up = upstream(done) { s ->
            val i = DataInputStream(s.getInputStream())
            val o = s.getOutputStream()
            val greeting = readN(s, 2)
            val methods = readN(s, greeting[1].toInt())
            o.write(byteArrayOf(5, 2)); o.flush()
            i.readUnsignedByte()
            val user = String(readN(s, i.readUnsignedByte()))
            val pass = String(readN(s, i.readUnsignedByte()))
            o.write(byteArrayOf(1, 0)); o.flush()
            val req = readN(s, 4)
            val host = String(readN(s, i.readUnsignedByte()))
            val port = i.readUnsignedShort()
            got.set("${greeting[0]} ${methods.toList()} $user:$pass ${req[1]} ${req[3]} $host:$port")
            o.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0)); o.flush()
            echo4(s)
        }
        MakoProxyForwarder { cfg(MakoAgentProxy.Kind.SOCKS5, up.localPort, "bob", "pw") }.start().use { f ->
            client(f.port).use { c ->
                c.getOutputStream().write("CONNECT api.ipify.org:443 HTTP/1.1\r\n\r\n".toByteArray())
                assertTrue(MakoProxyForwarder.readHead(c.getInputStream())!!.startsWith("HTTP/1.1 200"))
                c.getOutputStream().write("pong".toByteArray())
                assertEquals("pong", String(readN(c, 4)))
            }
        }
        done.await(5, TimeUnit.SECONDS)
        assertEquals("5 [0, 2] bob:pw 1 3 api.ipify.org:443", got.get())
    }

    @Test
    fun aRefusedSignInIsA502WithTheReasonNotADirectConnection() {
        val done = CountDownLatch(1)
        val up = upstream(done) { s ->
            MakoProxyForwarder.readHead(s.getInputStream())
            s.getOutputStream().apply { write("HTTP/1.1 407 Proxy Authentication Required\r\nContent-Length: 0\r\n\r\n".toByteArray()); flush() }
        }
        val f = MakoProxyForwarder { cfg(MakoAgentProxy.Kind.HTTP, up.localPort) }.start()
        f.use {
            client(f.port).use { c ->
                c.getOutputStream().write("CONNECT example.com:443 HTTP/1.1\r\n\r\n".toByteArray())
                val reply = c.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue(reply, reply.startsWith("HTTP/1.1 502"))
                assertTrue(reply, reply.contains("refused the user name or password"))
            }
        }
        assertTrue(f.lastError.orEmpty().contains("407"))
    }

    @Test
    fun aPlainHttpRequestIsPassedOnWithTheSignInAndClosed() {
        val seen = AtomicReference("")
        val done = CountDownLatch(1)
        val up = upstream(done) { s ->
            seen.set(MakoProxyForwarder.readHead(s.getInputStream()).orEmpty())
            s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".toByteArray()); flush() }
        }
        MakoProxyForwarder { cfg(MakoAgentProxy.Kind.HTTP, up.localPort) }.start().use { f ->
            client(f.port).use { c ->
                c.getOutputStream().write("GET http://example.com/a?b=1 HTTP/1.1\r\nHost: example.com\r\nProxy-Connection: keep-alive\r\n\r\n".toByteArray())
                val reply = c.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue(reply, reply.endsWith("ok"))
            }
        }
        done.await(5, TimeUnit.SECONDS)
        val head = seen.get()
        assertTrue(head, head.startsWith("GET http://example.com/a?b=1 HTTP/1.1"))
        assertTrue(head, head.contains("Proxy-Authorization: Basic dTpw"))
        assertTrue(head, head.contains("Connection: close"))
        assertTrue(head, !head.contains("Proxy-Connection"))
    }

    @Test
    fun proxyLinesFromAProvidersPage() {
        MakoAgentProxy.parseLine("1.2.3.4:8080:user:pa:ss")!!.let {
            assertEquals(listOf("1.2.3.4", "8080", "user", "pa:ss"), listOf(it.host, "${it.port}", it.user, it.password))
            assertNull(it.kind)
        }
        MakoAgentProxy.parseLine("socks5://u%40x:p@proxy.example.com:1080")!!.let {
            assertEquals(MakoAgentProxy.Kind.SOCKS5, it.kind)
            assertEquals("u@x", it.user)
            assertEquals("proxy.example.com", it.host)
            assertEquals(1080, it.port)
        }
        MakoAgentProxy.parseLine("user:pass@1.2.3.4:3128")!!.let {
            assertEquals(listOf("1.2.3.4", "3128", "user", "pass"), listOf(it.host, "${it.port}", it.user, it.password))
        }
        MakoAgentProxy.parseLine("""curl -x "http://1.2.3.4:8080" -U "bob:secret" https://ipinfo.io""")!!.let {
            assertEquals(MakoAgentProxy.Kind.HTTP, it.kind)
            assertEquals(listOf("1.2.3.4", "8080", "bob", "secret"), listOf(it.host, "${it.port}", it.user, it.password))
        }
        MakoAgentProxy.parseLine("curl --proxy socks5h://bob:pw@h.example:1080 https://api.ipify.org")!!.let {
            assertEquals(MakoAgentProxy.Kind.SOCKS5, it.kind)
            assertEquals("h.example", it.host)
        }
        assertEquals(8080, MakoAgentProxy.parseLine("h.example:8080")!!.port)
        assertNull(MakoAgentProxy.parseLine("1.2.3.4"))
        assertNull(MakoAgentProxy.parseLine("hello there"))
        assertNull(MakoAgentProxy.parseLine("ftp://x.example:21"))
        assertNull(MakoAgentProxy.parseLine("h.example:99999"))
    }
}
