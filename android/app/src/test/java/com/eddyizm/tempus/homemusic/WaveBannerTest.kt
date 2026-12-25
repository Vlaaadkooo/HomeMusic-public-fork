package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.homemusic.WaveBanner.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveBannerTest {

    private fun state(
        hubEnabled: Boolean = true,
        mediaPresent: Boolean = true,
        dislikesApplies: Boolean = true,
        seedPresent: Boolean = true,
        forcedOffline: Boolean = false,
        connected: Boolean = true,
        effectiveOffline: Boolean = false,
    ) = WaveBanner.state(hubEnabled, mediaPresent, dislikesApplies, seedPresent, forcedOffline, connected, effectiveOffline)

    @Test fun onlineSuitableTrackShowsClickableBanner() {
        val s = state()
        assertTrue(s.visible)
        assertTrue(s.clickable)
        assertEquals(Reason.ONLINE, s.reason)
    }

    @Test fun notSuitableTrackHidesBanner() {
        assertFalse(state(mediaPresent = false).visible)
        assertFalse(state(dislikesApplies = false).visible)
        assertFalse(state(seedPresent = false).visible)
        assertFalse(state(hubEnabled = false).visible)
    }

    @Test fun forcedOfflineShowsBannerButNotClickable() {
        val s = state(forcedOffline = true)
        assertTrue(s.visible)
        assertFalse(s.clickable)
        assertEquals(Reason.FORCED_OFFLINE, s.reason)
    }

    @Test fun noNetworkShowsBannerButNotClickable() {
        val s = state(connected = false)
        assertTrue(s.visible)
        assertFalse(s.clickable)
        assertEquals(Reason.NO_NETWORK, s.reason)
    }

    @Test fun serverUnreachableShowsBannerButNotClickable() {
        val s = state(effectiveOffline = true)
        assertTrue(s.visible)
        assertFalse(s.clickable)
        assertEquals(Reason.SERVER_UNREACHABLE, s.reason)
    }
}