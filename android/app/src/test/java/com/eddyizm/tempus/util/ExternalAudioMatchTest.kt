package com.eddyizm.tempus.util

import com.eddyizm.tempus.model.Download
import com.eddyizm.tempus.subsonic.models.Child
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
    fun duplicateSearchRowsForSameIdDoNotMakeAnOtherwiseUniqueMatchAmbiguous() {
        val candidate = AudioMatchCandidate("one", "Intro", "Artist", durationSeconds = 91)

        assertSame(
            candidate,
            ExternalAudioMatch.findUniqueMatch(
                AudioMatchMetadata("Intro", "Artist", durationSeconds = 91),
                listOf(candidate, candidate.copy()),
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
    fun normalizeKeepsLettersAndNumbersAndDropsMarksFeaturingAndSymbols() {
        assertEquals("dejavujayz", ExternalAudioMatch.normalize("Déjà Vu feat. Jay-Z"))
        assertEquals("songartist", ExternalAudioMatch.normalize("Song ft. Artist"))
        assertEquals("songx", ExternalAudioMatch.normalize("Song featuring X"))
        assertEquals("featurex", ExternalAudioMatch.normalize("Feature X"))
        assertEquals("esprit", ExternalAudioMatch.normalize("Ésprit"))
        assertEquals("track2", ExternalAudioMatch.normalize("Track 2"))
        assertEquals("rockroll", ExternalAudioMatch.normalize("Rock & Roll!! \uD83C\uDFB8"))
        assertEquals("", ExternalAudioMatch.normalize(" !! "))
        assertEquals("", ExternalAudioMatch.normalize(null))
    }

    @Test
    fun stripLastExtensionRemovesOnlyARealExtension() {
        assertEquals("a", ExternalAudioMatch.stripLastExtension("a.b"))
        assertEquals("song.name", ExternalAudioMatch.stripLastExtension("song.name.flac"))
        assertEquals("", ExternalAudioMatch.stripLastExtension(".mp3"))
        assertEquals("a.", ExternalAudioMatch.stripLastExtension("a."))
        assertEquals("a.b.", ExternalAudioMatch.stripLastExtension("a.b."))
        assertEquals("track", ExternalAudioMatch.stripLastExtension("track"))
    }

    @Test
    fun uriBasedLocalIdIsStableAndNamespaced() {
        val first = ExternalAudioMatch.localId("content://example/document/track")
        assertEquals(first, ExternalAudioMatch.localId("content://example/document/track"))
        assertTrue(first.startsWith("local:"))
    }

    @Test
    fun mergedLibraryRowKeepsExistingRecordAndPrefersServerThenCachedThenEmbeddedArtwork() {
        val existing = Download("server-id").apply {
            title = "Song"
            downloadUri = "content://example/old"
            coverArtId = "cached-cover"
        }
        val matched = Child("server-id").apply {
            title = "Song"
            coverArtId = "server-cover"
        }

        val merged = ExternalAudioMatch.mergeMatchedDownload(
            matched,
            existing,
            "content://example/old",
            "ea_embedded",
        )

        assertSame(existing, merged)
        assertEquals("server-cover", merged.coverArtId)
        assertEquals("content://example/old", merged.downloadUri)
        assertEquals(1, merged.downloadState)
    }

    @Test
    fun matchedLibraryWithoutCoverUsesCachedCoverBeforeEmbeddedArtwork() {
        val existing = Download("server-id").apply { coverArtId = "cached-cover" }
        val merged = ExternalAudioMatch.mergeMatchedDownload(
            Child("server-id"),
            existing,
            "content://example/track",
            "ea_embedded",
        )

        assertEquals("cached-cover", merged.coverArtId)
        assertEquals(
            "ea_embedded",
            ExternalAudioMatch.preferredCoverArtId(null, null, "ea_embedded"),
        )
    }
}
