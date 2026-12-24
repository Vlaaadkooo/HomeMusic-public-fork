package com.eddyizm.tempus.service

import org.junit.Assert.assertEquals
import org.junit.Test

class RampOffsetMetricsTest {

    private val metrics = RampOffsetMetrics()

    @Test
    fun theOffsetBeforeTheRampDoesNotCount() {
        metrics.observe(offsetMs = 173_758, rampStarted = false, rampEnded = false)

        assertEquals(0L, metrics.maxOffsetMs)
    }

    @Test
    fun theMaximumIsTakenOnlyDuringTheRamp() {
        metrics.onRampStarted()

        metrics.observe(offsetMs = 25, rampStarted = true, rampEnded = false)
        metrics.observe(offsetMs = -12, rampStarted = true, rampEnded = false)
        metrics.observe(offsetMs = 31, rampStarted = true, rampEnded = false)
        metrics.observe(offsetMs = 400, rampStarted = true, rampEnded = true)

        assertEquals(31L, metrics.maxOffsetMs)
    }

    @Test
    fun aNewRampRestartsTheMaximum() {
        metrics.onRampStarted()
        metrics.observe(offsetMs = 90, rampStarted = true, rampEnded = false)
        assertEquals(90L, metrics.maxOffsetMs)

        metrics.onRampStarted()
        metrics.observe(offsetMs = 10, rampStarted = true, rampEnded = false)

        assertEquals(10L, metrics.maxOffsetMs)
    }
}
