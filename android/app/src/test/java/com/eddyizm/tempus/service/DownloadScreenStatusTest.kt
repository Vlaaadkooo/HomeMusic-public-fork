package com.eddyizm.tempus.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadScreenStatusTest {

    @Test
    fun idleIsHiddenWithNoPercent() {
        val status = DownloadScreenStatus.combine(false, 0, 0, null, 0, 0)

        assertFalse(status.isActive())
        assertFalse(status.isDeterminate())
        assertEquals(DownloadScreenStatus.INDETERMINATE, status.getPercent())
        assertNull(status.getCurrentTitle())
    }

    @Test
    fun refreshingIsActiveAndIndeterminate() {
        val status = DownloadScreenStatus.combine(true, 0, 0, null, 0, 0)

        assertTrue(status.isActive())
        assertTrue(status.isRefreshing())
        assertFalse(status.isDeterminate())
        assertEquals(DownloadScreenStatus.INDETERMINATE, status.getPercent())
    }

    @Test
    fun externalDownloadsShowProgress() {
        val status = DownloadScreenStatus.combine(false, 5, 2, "Track", 0, 0)

        assertTrue(status.isActive())
        assertTrue(status.isDeterminate())
        assertEquals(5, status.getTotal())
        assertEquals(2, status.getCompleted())
        assertEquals(3, status.getInFlight())
        assertEquals(40, status.getPercent())
        assertEquals("Track", status.getCurrentTitle())
    }

    @Test
    fun media3DownloadsShowProgress() {
        val status = DownloadScreenStatus.combine(false, 0, 0, null, 4, 1)

        assertTrue(status.isActive())
        assertEquals(25, status.getPercent())
    }

    @Test
    fun bothDownloadPathsAreCombined() {
        val status = DownloadScreenStatus.combine(false, 2, 1, null, 4, 3)

        assertEquals(6, status.getTotal())
        assertEquals(4, status.getCompleted())
        assertEquals(2, status.getInFlight())
        assertEquals(67, status.getPercent())
    }

    @Test
    fun finishedBatchIsHidden() {
        val status = DownloadScreenStatus.combine(false, 5, 5, null, 3, 3)

        assertFalse(status.isActive())
        assertFalse(status.isDeterminate())
        assertEquals(DownloadScreenStatus.INDETERMINATE, status.getPercent())
    }

    @Test
    fun refreshKeepsRunningWhileAPreviousBatchIsFinished() {
        val status = DownloadScreenStatus.combine(true, 5, 5, null, 0, 0)

        assertTrue(status.isActive())
        assertTrue(status.isRefreshing())
        assertFalse(status.isDeterminate())
    }

    @Test
    fun negativeAndOverflowingCountsAreClamped() {
        val status = DownloadScreenStatus.combine(false, -1, 5, null, -2, 7)

        assertEquals(0, status.getTotal())
        assertEquals(0, status.getCompleted())
        assertFalse(status.isActive())

        val overflow = DownloadScreenStatus.combine(false, 2, 9, null, 0, 0)
        assertEquals(2, overflow.getTotal())
        assertEquals(2, overflow.getCompleted())
        assertFalse(overflow.isActive())
    }
}
