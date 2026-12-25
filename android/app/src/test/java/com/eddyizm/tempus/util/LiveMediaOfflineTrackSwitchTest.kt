package com.eddyizm.tempus.util

import com.eddyizm.tempus.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LiveMediaOfflineTrackSwitchTest {

    @Test
    fun switchingTracksOfflineKeepsNewTrack() {
        val tracker = LiveMediaTracker()
        val a = Child("track-a")
        val b = Child("track-b")

        tracker.beginTrack("track-a", a)
        assertEquals("track-a", tracker.getLiveMedia()?.id)

        // Offline: no network enrichment arrives for track A.
        // Switch to track B.
        tracker.beginTrack("track-b", b)
        assertEquals("track-b", tracker.getLiveMedia()?.id)

        // A stale response for track A must not overwrite track B.
        val applied = tracker.applyNetworkResult(1, "track-a", a)
        assertFalse(applied)
        assertEquals("track-b", tracker.getLiveMedia()?.id)
    }

    @Test
    fun networkEnrichmentAppliesForCurrentTrack() {
        val tracker = LiveMediaTracker()
        val b = Child("track-b")
        val enriched = Child("track-b").apply { title = "Enriched" }

        val gen = tracker.beginTrack("track-b", b)
        val applied = tracker.applyNetworkResult(gen, "track-b", enriched)
        org.junit.Assert.assertTrue(applied)
        assertEquals("Enriched", tracker.getLiveMedia()?.title)
    }
}