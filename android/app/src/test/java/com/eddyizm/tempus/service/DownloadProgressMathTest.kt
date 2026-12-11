package com.eddyizm.tempus.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadProgressMathTest {

    @Test
    fun sampleIsDueOnlyAfterHalfSecond() {
        assertFalse(DownloadProgressMath.isSampleDue(1_000L, 1_499L))
        assertTrue(DownloadProgressMath.isSampleDue(1_000L, 1_500L))
    }

    @Test
    fun speedIsAverageOverWindow() {
        assertEquals(2_000f, DownloadProgressMath.speedBytesPerSec(0L, 0L, 2_000L, 1_000L, 0f), 0.001f)
    }

    @Test
    fun shortWindowKeepsLastSpeedInsteadOfZero() {
        assertEquals(123f, DownloadProgressMath.speedBytesPerSec(0L, 0L, 50L, 400L, 123f), 0.001f)
    }

    @Test
    fun stalledWindowReportsZeroWhenWindowIsLongEnough() {
        assertEquals(0f, DownloadProgressMath.speedBytesPerSec(500L, 0L, 500L, 1_000L, 77f), 0.001f)
    }

    @Test
    fun counterGoingBackwardsKeepsLastSpeed() {
        assertEquals(77f, DownloadProgressMath.speedBytesPerSec(900L, 0L, 100L, 1_000L, 77f), 0.001f)
    }

    @Test
    fun speedFollowsTheWholeBatchAcrossATrackChange() {
        // track A: 1000 bytes in the first second; A leaves the active list, B starts at 0
        val first = DownloadProgressMath.sumBytes(listOf(1_000L))
        val second = DownloadProgressMath.sumBytes(listOf(1_000L, 0L))
        val third = DownloadProgressMath.sumBytes(listOf(1_000L, 500L))
        assertEquals(1_000f, DownloadProgressMath.speedBytesPerSec(0L, 0L, first, 1_000L, 0f), 0.001f)
        // B has not received a byte yet: the batch counter is flat, so the speed is really zero, not the old value
        assertEquals(0f, DownloadProgressMath.speedBytesPerSec(first, 1_000L, second, 2_000L, 1_000f), 0.001f)
        assertEquals(500f, DownloadProgressMath.speedBytesPerSec(second, 2_000L, third, 3_000L, 1_000f), 0.001f)
    }

    @Test
    fun batchBytesAreTheSumOfEveryDownload() {
        assertEquals(0L, DownloadProgressMath.sumBytes(java.util.Collections.emptyList()))
        assertEquals(600L, DownloadProgressMath.sumBytes(listOf(100L, 200L, 300L)))
    }

    @Test
    fun batchSizeIsUnknownUntilEveryLengthIsKnown() {
        assertEquals(300L, DownloadProgressMath.sumLengths(listOf(100L, 200L)))
        assertEquals(-1L, DownloadProgressMath.sumLengths(listOf(100L, -1L)))
        assertEquals(-1L, DownloadProgressMath.sumLengths(java.util.Collections.emptyList()))
    }

    @Test
    fun bytePercentUsesByteTotalWhenKnown() {
        assertEquals(25, DownloadProgressMath.bytePercent(50L, 200L, 0, 4))
        assertEquals(100, DownloadProgressMath.bytePercent(300L, 200L, 0, 4))
    }

    @Test
    fun bytePercentFallsBackToTracksWhenTotalUnknown() {
        assertEquals(25, DownloadProgressMath.bytePercent(999L, -1L, 1, 4))
    }

    @Test
    fun bytePercentIsZeroWithoutAnyData() {
        assertEquals(0, DownloadProgressMath.bytePercent(0L, -1L, 0, 0))
    }

    @Test
    fun trackPercentCountsCurrentTrackBytes() {
        assertEquals(75, DownloadProgressMath.trackPercent(1, 2, 50L, 100L))
    }

    @Test
    fun trackPercentIgnoresCurrentTrackWhenTotalUnknown() {
        assertEquals(50, DownloadProgressMath.trackPercent(1, 2, 50L, -1L))
    }

    @Test
    fun trackPercentClampsToHundred() {
        assertEquals(100, DownloadProgressMath.trackPercent(2, 2, 500L, 100L))
    }

    @Test
    fun trackPercentIsZeroWithoutTracks() {
        assertEquals(0, DownloadProgressMath.trackPercent(0, 0, 0L, -1L))
    }
}
