package com.eddyizm.tempus.service

/**
 * Keeps at most one pending delayed action.
 *
 * <p>Scheduling again replaces the pending action instead of stacking a
 * second callback: the promotion tick used to multiply (1 -> 2 -> 4 log lines
 * per tick) because a running tick both rescheduled itself and was scheduled
 * again by player events.
 */
internal class SinglePendingTick(
    private val postDelayed: (Long) -> Unit,
    private val removePending: () -> Unit,
) {
    /** Delay of the pending action, or null when nothing is queued. */
    var pendingDelayMs: Long? = null
        private set

    fun schedule(delayMs: Long) {
        if (delayMs < 0) {
            // No tick needed: drop anything still queued.
            stop()
            return
        }
        removePending()
        pendingDelayMs = delayMs
        postDelayed(delayMs)
    }

    /** The pending action started running: the slot is free again. */
    fun onRan() {
        pendingDelayMs = null
    }

    fun stop() {
        pendingDelayMs = null
        removePending()
    }
}
