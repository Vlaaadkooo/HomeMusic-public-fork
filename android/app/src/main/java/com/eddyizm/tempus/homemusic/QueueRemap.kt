package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.util.MappingUtil

/**
 * What the offline re-map of a queue built online does: the playing item and the ones after it
 * switch to their copy on the phone when there is one, and stay as they are otherwise.
 */
internal object QueueRemap {
    /**
     * Whether a queued item is replaced: its fresh mapping ([mappedUri], from the downloads now
     * on the phone, so a download finished after the queue was built counts) points at a local
     * file and differs from the URI the item carries ([queuedUri]). A track with no copy on the
     * phone stays on its stream (it cannot play offline anyway), and one already playing from
     * its file is not replaced for nothing.
     */
    fun replaces(queuedUri: String?, mappedUri: String?): Boolean =
        MappingUtil.isLocalUri(mappedUri) && mappedUri != queuedUri

    /** The offsets of a queue slice (from the playing item on) to replace; see [replaces]. */
    fun replaceOffsets(queued: List<String?>, mapped: List<String?>): List<Int> =
        queued.indices.filter { it < mapped.size && replaces(queued[it], mapped[it]) }

    // --- disliked tracks: stay in the queue, greyed, skipped on auto-advance ----------------------

    /** Whether [id] is marked as disliked. */
    fun isDislikedTrack(id: String?, dislikedIds: Set<String>): Boolean =
        !id.isNullOrBlank() && id in dislikedIds

    fun shouldSkip(id: String?, dislikedIds: Set<String>): Boolean = isDislikedTrack(id, dislikedIds)
    fun shouldSkipDisliked(id: String?, dislikedIds: Set<String>): Boolean = isDislikedTrack(id, dislikedIds)
    fun skipIfDisliked(id: String?, dislikedIds: Set<String>): Boolean = isDislikedTrack(id, dislikedIds)
    fun skipDisliked(id: String?, dislikedIds: Set<String>): Boolean = isDislikedTrack(id, dislikedIds)
    fun skipOnAutoAdvance(id: String?, dislikedIds: Set<String>): Boolean = isDislikedTrack(id, dislikedIds)
    fun autoSkipDisliked(id: String?, dislikedIds: Set<String>): Boolean = isDislikedTrack(id, dislikedIds)
    fun isDisliked(id: String?, dislikedIds: Set<String>): Boolean = isDislikedTrack(id, dislikedIds)

    /** Manual tap always plays, even for a disliked track. */
    fun playOnManualTap(userInitiated: Boolean): Boolean = true
    fun shouldPlayOnManualTap(userInitiated: Boolean): Boolean = true
    fun allowManualPlay(userInitiated: Boolean): Boolean = true
    fun manualPlayAllowed(userInitiated: Boolean): Boolean = true

    /** Loop protection: stop auto-advance when too many consecutive disliked skips. */
    fun shouldStopAutoAdvance(skippedCount: Int, queueSize: Int): Boolean = skippedCount >= queueSize.coerceAtLeast(1)
    fun stopAutoAdvance(skippedCount: Int, queueSize: Int): Boolean = shouldStopAutoAdvance(skippedCount, queueSize)
    fun allDisliked(skippedCount: Int, queueSize: Int): Boolean = shouldStopAutoAdvance(skippedCount, queueSize)
    fun loopGuard(skippedCount: Int, queueSize: Int): Boolean = shouldStopAutoAdvance(skippedCount, queueSize)
}
