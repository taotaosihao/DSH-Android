package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.session.LoggedEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.UUID

/**
 * One connected remote computer: an SSH Host whose dsh Web runtime the phone drives over dsh's own
 * API — [RemoteGateway] for unary calls, [RemoteStream] for `session/follow`.
 *
 * The computer runs an unmodified dsh: no plugin is installed there, and the phone keeps no second
 * copy of its sessions, so the drawer, the conversation and the trajectory are the app's existing
 * views over the Host's own log. Endpoint names are dsh's own (`dsh-api-session-controller`,
 * `dsh-api-workspace-controller`).
 */
class RemoteClient private constructor(val endpoint: RemoteEndpoint) {
    private val gateway = RemoteGateway(endpoint)

    /**
     * The Host's own session list, newest first (the remote rows of the drawer).
     *
     * The Host's rows are flat summaries (`sessionId`, `title`, `running`, `updatedAt`, `cwd`,
     * `projections.values.title`); only the fields the drawer shows are read.
     */
    suspend fun sessions(): List<RemoteSession> = runCatching {
        // session/list is the one endpoint whose wire field is `_request` (a reserved empty
        // object); every other session call takes `request`.
        val value = gateway.call("session/list", buildJsonObject {
            put("_request", JsonObject(emptyMap()))
        }) as? JsonObject ?: return@runCatching emptyList()
        val items = value["items"] as? JsonArray ?: return@runCatching emptyList()
        items.mapNotNull { element ->
            val row = element as? JsonObject ?: return@mapNotNull null
            val id = (row["sessionId"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val values = (row["projections"] as? JsonObject)?.get("values") as? JsonObject
            RemoteSession(
                hostId = endpoint.host.id,
                id = id,
                title = (values?.get("title") as? JsonPrimitive)?.contentOrNull
                    ?: (row["title"] as? JsonPrimitive)?.contentOrNull ?: "",
                running = (row["running"] as? JsonPrimitive)?.contentOrNull == "true",
                updatedAt = (row["updatedAt"] as? JsonPrimitive)?.longOrNull ?: 0L,
                cwd = (row["cwd"] as? JsonPrimitive)?.contentOrNull,
            )
        }.sortedByDescending { it.updatedAt }
    }.getOrDefault(emptyList())

    /**
     * One session's log as the app's own [LoggedEvent]s: the snapshot the Host replays, then every
     * appended event. [onStatus] gets the stream's terminal reason (null = ended cleanly).
     *
     * The follow stream keeps the connection open and pushes frames, so a turn streams in as it runs
     * (the same cadence as a local engine's `session.event` notifications).
     */
    fun follow(sessionId: String, onStatus: (String?) -> Unit = {}): Flow<LoggedEvent> =
        RemoteFollow(this, sessionId, onStatus).events()

    /** Sends a prompt; false when the Host refused it (the text stays in the composer). */
    suspend fun send(sessionId: String, text: String, requestId: String = UUID.randomUUID().toString()): Boolean = runCatching {
        gateway.call("session/prompt", buildJsonObject {
            put("request", buildJsonObject {
                put("requestId", requestId)
                put("sessionId", sessionId)
                put("mode", "queue")
                putJsonArray("content") {
                    add(JsonObject(mapOf("type" to JsonPrimitive("text"), "text" to JsonPrimitive(text))))
                }
            })
        })
        true
    }.getOrDefault(false)

    /** Stops the session's running turn (best effort: the Host may already be idle). */
    suspend fun cancel(sessionId: String): Boolean = runCatching {
        gateway.call("session/cancel", buildJsonObject {
            put("request", buildJsonObject { put("sessionId", sessionId) })
        })
        true
    }.getOrDefault(false)

    /** Renames a session (the Host stores the title the drawer shows). */
    suspend fun rename(sessionId: String, title: String): Boolean = runCatching {
        gateway.call("session/rename", buildJsonObject {
            put("request", buildJsonObject {
                put("sessionId", sessionId)
                put("title", title)
            })
        })
        true
    }.getOrDefault(false)

    /** Creates a blank session on the Host (the drawer's 新会话). */
    suspend fun createSession(): String? = runCatching {
        val value = gateway.call("session/create") as? JsonObject ?: return@runCatching null
        (value["sessionId"] as? JsonPrimitive)?.contentOrNull
    }.getOrNull()

    /** The Host's workspace paths (its own directories), for the remote picker. */
    suspend fun workspaces(): List<String> = runCatching {
        val value = gateway.call("workspace/list") as? JsonObject ?: return@runCatching emptyList()
        val items = value["items"] as? JsonArray ?: return@runCatching emptyList()
        items.mapNotNull { element ->
            val row = element as? JsonObject ?: return@mapNotNull null
            (row["path"] as? JsonPrimitive)?.contentOrNull
        }
    }.getOrDefault(emptyList())

    /** The Host's dsh version when it reports one (the drawer warns about an untested line). */
    suspend fun version(): String? = runCatching {
        val value = gateway.call("session/modelCatalog") as? JsonObject ?: return@runCatching null
        (value["version"] as? JsonPrimitive)?.contentOrNull
    }.getOrNull()

    /** One raw call, for the paging helper the follow stream uses (internal: the app's own transport). */
    internal suspend fun callGateway(method: String, payload: JsonObject): JsonElement = gateway.call(method, payload)

    /** Frees this client's own resources; the tunnel belongs to [RemoteConnection]. */
    fun close() = Unit

    companion object {
        /** Wraps an authenticated endpoint (the caller owns the tunnel). */
        fun connect(endpoint: RemoteEndpoint): RemoteClient = RemoteClient(endpoint)

        /** One `session.event` record → the app's log record (the Host's wire shape). */
        internal fun eventOf(value: JsonElement): LoggedEvent? {
            val frame = value as? JsonObject ?: return null
            val event = (if ((frame["type"] as? JsonPrimitive)?.contentOrNull == "event") frame["event"] as? JsonObject else frame)
                ?: return null
            val type = (event["type"] as? JsonPrimitive)?.contentOrNull ?: return null
            val seq = (event["seq"] as? JsonPrimitive)?.longOrNull ?: return null
            val time = (event["time"] as? JsonPrimitive)?.longOrNull ?: 0L
            val data = event["data"] as? JsonObject ?: JsonObject(emptyMap())
            return LoggedEvent(seq, type, time, data)
        }
    }
}
