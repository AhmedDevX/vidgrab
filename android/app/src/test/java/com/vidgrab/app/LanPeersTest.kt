package com.vidgrab.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The local servers answer the LAN and nothing else. A phone on mobile data can be addressed from the internet, and
 *  these are the addresses that must never get through. */
class LanPeersTest {

    @Test
    fun theLocalNetworkIsAllowed() {
        assertTrue("loopback", LanPeers.isLan("127.0.0.1"))
        assertTrue("10/8", LanPeers.isLan("10.1.2.3"))
        assertTrue("172.16/12 low", LanPeers.isLan("172.16.0.1"))
        assertTrue("172.16/12 high", LanPeers.isLan("172.31.255.254"))
        assertTrue("192.168/16", LanPeers.isLan("192.168.1.24"))
        assertTrue("hotspot link-local", LanPeers.isLan("169.254.10.20"))
        assertTrue("ipv6 loopback", LanPeers.isLan("::1"))
        assertTrue("ipv6 link-local", LanPeers.isLan("fe80::1c2b:3aff:fe4d:5e6f"))
        assertTrue("ipv6 unique local", LanPeers.isLan("fd12:3456:789a::1"))
        assertTrue("ipv4 mapped ipv6", LanPeers.isLan("::ffff:192.168.0.7"))
    }

    @Test
    fun theInternetIsNot() {
        assertFalse("public v4", LanPeers.isLan("8.8.8.8"))
        assertFalse("carrier NAT is not the LAN", LanPeers.isLan("100.64.12.3"))
        assertFalse("172.32 is outside 172.16/12", LanPeers.isLan("172.32.0.1"))
        assertFalse("public v6", LanPeers.isLan("2606:4700:4700::1111"))
        assertFalse("nothing at all", LanPeers.isLan(null))
        assertFalse("empty", LanPeers.isLan("  "))
        assertFalse("nonsense", LanPeers.isLan("not-an-address"))
        assertFalse("short v4", LanPeers.isLan("192.168.1"))
        assertFalse("out of range octet", LanPeers.isLan("192.168.1.300"))
    }
}
