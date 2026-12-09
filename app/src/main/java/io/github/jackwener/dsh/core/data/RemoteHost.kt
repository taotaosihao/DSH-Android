package io.github.jackwener.dsh.core.data

import kotlinx.serialization.Serializable

/**
 * One remote computer the user paired, as the app stores it.
 *
 * [target] is the ssh login: a `user@host` pair or a bare host the user logs into. [port] is the
 * ssh port (null = 22), [remoteDshHome] is the remote `DSH_HOME` when dsh does not live under
 * `~/.dsh`, and [entry] pins the remote dsh entry when the probe cannot find it (see
 * core/remote/RemoteRuntimeProbe).
 *
 * No credential is stored: the private key and the pinned host fingerprint live in the app's own
 * private dir (see core/remote/NodeSsh), and the Host's own `known_hosts` is not used — the app has
 * no OpenSSH trust store to read.
 */
@Serializable
data class RemoteHost(
    val id: String,
    val name: String,
    val target: String,
    val port: Int? = null,
    val remoteDshHome: String? = null,
    val entry: String? = null,
    /**
     * The relay to fall back to when the computer is not on this network (a [RelayConfig.id]).
     *
     * Null = direct only. The phone still prefers a direct SSH link whenever the computer answers
     * on the LAN; the relay is only the fallback, so a Host that also has a relay id is not slower
     * at home.
     */
    val relayId: String? = null,
) {
    /** The ssh destination exactly as ssh(1) wants it on its command line. */
    val destination: String get() = target.trim()
}
