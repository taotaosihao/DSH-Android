package io.github.jackwener.dsh.core.data

import kotlinx.serialization.Serializable

/**
 * A relay the phone can reach when the computer is not on the same LAN.
 *
 * A relay is only a **TCP hop**: it forwards the phone's connection to a port the computer
 * registered, and knows nothing about dsh, SSH or the app. That is deliberate — the phone always
 * talks to `127.0.0.1:<local>`, so the `Host` authority dsh sees (and the cookie bound to it)
 * stays loopback whether the bytes came over a direct SSH forward or through a relay.
 *
 * [host] is the relay's public host, [port] the relay's control port (the registration API), and
 * [token] the shared secret the computer uses to register and the phone uses to redeem. A relay
 * with no token is only usable by a computer that registered openly, which is not a supported
 * setup. The token lives in the app's private files dir and never leaves the device.
 */
@Serializable
data class RelayConfig(
    /** A stable id, so a Host can point at one and the UI can edit it. */
    val id: String,
    /** A display name ("我的中继"). */
    val name: String,
    /** The relay's public host or IP. */
    val host: String,
    /** The relay's control port (the registration/lookup API), 1..65535. */
    val port: Int,
    /** The shared secret: the computer registers with it, the phone redeems with it. */
    val token: String,
) {
    /** The control API's base URL (`http://<host>:<port>`). */
    val baseUrl: String get() = "http://" + host + ":" + port
}

/** What the phone asks a relay for: the public port a given computer registered. */
data class RelayLease(
    /** The relay's public host, as reachable from the phone. */
    val relayHost: String,
    /** The public port that reaches the computer's dsh listener. */
    val relayPort: Int,
)
