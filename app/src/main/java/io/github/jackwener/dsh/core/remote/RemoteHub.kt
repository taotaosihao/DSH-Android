package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.data.RemoteHost
import io.github.jackwener.dsh.core.data.RemoteHostRepository
import io.github.jackwener.dsh.core.data.RelayStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The phone's live links to remote computers, one per configured Host.
 *
 * A link outlives the screen that opened it: a turn started from the phone keeps running when the
 * user leaves the app, exactly as a local engine run does, so the links live here in the app process
 * and the UI only asks this hub to connect, hand out a client, or disconnect.
 */
@Singleton
class RemoteHub @Inject constructor(
    private val store: RemoteHostRepository,
    /** The SSH client this device can use (Node + ssh2; Android has no system ssh). */
    private val ssh: NodeSsh,
    /** The relays this phone knows about (LAN-first routing falls back to one). */
    private val relays: RelayStore,
) {
    private val connections = ConcurrentHashMap<String, RemoteConnection>()

    private val _links = MutableStateFlow<Map<String, RemoteLink>>(emptyMap())
    /** Per Host: what its link is doing (the drawer's connection chip). */
    val links: StateFlow<Map<String, RemoteLink>> = _links.asStateFlow()

    /** The configured Hosts. */
    fun hosts(): List<RemoteHost> = store.current()

    /** The link for [hostId], created on first use (it never dials on its own). */
    internal fun connection(hostId: String): RemoteConnection =
        connections.getOrPut(hostId) { RemoteConnection({ store.host(hostId) }, ssh) { relays.current() } }

    /** Connects [hostId] and returns its client; throws [RemoteHostException] when it cannot. */
    suspend fun connect(hostId: String): RemoteClient {
        publish(hostId, RemoteLink.Connecting)
        return try {
            val client = connection(hostId).connect()
            publish(hostId, RemoteLink.Connected)
            client
        } catch (e: Exception) {
            publish(hostId, RemoteLink.Failed(e.message ?: e.javaClass.simpleName))
            throw e
        }
    }

    /** The connected client for [hostId], or null when it is not connected (never dials). */
    fun clientOrNull(hostId: String): RemoteClient? =
        connections[hostId]?.takeIf { it.connected }?.clientOrNull()

    /** The relay the last connect used, or null when it was a direct (LAN) link. */
    fun lastRelayName(hostId: String): String? = connections[hostId]?.lastRelayName

    /** The current link state of [hostId] (what the UI renders). */
    fun linkState(hostId: String): RemoteLink = links.value[hostId] ?: RemoteLink.Idle

    /** Drops the link to [hostId] because it stopped answering (the next connect rebuilds it). */
    fun drop(hostId: String) {
        connections[hostId]?.drop()
        _links.value = _links.value - hostId
    }

    /** Drops the link to [hostId] (its tunnel and streams). */
    fun disconnect(hostId: String) {
        connections.remove(hostId)?.close()
        _links.value = _links.value - hostId
    }

    /** Drops every link (the user turned remote mode off, or signed out). */
    fun disconnectAll() {
        connections.values.forEach { it.close() }
        connections.clear()
        _links.value = emptyMap()
    }

    /**
     * The Host's own sessions, newest first (the drawer's remote rows), while [hostId] is connected.
     *
     * A pull per call, not a live stream: the drawer refreshes it when it opens and when a link
     * changes, and the conversation itself follows its own `session/follow` stream. A Host the phone
     * cannot reach contributes nothing, so a disconnected computer never empties the list.
     */
    suspend fun sessions(hostId: String): List<RemoteSession> =
        clientOrNull(hostId)?.sessions() ?: emptyList()

    /** A new conversation on [hostId], or null when it is not connected (the drawer keeps its own). */
    suspend fun newSession(hostId: String): String? =
        clientOrNull(hostId)?.createSession()?.let { RemoteSessionId.of(hostId, it) }

    /** Renames a remote session (the Host stores the title its list shows). */
    suspend fun renameSession(sessionId: String, title: String): Boolean {
        val parsed = RemoteSessionId.parse(sessionId) ?: return false
        return clientOrNull(parsed.hostId)?.rename(parsed.sessionId, title) ?: false
    }
    private fun publish(hostId: String, link: RemoteLink) {
        _links.value = _links.value + (hostId to link)
    }
}

/** What one Host's link is doing (the drawer's connection chip). */
sealed interface RemoteLink {
    data object Idle : RemoteLink
    data object Connecting : RemoteLink
    data object Connected : RemoteLink
    data class Failed(val message: String) : RemoteLink
}
