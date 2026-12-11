package com.eddyizm.tempus.ui.adapter

import com.eddyizm.tempus.model.DownloadStack
import com.eddyizm.tempus.subsonic.models.Child
import com.eddyizm.tempus.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The downloads screen repaints from one value: the downloaded songs plus the level of the
 * grouping stack. These tests pin the "menu selection -> new rows" half of that contract, so a
 * filter change is always recomputed from the current list instead of a snapshot.
 */
class DownloadFilterChangeTest {

    private fun song(
        id: String,
        albumId: String? = null,
        album: String? = null,
        artistId: String? = null,
        artist: String? = null,
        genre: String? = null,
        year: Int? = null,
    ) = Child(id).apply {
        this.albumId = albumId
        this.album = album
        this.artistId = artistId
        this.artist = artist
        this.genre = genre
        this.year = year
    }

    private val s1 = song("1", albumId = "alb-a", album = "First", artistId = "ar-z", artist = "Zed", genre = "Rock", year = 2001)
    private val s2 = song("2", albumId = "alb-a", album = "First", artistId = "ar-z", artist = "Zed", genre = "Rock", year = 2001)
    private val s3 = song("3", albumId = "alb-b", album = "Second", artistId = "ar-a", artist = "Ann", genre = "Jazz", year = 1999)
    private val songs = listOf(s1, s2, s3)

    private fun level(type: String, filter: String? = null) = DownloadStack(type, filter)

    @Test
    fun selectingAlbumRegroupsTheSameListIntoAlbums() {
        val tracks = DownloadGrouping.computeForLevel(level(Constants.DOWNLOAD_TYPE_TRACK), songs)
        val albums = DownloadGrouping.computeForLevel(level(Constants.DOWNLOAD_TYPE_ALBUM), songs)

        assertEquals(listOf("1", "2", "3"), tracks.grouped.map { it.id })
        assertEquals(listOf("alb-a", "alb-b"), albums.grouped.map { it.albumId })
    }

    @Test
    fun switchingBetweenGroupingsRebuildsRowsAndCounts() {
        val albums = DownloadGrouping.computeForLevel(level(Constants.DOWNLOAD_TYPE_ALBUM), songs)
        val artists = DownloadGrouping.computeForLevel(level(Constants.DOWNLOAD_TYPE_ARTIST), songs)
        val years = DownloadGrouping.computeForLevel(level(Constants.DOWNLOAD_TYPE_YEAR), songs)

        assertEquals(listOf("Ann", "Zed"), artists.grouped.map { it.artist })
        assertEquals(2, DownloadGrouping.countOf(artists.counts, "ar-z"))
        assertEquals(listOf(2001, 1999), years.grouped.map { it.year })
        assertEquals(1, DownloadGrouping.countOf(years.counts, "1999"))
        assertEquals(2, DownloadGrouping.countOf(albums.counts, "alb-a"))
    }

    @Test
    fun aDrillDownLevelShowsOnlyTheMatchingTracks() {
        // Tapping an album pushes the album type with the album id as its filter value.
        val insideAlbum = DownloadGrouping.computeForLevel(level(Constants.DOWNLOAD_TYPE_ALBUM, "alb-a"), songs)

        assertEquals(Constants.DOWNLOAD_TYPE_TRACK, DownloadGrouping.displayView(level(Constants.DOWNLOAD_TYPE_ALBUM, "alb-a")))
        assertEquals(listOf("1", "2"), insideAlbum.grouped.map { it.id })
        assertEquals(listOf("1", "2"), insideAlbum.shuffling.map { it.id })
    }

    @Test
    fun insideAnArtistTheRowsAreTheArtistsAlbums() {
        val insideArtist = DownloadGrouping.computeForLevel(level(Constants.DOWNLOAD_TYPE_ARTIST, "ar-z"), songs)

        assertEquals(Constants.DOWNLOAD_TYPE_ALBUM, DownloadGrouping.displayView(level(Constants.DOWNLOAD_TYPE_ARTIST, "ar-z")))
        assertEquals(listOf("alb-a"), insideArtist.grouped.map { it.albumId })
    }

    @Test
    fun theSelectedGroupingIsTheOnlyInputSoTheSameListIsRecomputedEveryTime() {
        // A filter change must not reuse a list captured when the screen was first opened.
        val first = DownloadGrouping.computeForLevel(level(Constants.DOWNLOAD_TYPE_ALBUM), songs)
        val second = DownloadGrouping.computeForLevel(level(Constants.DOWNLOAD_TYPE_ALBUM), songs)

        assertEquals(first.grouped, second.grouped)
        assertNotSame(first.grouped, second.grouped)
        assertEquals(first.grouped.map { it.id }, second.grouped.map { it.id })
    }

    @Test
    fun displayViewKeepsTheGroupingAtTheTopLevelAndFollowsAMissingLevelToTracks() {
        assertEquals(Constants.DOWNLOAD_TYPE_TRACK, DownloadGrouping.displayView(level(Constants.DOWNLOAD_TYPE_TRACK)))
        assertEquals(Constants.DOWNLOAD_TYPE_ALBUM, DownloadGrouping.displayView(level(Constants.DOWNLOAD_TYPE_ALBUM)))
        assertEquals(Constants.DOWNLOAD_TYPE_ARTIST, DownloadGrouping.displayView(level(Constants.DOWNLOAD_TYPE_ARTIST)))
        assertEquals(Constants.DOWNLOAD_TYPE_GENRE, DownloadGrouping.displayView(level(Constants.DOWNLOAD_TYPE_GENRE)))
        assertEquals(Constants.DOWNLOAD_TYPE_YEAR, DownloadGrouping.displayView(level(Constants.DOWNLOAD_TYPE_YEAR)))
        assertEquals(Constants.DOWNLOAD_TYPE_PLAYLIST, DownloadGrouping.displayView(level(Constants.DOWNLOAD_TYPE_PLAYLIST)))
        assertEquals(Constants.DOWNLOAD_TYPE_TRACK, DownloadGrouping.displayView(null))
        assertEquals(Constants.DOWNLOAD_TYPE_TRACK, DownloadGrouping.displayView(level("stale_type")))
    }

    @Test
    fun anEmptyListClearsTheRowsForEveryGrouping() {
        for (type in listOf(
            Constants.DOWNLOAD_TYPE_TRACK,
            Constants.DOWNLOAD_TYPE_ALBUM,
            Constants.DOWNLOAD_TYPE_ARTIST,
            Constants.DOWNLOAD_TYPE_GENRE,
            Constants.DOWNLOAD_TYPE_YEAR,
            Constants.DOWNLOAD_TYPE_PLAYLIST,
        )) {
            val result = DownloadGrouping.computeForLevel(level(type), emptyList())

            assertTrue(result.grouped.isEmpty())
            assertTrue(result.shuffling.isEmpty())
        }
    }
}
