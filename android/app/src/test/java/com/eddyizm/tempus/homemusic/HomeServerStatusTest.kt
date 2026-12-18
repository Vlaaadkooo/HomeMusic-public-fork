package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.homemusic.ServerCheckState.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeServerStatusTest {
    private val timeout = 5_000L

    @Test fun aRunningCheckIsNotStartedAgain() {
        val state = ServerCheckState()
        assertTrue(state.begin(0, force = false, timeoutMs = timeout) > 0)
        // onStart and onResume both ask: the second one is kept out
        assertEquals(-1L, state.begin(1_000, force = false, timeoutMs = timeout))
        assertEquals(State.CHECKING, state.state)
    }

    @Test fun aStuckCheckDoesNotBlockForever() {
        val state = ServerCheckState()
        state.begin(0, force = false, timeoutMs = timeout)
        assertTrue(state.begin(timeout, force = false, timeoutMs = timeout) > 0)
    }

    @Test fun aFreshAnswerIsNotAskedAgainButAForcedCheckIs() {
        val state = ServerCheckState()
        val check = state.begin(0, force = false, timeoutMs = timeout)
        assertTrue(state.answered(check, 100))
        assertEquals(State.ONLINE, state.state)
        assertEquals(-1L, state.begin(2_000, force = false, timeoutMs = timeout))
        assertTrue(state.begin(4_000, force = false, timeoutMs = timeout) > 0)
        assertTrue(state.begin(4_001, force = true, timeoutMs = timeout) > 0)
    }

    @Test fun anAnswerToAnOlderCheckIsDropped() {
        val state = ServerCheckState()
        val old = state.begin(0, force = false, timeoutMs = timeout)
        val forced = state.begin(10, force = true, timeoutMs = timeout)
        assertFalse(state.answered(old, 20))
        assertFalse(state.unanswered(old))
        assertEquals(State.CHECKING, state.state)
        assertTrue(state.unanswered(forced))
        assertEquals(State.UNREACHABLE, state.state)
    }

    @Test fun aServerThatAnswersAgainLeavesTheUnreachableState() {
        val state = ServerCheckState()
        assertTrue(state.unanswered(state.begin(0, force = false, timeoutMs = timeout)))
        assertEquals(State.UNREACHABLE, state.state)
        assertTrue(state.answered(state.begin(1, force = true, timeoutMs = timeout), 2))
        assertEquals(State.ONLINE, state.state)
    }

    @Test fun enablingForcedOfflineDropsTheRunningCheck() {
        val state = ServerCheckState()
        val running = state.begin(0, force = false, timeoutMs = timeout)
        state.supersede()
        assertFalse(state.isCurrent(running))
        assertEquals(State.UNKNOWN, state.state)
        assertFalse(state.answered(running, 10))
    }

    @Test fun anAbortedCheckLeavesNoStaleState() {
        val state = ServerCheckState()
        state.abort(state.begin(0, force = false, timeoutMs = timeout))
        assertEquals(State.UNKNOWN, state.state)
        assertTrue(state.begin(1, force = false, timeoutMs = timeout) > 0)
    }

    @Test fun aProbeThatAnsweredMarksTheServerOnline() {
        val state = ServerCheckState()
        state.markOnline(0)
        assertEquals(State.ONLINE, state.state)
        assertEquals(-1L, state.begin(1_000, force = false, timeoutMs = timeout))
    }

    @Test fun theForcedOfflineTimerIsAnHourNotADay() {
        assertEquals(3_600_000L, ForcedOffline.parse("1", hours = true))
        assertEquals(7_200_000L, ForcedOffline.parse("2", hours = true))
        assertEquals(60_000L, ForcedOffline.parse("1", hours = false))
        assertEquals(45 * 60_000L, ForcedOffline.parse(" 45 ", hours = false))
        assertEquals(72 * 3_600_000L, ForcedOffline.parse("72", hours = true))
    }

    @Test fun outOfBoundsOrNotANumberIsRefused() {
        assertEquals(0L, ForcedOffline.parse("0", hours = false))
        assertEquals(0L, ForcedOffline.parse("73", hours = true))
        assertEquals(0L, ForcedOffline.parse("4321", hours = false))
        assertEquals(0L, ForcedOffline.parse("1,5", hours = true))
        assertEquals(0L, ForcedOffline.parse("", hours = false))
    }

    @Test fun theTimeLeftIsRoundedUpToTheMinute() {
        assertEquals(1L, ForcedOffline.minutesLeft(60_000L, 0L))
        assertEquals(1L, ForcedOffline.minutesLeft(60_000L, 1L))
        assertEquals(60L, ForcedOffline.minutesLeft(3_600_000L, 0L))
        assertEquals(2L, ForcedOffline.minutesLeft(61_000L, 0L))
        assertEquals(0L, ForcedOffline.minutesLeft(5_000L, 5_000L))
        assertEquals(0L, ForcedOffline.minutesLeft(1_000L, 9_000L))
    }

    @Test fun turningOfflineFiresOnceAndOnlyOnTheChange() {
        val transition = OfflineTransition()
        transition.seed(false)

        assertTrue(transition.update(true))
        assertFalse("still offline is not a new change", transition.update(true))
        assertFalse(transition.update(false))
        assertTrue("going offline again fires again", transition.update(true))
        assertFalse(transition.update(false))
    }

    @Test fun theFirstLookAtAnOfflineAppIsNotAChange() {
        val transition = OfflineTransition()

        assertFalse(transition.update(true))
        assertFalse(transition.update(false))
        assertTrue(transition.update(true))
    }

    @Test fun aLaterSeedDoesNotSwallowAPendingOfflineChange() {
        val transition = OfflineTransition()
        transition.seed(false)
        assertTrue(transition.update(true))
        transition.seed(true)

        assertFalse("still offline is not a new change", transition.update(true))
        assertFalse(transition.update(false))
        assertTrue(transition.update(true))
    }
}
