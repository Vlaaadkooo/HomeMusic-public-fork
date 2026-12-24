package com.eddyizm.tempus.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossfadeMathTest {

    @Test
    fun quietTailUsesMinus40DbfsThreshold() {
        assertEquals(-40f, CrossfadeMath.QUIET_TAIL_THRESHOLD_DBFS, 0.0001f)
        assertEquals(0.01f, CrossfadeMath.QUIET_TAIL_THRESHOLD_RMS, 0.0001f)
        assertEquals(0.01f, CrossfadeMath.dbfsToRms(-40f), 0.0001f)

        // Below -40 dBFS is quiet -> hard cut, no fade.
        assertTrue(CrossfadeMath.isQuietTail(0.001f))
        assertTrue(CrossfadeMath.isQuietTail(0.0099f))
        // At or above the threshold the tail still has audible energy -> fade.
        assertFalse(CrossfadeMath.isQuietTail(0.01f))
        assertFalse(CrossfadeMath.isQuietTail(0.05f))
        assertFalse(CrossfadeMath.isQuietTail(0.5f))
    }

    @Test
    fun quietTailHonoursCustomThreshold() {
        val customThreshold = CrossfadeMath.dbfsToRms(-30f)
        assertTrue(CrossfadeMath.isQuietTail(0.02f, customThreshold))
        assertFalse(CrossfadeMath.isQuietTail(0.05f, customThreshold))
    }

    @Test
    fun fadeInRampsFromSilenceToUnity() {
        assertEquals(0f, CrossfadeMath.fadeGain(0, 100, true), 0.0001f)
        assertEquals(0.5f, CrossfadeMath.fadeGain(50, 100, true), 0.0001f)
        assertEquals(1f, CrossfadeMath.fadeGain(100, 100, true), 0.0001f)
        assertEquals(1f, CrossfadeMath.fadeGain(200, 100, true), 0.0001f)
    }

    @Test
    fun fadeOutRampsFromUnityToSilence() {
        assertEquals(1f, CrossfadeMath.fadeGain(0, 100, false), 0.0001f)
        assertEquals(0.5f, CrossfadeMath.fadeGain(50, 100, false), 0.0001f)
        assertEquals(0f, CrossfadeMath.fadeGain(100, 100, false), 0.0001f)
        assertEquals(0f, CrossfadeMath.fadeGain(200, 100, false), 0.0001f)
    }

    @Test
    fun zeroDurationFadeIsAHardCutOrImmediateFullLevel() {
        assertEquals(1f, CrossfadeMath.fadeGain(0, 0, true), 0.0001f)
        assertEquals(0f, CrossfadeMath.fadeGain(0, 0, false), 0.0001f)
    }

    @Test
    fun rmsToDbfsRoundTrips() {
        assertEquals(-40f, CrossfadeMath.rmsToDbfs(CrossfadeMath.dbfsToRms(-40f)), 0.01f)
        assertEquals(-120f, CrossfadeMath.rmsToDbfs(0f), 0.0001f)
    }

    @Test
    fun theOverlapOwnsTheFadeWhileItIsEnabled() {
        // Overlap on: neither smart fade nor the legacy processor may run.
        assertFalse(CrossfadeMath.primarySmartFadeEnabled(true, true))
        assertFalse(CrossfadeMath.primarySmartFadeEnabled(false, true))

        // Overlap off: the smart fade comes back with the base crossfade switch.
        assertTrue(CrossfadeMath.primarySmartFadeEnabled(true, false))
        assertFalse(CrossfadeMath.primarySmartFadeEnabled(false, false))
    }
}
