package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.data.RelayConfig
import io.github.jackwener.dsh.core.data.RelayLease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The phone's side of a relay: ask it for a lease, and for the one-time ticket that hop needs.
 *
 * The control channel is a **plain TCP line protocol**, not HTTP. That is deliberate: on a
 * mainland-China cloud, a plaintext HTTP port answers with the provider's ICP notice (403) instead of
 * the application's own response, which would be indistinguishable from a relay failure. A non-HTTP
 * port is not inspected, so one socket speaks JSON per line:
 *
 *     {"op":"lease","token":"…","host":"<computerId>"}
 *       → {"ok":true,"host":"relay.example","port":8443}
 *     {"op":"hop-ticket","token":"…","host":"<computerId>"}
 *       → {"ok":true,"ticket":"…"}
 *
 * The relay is still only a TCP hop: it forwards the phone's connection to the computer's dsh and
 * sees nothing of dsh's own token.
 */
internal object RelayClient {
    private val Json = Json { ignoreUnknownKeys = true }
    private const val TIMEOUT_MS = 10_000
    /** The line terminator of the control protocol. */
    private const val LINE = "\n"

    /**
     * A `healthz` round trip: proves the address, the control port and the shared token at once.
     *
     * Returns how many computers the relay currently holds tunnels for, which is what makes a test
     * worth showing the user (a reachable relay with nothing registered is still a correct setup).
     */
    suspend fun healthz(relay: RelayConfig): Int = withContext(Dispatchers.IO) {
        val answer = ask(relay, "healthz", "")
        answer["backends"]?.jsonPrimitive?.intOrNull ?: 0
    }

    /**
     * Redeems the port [computerId] registered on [relay].
     *
     * @throws RemoteHostException when the relay is unreachable, refuses the token, or has no lease.
     */
    suspend fun lease(relay: RelayConfig, computerId: String): RelayLease = withContext(Dispatchers.IO) {
        val answer = ask(relay, "lease", computerId)
        val port = answer["port"]?.jsonPrimitive?.intOrNull
            ?: throw RemoteHostException("the relay named no port for the computer")
        RelayLease(answer["host"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: relay.host, port)
    }

    /**
     * Redeems the shared token for a one-time hop ticket.
     *
     * The hop port is public, so it cannot forward for whoever dials it: the phone proves it holds
     * the token by exchanging it for a short-lived ticket, then sends that ticket as the first line
     * of its hop connection. A stranger who finds the port gets dropped.
     *
     * @throws RemoteHostException when the relay refuses or the answer does not parse.
     */
    suspend fun hopTicket(relay: RelayConfig, computerId: String): String = withContext(Dispatchers.IO) {
        val answer = ask(relay, "hop-ticket", computerId)
        answer["ticket"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw RemoteHostException("the relay issued no hop ticket")
    }

    /**
     * One control request: connect, send one JSON line, read one answer, close.
     *
     * A failure is always an exception with the relay's own reason (or the transport's), never a
     * `null` — a caller cannot tell "no lease" from "no relay" otherwise.
     */
    private fun ask(relay: RelayConfig, op: String, computerId: String): JsonObject {
        var socket: Socket? = null
        try {
            socket = Socket()
            socket.connect(InetSocketAddress(relay.host, relay.port), TIMEOUT_MS)
            socket.soTimeout = TIMEOUT_MS
            val request = buildJsonObject {
                put("op", op)
                put("token", relay.token)
                put("host", computerId)
            }
            val out: OutputStream = socket.getOutputStream()
            out.write((request.toString() + LINE).toByteArray())
            out.flush()

            val reader: BufferedReader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val line: String = reader.readLine()
                ?: throw RemoteHostException("the relay closed the control channel")
            val answer = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull()
                ?: throw RemoteHostException("the relay answered with unreadable JSON")
            if (answer["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                throw RemoteHostException(
                    answer["message"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: "the relay refused the $op"
                )
            }
            return answer
        } catch (e: RemoteHostException) {
            throw e
        } catch (e: Exception) {
            throw RemoteHostException("the relay at " + relay.host + " is unreachable: " + (e.message ?: e.javaClass.simpleName), e)
        } finally {
            runCatching { socket?.close() }
        }
    }
}
