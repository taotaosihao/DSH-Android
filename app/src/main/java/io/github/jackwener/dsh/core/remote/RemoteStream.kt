package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.Channel.Factory.UNLIMITED
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.contentOrNull
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Base64

/** One frame of dsh's stream mux (`/api/remote.mux`). */
sealed interface MuxFrame {
    data class Item(val value: JsonElement) : MuxFrame
    data object End : MuxFrame
    data class Error(val message: String) : MuxFrame
}

/**
 * dsh's remote stream mux: one logical stream per socket.
 *
 * The Web client opens a WebSocket to `/api/remote.mux` (the same cookie authenticates the upgrade)
 * and speaks `{type:"open",streamId,endpoint,payload}` uplink, then receives `item` / `end` /
 * `error` frames (the shipped `dsh-api-gateway`'s `RemoteStreamMux`). The phone implements the
 * WebSocket framing itself: the mux is a plain loopback TCP socket through the SSH forward, and one
 * small text-frame codec is far cheaper than a WebSocket dependency in the APK.
 */
class RemoteStream(private val endpoint: RemoteEndpoint) {
    /**
     * Opens [method] as a logical stream. [onValue] runs for every `item` in order; [onEnd] runs once
     * with the terminal reason (null = the Host ended the stream cleanly).
     */
    suspend fun open(
        method: String,
        payload: JsonObject = JsonObject(emptyMap()),
        onValue: suspend (JsonElement) -> Unit,
        onEnd: suspend (String?) -> Unit,
    ): Handle = withContext(Dispatchers.IO) {
        val streamId = "stream-" + java.util.UUID.randomUUID().toString().replace("-", "")
        val socket = openSocket()
        val frames = Channel<MuxFrame>(UNLIMITED)
        val scope = CoroutineScope(Dispatchers.IO + Job())
        scope.launch {
            for (frame in frames) {
                when (frame) {
                    is MuxFrame.Item -> runCatching { onValue(frame.value) }
                    is MuxFrame.End -> { runCatching { onEnd(null) }; break }
                    is MuxFrame.Error -> { runCatching { onEnd(frame.message) }; break }
                }
            }
            socket.close()
        }
        scope.launch { readLoop(socket, frames) }
        sendFrame(socket, buildJsonObject {
            put("type", "open")
            put("streamId", streamId)
            put("endpoint", method)
            // The mux's Remote request takes exactly one plain-object `args` field (the gateway
            // rejects anything else), so the endpoint's own request object goes under it.
            put("payload", buildJsonObject { put("args", payload) })
        })
        Handle {
            runCatching {
                sendFrame(socket, buildJsonObject { put("type", "cancel"); put("streamId", streamId) })
            }
            frames.close()
            socket.close()
            scope.cancel()
        }
    }

    private fun openSocket(): WsSocket {
        val uri = URI.create(endpoint.baseUrl.trimEnd('/') + "/api/remote.mux")
        val host = uri.host ?: throw RemoteHostException("the remote stream URL has no host")
        val port = if (uri.port > 0) uri.port else 80
        val socket = Socket()
        socket.connect(InetSocketAddress(host, port), 20_000)
        socket.soTimeout = 0
        val key = Base64.getEncoder().encodeToString(ByteArray(16) { (it * 31 + 17).toByte() })
        val request = buildString {
            append("GET ").append(if (uri.rawPath.isEmpty()) "/" else uri.rawPath).append(" HTTP/1.1\r\n")
            append("Host: ").append(if (uri.port > 0) host + ":" + port else host).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            append("Sec-WebSocket-Key: ").append(key).append("\r\n")
            append("Cookie: ").append(endpoint.cookie).append("\r\n")
            append("\r\n")
        }
        socket.getOutputStream().write(request.toByteArray())
        socket.getOutputStream().flush()
        val head = readHttpHead(socket.getInputStream())
        val statusLine = head.lineSequence().firstOrNull() ?: ""
        if (!statusLine.contains(" 101")) {
            runCatching { socket.close() }
            throw RemoteHostException("the remote stream mux refused the upgrade (" + statusLine.take(120) + ")")
        }
        return WsSocket(socket)
    }

