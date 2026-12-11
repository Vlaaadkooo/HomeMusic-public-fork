package com.eddyizm.tempus.homemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalServersTest {
    @Test fun aDelayedOldHubRequestCannotAcquireTheNewServerCredentials() {
        val old = LocalServers.loginTarget("http://a.example:8080", "http://a.example:4533", "http://a.example:4533",
            "http://a.example:8080", null, "listener-a", "example-a")!!
        assertNull(LocalServers.loginTarget(old.base, "http://b.example:4533", "http://b.example:4533",
            "http://b.example:8080", null, "listener-b", "example-b"))
        assertNull(LocalServers.loginTarget(old.base, "http://a.example:4533", "http://b.example:4533",
            "http://a.example:8080", null, "listener-b", "example-b"))
        val otherAccount = LocalServers.loginTarget(old.base, old.music, old.music, old.base, null, "listener-b", "example-b")
        assertNotEquals(old, otherAccount)
        assertFalse(old.toString().contains("example-a"))
    }

    @Test fun aLocalPcGetsTheComposePortsWithoutAnyMaintainerDefault() {
        assertEquals("http://192.0.2.10:4533", LocalServers.music(" 192.0.2.10 "))
        assertEquals("http://music-pc.local:4533", LocalServers.music("music-pc.local"))
        assertEquals("http://music-pc:4533", LocalServers.music("music-pc"))
        assertEquals("http://192.0.2.10:8080", LocalServers.hub("192.0.2.10"))
        assertEquals("http://192.0.2.10:8080", LocalServers.suggestedHub("http://192.0.2.10:4533"))
        assertNull(LocalServers.music(""))
        assertNull(LocalServers.hub(""))
    }

    @Test fun explicitUrlsPortsAndProxyPathsAreKept() {
        assertEquals("http://music-pc:14533", LocalServers.music("music-pc:14533/"))
        assertEquals("https://music.example.com/navidrome", LocalServers.music("https://music.example.com/navidrome/"))
        assertEquals("http://music-pc", LocalServers.hub("http://music-pc/"))
        assertEquals("https://music.example.com:8080", LocalServers.suggestedHub("https://music.example.com/navidrome"))
        assertEquals("http://[2001:db8::1]:4533", LocalServers.music("[2001:db8::1]"))
    }

    @Test fun pastedCredentialsQueriesAndInvalidAddressesAreNotAccepted() {
        val credentialUrl = listOf("http", "user:password@music-pc:4533").joinToString("://")
        assertNull(LocalServers.music(credentialUrl))
        assertNull(LocalServers.music("http://music-pc:4533?token=example"))
        assertNull(LocalServers.music("http://music-pc:4533#secret"))
        assertNull(LocalServers.music("file:///music"))
        assertNull(LocalServers.music("not an address"))
        assertNull(LocalServers.music("http://"))
    }

    @Test fun aHubBindingCannotMatchADifferentMusicServer() {
        assertTrue(LocalServers.same("http://music-pc:4533", "http://music-pc:4533/"))
        assertFalse(LocalServers.same("http://music-pc:4533", "http://other-pc:4533"))
        assertFalse(LocalServers.same("http://music-pc:4533", "http://music-pc:14533"))
        assertFalse(LocalServers.same(null, null))
        assertFalse(LocalServers.same("bad-a", "bad-b"))
    }

    @Test fun lanAndCleartextHostsAreTold() {
        assertTrue(LocalServers.isLanAddress("192.168.1.10:8080"))
        assertTrue(LocalServers.isLanAddress("http://172.16.0.5"))
        assertTrue(LocalServers.isLanAddress("10.1.2.3"))
        assertTrue(LocalServers.isLanAddress("music-pc.local"))
        assertFalse(LocalServers.isLanAddress("172.32.0.1"))
        // Tailscale is remote for the music account, though it needs no TLS
        assertFalse(LocalServers.isLanAddress("100.101.102.103:8080"))
        assertFalse(LocalServers.isLanAddress("203.0.113.10"))
        assertFalse(LocalServers.isLanAddress("music.example.com"))
        assertFalse(LocalServers.isLanAddress(null))

        assertTrue(LocalServers.isCleartextHost("192.168.1.10:8080"))
        assertTrue(LocalServers.isCleartextHost("100.101.102.103:8080"))
        assertFalse(LocalServers.isCleartextHost("203.0.113.10:8445"))
        assertFalse(LocalServers.isCleartextHost("music.example.com"))
    }

    @Test fun hubAddressGetsTheSchemeItsHostNeeds() {
        assertEquals("http://192.168.1.10:8080", LocalServers.normalizeHub("192.168.1.10:8080"))
        assertEquals("http://100.101.102.103:8080", LocalServers.normalizeHub(" 100.101.102.103:8080/ "))
        assertEquals("https://203.0.113.10:8445", LocalServers.normalizeHub("203.0.113.10:8445/"))
        assertEquals("https://hub.example.com", LocalServers.normalizeHub("hub.example.com/#/search"))
        assertEquals("http://192.0.2.10:8080", LocalServers.normalizeHub("http://192.0.2.10:8080/#/search"))
        assertNull(LocalServers.normalizeHub(" "))
        assertNull(LocalServers.normalizeHub(null))
    }

    @Test fun aTailscaleNavidromeAddressIsTheCgnatRangeOnly() {
        assertEquals("http://100.101.102.103:4533", LocalServers.tailscale("100.101.102.103"))
        assertEquals("http://100.64.0.1:14533", LocalServers.tailscale(" 100.64.0.1:14533/ "))
        assertEquals("http://100.127.255.254:4533", LocalServers.tailscale("100.127.255.254"))
        assertNull(LocalServers.tailscale("100.63.0.1"))
        assertNull(LocalServers.tailscale("100.128.0.1"))
        assertNull(LocalServers.tailscale("192.168.1.10:4533"))
        assertNull(LocalServers.tailscale("music.example.com"))
        assertNull(LocalServers.tailscale(" "))
        assertNull(LocalServers.tailscale(null))
        assertTrue(LocalServers.isTailscaleHost("100.100.100.100"))
        assertFalse(LocalServers.isTailscaleHost("100.200.0.1"))
    }

    @Test fun aLanNavidromeAddressIsTheHomeNetworkOnly() {
        assertEquals("http://192.168.1.10:4533", LocalServers.lan("192.168.1.10"))
        assertEquals("http://192.168.1.10:4533", LocalServers.lan(" 192.168.1.10:4533/ "))
        assertEquals("http://10.1.2.3", LocalServers.lan("http://10.1.2.3/"))
        assertEquals("http://music-pc.local:4533", LocalServers.lan("music-pc.local"))
        // a plain host name in the home network, as the sign-in field takes it
        assertEquals("http://music-pc:4533", LocalServers.lan("music-pc"))
        // Tailscale and public addresses have their own fields
        assertNull(LocalServers.lan("100.101.102.103:4533"))
        assertNull(LocalServers.lan("100.64.0.1"))
        assertNull(LocalServers.lan("music.example.com"))
        assertNull(LocalServers.lan("203.0.113.10:4533"))
        assertNull(LocalServers.lan(""))
        assertNull(LocalServers.lan(" "))
        assertNull(LocalServers.lan(null))
        assertNull(LocalServers.lan("not an address"))
    }

    @Test fun theSettingsLanIsPreferredOverTheOneRememberedAtSignIn() {
        assertEquals("http://192.168.1.10:4533", LocalServers.preferredLan("192.168.1.10", "192.168.1.99"))
        assertEquals("http://192.168.1.99:4533", LocalServers.preferredLan(null, "192.168.1.99"))
        assertEquals("http://192.168.1.99:4533", LocalServers.preferredLan(" ", "192.168.1.99"))
        // a value of another kind is not a home address, so the remembered one stays
        assertEquals("http://192.168.1.99:4533", LocalServers.preferredLan("100.101.102.103", "192.168.1.99"))
        assertEquals("http://192.168.1.99:4533", LocalServers.preferredLan("music.example.com", "192.168.1.99"))
        assertNull(LocalServers.preferredLan(null, null))
        assertNull(LocalServers.preferredLan("100.101.102.103", "203.0.113.10"))
    }

    @Test fun bothAlternatesAreNormalizedAndKeptApartFromTheHubBoundIdentity() {
        assertEquals(
            listOf("http://192.168.1.10:4533", "http://100.101.102.103:4533"),
            LocalServers.alternates("https://music.example.com", "192.168.1.10:4533", "100.101.102.103"),
        )
        // an invalid or empty field adds nothing
        assertEquals(emptyList<String>(), LocalServers.alternates("https://music.example.com", "not an address", "nonsense"))
    }

    @Test fun theAlternatesAreTheLanThenTailscaleAndNeverThePublicOne() {
        val server = "https://music.example.com"
        assertEquals(
            listOf("http://192.168.1.10:4533", "http://100.101.102.103:4533"),
            LocalServers.alternates(server, "http://192.168.1.10:4533", "100.101.102.103"),
        )
        assertEquals(listOf("http://100.101.102.103:4533"), LocalServers.alternates(server, null, "100.101.102.103"))
        assertEquals(listOf("http://192.168.1.10:4533"), LocalServers.alternates(server, "http://192.168.1.10:4533", "203.0.113.7"))
        // an alternate equal to the public address is not one (issue #242): nothing to switch to
        assertEquals(emptyList<String>(), LocalServers.alternates(server, server, null))
        assertEquals(emptyList<String>(), LocalServers.alternates(server, null, null))
        assertEquals(listOf("http://100.101.102.103:4533"), LocalServers.alternates(server, "  ", "100.101.102.103:4533/"))
    }

    @Test fun aTailscaleAddressDoesNotChangeTheMusicIdentity() {
        // the Hub is bound to the public address: a Tailscale one is another address of the same server only
        assertFalse(LocalServers.same("https://music.example.com", "http://100.101.102.103:4533"))
        assertTrue(LocalServers.isCleartextHost("100.101.102.103:4533"))
    }

    @Test fun aMusicAccountKeepsTheOtherAddressOfItsServer() {
        assertEquals("http://192.168.1.10:4533", LocalServers.musicPair("https://music.example.com", listOf("http://192.168.1.10:4533")))
        assertEquals("http://192.168.1.10:4533", LocalServers.musicPair("https://music.example.com", listOf("192.168.1.10")))
        assertEquals("https://music.example.com", LocalServers.musicPair("http://192.168.1.10:4533", listOf(null, "https://music.example.com")))
        assertNull(LocalServers.musicPair("http://192.168.1.10:4533", listOf("http://192.168.1.10:4533", "")))
        assertNull(LocalServers.musicPair("https://music.example.com", emptyList()))
    }
}
