package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.data.RelayConfig
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference

/**
 * The relay control channel is a JSON line protocol over plain TCP, so it is worth a test that the
 * bytes on the wire are exactly what `relay/server.mjs` expects: one JSON object per line, one
 * answer per line, and a failure that carries the relay's own message.
 */
class RelayClientTest {
    private lateinit var server: ServerSocket
    private val received = AtomicReference<String?>(null)
    private val answer = AtomicReference(OK)

    @Before fun start() {
        server = ServerSocket(0)
        Thread {
            runCatching {
                while (!server.isClosed) {
                    val socket = server.accept()
                    Thread {
                        runCatching {
                            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                            received.set(reader.readLine())
                            val out = socket.getOutputStream()
                            out.write((answer.get() + LINE).toByteArray())
                            out.flush()
                            socket.close()
                        }
                    }.apply { isDaemon = true }.start()
                }
            }
        }.apply { isDaemon = true }.start()
    }

    @After fun stop() {
        runCatching { server.close() }
    }

    private fun relay(): RelayConfig =
        RelayConfig("r1", "测试中继", "127.0.0.1", server.localPort, "secret")

    @Test fun healthzReadsTheBackendCount() = runBlocking {
        answer.set("{\"ok\":true,\"backends\":2}")
        assertEquals(2, RelayClient.healthz(relay()))
        val line = received.get()
        assertNotNull("the client must send a line", line)
        assertTrue(line!!, line.contains("\"op\":\"healthz\""))
        assertTrue(line, line.contains("\"token\":\"secret\""))
    }

    @Test fun leaseParsesHostAndPort() = runBlocking {
        answer.set("{\"ok\":true,\"host\":\"relay.example\",\"port\":8443}")
        val lease = RelayClient.lease(relay(), "mac")
        assertEquals("relay.example", lease.relayHost)
        assertEquals(8443, lease.relayPort)
        assertTrue(received.get()!!.contains("\"host\":\"mac\""))
    }

    @Test fun aRefusedRequestCarriesTheRelaysReason() = runBlocking {
        answer.set("{\"ok\":false,\"message\":\"bad token\"}")
        try {
            RelayClient.hopTicket(relay(), "mac")
            fail("a refused request must throw")
        } catch (e: RemoteHostException) {
            assertTrue(e.message!!, e.message!!.contains("bad token"))
        }
    }

    @Test fun aMissingRelayIsUnreachable() = runBlocking {
        // Port 1 is reserved and nothing listens on it: the client must fail, not hang.
        val dead = RelayConfig("dead", "死中继", "127.0.0.1", 1, "x")
        try {
            RelayClient.healthz(dead)
            fail("an unreachable relay must throw")
        } catch (e: RemoteHostException) {
            assertTrue(e.message!!, e.message!!.contains("unreachable"))
        }
    }

    private companion object {
        const val LINE = "\n"
        const val OK = "{\"ok\":true,\"backends\":0}"
    }
}
