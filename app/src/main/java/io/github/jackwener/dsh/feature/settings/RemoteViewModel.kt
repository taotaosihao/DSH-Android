package io.github.jackwener.dsh.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.RemoteHost
import io.github.jackwener.dsh.core.data.RemoteHostNames
import io.github.jackwener.dsh.core.data.RemoteHostRepository
import io.github.jackwener.dsh.core.data.RelayConfig
import io.github.jackwener.dsh.core.data.RelayStore
import io.github.jackwener.dsh.core.remote.RelayClient
import io.github.jackwener.dsh.core.remote.RemoteHub
import io.github.jackwener.dsh.core.remote.NodeSsh
import io.github.jackwener.dsh.core.remote.RemoteLink
import io.github.jackwener.dsh.core.remote.RemoteRuntimeProbe
import io.github.jackwener.dsh.core.remote.RemoteSessionId
import io.github.jackwener.dsh.core.remote.RemoteSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** What one relay row shows: the last test result, or the error that stopped it. */
data class RelayStatus(
    val testing: Boolean = false,
    /** The relay's own message (how many computers it holds), when it answered. */
    val note: String? = null,
    /** The last test error, or null. */
    val error: String? = null,
)

/** What one Host row shows while a check or a connect is in flight. */
data class RemoteBusy(
    val testing: Boolean = false,
    val connecting: Boolean = false,
    /** The last test/connect error text, or null after a success. */
    val error: String? = null,
    /** The remote dsh version the probe found, when it could read one. */
    val version: String? = null,
    /** The route the last connect took ("直连" or "中继 <name>"), for the row's subtitle. */
    val route: String? = null,
)

/**
 * 设置 → 远程主机: the Host list plus every action on it (add, edit, delete, test, connect).
 *
 * All network work happens here, never in the composable: an SSH probe, a dsh boot on the Host and a
 * cookie mint take seconds, and the screen only renders [hosts], [links] and [busy].
 */
@HiltViewModel
class RemoteViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: RemoteHostRepository,
    private val hub: RemoteHub,
    /** The SSH client the probe uses (Node + ssh2). */
    private val ssh: NodeSsh,
    /** The relays this phone knows about (the Host editor picks one to fall back to). */
    private val relays: RelayStore,
) : ViewModel() {
    val hosts: StateFlow<List<RemoteHost>> = store.hosts

    /** The configured relays (设置 → 远程主机 → 中继). */
    val relayList: StateFlow<List<RelayConfig>> = relays.relays

    /** Per-relay test state, keyed by relay id (the row renders it). */
    private val relayStatus = MutableStateFlow<Map<String, RelayStatus>>(emptyMap())
    val relayStates: StateFlow<Map<String, RelayStatus>> = relayStatus.asStateFlow()

    private fun publishRelay(id: String, block: (RelayStatus) -> RelayStatus) {
        relayStatus.update { it + (id to block(it[id] ?: RelayStatus())) }
    }

    /**
     * Tests one relay: a single `healthz` round trip, which proves the address, the control port and
     * the shared token at once. It registers no computer and opens no tunnel, so a test can be run
     * twice without side effects.
     */
    fun testRelay(relay: RelayConfig) = viewModelScope.launch {
        publishRelay(relay.id) { it.copy(testing = true, error = null, note = null) }
        val outcome = withContext(Dispatchers.IO) { runCatching { RelayClient.healthz(relay) } }
        publishRelay(relay.id) { current ->
            outcome.fold(
                onSuccess = { current.copy(testing = false, note = "在线 · " + it + " 台电脑") },
                onFailure = { e -> current.copy(testing = false, error = e.message ?: e.javaClass.simpleName) },
            )
        }
    }

    fun saveRelay(relay: RelayConfig) {
        relays.save(relay)
    }

    fun deleteRelay(id: String) {
        relays.remove(id)
        // A Host that pointed at it now has no fallback: clear the id so it is not a dangling name.
        store.current().filter { it.relayId == id }.forEach { store.save(it.copy(relayId = null)) }
    }

    /** A relay id that is not taken yet (the UI suggests one). */
    fun newRelayId(): String = "relay-" + RemoteHostNames.newId().take(8)

    /** Per Host: what its link is doing. */
    val links: StateFlow<Map<String, RemoteLink>> = hub.links

    private val _busy = MutableStateFlow<Map<String, RemoteBusy>>(emptyMap())
    val busy: StateFlow<Map<String, RemoteBusy>> = _busy.asStateFlow()

    fun save(host: RemoteHost) {
        store.save(host)
    }

    fun delete(id: String) {
        store.remove(id)
        hub.disconnect(id)
    }

    fun newId(): String = RemoteHostNames.newId()

    /** The name suggested for a new Host, unique against the ones already paired. */
    fun suggestedName(target: String): String =
        RemoteHostNames.unique(RemoteHostNames.of(target), store.current().map { it.name }.toSet())

    private fun publish(id: String, patch: (RemoteBusy) -> RemoteBusy) {
        _busy.value = _busy.value + (id to patch(_busy.value[id] ?: RemoteBusy()))
    }

    /**
     * 测试连接: ssh to the Host and locate its dsh, without booting anything (booting is the connect
     * path, so a test never starts a process on the user's computer). The result is the Host's own
     * version when it reports one, or a failure reason to show under the row.
     */
    fun test(host: RemoteHost) = viewModelScope.launch {
        publish(host.id) { it.copy(testing = true, error = null) }
        val result = runCatching {
            withContext(kotlinx.coroutines.Dispatchers.IO) { RemoteRuntimeProbe(ssh).require(host, allowStart = false) }
        }
        result.fold(
            onSuccess = { publish(host.id) { it.copy(testing = false, version = it.version ?: "dsh") } },
            onFailure = { e -> publish(host.id) { it.copy(testing = false, error = e.message ?: e.javaClass.simpleName) } },
        )
    }

    /** 连接: opens the link and keeps it (the drawer and the conversation use it). */
    fun connect(host: RemoteHost) = viewModelScope.launch {
        publish(host.id) { it.copy(connecting = true, error = null) }
        runCatching { hub.connect(host.id) }.fold(
            onSuccess = {
                publish(host.id) { it.copy(connecting = false, route = hub.lastRelayName(host.id)?.let { n -> "中继 " + n } ?: "直连") }
            },
            onFailure = { e -> publish(host.id) { it.copy(connecting = false, error = e.message ?: e.javaClass.simpleName) } },
        )
    }

    fun disconnect(hostId: String) {
        hub.disconnect(hostId)
    }

    /** The Host's own sessions, newest first; empty while it is not connected. */
    suspend fun sessions(hostId: String): List<RemoteSession> =
        hub.clientOrNull(hostId)?.sessions() ?: emptyList()

    /** A new conversation on the Host, addressed for the phone as a remote session. */
    suspend fun newSession(hostId: String): String? {
        val client = hub.clientOrNull(hostId) ?: return null
        val id = client.createSession() ?: return null
        return RemoteSessionId.of(hostId, id)
    }
}
