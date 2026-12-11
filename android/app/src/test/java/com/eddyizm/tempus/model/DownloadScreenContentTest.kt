package com.eddyizm.tempus.model

import com.eddyizm.tempus.subsonic.models.Child
import com.eddyizm.tempus.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The downloads screen paints from one value. These tests pin the trigger half of the contract:
 * a menu selection replaces the level in that value while the current list is carried along, so the
 * screen regroups the songs it already has instead of waiting for the list to be reloaded.
 */
class DownloadScreenContentTest {

    private val songs = listOf(Child("1"), Child("2"))

    @Test
    fun contentCarriesTheLevelOnTopOfTheStack() {
        val stack = arrayListOf(
            DownloadStack(Constants.DOWNLOAD_TYPE_ARTIST, "ar-z"),
            DownloadStack(Constants.DOWNLOAD_TYPE_ALBUM, "alb-a"),
        )

        val content = DownloadScreenContent.of(songs, stack)

        assertSame(songs, content.songs)
        assertEquals(DownloadStack(Constants.DOWNLOAD_TYPE_ALBUM, "alb-a"), content.level)
    }

    @Test
    fun aMenuSelectionChangesTheLevelAndKeepsTheSameList() {
        val topLevel = DownloadScreenContent.of(songs, arrayListOf(DownloadStack(Constants.DOWNLOAD_TYPE_TRACK, null)))

        // DownloadViewModel.selectViewType() replaces the stack and republishes the content.
        val albumLevel = DownloadScreenContent.of(songs, arrayListOf(DownloadStack(Constants.DOWNLOAD_TYPE_ALBUM, null)))

        assertEquals(Constants.DOWNLOAD_TYPE_TRACK, topLevel.level?.id)
        assertEquals(Constants.DOWNLOAD_TYPE_ALBUM, albumLevel.level?.id)
        assertSame(topLevel.songs, albumLevel.songs)
    }

    @Test
    fun anEmptyOrMissingStackHasNoLevel() {
        assertNull(DownloadScreenContent.of(songs, emptyList()).level)
        assertNull(DownloadScreenContent.of(songs, null).level)
    }

    @Test
    fun contentKeepsANullListWhileTheDownloadsAreStillLoading() {
        val content = DownloadScreenContent.of(null, arrayListOf(DownloadStack(Constants.DOWNLOAD_TYPE_TRACK, null)))

        assertNull(content.songs)
    }
}
