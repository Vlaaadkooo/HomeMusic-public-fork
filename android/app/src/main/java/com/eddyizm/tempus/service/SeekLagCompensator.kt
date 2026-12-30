package com.eddyizm.tempus.service

/**
 * Estimates how long the primary needs before its position starts growing
 * after a handoff seek (the buffering lead).
 *
 * <p>The handoff aims at the tail position plus this lead: by the time the
 * primary starts advancing, the tail has advanced by about the same amount,
 * so the two players meet instead of the primary chasing a moving target.
 * The lead starts from a measured value and is smoothed with every seek.
 */
class SeekLagCompensator(
    initialLeadMs: Int = DEFAULT_INITIAL_SEEK_LEAD_MS,
) {
    /** Smoothed lead added to every handoff seek target. */
    var leadMs: Int = initialLeadMs.coerceIn(0, MAX_SEEK_LEAD_MS)
        private set

    /** Lag measured for the last seek, or null before the first measurement. */
    var lastSeekLagMs: Int? = null
        private set

    private var seekIssuedAtMs = 0L
    private var lastObservedPositionMs = 0L
    private var settled = true

    /** Call right after issuing a seek, with the position the player reports then. */
    fun onSeekIssued(nowMs: Long, positionMs: Long) {
        seekIssuedAtMs = nowMs
        lastObservedPositionMs = positionMs
        settled = false
    }

    /**
     * Call on every readiness poll. Returns the measured lag the first time the
     * position grows after a seek, and null otherwise.
     */
    fun onPositionObserved(nowMs: Long, positionMs: Long): Int? {
        if (settled) return null
        if (positionMs <= lastObservedPositionMs) {
            lastObservedPositionMs = positionMs
            return null
        }
        val lagMs = (nowMs - seekIssuedAtMs).coerceAtLeast(0L).toInt()
        lastSeekLagMs = lagMs
        // Track the measured lag directly: smoothing kept the lead below
        // the real buffering delay, so the primary never caught up. An
        // over-long lead just lands ahead and is corrected by the next seek.
        leadMs = lagMs.coerceIn(0, MAX_SEEK_LEAD_MS)
        settled = true
        lastObservedPositionMs = positionMs
        return lagMs
    }

    /** Seek target for a tail position: the tail plus the current lead. */
    fun targetFor(tailPositionMs: Long): Long = tailPositionMs + leadMs

    companion object {
        /** First guess, from the on-device measurement. */
        const val DEFAULT_INITIAL_SEEK_LEAD_MS = 130

        /** Upper bound: a seek that takes longer is not worth chasing. */
        const val MAX_SEEK_LEAD_MS = 500
    }
}
