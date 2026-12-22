package com.eddyizm.tempus.service

import kotlin.math.abs

/**
 * Bookkeeping for the primary seek issued by the crossfade handoff.
 *
 * <p>The handoff seeks the primary to the tail's position; that seek arrives
 * as an ordinary position discontinuity and must not be mistaken for the
 * user's seek, which cancels the promotion. The state is cleared whenever the
 * coordinator leaves [CrossfadeCoordinator.State.PROMOTING], so a stale target
 * cannot swallow a later user seek.
 */
internal class PromotionSeekState(
    private val toleranceMs: Long = CrossfadeCoordinator.DEFAULT_DRIFT_TOLERANCE_MS,
) {
    /** Target of the last handoff seek. */
    var targetMs: Long = 0L
        private set

    /** True between issuing the handoff seek and seeing its discontinuity. */
    var pending: Boolean = false
        private set

    /** True once a readiness poll saw the primary at the target. */
    var reached: Boolean = false
        private set

    /** Records a handoff seek to [targetMs]. */
    fun onIssued(targetMs: Long) {
        this.targetMs = targetMs
        pending = true
        reached = false
    }

    /**
     * Readiness poll: true once the primary sits at the target. Before any seek
     * is pending the handoff is considered ready.
     */
    fun onPositionObserved(positionMs: Long): Boolean {
        if (!pending) return true
        val atTarget = abs(positionMs - targetMs) <= toleranceMs
        if (atTarget) reached = true
        return atTarget
    }

    /**
     * Position discontinuity at [positionMs]: true when it was the handoff
     * seek, false when it was the user's.
     */
    fun onDiscontinuity(positionMs: Long): Boolean {
        val atTarget = abs(positionMs - targetMs) <= toleranceMs
        val isPromotionSeek = atTarget && (pending || reached)
        if (isPromotionSeek) {
            pending = false
            reached = false
        }
        return isPromotionSeek
    }

    /** Drops the target and both flags: the promotion is no longer running. */
    fun clear() {
        targetMs = 0L
        pending = false
        reached = false
    }
}
