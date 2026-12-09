package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.data.RemoteHost
import io.github.jackwener.dsh.core.data.RelayConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Decides how to reach a Host: **LAN first, relay as fallback**.
 *
 * The probe is deliberately cheap and local: one TCP connect to the Host's sshd on the phone's own
 * network. A direct SSH route is a real link (the phone can run commands and open a forward), so a
 * LAN that can reach the sshd needs no relay at all — and a relay in the path would add a hop, a
 * monthly bill and another failure mode to a link that already works.
 *
 * What counts as "reachable" is the sshd port only, never dsh: dsh may not be running yet (the app
 * boots it), and a TCP connect to the sshd is a few milliseconds on a LAN, so a wrong guess costs
 * almost nothing.
 *
 * A relay is used when the direct probe fails **and** the Host names one. When the relay is the
 * fallback, its lease is redeemed per connect (never cached across attempts): a lease outliving the
 * attempt is exactly what makes a stale port look live.
 */
internal object RemoteRouter {
    /** How long a LAN probe may take before the relay is tried. */
    private const val LAN_PROBE_MS = 1_200

    /**
     * The route for [host], probing the LAN first.
     *
     * @param relays the relay records; [RemoteHost.relayId] selects the one to fall back to.
     * @throws RemoteHostException when neither route works, with a reason that names both attempts.
     */
    suspend fun route(host: RemoteHost, relays: List<RelayConfig>): RemoteRoute = withContext(Dispatchers.IO) {
        if (lanReachable(host)) return@withContext RemoteRoute.Direct(host)
        val relay = host.relayId?.let { id -> relays.firstOrNull { it.id == id } }
            ?: throw RemoteHostException(
                "the computer is not reachable on this network and no relay is configured for it"
            )
        // A lease is redeemed per connect, never cached: a stale one is how a dead port looks live.
        RemoteRoute.Relayed(host, relay, RelayClient.lease(relay, host.id))
    }

    /**
     * The routing decision, with the LAN probe replaced by [lanReachable].
     *
     * Split out so the rule ("LAN first, relay only when one is configured") is a unit test rather
     * than a thing that needs a socket — the probe itself is a plain TCP connect, not the logic.
     */
    fun routeForTest(host: RemoteHost, lanReachable: Boolean, relays: List<RelayConfig>): RemoteRoute {
        if (lanReachable) return RemoteRoute.Direct(host)
        val relay = host.relayId?.let { id -> relays.firstOrNull { it.id == id } }
            ?: throw RemoteHostException(
                "the computer is not reachable on this network and no relay is configured for it"
            )
        val lease = io.github.jackwener.dsh.core.data.RelayLease(relay.host, relay.port)
        return RemoteRoute.Relayed(host, relay, lease)
    }

    /**
     * Whether the Host's sshd answers on this network.
     *
     * A refused connection is a clear "not here"; a timeout is a clear "not reachable". Both are
     * `false`, and neither is an error the user has to read.
     */
    private fun lanReachable(host: RemoteHost): Boolean {
        val port = host.port ?: 22
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host.destination, port), LAN_PROBE_MS)
                socket.isConnected
            }
        } catch (_: Exception) {
            false
        }
    }
}
