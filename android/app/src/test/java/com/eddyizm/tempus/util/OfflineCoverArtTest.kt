package com.eddyizm.tempus.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineCoverArtTest {

    @Test
    fun ordinaryCoverId_isUsedAsFileName() {
        assertEquals("al-1234-abcd", OfflineCoverArt.safeKey("al-1234-abcd"))
        assertEquals("oc_al-1234-abcd", OfflineCoverArt.localIdForKey("al-1234-abcd"))
    }

    @Test
    fun unsafeCoverId_isHashedSoItCannotEscapeTheCoverDirectory() {
        val traversal = OfflineCoverArt.safeKey("../../secret")
        val url = OfflineCoverArt.safeKey("https://192.0.2.10/cover/1.jpg")

        assertNotNull(traversal)
        assertNotNull(url)
        assertFalse(traversal!!.contains('/'))
        assertFalse(traversal.contains(".."))
        assertFalse(url!!.contains('/'))
        assertFalse(url.contains(':'))
        assertTrue(traversal.startsWith("h_"))
        assertTrue(url.startsWith("h_"))
        assertNotEquals(traversal, url)
        assertEquals(traversal, OfflineCoverArt.safeKey("../../secret"))
    }

    @Test
    fun blankCoverId_hasNoKey() {
        assertNull(OfflineCoverArt.safeKey(null))
        assertNull(OfflineCoverArt.safeKey(""))
        assertNull(OfflineCoverArt.safeKey("   "))
        assertNull(OfflineCoverArt.localIdForKey(null))
        assertNull(OfflineCoverArt.findExisting(null, "al-1", "track-1"))
    }

    @Test
    fun localId_roundTripsOnlyForSafeKeys() {
        assertTrue(OfflineCoverArt.localIdForKey("al-1")!!.startsWith(OfflineCoverArt.LOCAL_PREFIX))
        assertNull(OfflineCoverArt.getLocalCoverFile(null, "oc_al-1"))
        assertFalse(OfflineCoverArt.hasLocalCover(null, "oc_al-1"))
        // A local id that is not ours or carries a path is never resolved to a file.
        assertNull(OfflineCoverArt.getLocalCoverFile(null, "al-1"))
        assertNull(OfflineCoverArt.getLocalCoverFile(null, "oc_../../secret"))
        assertFalse(OfflineCoverArt.hasLocalCover(null, null))
    }
}
