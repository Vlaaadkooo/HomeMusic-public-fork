package com.eddyizm.tempus.util

import com.eddyizm.tempus.model.Download
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.function.Supplier

class MappingUtilLocalUriTest {

    @Test
    fun missingDownload_hasNoLocalUri() {
        assertNull(MappingUtil.localDownloadUri(null))
    }

    @Test
    fun downloadWithoutUri_hasNoLocalUri() {
        assertNull(MappingUtil.localDownloadUri(Download("d1", downloadUri = null)))
        assertNull(MappingUtil.localDownloadUri(Download("d2", downloadUri = "")))
    }

    @Test
    fun downloadWithUri_returnsItUnchanged() {
        val uri = "content://example.com/tree/track.flac"

        assertEquals(uri, MappingUtil.localDownloadUri(Download("d3", downloadUri = uri)))
    }

    @Test
    fun onPhone_needsBothTheTrackerAndAFileUri() {
        val file = Download("d4", downloadUri = "content://example.com/tree/track.flac")

        assertTrue(MappingUtil.isOnPhone(true, file))
        assertFalse("the tracker does not have it", MappingUtil.isOnPhone(false, file))
        assertFalse("no row", MappingUtil.isOnPhone(true, null))
        assertFalse(MappingUtil.isOnPhone(true, Download("d5", downloadUri = null)))
        assertFalse(MappingUtil.isOnPhone(true, Download("d6", downloadUri = "")))
    }

    @Test
    fun localUri_isAFileOnThePhoneNotAStream() {
        assertTrue(MappingUtil.isLocalUri("content://example.com/tree/track.flac"))
        assertTrue(MappingUtil.isLocalUri("file:///storage/emulated/0/Music/track.flac"))
        assertFalse(MappingUtil.isLocalUri("https://192.0.2.10/rest/stream?id=1"))
        assertFalse(MappingUtil.isLocalUri("homemusic-hub://track?id=1"))
        assertFalse(MappingUtil.isLocalUri(null))
    }

    @Test
    fun downloadedTrackWithFileUri_usesTheLocalUriNotTheStream() {
        val local = "content://example.com/tree/track.flac"
        var streamAsked = false
        val stream = Supplier {
            streamAsked = true
            "https://192.0.2.10/rest/stream?id=d7"
        }

        val resolved = MappingUtil.resolveUriString(Download("d7", downloadUri = local), stream)

        assertEquals(local, resolved)
        assertFalse("a copy on the phone must not fall back to the stream", streamAsked)
    }

    @Test
    fun downloadedTrackWithBlankUri_isNotOnPhoneAndGetsNoStreamUri() {
        var streamAsked = false
        val stream = Supplier {
            streamAsked = true
            "https://192.0.2.10/rest/stream?id=d8"
        }

        assertNull(MappingUtil.resolveUriString(Download("d8", downloadUri = null), stream))
        assertNull(MappingUtil.resolveUriString(Download("d8", downloadUri = ""), stream))
        assertFalse("a blank download row must not be streamed as if it were downloaded", streamAsked)

        // With no row at all the same track is an ordinary stream.
        assertEquals(
            "https://192.0.2.10/rest/stream?id=d8",
            MappingUtil.resolveUriString(null, stream),
        )
        assertTrue(streamAsked)
    }

    @Test
    fun downloadTable_isReadAgainAfterItsTtl() {
        val memo = MappingUtil.DownloadMemo(1_000)
        var rows = listOf(Download("d9", downloadUri = ""))
        var loads = 0
        val load = Supplier {
            loads++
            rows
        }

        val first = memo.get(100, load)
        assertFalse(MappingUtil.isOnPhone(true, first["d9"]))
        assertSame("inside the TTL the same table is kept", first, memo.get(1_099, load))
        assertEquals(1, loads)

        // The download finished after the queue was built: the re-map past the TTL sees its file.
        rows = listOf(Download("d9", downloadUri = "content://example.com/tree/d9.flac"))
        val refreshed = memo.get(1_100, load)
        assertEquals(2, loads)
        assertEquals("content://example.com/tree/d9.flac", MappingUtil.localDownloadUri(refreshed["d9"]))
        assertTrue(MappingUtil.isOnPhone(true, refreshed["d9"]))
    }
}
