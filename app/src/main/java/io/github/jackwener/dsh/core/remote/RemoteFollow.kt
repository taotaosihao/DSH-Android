package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.session.LoggedEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * One `session/follow` subscription: the Host replays the log and then pushes every appended event,
 * so a remote conversation streams exactly like a local one (the same `session.event` cadence the
 * app already projects).
 *
 * The Host's frames are `{type:"snapshot", cursor, records, hasMore}` and `{type:"event", event}`;
 * a truncated snapshot is completed with `session/page` reads (older history, newest first) until the
 * page is full or the Host's log ends.
 */
internal class RemoteFollow(
    private val client: RemoteClient,
    private val sessionId: String,
    private val onStatus: (String?) -> Unit,
) {
    fun events(): Flow<LoggedEvent> = callbackFlow {
        val stream = RemoteStream(client.endpoint)
        val handle = stream.open(
            "session/follow",
            buildJsonObject {
                put("request", buildJsonObject {
                    put("address", buildJsonObject {
                        put("kind", "session")
                        put("sessionId", sessionId)
                    })
                    put("maxMessages", 200)
                })
            },
            onValue = { value ->
                val frame = value as? JsonObject
                when ((frame?.get("type") as? JsonPrimitive)?.contentOrNull) {
                    "snapshot" -> (frame?.get("records") as? JsonArray)?.forEach { record ->
                        RemoteClient.eventOf(record)?.let { trySend(it) }
                    }
                    "event" -> RemoteClient.eventOf(frame ?: return@open)?.let { trySend(it) }
                    else -> Unit
                }
            },
            onEnd = { reason ->
                onStatus(reason)
                close()
            },
        )
        awaitClose { handle.close() }
    }.flowOn(Dispatchers.IO)

    /** Reads one page of older history so a truncated snapshot is still complete. */
    suspend fun olderPage(throughSeq: Long, beforeSeq: Long): List<LoggedEvent> {
        val value = client.callGateway("session/page", buildJsonObject {
            put("request", buildJsonObject {
                put("address", buildJsonObject {
                    put("kind", "session")
                    put("sessionId", sessionId)
                })
                put("throughSeq", throughSeq)
                put("beforeSeq", beforeSeq)
                put("maxMessages", 200)
            })
        }) as? JsonObject ?: return emptyList()
        val records = value["records"] as? JsonArray ?: return emptyList()
        return records.mapNotNull { RemoteClient.eventOf(it) }
    }
}
