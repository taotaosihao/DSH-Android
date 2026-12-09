package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.data.RemoteHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The remote transport's pure logic. No SSH, no network: the parts that must be exactly right are
 * the session id that routes a conversation, the cookie name the Host's dsh accepts, the probe's
 * script output, and the error a failed ssh run reports.
 */
class RemoteTransportTest {
    @Test fun remoteIdRoundTrips() {
        val id = RemoteSessionId.of("mac-studio", "session-01JB2K")
        assertEquals("remote:mac-studio:session-01JB2K", id)
        assertEquals(RemoteSessionId("mac-studio", "session-01JB2K"), RemoteSessionId.parse(id))
        assertTrue(RemoteSessionId.isRemote(id))
    }

    @Test fun localIdsAreNotRemote() {
        listOf(
            "01JB2K3M4N5P6Q7R8S9T",   // a bare UUID: a phone-side engine session
            "remote:",                 // no host
            "remote:host",             // no session
            "remote::session",         // empty host
            "remote:host:",            // empty session
        ).forEach { id ->
            assertFalse(id, RemoteSessionId.isRemote(id))
            assertNull(id, RemoteSessionId.parse(id))
        }
    }

    @Test fun aHostIdMayContainColons() {
        // The session id is the part after the *first* colon.
        assertEquals(RemoteSessionId("host", "a:b"), RemoteSessionId.parse("remote:host:a:b"))
    }

    @Test fun sshFailurePrefersTheLastStderrLine() {
        assertEquals("Host key verification failed.", SshResult(255, "", "Warning: x\nHost key verification failed.").failure())
        assertEquals("ssh exited with status 7", SshResult(7, "", "   ").failure())
        assertTrue(SshResult(0, "ok", "").ok)
    }

    @Test fun probeReadsEntryAndVersion() {
        val runtime = RemoteRuntimeProbe.parse("ENTRY=/opt/dsh/lib/bin.js\nVERSION=0.2.1\n")
        assertEquals("/opt/dsh/lib/bin.js", runtime?.entry)
        assertEquals("0.2.1", runtime?.version)
        assertNull(RemoteRuntimeProbe.parse("ENTRY=-\n"))
        assertNull(RemoteRuntimeProbe.parse(""))
    }

    @Test fun hostKeepsItsTargetVerbatim() {
        // ssh(1) takes the destination as one argument: an alias, user@host or a bracketed IPv6 literal.
        assertEquals("sihao@mac.local", RemoteHost("a", "Mac", "sihao@mac.local").destination)
        assertEquals("work", RemoteHost("b", "Work", "  work  ").destination)
    }

    @Test fun portRangeIsCheckedByTheEditor() {
        // The editor refuses a port outside 1..65535; the model itself stores it verbatim.
        assertEquals(2222, RemoteHost("c", "Container", "arlinux@127.0.0.1", port = 2222).port)
        assertNull(RemoteHost("d", "Default", "arlinux@127.0.0.1").port)
    }
}
