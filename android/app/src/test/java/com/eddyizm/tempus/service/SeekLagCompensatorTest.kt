package com.eddyizm.tempus.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeekLagCompensatorTest {

    @Test
    fun theSeekTargetIncludesTheLead() {
        val lag = SeekLagCompensator()

        assertEquals(130, lag.leadMs)
        assertEquals(10_130L, lag.targetFor(10_000L))
    }

    @Test
    fun theLeadIsSmoothedFromTheMeasuredGrowth() {
        val lag = SeekLagCompensator()

        lag.onSeekIssued(nowMs = 0L, positionMs = 5_000L)
        assertNull(lag.onPositionObserved(nowMs = 50L, positionMs = 5_000L))
        assertEquals(200, lag.onPositionObserved(nowMs = 200L, positionMs = 5_010L))

        // (130 * 3 + 200) / 4
        assertEquals(147, lag.leadMs)
        assertEquals(200, lag.lastSeekLagMs)
    }

    @Test
    fun aFastSeekPullsTheLeadDown() {
        val lag = SeekLagCompensator(initialLeadMs = 200)

        lag.onSeekIssued(nowMs = 0L, positionMs = 0L)
        assertEquals(40, lag.onPositionObserved(nowMs = 40L, positionMs = 1L))

        // (200 * 3 + 40) / 4
        assertEquals(160, lag.leadMs)
    }

    @Test
    fun theLeadIsCapped() {
        val lag = SeekLagCompensator(initialLeadMs = 490)

        lag.onSeekIssued(nowMs = 0L, positionMs = 0L)
        lag.onPositionObserved(nowMs = 10_000L, positionMs = 1L)

        assertEquals(SeekLagCompensator.MAX_SEEK_LEAD_MS, lag.leadMs)
    }
}
