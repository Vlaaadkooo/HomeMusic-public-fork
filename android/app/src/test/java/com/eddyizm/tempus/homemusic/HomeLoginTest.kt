package com.eddyizm.tempus.homemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeLoginTest {
    @Test
    fun serverAddressGetsASchemeAndLosesTheSlash() {
        assertEquals("https://203.0.113.10:8444", HomeLogin.normalizeServer(" 203.0.113.10:8444/ "))
        assertEquals("http://192.0.2.10:4533", HomeLogin.normalizeServer("http://192.0.2.10:4533"))
        assertEquals("https://music.example.com", HomeLogin.normalizeServer("music.example.com"))
        // a path is kept: Navidrome may live under one
        assertEquals("https://example.com/navidrome", HomeLogin.normalizeServer("https://example.com/navidrome/"))
    }

    @Test
    fun notAnAddress() {
        assertNull(HomeLogin.normalizeServer(""))
        assertNull(HomeLogin.normalizeServer("   "))
        assertNull(HomeLogin.normalizeServer("мама"))
        assertNull(HomeLogin.normalizeServer("http://"))
    }

    @Test
    fun sameServerIgnoresSchemeDefaultsCaseAndSlash() {
        assertTrue(HomeLogin.sameServer("203.0.113.10:8444", "https://203.0.113.10:8444/"))
        assertTrue(HomeLogin.sameServer("HTTPS://Music.Example.com", "music.example.com"))
        assertFalse(HomeLogin.sameServer("https://203.0.113.10:8444", "https://203.0.113.10:8445"))
        assertFalse(HomeLogin.sameServer("http://192.0.2.10:4533", "https://192.0.2.10:4533"))
        assertFalse(HomeLogin.sameServer(null, "https://a.b"))
        assertFalse(HomeLogin.sameServer("", ""))
    }

    @Test
    fun signingInKeepsTheHomeAddressOfTheServerNotOnlyThePublicOne() {
        // the public address typed, the home one kept from the build's pair of it
        assertEquals("http://192.168.1.10:4533", LocalServers.musicPair("https://music.example.com", listOf(null, "http://192.168.1.10:4533")))
        // the home address typed, the public one is the other address
        assertEquals("https://music.example.com", LocalServers.musicPair("http://192.168.1.10:4533", listOf("https://music.example.com")))
    }

    @Test
    fun theSignInTakesAHomeAddressAndATailscaleOne() {
        // a LAN address, a plain host name and a Tailscale address all become the player's kind of address
        assertEquals("http://192.168.1.10:4533", LocalServers.music("192.168.1.10:4533"))
        assertEquals("http://music-pc:4533", LocalServers.music("music-pc"))
        assertEquals("http://100.101.102.103:4533", LocalServers.music("100.101.102.103"))
        assertTrue(LocalServers.isCleartextHost("192.168.1.10"))
        assertTrue(LocalServers.isCleartextHost("100.101.102.103"))
        // and neither is mistaken for the other field in the settings
        assertNull(LocalServers.lan("100.101.102.103"))
        assertNull(LocalServers.tailscale("192.168.1.10"))
    }

    @Test
    fun usernameFromEmail() {
        assertEquals("listener.k", HomeLogin.usernameFromEmail("Listener.K@example.com"))
        assertEquals("test_user-1", HomeLogin.usernameFromEmail("test_user-1@example.com"))
        assertEquals("ab", HomeLogin.usernameFromEmail("a+b@x.y"))
        assertEquals("", HomeLogin.usernameFromEmail(null))
    }
}
