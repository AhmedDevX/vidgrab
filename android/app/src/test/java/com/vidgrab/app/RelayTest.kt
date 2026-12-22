package com.vidgrab.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The relay settings are the one part of sharing over the internet that has to be right before any transfer can work:
 * a wrong address or a missing credential does not fail loudly, it fails at the moment someone is waiting for a file.
 * These are the rules, checked without a network and without the WebRTC library.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RelayTest {

    private fun app(): Context = ApplicationProvider.getApplicationContext()

    @Test
    fun freshInstallHasStunOnlyAndNoRelay() {
        Relay.clearTurn(app())
        val servers = Relay.servers(app())
        assertEquals("one server: STUN", 1, servers.size)
        assertEquals(listOf(Relay.DEFAULT_STUN), servers[0].urls)
        assertTrue("STUN carries no credential", servers[0].username.isEmpty() && servers[0].credential.isEmpty())
        assertFalse("nothing is relayed until it is configured", Relay.relayConfigured(app()))
    }

    @Test
    fun configuredRelayComesAfterStun() {
        Relay.setTurn(app(), "turn:relay.example.com:3478", "wagha", "s3cret")
        assertTrue(Relay.relayConfigured(app()))
        val servers = Relay.servers(app())
        assertEquals("STUN then the relay", 2, servers.size)
        assertEquals(listOf(Relay.DEFAULT_STUN), servers[0].urls)
        assertEquals(listOf("turn:relay.example.com:3478"), servers[1].urls)
        assertEquals("wagha", servers[1].username)
        assertEquals("s3cret", servers[1].credential)
        Relay.clearTurn(app())
    }

    @Test
    fun aHalfConfiguredRelayIsNotUsed() {
        Relay.clearTurn(app())
        Relay.setTurn(app(), "turn:relay.example.com:3478", "wagha", "")
        assertFalse("a URL and a username with no credential cannot authenticate", Relay.relayConfigured(app()))
        assertEquals("so only STUN is used", 1, Relay.servers(app()).size)
        assertEquals("The relay needs a credential.", Relay.problem("turn:relay.example.com:3478", "wagha", ""))
        Relay.clearTurn(app())
    }

    @Test
    fun problemNamesTheMistake() {
        assertEquals("", Relay.problem("", "", ""))
        assertTrue(Relay.problem("relay.example.com:3478", "u", "c").contains("turn:"))
        assertTrue(Relay.problem("turn://relay.example.com", "u", "c").contains("//"))
        assertTrue(Relay.problem("turn:", "u", "c").contains("host"))
        assertTrue(Relay.problem("turns:relay.example.com:5349", "u", "").contains("credential"))
        assertEquals("turns: is allowed", "", Relay.problem("turns:relay.example.com:5349", "u", "c"))
    }

    @Test
    fun theCredentialIsNeverInTheDescription() {
        Relay.setTurn(app(), "turn:relay.example.com:3478", "wagha", "top-secret-value")
        val described = Relay.describe(app())
        assertTrue("the address is there", described.contains("turn:relay.example.com:3478"))
        assertTrue("the username is there", described.contains("wagha"))
        assertFalse("the credential is not: " + described, described.contains("top-secret-value"))
        Relay.clearTurn(app())
    }

    @Test
    fun clearingLeavesStunWorking() {
        Relay.setTurn(app(), "turn:relay.example.com:3478", "wagha", "c")
        Relay.clearTurn(app())
        assertEquals(1, Relay.servers(app()).size)
        assertEquals(Relay.DEFAULT_STUN, Relay.servers(app())[0].urls[0])
    }
}
