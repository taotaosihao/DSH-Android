package io.github.jackwener.dsh.core.remote

import java.net.ServerSocket

/**
 * Loopback ports for the phone's SSH forwards.
 *
 * A forward needs a free 127.0.0.1 port on this device. Reserving one by binding and closing is
 * inherently racy (another process can take it in between), so the port is only a hint: the caller
 * must treat "the forward did not come up" as a retryable failure, never as a hard error. Ports are
 * recycled after the forward closes, so a long session does not exhaust the ephemeral range.
 */
internal object LoopbackPorts {
    private val inUse = java.util.Collections.synchronizedSet(HashSet<Int>())

    /** A free loopback port, reserved so two forwards in this process do not pick the same one. */
    fun reserve(): Int {
        repeat(64) {
            try {
                ServerSocket(0).use { socket ->
                    val port = socket.localPort
                    if (inUse.add(port)) return port
                }
            } catch (_: Exception) {
                // A port race: try the next one.
            }
        }
        error("no free loopback port for the SSH forward")
    }

    /** Returns a port to the pool once its forward is gone. */
    fun release(port: Int) {
        inUse.remove(port)
    }
}