    private fun readHttpHead(input: InputStream): String {
        val out = StringBuilder()
        val marker = charArrayOf('\r', '\n', '\r', '\n')
        var matched = 0
        val buffer = ByteArray(1)
        while (out.length < 16 * 1024) {
            val read = input.read(buffer)
            if (read <= 0) break
            val c = buffer[0].toInt().toChar()
            out.append(c)
            if (c == marker[matched]) {
                if (++matched == marker.size) break
            } else {
                matched = if (c == marker[0]) 1 else 0
            }
        }
        return out.toString()
    }

    private suspend fun readLoop(socket: WsSocket, frames: Channel<MuxFrame>) {
        try {
            while (true) {
                val frame = socket.read() ?: break
                when (frame.opcode) {
                    0x8 -> break
                    0x9 -> socket.write(ByteArray(0), 0xA)
                    0x1, 0x2 -> {
                        val text = String(frame.payload, Charsets.UTF_8)
                        val message = runCatching { RpcJson.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: continue
                        frames.send(
                            when ((message["type"] as? JsonPrimitive)?.contentOrNull) {
                                "item" -> MuxFrame.Item(message["value"] ?: JsonPrimitive(""))
                                "end" -> MuxFrame.End
                                "error" -> {
                                    val error = message["error"] as? JsonObject
                                    val detail = (error?.get("message") as? JsonPrimitive)?.contentOrNull
                                        ?: (error?.get("code") as? JsonPrimitive)?.contentOrNull
                                        ?: "the remote stream failed"
                                    MuxFrame.Error(detail)
                                }
                                else -> continue
                            }
                        )
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            frames.close()
        }
    }

    private fun sendFrame(socket: WsSocket, message: JsonObject) {
        socket.write(message.toString().toByteArray(), 0x1)
    }

    /** Minimal client-side WebSocket: masked text frames out, unmasked frames in. */
    private class WsSocket(private val socket: Socket) {
        private val input = socket.getInputStream()
        private val output: OutputStream = socket.getOutputStream()
        private val lock = Any()

        fun write(payload: ByteArray, opcode: Int) = synchronized(lock) {
            output.write(0x80 or opcode)
            val size = payload.size
            when {
                size < 126 -> output.write(0x80 or size)
                size <= 0xFFFF -> {
                    output.write(0x80 or 126)
                    output.write((size ushr 8) and 0xFF)
                    output.write(size and 0xFF)
                }
                else -> {
                    output.write(0x80 or 127)
                    for (shift in 56 downTo 0 step 8) output.write((size.toLong() ushr shift).toInt() and 0xFF)
                }
            }
            val key = ByteArray(4) { (it * 37 + size).toByte() }
            output.write(key)
            for (i in payload.indices) output.write(payload[i].toInt() xor key[i % 4].toInt())
            output.flush()
        }

        fun read(): WsFrame? {
            val first = input.read()
            if (first < 0) return null
            val second = input.read()
            if (second < 0) return null
            val opcode = first and 0x0F
            var length: Long = (second and 0x7F).toLong()
            if (length == 126L) length = (((input.read() and 0xFF) shl 8) or (input.read() and 0xFF)).toLong()
            else if (length == 127L) {
                length = 0
                for (i in 0 until 8) length = (length shl 8) or (input.read() and 0xFF).toLong()
            }
            if (length > 8L * 1024 * 1024) throw RemoteHostException("the remote stream sent an oversized frame")
            val payload = ByteArray(length.toInt())
            var read = 0
            while (read < payload.size) {
                val n = input.read(payload, read, payload.size - read)
                if (n < 0) break
                read += n
            }
            return WsFrame(opcode, payload)
        }

        fun close() {
            runCatching { write(ByteArray(0), 0x8) }
            runCatching { socket.close() }
        }
    }

    private class WsFrame(val opcode: Int, val payload: ByteArray)

    /** Stops the stream (cancel + close) exactly once. */
    class Handle(private val close: () -> Unit) : AutoCloseable {
        @Volatile private var closed = false
        override fun close() {
            if (closed) return
            closed = true
            close()
        }
    }
}
