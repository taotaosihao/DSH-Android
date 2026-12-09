package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.data.RemoteHost

/**
 * Why a remote Host could not be used. [message] is shown as-is: it never carries a token, a cookie
 * or a key, only the Host's own reason or an ssh(1) diagnostic.
 */
class RemoteHostException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A remote dsh installation the phone can drive: its entry point and, when readable, its version. */
data class RemoteRuntime(
    /** Absolute path of the remote dsh entry. */
    val entry: String,
    /** The remote harness version, e.g. `0.2.1-rc.5`; null when the probe could not read it. */
    val version: String? = null,
)

/** Result of one ssh(1) run: exit status ([code], null when the child was signalled) and its output. */
data class SshResult(val code: Int?, val stdout: String, val stderr: String) {
    val ok: Boolean get() = code == 0
    /** A bounded one-line reason for a failure (the last stderr line), never empty. */
    fun failure(): String = stderr.trim().lineSequence().lastOrNull()?.take(300)?.ifBlank { null }
        ?: "ssh exited with status " + code
}

/** One spawned `ssh -N -L` forward: this device's [localPort] to the Host's [remotePort]. */
interface SshTunnel : AutoCloseable {
    val localPort: Int
    val remotePort: Int
}

/**
 * One remote dsh Web runtime the phone drives: a loopback tunnel to the Host's own dsh listener plus
 * the cookie its launch token minted.
 *
 * Authentication is dsh's own browser flow: `GET /` with `?token=…` answers `303` plus
 * `Set-Cookie: dsh-auth-<hash>=…`, and that cookie — bound to the request's `Host` authority, which
 * is the tunnel's own `127.0.0.1:<localPort>` — authorizes every `/api` call. The cookie is a
 * capability: memory only for this connection, never written to disk and never logged.
 */
data class RemoteEndpoint(
    val host: RemoteHost,
    val tunnel: SshTunnel,
    /** The dsh URL as the phone sees it, `http://127.0.0.1:<localPort>`. */
    val baseUrl: String,
    /** The full `Cookie` request header value. */
    val cookie: String,
)

/** One row of the Host's session list (its own session, not a phone copy). */
data class RemoteSession(
    val hostId: String,
    val id: String,
    val title: String,
    val running: Boolean,
    val updatedAt: Long,
    val cwd: String? = null,
)
