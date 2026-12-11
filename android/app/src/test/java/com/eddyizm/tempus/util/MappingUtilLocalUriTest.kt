package com.eddyizm.tempus.util

import com.eddyizm.tempus.model.Download
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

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
}
