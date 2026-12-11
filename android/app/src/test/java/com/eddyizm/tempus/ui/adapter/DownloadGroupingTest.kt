package com.eddyizm.tempus.ui.adapter

import com.eddyizm.tempus.model.Download
import com.eddyizm.tempus.subsonic.models.Child
import com.eddyizm.tempus.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadGroupingTest {

    private fun song(
        id: String,
        albumId: String? = null,
        artistId: String? = null,
        artist: String? = null,
        genre: String? = null,
        year: Int? = null,
    ) = Child(id).apply {
        this.albumId = albumId
        this.artistId = artistId
        this.artist = artist
        this.genre = genre
        this.year = year
    }

    private val s1 = song("1", albumId = "alb-a", artistId = "ar-z", artist = "Zed", genre = "Rock", year = 2001)
    private val s2 = song("2", albumId = "alb-a", artistId = "ar-z", artist = "Zed", genre = "Rock", year = 2001)
    private val s3 = song("3", albumId = "alb-b", artistId = "ar-a", artist = "Ann", genre = "Jazz", year = 1999)
    private val orphan = song("4")
    private val songs = listOf(s1, s2, s3, orphan)

    @Test
    fun trackView_keepsEverySongOnce_andHasNoCounts() {
        val result = DownloadGrouping.compute(Constants.DOWNLOAD_TYPE_TRACK, Constants.DOWNLOAD_TYPE_TRACK, null, songs)

        assertEquals(listOf("1", "2", "3", "4"), result.grouped.map { it.id })
        assertTrue(result.counts.isEmpty())
    }

    @Test
    fun trackViewReconcilesLegacyLocalAndServerRowsAndDeduplicatesShuffleAndCounts() {
        val local = Child("local:file").apply {
            title = "Same Song"
            artist = "Same Artist"
            album = "Same Album"
            albumId = "album"
            duration = 180
        }
        val server = Child("server-id").apply {
            title = "Same Song"
            artist = "Same Artist"
            album = "Same Album"
            albumId = "album"
            duration = 182
        }

        val result = DownloadGrouping.compute(
            Constants.DOWNLOAD_TYPE_TRACK,
            Constants.DOWNLOAD_TYPE_TRACK,
            null,
            listOf(local, server, server),
        )

        assertEquals(listOf("server-id"), result.grouped.map { it.id })
        assertEquals(listOf("server-id"), result.shuffling.map { it.id })
    }

    @Test
    fun albumView_groupsByAlbumId_skipsSongsWithoutAlbum_andCountsPerGroup() {
        val result = DownloadGrouping.compute(Constants.DOWNLOAD_TYPE_ALBUM, Constants.DOWNLOAD_TYPE_ALBUM, null, songs)

        assertEquals(listOf("alb-a", "alb-b"), result.grouped.map { it.albumId })
        assertSame(s1, result.grouped[0])
        assertEquals(2, DownloadGrouping.countOf(result.counts, "alb-a"))
        assertEquals(1, DownloadGrouping.countOf(result.counts, "alb-b"))
        assertEquals(0, DownloadGrouping.countOf(result.counts, null))
    }

    @Test
    fun artistView_sortsByArtistName_withNullNamesLast() {
        val unnamed = song("5", artistId = "ar-n", artist = null)
        val result = DownloadGrouping.compute(
            Constants.DOWNLOAD_TYPE_ARTIST,
            Constants.DOWNLOAD_TYPE_ARTIST,
            null,
            listOf(unnamed, s1, s3),
        )

        assertEquals(listOf("Ann", "Zed", null), result.grouped.map { it.artist })
    }

    @Test
    fun filter_appliesToGroupRepresentatives() {
        val result = DownloadGrouping.compute(
            Constants.DOWNLOAD_TYPE_ALBUM,
            Constants.DOWNLOAD_TYPE_ARTIST,
            "ar-z",
            songs,
        )

        assertEquals(listOf("alb-a"), result.grouped.map { it.albumId })
    }

    @Test
    fun shuffling_isCopyOfAllSongs_withoutFilter() {
        val result = DownloadGrouping.compute(Constants.DOWNLOAD_TYPE_ALBUM, Constants.DOWNLOAD_TYPE_ALBUM, null, songs)

        assertEquals(songs, result.shuffling)
        assertNotSame(songs, result.shuffling)
    }

    @Test
    fun shuffling_keepsOnlyMatchingSongs_withFilter() {
        val result = DownloadGrouping.compute(Constants.DOWNLOAD_TYPE_ALBUM, Constants.DOWNLOAD_TYPE_ALBUM, "alb-a", songs)

        assertEquals(listOf(s1, s2), result.shuffling)
    }

    @Test
    fun yearView_usesYearAsKey() {
        val result = DownloadGrouping.compute(Constants.DOWNLOAD_TYPE_YEAR, Constants.DOWNLOAD_TYPE_YEAR, null, songs)

        assertEquals(listOf(2001, 1999), result.grouped.map { it.year })
        assertEquals(2, DownloadGrouping.countOf(result.counts, "2001"))
        assertEquals(1, DownloadGrouping.countOf(result.counts, "1999"))
    }

    @Test
    fun yearFilter_withInvalidValue_matchesNothingInsteadOfThrowing() {
        val result = DownloadGrouping.compute(Constants.DOWNLOAD_TYPE_YEAR, Constants.DOWNLOAD_TYPE_YEAR, "abc", songs)

        assertTrue(result.grouped.isEmpty())
    }

    @Test
    fun playlistView_countsOnlyDownloadsOfThatPlaylist() {
        val playlistSongs = listOf(
            Download("d1", playlistId = "p1"),
            Download("d2", playlistId = "p1"),
            Download("d3", playlistId = "p2"),
            Child("c1"),
        )

        val result = DownloadGrouping.compute(
            Constants.DOWNLOAD_TYPE_PLAYLIST,
            Constants.DOWNLOAD_TYPE_PLAYLIST,
            null,
            playlistSongs,
        )

        assertEquals(listOf("p1", "p2"), result.grouped.map { (it as Download).playlistId })
        assertEquals(2, DownloadGrouping.countOf(result.counts, "p1"))
        assertEquals(1, DownloadGrouping.countOf(result.counts, "p2"))
    }

    @Test
    fun unknownFilterKey_keepsEveryGroup() {
        val result = DownloadGrouping.compute(Constants.DOWNLOAD_TYPE_TRACK, "unknown", "x", songs)

        assertEquals(4, result.grouped.size)
    }

    @Test
    fun filter_nullValue_returnsEverySong() {
        assertEquals(songs, DownloadGrouping.filter(Constants.DOWNLOAD_TYPE_ALBUM, null, songs))
    }

    @Test
    fun filter_returnsOnlyMatchingSongs() {
        assertEquals(listOf(s3), DownloadGrouping.filter(Constants.DOWNLOAD_TYPE_GENRE, "Jazz", songs))
    }

    @Test
    fun countOf_missingOrNullKey_isZero() {
        assertEquals(0, DownloadGrouping.countOf(emptyMap(), "absent"))
        assertEquals(0, DownloadGrouping.countOf(mapOf("a" to 1), null))
    }

    @Test
    fun filterIsAppliedBeforeGrouping_soAMatchingLaterTrackKeepsItsAlbum() {
        val otherArtistFirst = song("10", albumId = "alb-x", artistId = "ar-other", artist = "Other")
        val matchingSecond = song("11", albumId = "alb-x", artistId = "ar-z", artist = "Zed")

        val result = DownloadGrouping.compute(
            Constants.DOWNLOAD_TYPE_ALBUM,
            Constants.DOWNLOAD_TYPE_ARTIST,
            "ar-z",
            listOf(otherArtistFirst, matchingSecond),
        )

        assertEquals(listOf("11"), result.grouped.map { it.id })
    }

    @Test
    fun countsAreComputedFromFilteredSongs() {
        val result = DownloadGrouping.compute(
            Constants.DOWNLOAD_TYPE_ALBUM,
            Constants.DOWNLOAD_TYPE_ARTIST,
            "ar-a",
            songs,
        )

        assertEquals(1, DownloadGrouping.countOf(result.counts, "alb-b"))
        assertEquals(0, DownloadGrouping.countOf(result.counts, "alb-a"))
    }

    @Test
    fun groupingFallsBackToNamesWhenLibraryIdsAreMissing() {
        val local = song("local:1").apply {
            album = "Local Album"
            artist = "Local Artist"
            genre = "Folk"
            year = 2020
        }

        val album = DownloadGrouping.compute(Constants.DOWNLOAD_TYPE_ALBUM, Constants.DOWNLOAD_TYPE_ALBUM, null, listOf(local))
        val artist = DownloadGrouping.compute(Constants.DOWNLOAD_TYPE_ARTIST, Constants.DOWNLOAD_TYPE_ARTIST, null, listOf(local))

        assertEquals(listOf("local:1"), album.grouped.map { it.id })
        assertEquals(DownloadGrouping.groupValue(Constants.DOWNLOAD_TYPE_ALBUM, local), "Local Album")
        assertEquals(DownloadGrouping.groupValue(Constants.DOWNLOAD_TYPE_ARTIST, local), "Local Artist")
        assertEquals(listOf("local:1"), artist.grouped.map { it.id })
    }

    @Test
    fun filterMatchesAlbumAndArtistNamesWhenTheFilterValueIsAName() {
        val local = song("local:1").apply {
            album = "Local Album"
            artist = "Local Artist"
        }

        assertEquals(
            listOf(local),
            DownloadGrouping.filter(Constants.DOWNLOAD_TYPE_ALBUM, "Local Album", listOf(local)),
        )
        assertEquals(
            listOf(local),
            DownloadGrouping.filter(Constants.DOWNLOAD_TYPE_ARTIST, "Local Artist", listOf(local)),
        )
    }

    @Test
    fun normalizeViewFallsBackToTracksForUnknownOrMissingValues() {
        assertEquals(Constants.DOWNLOAD_TYPE_TRACK, DownloadGrouping.normalizeView(null))
        assertEquals(Constants.DOWNLOAD_TYPE_TRACK, DownloadGrouping.normalizeView("unknown"))
        assertEquals(Constants.DOWNLOAD_TYPE_ALBUM, DownloadGrouping.normalizeView(Constants.DOWNLOAD_TYPE_ALBUM))
    }

    @Test
    fun computeWithNullSongsReturnsAnEmptyResult() {
        val result = DownloadGrouping.compute(null, null, null, null)

        assertTrue(result.grouped.isEmpty())
        assertTrue(result.shuffling.isEmpty())
        assertTrue(result.counts.isEmpty())
    }
}
