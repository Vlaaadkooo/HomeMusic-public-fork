package com.eddyizm.tempus.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromotionSeekStateTest {

    private val state = PromotionSeekState(toleranceMs = 50)

    @Test
    fun readyBeforeAnySeek() {
        assertTrue(state.onPositionObserved(1_000))
    }

    @Test
    fun handoffSeekIsNotAUserSeek() {
        state.onIssued(4_000)

        assertTrue(state.pending)
        assertTrue(state.onDiscontinuity(4_020))
        assertFalse(state.pending)
        assertFalse(state.reached)
    }

    @Test
    fun seekFarFromTheTargetStaysAUserSeek() {
        state.onIssued(4_000)

        assertFalse(state.onDiscontinuity(1_000))
        assertTrue(state.pending)
    }

    @Test
    fun observedTargetMarksReached() {
        state.onIssued(4_000)

        assertFalse(state.onPositionObserved(3_000))
        assertTrue(state.onPositionObserved(4_010))
        assertTrue(state.reached)
    }

    @Test
    fun clearForgetsTheTargetAndFlags() {
        state.onIssued(4_000)
        state.onPositionObserved(4_000)

        state.clear()

        assertEquals(0L, state.targetMs)
        assertFalse(state.pending)
        assertFalse(state.reached)
        // A later user seek near the old target is no longer swallowed.
        assertFalse(state.onDiscontinuity(4_000))
    }
}
