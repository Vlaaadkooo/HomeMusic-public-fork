package com.eddyizm.tempus.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LrclibSelectionTest {

    private fun track(
        trackName: String,
        artist: String,
        album: String? = null,
        duration: Double = 200.0,
        synced: String? = null,
        plain: String? = null,
        instrumental: Boolean = false
    ): OfflineLyricsFetcher.LrclibTrack {
        val t = OfflineLyricsFetcher.LrclibTrack()
        t.trackName = trackName
        t.artistName = artist
        t.albumName = album
        t.duration = duration
        t.syncedLyrics = synced
        t.plainLyrics = plain
        t.instrumental = instrumental
        return t
    }

    @Test
    fun prefersSyncedOverPlain() {
        val candidates = listOf(
            track("Song", "Artist", duration = 200.0, plain = "plain text"),
            track("Song", "Artist", duration = 200.0, synced = "[00:01.00]synced")
        )
        val chosen = OfflineLyricsFetcher.chooseBest(candidates, "Song", "Artist", null, 200)
        assertEquals("[00:01.00]synced", chosen!!.syncedLyrics)
    }

    @Test
    fun choosesClosestDuration() {
        val candidates = listOf(
            track("Song", "Artist", duration = 180.0, synced = "[00:01.00]a"),
            track("Song", "Artist", duration = 200.0, synced = "[00:01.00]b")
        )
        val chosen = OfflineLyricsFetcher.chooseBest(candidates, "Song", "Artist", null, 200)
        assertEquals("[00:01.00]b", chosen!!.syncedLyrics)
    }

    @Test
    fun returnsNullWhenDurationTooFar() {
        val candidates = listOf(track("Song", "Artist", duration = 300.0, synced = "[00:01.00]a"))
        val chosen = OfflineLyricsFetcher.chooseBest(candidates, "Song", "Artist", null, 200)
        assertNull(chosen)
    }

    @Test
    fun returnsNullWhenNoMatch() {
        val candidates = listOf(track("Other", "Someone", duration = 200.0, synced = "[00:01.00]a"))
        val chosen = OfflineLyricsFetcher.chooseBest(candidates, "Song", "Artist", null, 200)
        assertNull(chosen)
    }

    @Test
    fun instrumentalWithoutLyricsReturnsNull() {
        val candidates = listOf(track("Song", "Artist", duration = 200.0, instrumental = true))
        val chosen = OfflineLyricsFetcher.chooseBest(candidates, "Song", "Artist", null, 200)
        assertNull(chosen)
    }
}