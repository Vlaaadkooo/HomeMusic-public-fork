package com.eddyizm.tempus.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalAudioMatchTest {
    @Test
    fun matchesFormattingDifferencesInTitleAndArtist() {
        val candidate = AudioMatchCandidate(
            id = "navidrome-1",
            title = "Déjà Vu",
            artist = "Beyonce & Jay-Z",
            album = "B'Day",
            durationSeconds = 210,
        )

        val match = ExternalAudioMatch.findUniqueMatch(
            AudioMatchMetadata(
                title = "Deja Vu",
                artist = "Beyoncé feat. Jay Z",
                album = "B Day",
                durationSeconds = 211,
            ),
            listOf(candidate),
        )

        assertSame(candidate, match)
    }

    @Test
    fun missingArtistRequiresAUniqueCloseDurationMatch() {
        val candidate = AudioMatchCandidate("one", "Intro", "Artist", durationSeconds = 91)

        assertSame(
            candidate,
            ExternalAudioMatch.findUniqueMatch(
                AudioMatchMetadata("Intro", durationSeconds = 92),
                listOf(candidate),
            ),
        )
        assertNull(
            ExternalAudioMatch.findUniqueMatch(
                AudioMatchMetadata("Intro"),
                listOf(candidate),
            ),
        )
    }

    @Test
    fun ambiguousSameTitleAndMetadataDoesNotGuess() {
        val candidates = listOf(
            AudioMatchCandidate("one", "Intro", "Artist", "First", 91),
            AudioMatchCandidate("two", "Intro", "Artist", "Second", 91),
        )

        assertNull(
            ExternalAudioMatch.findUniqueMatch(
                AudioMatchMetadata("Intro", "Artist", durationSeconds = 91),
                candidates,
            ),
        )
    }

    @Test
    fun rejectsDifferentDurationVersionsAndDifferentArtists() {
        val candidates = listOf(
            AudioMatchCandidate("long-version", "Song", "Artist", durationSeconds = 240),
            AudioMatchCandidate("other-artist", "Song", "Someone Else", durationSeconds = 181),
        )

        assertNull(
            ExternalAudioMatch.findUniqueMatch(
                AudioMatchMetadata("Song", "Artist", durationSeconds = 180),
                candidates,
            ),
        )
    }

    @Test
    fun filenameFallbackExtractsTrackNumberArtistTitleAndAlbum() {
        assertEquals(
            AudioMatchMetadata("My Song", "Some Artist", "My Album"),
            ExternalAudioMatch.fromFileName("03 - Some Artist - My Song (My Album).flac"),
        )
    }

    @Test
    fun filenameWithoutArtistStillProvidesTitle() {
        assertEquals(
            AudioMatchMetadata("A song"),
            ExternalAudioMatch.fromFileName("A song.mp3"),
        )
    }

    @Test
    fun uriBasedLocalIdIsStableAndNamespaced() {
        val first = ExternalAudioMatch.localId("content://example/document/track")
        assertEquals(first, ExternalAudioMatch.localId("content://example/document/track"))
        assertTrue(first.startsWith("local:"))
    }
}
