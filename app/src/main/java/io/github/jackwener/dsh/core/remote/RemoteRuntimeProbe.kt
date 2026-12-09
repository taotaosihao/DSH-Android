package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.data.RemoteHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Finds the remote harness over SSH and, when the user asks, starts it there.
 *
 * Everything is one bounded \`sh -c\` script per SSH round trip (absolute paths only, so no login
 * shell is needed):
 *
 * 1. [probe] — locate a Node and a dsh entry, then print \`ENTRY=<path>\` and \`VERSION=<version>\`.
 * 2. [start] — boot dsh's own Web profile (\`--profile web --host 127.0.0.1 --port 0 --no-open\`)
 *    under the remote \`DSH_HOME\` (or the Host's \`remoteDshHome\`), detached with \`nohup\` so it
 *    outlives the SSH session.
 * 3. [tokenUrl] — read the tokenized URL the booted dsh printed (\`http://127.0.0.1:<port>/?token=…\`).
 *
 * The token is a capability the Host printed: it is read only to mint the connection cookie, never
 * written to disk and never logged by the app.
 */
internal class RemoteRuntimeProbe(
    private val ssh: SshTransport,
    /** Set when the phone reaches the Host through a relay (the probe dials the relay's port). */
    private val lease: io.github.jackwener.dsh.core.data.RelayLease? = null,
) {
    /** The Host's runtime, or null when it has no dsh installation ([allowStart] false). */
    suspend fun probe(host: RemoteHost, allowStart: Boolean = false): RemoteRuntime? = withContext(Dispatchers.IO) {
        probeOnce(host) ?: run {
            if (!allowStart) return@run null
            start(host)
            probeOnce(host)
        }
    }

    /** [probe], failing when the Host has no usable dsh even after a start attempt. */
    suspend fun require(host: RemoteHost, allowStart: Boolean = false): RemoteRuntime = withContext(Dispatchers.IO) {
        probe(host, allowStart) ?: throw RemoteHostException("no usable dsh installation on " + host.name)
    }

    /**
     * The Host's tokenized dsh URL. A Host whose dsh web is already running (its log carries a
     * token) is reused; otherwise one is booted here and the URL read from its log.
     */
    suspend fun tokenUrl(host: RemoteHost, allowStart: Boolean = true): String? = withContext(Dispatchers.IO) {
        runningUrl(host)?.let { return@withContext it }
        if (!allowStart) return@withContext null
        // A dsh this app started earlier but whose URL is gone (the Host rebooted, or the log rotated):
        // stop that pid before booting a fresh one, so two harnesses never race for the same profile.
        stopExisting(host)
        start(host)
        val log = ssh.exec(host, READ_LOG_SCRIPT, timeoutSec = LOG_TIMEOUT_SEC, lease)
        if (!log.ok) return@withContext null
        WEB_URL.findAll(log.stdout).lastOrNull()?.value
    }

    /** Boots the Web profile (bounded) and waits for it to print a URL. */
    suspend fun start(host: RemoteHost): Boolean = withContext(Dispatchers.IO) {
        val started = ssh.exec(host, START_SCRIPT, timeoutSec = START_TIMEOUT_SEC, lease)
        if (!started.ok) throw RemoteHostException("could not start the remote harness: " + started.failure())
        // The process needs a moment to bind and print its URL; poll the log briefly.
        repeat(10) {
            val log = ssh.exec(host, READ_LOG_SCRIPT, timeoutSec = LOG_TIMEOUT_SEC, lease)
            if (log.ok && WEB_URL.findAll(log.stdout).any()) return@withContext true
            delay(800)
        }
        true
    }

    /** Stops the dsh web this app started (its pidfile records a process the app owns). */
    suspend fun stop(host: RemoteHost): Boolean = withContext(Dispatchers.IO) {
        ssh.exec(host, STOP_SCRIPT, timeoutSec = 20, lease).ok
    }

    /**
     * Stops a dsh web this app started earlier (its pidfile is ours) and waits for its URL to go.
     *
     * A Host whose 3080 is the user's own \`dsh web\` must never be stopped: the Host runs the app's
     * harness on an ephemeral port (\`--port 0\`) with its own pidfile, so the app only ever stops the
     * process it started.
     */
    private suspend fun stopExisting(host: RemoteHost): Boolean {
        val stopped = ssh.exec(host, STOP_SCRIPT, timeoutSec = 20, lease)
        if (!stopped.ok) return false
        repeat(15) {
            val log = ssh.exec(host, READ_LOG_SCRIPT, timeoutSec = LOG_TIMEOUT_SEC, lease)
            if (log.ok && WEB_URL.findAll(log.stdout).none()) return true
            delay(400)
        }
        return true
    }

    private suspend fun probeOnce(host: RemoteHost): RemoteRuntime? {
        val result = ssh.exec(host, PROBE_SCRIPT, timeoutSec = PROBE_TIMEOUT_SEC, lease)
        if (!result.ok) {
            if (result.code == 255) throw RemoteHostException("ssh to " + host.name + " failed: " + result.failure())
            return null
        }
        return parse(result.stdout)
    }

    /** The last tokenized URL in the Host's log, or null when the log has none. */
    private suspend fun runningUrl(host: RemoteHost): String? {
        val log = ssh.exec(host, READ_LOG_SCRIPT, timeoutSec = LOG_TIMEOUT_SEC, lease)
        if (!log.ok) return null
        return WEB_URL.findAll(log.stdout).lastOrNull()?.value
    }

    companion object {
        private const val PROBE_TIMEOUT_SEC = 30
        private const val START_TIMEOUT_SEC = 45
        private const val LOG_TIMEOUT_SEC = 20

        /** dsh web prints exactly this on startup. */
        internal val WEB_URL = Regex("https?://127[.]0[.]0[.]1:[0-9]+/[?]token=[A-Za-z0-9_.~-]+")

        /** \`ENTRY=<path>\` / \`VERSION=<version>\` → a runtime, or null when the script found no entry. */
        fun parse(output: String): RemoteRuntime? {
            val entry = Regex("^ENTRY=(.+)$", RegexOption.MULTILINE).find(output)?.groupValues?.get(1)?.trim()
                ?.takeUnless { it.isEmpty() || it == "-" } ?: return null
            val version = Regex("^VERSION=(.+)$", RegexOption.MULTILINE).find(output)?.groupValues?.get(1)?.trim()
                ?.takeUnless { it.isEmpty() || it == "-" }
            return RemoteRuntime(entry, version)
        }

        /** Node candidates, then the dsh entry: one bounded script per probe. */
        internal val PROBE_SCRIPT: String = "" +
            "ENTRY=''\nVERSION=''\n" +
            "if [ -n \"\${DSH_REMOTE_ENTRY:-}\" ]; then ENTRY=\"\$DSH_REMOTE_ENTRY\"; fi\n" +
            "if [ -z \"\$ENTRY\" ] && [ -f \"\$HOME/.dsh-remote/entry\" ]; then ENTRY=\"\$(cat \"\$HOME/.dsh-remote/entry\" 2>/dev/null)\"; fi\n" +
            "NODE_BIN=''\n" +
            "for CANDIDATE in \"\$(command -v node 2>/dev/null)\" \"\$HOME/.nvm/versions/node\"/*/bin/node \"\$HOME/.local/bin/node\" /usr/local/bin/node /opt/homebrew/bin/node /usr/bin/node; do\n" +
            "  if [ -n \"\$CANDIDATE\" ] && [ -x \"\$CANDIDATE\" ]; then NODE_BIN=\"\$CANDIDATE\"; break; fi\n" +
            "done\n" +
            "if [ -z \"\$ENTRY\" ] && [ -n \"\$NODE_BIN\" ]; then\n" +
            "  ENTRY=\"\$(node -e 'try{process.stdout.write(require.resolve(\"@deepseek-ai/dsh/lib/bin.js\"))}catch(e){}' 2>/dev/null)\"\n" +
            "fi\n" +
            "if [ -z \"\$ENTRY\" ] || [ ! -f \"\$ENTRY\" ]; then echo 'ENTRY=-'; exit 0; fi\n" +
            "if [ -n \"\$NODE_BIN\" ]; then VERSION=\"\$(node \"\$ENTRY\" --version 2>/dev/null | head -n 1)\"; fi\n" +
            "echo \"ENTRY=\$ENTRY\"\n" +
            "if [ -n \"\$VERSION\" ]; then echo \"VERSION=\$VERSION\"; else echo 'VERSION=unknown'; fi\n" +
            "exit 0"

        /** Boots the Web profile under the remote DSH_HOME and records its pid. */
        internal val START_SCRIPT: String = "" +
            "NODE_BIN=''\n" +
            "for CANDIDATE in \"\$(command -v node 2>/dev/null)\" \"\$HOME/.nvm/versions/node\"/*/bin/node \"\$HOME/.local/bin/node\" /usr/local/bin/node /opt/homebrew/bin/node /usr/bin/node; do\n" +
            "  if [ -n \"\$CANDIDATE\" ] && [ -x \"\$CANDIDATE\" ]; then NODE_BIN=\"\$CANDIDATE\"; break; fi\n" +
            "done\n" +
            "if [ -z \"\$NODE_BIN\" ]; then echo 'no node on the remote Host' >&2; exit 1; fi\n" +
            "ENTRY=''\n" +
            "if [ -n \"\${DSH_REMOTE_ENTRY:-}\" ]; then ENTRY=\"\$DSH_REMOTE_ENTRY\";\n" +
            "elif [ -f \"\$HOME/.dsh-remote/entry\" ]; then ENTRY=\"\$(cat \"\$HOME/.dsh-remote/entry\" 2>/dev/null)\";\n" +
            "else ENTRY=\"\$(node -e 'try{process.stdout.write(require.resolve(\"@deepseek-ai/dsh/lib/bin.js\"))}catch(e){}' 2>/dev/null)\"; fi\n" +
            "if [ -z \"\$ENTRY\" ] || [ ! -f \"\$ENTRY\" ]; then echo 'no dsh installation on the remote Host' >&2; exit 1; fi\n" +
            "mkdir -p \"\$HOME/.dsh-remote\" || exit 1\n" +
            "OLD=\"\$(cat \"\$HOME/.dsh-remote/web.pid\" 2>/dev/null || true)\"\n" +
            "case \"\$OLD\" in ''|*[!0-9]*) ;; *) kill -TERM \"\$OLD\" 2>/dev/null || true; sleep 1 ;; esac\n" +
            "nohup \"\$NODE_BIN\" \"\$ENTRY\" --profile web --host 127.0.0.1 --port 0 --no-open >>\"\$HOME/.dsh-remote/web.log\" 2>&1 &\n" +
            "echo \$! > \"\$HOME/.dsh-remote/web.pid\"\n" +
            "sleep 2\n" +
            "exit 0"

        /** Tail of the Host's own log (the URL line dsh prints once it is up). */
        internal val READ_LOG_SCRIPT: String = "tail -n 20 \"\$HOME/.dsh-remote/web.log\" 2>/dev/null"

        /** Stops the dsh web this app started (the pidfile records a process the app owns). */
        internal val STOP_SCRIPT: String = "P=\"\$(cat \"\$HOME/.dsh-remote/web.pid\" 2>/dev/null || true)\"; " +
            "case \"\$P\" in ''|*[!0-9]*) exit 0;; esac; kill -TERM \"\$P\" 2>/dev/null || true; " +
            "rm -f \"\$HOME/.dsh-remote/web.pid\"; exit 0"
    }
}
