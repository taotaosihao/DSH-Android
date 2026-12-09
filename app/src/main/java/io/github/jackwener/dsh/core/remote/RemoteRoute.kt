package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.data.RemoteHost
import io.github.jackwener.dsh.core.data.RelayConfig
import io.github.jackwener.dsh.core.data.RelayLease

/**
 * How the phone reaches one Host: straight over SSH on the LAN, or through a relay.
 *
 * The choice is made per connection attempt and remembered for the life of that link, so a phone
 * that walks out of Wi-Fi keeps the link it has until it drops; the next connect re-decides. This is
 * the whole of the "LAN first, relay as fallback" rule: there is no background probing, because a
 * probe that outlives the UI is what makes a tunnel look up while it is already gone.
 */
sealed interface RemoteRoute {
    /** Direct SSH to the computer (same LAN, or a reachable public sshd). */
    data class Direct(val host: RemoteHost) : RemoteRoute

    /** Through a relay: the phone dials the relay, which forwards to the computer. */
    data class Relayed(val host: RemoteHost, val relay: RelayConfig, val lease: RelayLease) : RemoteRoute
}
