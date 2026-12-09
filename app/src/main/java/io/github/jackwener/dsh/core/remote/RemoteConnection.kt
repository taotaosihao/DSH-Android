package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.data.RemoteHost
import io.github.jackwener.dsh.core.data.RelayConfig
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val READY_TIMEOUT_MS = 20_000L

/**
 * The phone's live link to one remote computer: find its dsh, tunnel its loopback listener, and
 * authenticate through the tokenized URL it printed.
 *
 * One instance per configured Host, kept for the life of the app (like a connected account): the
 * tunnel must outlive the screen that opened it, so it lives here and the UI asks it for
 * [clientOrNull]. Connecting is serialized, so two screens cannot dial the same Host twice. The
 * token never leaves [RemoteEndpoint] (memory only) and is never logged.
 */
internal class RemoteConnection(
    private val ref: () -> RemoteHost?,
    /** The transport this device can use (the Node SSH client; Android has no system ssh). */
    private val ssh: SshTransport,
    /** The relays this phone knows about (the LAN-first router falls back to one). */
    private val relays: () -> List<RelayConfig> = { emptyList() },
) {
    private val mutex = Mutex()
    private var endpoint: RemoteEndpoint? = null
    private var client: RemoteClient? = null
    private var lastError: String? = null

    /** The route the last successful connect took: `null` = direct, else the relay's name. */
    @Volatile
    var lastRelayName: String? = null
        private set

    /** The Host this connection serves, or null once it was removed from settings. */
    private val host: RemoteHost? get() = ref()

    /** Whether this Host is connected right now (a live tunnel and an authenticated endpoint). */
    val connected: Boolean get() = endpoint != null

    /** The Host this connection serves (the drawer groups remote rows by it). */
    val hostId: String get() = host?.id ?: ""

    /** Why the last [connect] failed (shown as-is; never a token or a credential). */
    val failure: String? get() = lastError

    /**
     * Connects and returns the client, reusing a live link (a verify is an SSH round trip, so it is
     * not repeated per call; [drop] clears a link that stopped answering). Throws
     * [RemoteHostException] with a readable reason when the Host is gone, cannot be reached, has no
     * dsh, or refuses the token.
     */
    suspend fun connect(): RemoteClient = mutex.withLock {
        val host = host ?: throw RemoteHostException("this host is no longer configured")
        // Reuse a live client without re-verifying (a verify is an SSH round trip); the first call
        // that fails on a dead tunnel rebuilds it.
        client?.let { return@withLock it }
        lastError = null
        try {
            // LAN first, relay as fallback (see RemoteRouter): the probe is one TCP connect, and a
            // relay lease is redeemed only when the direct route is gone.
            val route = RemoteRouter.route(host, relays())
            val lease = (route as? RemoteRoute.Relayed)?.lease
            lastRelayName = (route as? RemoteRoute.Relayed)?.relay?.name
            val probe = RemoteRuntimeProbe(ssh, lease)
            // No dsh on the Host yet: boot it over SSH (bounded and detached), then read its URL.
            val url = probe.tokenUrl(host)
                ?: throw RemoteHostException("the remote harness printed no URL; check that dsh web runs on " + host.name)
            val port = url.substringAfter("//").substringBefore("/").substringAfterLast(':').toIntOrNull()
                ?: throw RemoteHostException("the remote URL has no port")
            val tunnel = ssh.tunnel(host, port, READY_TIMEOUT_MS, lease)
            val endpoint = RemoteAuth.endpoint(host, tunnel, url)
            this.endpoint = endpoint
            return RemoteClient.connect(endpoint).also { client = it }
        } catch (e: RemoteHostException) {
            lastError = e.message
            closeLocked()
            throw e
        } catch (e: Exception) {
            lastError = e.message ?: e.javaClass.simpleName
            closeLocked()
            throw RemoteHostException(e.message ?: "could not connect to " + host.name, e)
        }
    }

    /** The connected client, or null when [connect] has not succeeded (never dials). */
    fun clientOrNull(): RemoteClient? = client

    /** Drops the link because it stopped answering (the next [connect] rebuilds the tunnel). */
    fun drop() {
        synchronized(this) { closeLocked() }
    }

    /** Drops the tunnel and everything that depends on it (never throws). */
    fun close() {
        synchronized(this) { closeLocked() }
    }

    private fun closeLocked() {
        runCatching { client?.close() }
        client = null
        runCatching { endpoint?.tunnel?.close() }
        endpoint = null
    }
}
