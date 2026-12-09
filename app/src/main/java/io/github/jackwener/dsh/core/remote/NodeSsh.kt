package io.github.jackwener.dsh.core.remote

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.RemoteHost
import io.github.jackwener.dsh.core.data.RelayLease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How the phone reaches a Host's sshd.
 *
 * Android ships no \`ssh\` binary (the system image has none, and Termux's lives in its own private
 * dir the app cannot read), so [NodeSsh] drives the app's own Node with the \`ssh2\` library from the
 * engine tree — the same Node and the same tree that run dsh itself, so there is no new native
 * dependency. A device that does have an \`ssh\` (a Linux build of the app, a rooted phone) uses
 * [SystemSsh] instead, and OpenSSH's \`known_hosts\` and \`~/.ssh/config\` are then the trust root.
 *
 * Both do the same two things the rest of \`core/remote\` needs: run one bounded command, and open a
 * loopback forward.
 */
internal interface SshTransport {
    /** One command on the Host; never throws for a non-zero exit (read [SshResult.ok]). */
    suspend fun exec(host: RemoteHost, command: String, timeoutSec: Int, route: RelayLease? = null): SshResult

    /**
     * Starts a loopback forward to the Host's own \`127.0.0.1:<remotePort>\` and returns once it
     * accepts TCP. Throws [RemoteHostException] when it cannot; the returned [SshTunnel.close] stops it.
     */
    suspend fun tunnel(host: RemoteHost, remotePort: Int, readyTimeoutMs: Long, route: RelayLease? = null): SshTunnel
}

/**
 * Runs the app's own Node as a small SSH client (\`js/packages/bundle-android/remote-ssh.mjs\`).
 *
 * The engine tree carries \`ssh2\` and the app starts Node in-process (\`libdshengine\` +
 * [NodeRuntime]), so a Host is reached without a new native dependency. Each call is one child
 * process: a dead Host is a non-zero exit, never a stuck socket.
 *
 * The forward is an ssh direct-tcpip channel, not \`ssh -L\`: it needs no server-side TCP forwarding
 * (so \`AllowTcpForwarding=no\` Hosts work), and the app's HttpURLConnection still talks to a real
 * loopback socket, so dsh's loopback-only bind and its \`Host\`-authority cookie apply unchanged.
 */
@Singleton
class NodeSsh @Inject constructor(
    @ApplicationContext private val context: Context,
    /** The relays this phone knows about (the hop ticket is minted from one). */
    private val relayStore: io.github.jackwener.dsh.core.data.RelayStore,
) : SshTransport {
    /** The engine tree this process installed; its node_modules carry ssh2. */
    private val engineDir: File by lazy { io.github.jackwener.dsh.core.engine.EngineInstaller.install(context) }

    /** The helper script, shipped inside the engine bundle. */
    private val script: File by lazy {
        File(engineDir, "node_modules/@dsh-android/bundle-android/remote-ssh.mjs").apply {
            require(exists()) { "the engine bundle does not carry remote-ssh.mjs" }
        }
    }

    /** The app's own Node launcher (\`files/bin/node\`, linked by EngineInstaller). */
    private val node: File by lazy { File(context.filesDir, "bin/node").apply { require(canExecute()) { "the app has no node at $path" } } }

    override suspend fun exec(host: RemoteHost, command: String, timeoutSec: Int, route: RelayLease?): SshResult = withContext(Dispatchers.IO) {
        val out = StringBuilder()
        val err = StringBuilder()
        val process = start(host, route, listOf("exec", timeoutSec.toString(), command), out, err, null, null)
        val finished = process.waitFor((timeoutSec + 10).toLong(), java.util.concurrent.TimeUnit.SECONDS)
        if (!finished) {
            runCatching { process.destroy() }
            return@withContext SshResult(null, out.toString(), err.toString() + "\nssh timed out")
        }
        SshResult(exitCodeOf(out.toString()), stripMarkers(out.toString()), err.toString())
    }

    override suspend fun tunnel(host: RemoteHost, remotePort: Int, readyTimeoutMs: Long, route: RelayLease?): SshTunnel = withContext(Dispatchers.IO) {
        val out = StringBuilder()
        val err = StringBuilder()
        val ready = java.util.concurrent.CountDownLatch(1)
        val portBox = intArrayOf(0)
        // A relayed dsh is reached through the relay's hop port, not an ssh forward: the hop takes a
        // one-time ticket and pipes the bytes to the computer's dsh listener.
        val ticket = relayedTicket(host, route)
        val args: List<String> = if (ticket != null && route != null) {
            listOf("hop", route.relayHost, route.relayPort.toString(), ticket, (readyTimeoutMs / 1000).toString())
        } else {
            listOf("forward", remotePort.toString(), (readyTimeoutMs / 1000).toString())
        }
        val process = start(host, route, args, out, err, ready, portBox)
        if (!runCatching { ready.await(readyTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(false) || portBox[0] == 0) {
            val tail = err.toString().trim().take(300)
            runCatching { process.destroy() }
            throw RemoteHostException("the SSH forward did not come up" + if (tail.isEmpty()) "" else ": " + tail)
        }
        val localPort = portBox[0]
        object : SshTunnel {
            override val localPort: Int = localPort
            override val remotePort: Int = remotePort
            @Volatile private var closed = false
            override fun close() {
                if (closed) return
                closed = true
                runCatching { process.outputStream.close() }   // stdin EOF is the child's stop signal
                runCatching { process.destroy() }
                LoopbackPorts.release(localPort)
            }
        }
    }

    /** Starts the helper with [args] and returns its process (both pipes drained). */
    private fun start(
        host: RemoteHost,
        route: RelayLease?,
        args: List<String>,
        out: StringBuilder,
        err: StringBuilder,
        ready: java.util.concurrent.CountDownLatch?,
        portBox: IntArray?,
    ): Process {
        val argv = ArrayList<String>()
        argv += node.absolutePath
        argv += script.absolutePath
        argv += args
        val home = File(context.filesDir, "home/largedroid")
        val builder = ProcessBuilder(argv).redirectErrorStream(false).directory(context.filesDir)
        builder.environment().putAll(buildMap {
            // The Host's private key and pinned fingerprint live in the app's private dir; neither is
            // ever written elsewhere or logged.
            put("DSH_REMOTE_HOME", home.absolutePath)
            // A relayed route dials the relay's public port (the computer's sshd is behind it); the
            // SSH user is still the computer's, and the key is still the phone's own.
            put("DSH_REMOTE_SSH_HOST", route?.relayHost ?: "127.0.0.1")
            put("DSH_REMOTE_SSH_PORT", (route?.relayPort ?: host.port ?: 22).toString())
            put("DSH_REMOTE_SSH_USER", sshUserOf(host))
            // A Host whose dsh is not under ~/.dsh: the probe's script reads both.
            host.remoteDshHome?.takeIf { it.isNotBlank() }?.let { put("DSH_REMOTE_DSH_HOME", it) }
            host.entry?.takeIf { it.isNotBlank() }?.let { put("DSH_REMOTE_ENTRY", it) }
        })
        val process = builder.start()
        drain(process.inputStream, out, ready, portBox)
        drain(process.errorStream, err, null, null)
        return process
    }

    /**
     * A hop ticket for a relayed route, or null for a direct one.
     *
     * The relay's hop port is public, so it forwards only for a peer that presents a one-time ticket
     * (the phone proves it holds the token by exchanging it). A direct SSH link needs none: the
     * sshd is reached over the LAN.
     */
    private suspend fun relayedTicket(host: RemoteHost, route: RelayLease?): String? {
        if (route == null) return null
        val relay = relayStore.current().firstOrNull { it.host == route.relayHost }
            ?: throw RemoteHostException("the relay used for this link is no longer configured")
        return RelayClient.hopTicket(relay, host.id)
    }

    /** The login user: the Host row's \`user@\` part, else the LargeDroid container user. */
    private fun sshUserOf(host: RemoteHost): String {
        val at = host.destination.indexOf('@')
        if (at <= 0) return "arlinux"
        return host.destination.substring(0, at)
    }

    /** Reads one pipe to the end, picking out the ready/exit markers as they arrive. */
    private fun drain(
        stream: java.io.InputStream,
        into: StringBuilder,
        ready: java.util.concurrent.CountDownLatch?,
        portBox: IntArray?,
    ) {
        Thread({
            try {
                stream.bufferedReader().use { input ->
                    val buffer = CharArray(4096)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        val chunk = String(buffer, 0, read)
                        READY.find(chunk)?.let { match ->
                            portBox?.let { box ->
                                box[0] = match.groupValues[1].toIntOrNull() ?: 0
                                ready?.countDown()
                            }
                        }
                        into.append(chunk)
                    }
                }
            } catch (_: Exception) {
            } finally {
                ready?.countDown()   // never leave the caller waiting on a closed pipe
            }
        }, "ssh2-out").apply { isDaemon = true }.start()
    }

    private fun exitCodeOf(out: String): Int? =
        EXIT.findAll(out).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()

    /** The command's own stdout, without the helper's bookkeeping line. */
    private fun stripMarkers(out: String): String =
        out.lineSequence().filterNot { it.startsWith("__SSH2_") }.joinToString("\n")

    private companion object {
        val READY = Regex("__SSH2_READY__ (\\d+)")
        val EXIT = Regex("__SSH2_EXIT__ (\\d+)")
    }
}
