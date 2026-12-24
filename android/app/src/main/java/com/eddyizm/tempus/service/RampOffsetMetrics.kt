package com.eddyizm.tempus.service

import kotlin.math.abs

/**
 * Tracks the largest primary-minus-tail offset while the promotion ramp runs.
 *
 * <p>Before the ramp the primary is still on the outgoing track, so its offset
 * to the tail is meaningless (hundreds of seconds) and must not poison the
 * go/no-go verdict. The maximum is restarted when the ramp starts and frozen
 * when it ends.
 */
internal class RampOffsetMetrics {
    var maxOffsetMs: Long = 0L
        private set

    /** Called when the coordinator publishes the ramp start: the maximum restarts. */
    fun onRampStarted() {
        maxOffsetMs = 0L
    }

    /** Feeds one promotion tick; offsets outside the ramp are ignored. */
    fun observe(offsetMs: Long, rampStarted: Boolean, rampEnded: Boolean) {
        if (!rampStarted || rampEnded) return
        val value = abs(offsetMs)
        if (value > maxOffsetMs) maxOffsetMs = value
    }
}
