package com.eddyizm.tempus.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsOfflineDecisionTest {

    @Test
    fun serverFetchAllowedOnlyWhenOnlineAndNotForced() {
        assertTrue(OfflineLyricsFetcher.canFetchFromServer(false, false, false, false))
        assertFalse(OfflineLyricsFetcher.canFetchFromServer(true, false, false, false))
        assertFalse(OfflineLyricsFetcher.canFetchFromServer(false, true, false, false))
        assertFalse(OfflineLyricsFetcher.canFetchFromServer(false, false, true, false))
        assertFalse(OfflineLyricsFetcher.canFetchFromServer(false, false, false, true))
    }

    @Test
    fun lrclibAllowedWhenInternetAndNotForced() {
        assertTrue(OfflineLyricsFetcher.canUseLrclib(false, true, false))
        assertFalse(OfflineLyricsFetcher.canUseLrclib(true, true, false))
        assertFalse(OfflineLyricsFetcher.canUseLrclib(false, false, false))
        assertFalse(OfflineLyricsFetcher.canUseLrclib(false, true, true))
    }

    @Test
    fun lrclibAllowedForHubTrackWithMetadata() {
        assertTrue(OfflineLyricsFetcher.canUseLrclib(false, true, true, true))
        assertFalse(OfflineLyricsFetcher.canUseLrclib(false, true, true, false))
        assertFalse(OfflineLyricsFetcher.canUseLrclib(true, true, true, true))
        assertFalse(OfflineLyricsFetcher.canUseLrclib(false, false, true, true))
    }
}