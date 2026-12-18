package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DislikedSongsModelTest {
    private fun row(
        ref: String? = null,
        nd: String? = null,
        artistRef: String? = null,
        artist: String? = null,
        title: String? = null,
        createdAt: String? = null,
    ) = DislikeOut().apply {
        this.ref = ref
        ndSongId = nd
        this.artistRef = artistRef
        this.artist = artist
        this.title = title
        this.createdAt = createdAt
    }

    @Test
    fun durableMarksAreListedNewestFirstAndKeepTheirId() {
        val marks = listOf(
            DislikeMark("nd-old", 1_000L),
            DislikeMark("hub:dz:1", 3_000L),
            DislikeMark("nd-middle", 2_000L),
        )

        val songs = dislikedSongsOf(marks)

        assertEquals(listOf("hub:dz:1", "nd-middle", "nd-old"), songs.map { it.id })
    }

    @Test
    fun serverRowGivesTitleArtistAndUsesTheNavidromeId() {
        val mark = DislikeMark(setOf("hub:dz:1", "nd-1"), 2_000L)
        val server = listOf(row(ref = "dz:1", nd = "nd-1", artist = "Artist", title = "Track"))

        val songs = dislikedSongsOf(listOf(mark), server)

        assertEquals(1, songs.size)
        assertEquals("nd-1", songs.single().id)
        assertEquals("Track", songs.single().title)
        assertEquals("Artist", songs.single().artist)
    }

    @Test
    fun serverMetadataMatchesAnyIdOfTheMark() {
        val marks = listOf(
            DislikeMark("nd-1", 1_000L),
            DislikeMark("hub:dz:2", 2_000L),
        )
        val server = listOf(
            row(ref = "dz:1", nd = "nd-1", artist = "A1", title = "T1"),
            row(ref = "dz:2", artist = "A2", title = "T2"),
        )

        val songs = dislikedSongsOf(marks, server)

        assertEquals(listOf("hub:dz:2", "nd-1"), songs.map { it.id })
        assertEquals("T2", songs[0].title)
        assertEquals("A2", songs[0].artist)
        assertEquals("T1", songs[1].title)
        assertEquals("A1", songs[1].artist)
    }

    @Test
    fun artistRowsAreNotSongs() {
        assertNull(dislikedTrackOf(row(artistRef = "dz:artist:5", artist = "Artist")))
        assertEquals("nd-1", dislikedTrackOf(row(artistRef = "dz:artist:5", nd = "nd-1"))?.id)
    }

    @Test
    fun rowIdStaysOneOfTheMarkTargetsWhenServerKnowsAnotherAlias() {
        val mark = DislikeMark("hub:dz:1", 1_000L)
        val server = listOf(row(ref = "dz:1", nd = "nd-1", artist = "Artist", title = "Track"))

        val songs = dislikedSongsOf(listOf(mark), server)

        assertEquals("hub:dz:1", songs.single().id)
        assertEquals("Track", songs.single().title)
        assertEquals("Artist", songs.single().artist)
    }

    @Test
    fun knownSongFillsMetadataMissingFromTheServer() {
        val known = Child("hub:dz:1").apply {
            title = "Known title"
            artist = "Known artist"
            coverArtId = "cover-1"
            duration = 123
        }
        val mark = DislikeMark(setOf("hub:dz:1", "nd-1"), 1L)
        val server = listOf(row(ref = "dz:1", nd = "nd-1"))

        val songs = dislikedSongsOf(listOf(mark), server, mapOf("hub:dz:1" to known))

        assertEquals("nd-1", songs.single().id)
        assertEquals("Known title", songs.single().title)
        assertEquals("Known artist", songs.single().artist)
        assertEquals("cover-1", songs.single().coverArtId)
        assertEquals(123, songs.single().duration)
    }

    @Test
    fun twoMarksOfTheSameTrackShowOnce() {
        val marks = listOf(DislikeMark("hub:dz:1", 1L), DislikeMark("nd-1", 2L))
        val server = listOf(row(ref = "dz:1", nd = "nd-1", artist = "A", title = "T"))

        val songs = dislikedSongsOf(marks, server)

        assertEquals(listOf("nd-1"), songs.map { it.id })
    }

    @Test
    fun noMarksMeansNoRows() {
        assertTrue(dislikedSongsOf(emptyList()).isEmpty())
        assertTrue(dislikedSongsOf(listOf(DislikeMark(" "))).isEmpty())
    }

    @Test
    fun markWithoutMetadataStillAppearsByItsId() {
        val songs = dislikedSongsOf(listOf(DislikeMark("nd-9", 1L)))

        assertEquals("nd-9", songs.single().id)
        assertNull(songs.single().title)
        assertNull(songs.single().artist)
    }
}
