package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URI

/**
 * The remote Host's native dsh API: unary calls over `POST /api/<endpoint>`.
 *
 * This is exactly what dsh's own Web UI sends, verified against the shipped `dsh-client-connection`
 * and `dsh-api-gateway`: the endpoint is `<namespace>/<method>` and the payload must be exactly one
 * plain object under `args` (the gateway rejects anything else):
 *
 *     {"type":"client-request","rpcId":"<id>","method":"session/list","payload":{"args":{}}}
 *     → {"type":"server-response","rpcId":"<id>","result":{"ok":true,"value":…}}
 *     or {…,"result":{"ok":false,"error":{code,message,details}}}
 *
 * The connection cookie (minted once per tunnel, see [RemoteAuth]) rides along in the `Cookie`
 * header, so no per-call token travels.
 */
class RemoteGateway(private val endpoint: RemoteEndpoint) {
    private val nextId = java.util.concurrent.atomic.AtomicLong(1)

    /** One unary call. Returns the result's `value`; throws [RemoteCallException] on failure. */
    suspend fun call(method: String, args: JsonObject = JsonObject(emptyMap())): JsonElement = withContext(Dispatchers.IO) {
        val rpcId = "rpc-" + nextId.incrementAndGet()
        val body = buildJsonObject {
            put("type", "client-request")
            put("rpcId", rpcId)
            put("method", method)
            put("payload", buildJsonObject { put("args", args) })
        }.toString()
        val url = endpoint.baseUrl.trimEnd('/') + "/api/" + method
        val connection = (URI.create(url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 120_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Cookie", endpoint.cookie)
        }
        try {
            connection.outputStream.use { it.write(body.toByteArray()) }
            val status = connection.responseCode
            val text = try {
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                stream?.bufferedReader()?.use { it.readText() } ?: ""
            } catch (_: Exception) {
                ""
            }
            if (status !in 200..299) {
                throw RemoteCallException(method, "HTTP " + status + text.take(300).let { if (it.isBlank()) "" else ": " + it })
            }
            val message = runCatching { RpcJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
                ?: throw RemoteCallException(method, "the remote Host answered with unreadable JSON")
            val result = message["result"] as? JsonObject
                ?: throw RemoteCallException(method, "the remote Host sent no result")
            if ((result["ok"] as? JsonPrimitive)?.contentOrNull != "true") {
                val error = result["error"] as? JsonObject
                val code = (error?.get("code") as? JsonPrimitive)?.contentOrNull
                val detail = (error?.get("message") as? JsonPrimitive)?.contentOrNull
                throw RemoteCallException(method, listOfNotNull(code, detail).joinToString(": ").ifBlank { "the remote Host rejected the call" })
            }
            result["value"] ?: JsonPrimitive("ok")
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    /** One failed remote call: the endpoint, the Host's own reason, and nothing else. */
    class RemoteCallException(val method: String, message: String) : Exception("remote " + method + " failed: " + message)
}
