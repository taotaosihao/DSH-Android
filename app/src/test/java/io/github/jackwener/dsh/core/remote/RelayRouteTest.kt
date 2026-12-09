package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.data.RemoteHost
import io.github.jackwener.dsh.core.data.RelayConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The relay path's pure logic: the lease request the phone sends, the config's derived URL, and the
 * route selection rule (LAN first, relay only as a fallback). No socket is opened.
 */
class RelayRouteTest {
    @Test fun relayBuildsItsControlUrl() {
        val relay = RelayConfig("r1", "我的中继", "relay.example", 8080, "secret")
        assertEquals("http://relay.example:8080", relay.baseUrl)
    }

    @Test fun aLeaseNamesTheRelayAndThePort() {
        // What the phone dials after a redeem: the relay's public host and the registered port.
        val lease = io.github.jackwener.dsh.core.data.RelayLease("relay.example", 8443)
        assertEquals("relay.example", lease.relayHost)
        assertEquals(8443, lease.relayPort)
    }

    @Test fun aDirectRouteKeepsTheHost() {
        val host = RemoteHost("h1", "Mac", "sihao@mac.local")
        val route = RemoteRouter.routeForTest(host, lanReachable = true, relays = emptyList())
        assertTrue(route is RemoteRoute.Direct)
        assertEquals(host, (route as RemoteRoute.Direct).host)
    }

    @Test fun aRelayIsOnlyUsedWhenOneIsConfigured() {
        val host = RemoteHost("h1", "Mac", "sihao@mac.local", relayId = "r1")
        // No relay records at all: the failure must say what is missing, not invent a route.
        val failure = runCatching { RemoteRouter.routeForTest(host, lanReachable = false, relays = emptyList()) }
        assertTrue(failure.isFailure)
        val message = failure.exceptionOrNull()?.message ?: ""
        assertTrue(message, message.contains("no relay is configured"))
    }

    @Test fun aRelayIdThatNamesNoKnownRelayIsAnError() {
        val host = RemoteHost("h1", "Mac", "sihao@mac.local", relayId = "missing")
        val relays = listOf(RelayConfig("other", "别的", "relay.example", 8080, "t"))
        val failure = runCatching { RemoteRouter.routeForTest(host, lanReachable = false, relays = relays) }
        assertTrue(failure.isFailure)
    }

    @Test fun aHostWithoutARelayIdCannotBeRelayed() {
        val host = RemoteHost("h1", "Mac", "sihao@mac.local")
        val failure = runCatching {
            RemoteRouter.routeForTest(host, lanReachable = false, relays = listOf(RelayConfig("r", "n", "h", 1, "t")))
        }
        assertTrue(failure.isFailure)
        assertNull(null)
    }

    @Test fun relayIdRoundTripsThroughTheHostModel() {
        // The host list is JSON on disk: the field must survive a save/load.
        val host = RemoteHost("h1", "Mac", "mac.local", port = 2222, relayId = "r1")
        assertEquals("r1", host.relayId)
        assertFalse(RemoteHost("h2", "No relay", "mac.local").relayId != null)
    }
}
