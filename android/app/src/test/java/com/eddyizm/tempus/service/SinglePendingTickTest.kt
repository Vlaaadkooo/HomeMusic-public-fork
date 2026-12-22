package com.eddyizm.tempus.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SinglePendingTickTest {

    private val queued = mutableListOf<Long>()
    private var removals = 0
    private val tick = SinglePendingTick(
        postDelayed = { delayMs -> queued.add(delayMs) },
        removePending = {
            removals++
            queued.clear()
        },
    )

    @Test
    fun reschedulingKeepsASinglePendingAction() {
        tick.schedule(30)
        tick.schedule(30)
        tick.schedule(30)

        assertEquals(listOf(30L), queued)
        assertEquals(30L, tick.pendingDelayMs)
        assertEquals(3, removals)
    }

    @Test
    fun runningFreesTheSlotForTheNextAction() {
        tick.schedule(30)
        tick.onRan()

        assertNull(tick.pendingDelayMs)
    }

    @Test
    fun stopDropsThePendingAction() {
        tick.schedule(30)
        tick.stop()

        assertNull(tick.pendingDelayMs)
        assertTrue(queued.isEmpty())
    }

    @Test
    fun aNegativeDelaySchedulesNothing() {
        tick.schedule(-1)

        assertTrue(queued.isEmpty())
        assertNull(tick.pendingDelayMs)
    }
}
