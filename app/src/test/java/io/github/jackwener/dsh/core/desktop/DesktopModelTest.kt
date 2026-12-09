package io.github.jackwener.dsh.core.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The desktop layer's pure rules: one active bundle, the environment a Linux client needs, and the
 * state machine the UI renders. No Android, no native library.
 */
class DesktopModelTest {
    private fun bundle(id: String, active: Boolean = false) =
        LinuxBundle(id, id.uppercase(), "/rootfs/" + id, "/home/" + id, "1.0", active)

    @Test fun aSessionHandsOutTheProtocolEnvironment() {
        val session = DesktopSession("debian", "wayland-0", ":0", 1080, 2400, running = true)
        val env = session.environment("/home/x")
        assertEquals("/home/x", env["HOME"])
        assertEquals("/home/x/run", env["XDG_RUNTIME_DIR"])
        assertEquals("wayland-0", env["WAYLAND_DISPLAY"])
        assertEquals(":0", env["DISPLAY"])
    }

    @Test fun statesAreDistinct() {
        val states = listOf(
            DesktopState.Stopped(),
            DesktopState.Starting("debian"),
            DesktopState.Running(DesktopSession("debian", "wayland-0", ":0", 1, 1, true)),
            DesktopState.Failed("nope"),
        )
        assertEquals(4, states.distinct().size)
        assertTrue(states[0] is DesktopState.Stopped)
        assertTrue(states[3] is DesktopState.Failed)
    }

    @Test fun onlyARunningStateHasASession() {
        assertNull(desktopSession(DesktopState.Stopped()))
        assertNull(desktopSession(DesktopState.Failed("x")))
        assertNull(desktopSession(DesktopState.Starting("x")))
        assertTrue(desktopSession(DesktopState.Running(DesktopSession("d", "wayland-0", ":0", 1, 1, true))) != null)
    }

    private fun desktopSession(state: DesktopState): DesktopSession? =
        (state as? DesktopState.Running)?.session

    @Test fun aFailedStartKeepsItsReason() {
        val state: DesktopState = DesktopState.Failed("the bundle Debian is not installed on this device")
        val message = (state as DesktopState.Failed).message
        assertTrue(message, message.contains("not installed"))
        assertFalse(message.isBlank())
    }

    @Test fun theModelCanHoldSeveralActiveFlags() {
        // Uniqueness is BundleStore.setActive's job; the data class must not pretend to enforce it.
        val a = bundle("a", active = true)
        val b = bundle("b", active = false)
        assertEquals("a", listOf(a, b).first { it.active }.id)
    }
}
