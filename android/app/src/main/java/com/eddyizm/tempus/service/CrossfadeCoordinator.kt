package com.eddyizm.tempus.service

import androidx.media3.common.MediaItem
import com.eddyizm.tempus.util.Preferences
import kotlin.math.abs

/**
 * The incoming player used during a crossfade.
 *
 * The coordinator owns the lifecycle of one fade: it prepares the tail,
 * starts it once it is ready, fades it in with [setVolume] and either hands it
 * over after a completed fade or stops and releases it when the fade is
 * cancelled.
 */
interface TailPlayback {
    /**
     * Loads [item] at [startPositionMs] and gets the player ready. Must not be
     * audible yet: a prepared tail is silent until [start].
     */
    fun prepare(item: MediaItem, startPositionMs: Long)

    /** Starts playback of the prepared item. */
    fun start()

    /** True once the prepared item can start without a stall. */
    fun isReady(): Boolean

    /** True once the prepared item played to its end. */
    fun hasEnded(): Boolean

    /** Sets the tail volume: 0f is silent, 1f is full volume. */
    fun setVolume(volume: Float)

    /** Stops playback of the tail. */
    fun stop()

    /** Releases the tail's resources. Called after [stop], never while playing. */
    fun release()

    /** Current playback position of the tail, in milliseconds. */
    fun positionMs(): Long
}

/** Sets the volume of the outgoing (primary) player. */
fun interface PrimaryVolume {
    fun setVolume(volume: Float)
}

/**
 * Moves the primary player to the incoming item once the overlap is over, so
 * the primary can take over from the tail without a gap.
 */
interface PrimaryHandoff {
    /** Points the primary at the incoming item at [positionMs]. */
    fun seekTo(positionMs: Long)

    /** True once the primary plays the incoming item at the requested position. */
    fun isReady(): Boolean

    /**
     * Aligns the primary to [tailPositionMs] once the promotion ramp is over,
     * so the handoff does not leave the primary behind the tail (which would
     * replay the tail's last moments). Default: no-op.
     */
    fun alignTo(tailPositionMs: Long) = Unit

    companion object {
        /** Placeholder used while the coordinator is not wired to a real player. */
        val Immediate: PrimaryHandoff = object : PrimaryHandoff {
            override fun seekTo(positionMs: Long) = Unit
            override fun isReady() = true
        }
    }
}

/** Where a [CrossfadeCoordinator.PrimaryEvent.Seek] came from. */
enum class SeekSource {
    /** The user seeked or skipped. Cancels the fade. */
    USER,

    /** The coordinator moved the primary during promotion. Must not cancel. */
    PROMOTION,
}

/** Where a [CrossfadeCoordinator.PrimaryEvent.TrackTransition] came from. */
enum class TransitionSource {
    /** The player moved on by itself at the end of the item. Does not cancel. */
    AUTO,

    /** The user skipped or edited the queue. Cancels the fade. */
    USER,
}

/**
 * Classifies a primary media-item transition.
 *
 * <p>The reason decides first: a natural auto transition is never a user
 * action. The coordinator's own handoff seek is the one exception that also
 * must not cancel, and it is identified by [promotionSeekPending], not by the
 * coordinator state: while promoting, the user can still skip or edit the
 * queue, and those transitions must stay [TransitionSource.USER].
 */
internal fun transitionSourceFor(
    isAutoReason: Boolean,
    promotionSeekPending: Boolean,
): TransitionSource = when {
    isAutoReason -> TransitionSource.AUTO
    promotionSeekPending -> TransitionSource.AUTO
    else -> TransitionSource.USER
}

/**
 * Runs the true overlapping crossfade on top of the primary player.
 *
 * The service feeds player facts with [onPrimaryEvent] and playback positions
 * with [tick], and provides a [TailPlayback] for the incoming item.
 *
 * The tail plays the incoming item. The fade overlaps the last
 * `fadeDurationMs` of the outgoing track: it is armed once the remaining time
 * fits in twice the fade (the tail gets one fade length to get ready) and
 * starts as soon as the tail is ready inside the fade window.
 *
 * When the outgoing track ends, [State.PROMOTING] moves the primary to the
 * tail's position through [PrimaryHandoff]. The primary stays silent while the
 * handoff is not ready; if the two players drift apart by more than
 * `driftToleranceMs` the handoff is asked again. Then a short
 * `promotionFadeMs` crossfade brings the primary back to full volume, the tail
 * is stopped and released, and the state becomes [State.DONE].
 *
 * DONE is terminal for this coordinator: the owner starts a new one for the
 * next boundary.
 */
class CrossfadeCoordinator(
    private val tail: TailPlayback,
    private val fadeDurationMs: Long = DEFAULT_FADE_MS,
    private val crossfadeEnabled: () -> Boolean = { Preferences.isTrueCrossfadeEnabled() },
    private val primaryVolume: PrimaryVolume = PrimaryVolume { },
    private val handoff: PrimaryHandoff = PrimaryHandoff.Immediate,
    private val promotionFadeMs: Long = DEFAULT_PROMOTION_FADE_MS,
    private val nextItem: () -> MediaItem? = { null },
    private val nextItemDurationMs: () -> Long? = { null },
    private val seekLeadMs: () -> Long = { 0L },
    private val driftToleranceMs: Long = DEFAULT_DRIFT_TOLERANCE_MS,
    private val maxResyncAttempts: Int = DEFAULT_MAX_RESYNC_ATTEMPTS,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {

    enum class State { IDLE, ARMING, TAIL, PROMOTING, DONE }

    /** Facts reported by the primary player. */
    sealed interface PrimaryEvent {
        /**
         * Play/pause changed.
         *
         * Send `false` only for a real pause (`playWhenReady == false`), never
         * for buffering: while the player buffers `isPlaying` can be false
         * even though the user did not pause, and cancelling the fade there
         * would drop a healthy overlap.
         */
        data class PlayingChanged(val isPlaying: Boolean) : PrimaryEvent

        /** The playback speed changed. */
        data class SpeedChanged(val playbackSpeed: Float) : PrimaryEvent

        /**
         * The next queue item changed. [mediaId] is its identity and [isRadio]
         * says whether it is a radio stream; both are null/false when none.
         */
        data class NextItemChanged(
            val hasNextItem: Boolean,
            val mediaId: String? = null,
            val isRadio: Boolean = false,
        ) : PrimaryEvent

        /** The current item became (or stopped being) a radio stream. */
        data class RadioChanged(val isRadio: Boolean) : PrimaryEvent

        /** The sleep timer was started or stopped. */
        data class SleepTimerChanged(val active: Boolean) : PrimaryEvent

        /** A seek inside the current item. [source] separates user seeks from promotion seeks. */
        data class Seek(val source: SeekSource = SeekSource.USER) : PrimaryEvent

        /**
         * The player moved to another item. [source] separates the natural
         * end-of-item transition from a user skip.
         */
        data class TrackTransition(
            val source: TransitionSource = TransitionSource.USER,
        ) : PrimaryEvent

        /** The current item reached its end. Starts the promotion when fading. */
        data object Boundary : PrimaryEvent

        /** Playback reached the end of the queue/item. */
        data object Ended : PrimaryEvent

        /** Playback was stopped and the player went idle. */
        data object Stopped : PrimaryEvent

        /** Repeat mode changed. */
        data class RepeatModeChanged(val repeatMode: Int) : PrimaryEvent

        /** Shuffle mode changed. */
        data class ShuffleModeChanged(val shuffleModeEnabled: Boolean) : PrimaryEvent

        /** The player reported an error. */
        data class Error(val message: String? = null) : PrimaryEvent
    }

    /** Why a fade was cancelled. Kept in [lastCancelReason] for diagnostics. */
    enum class CancelReason {
        PAUSED,
        UNSTABLE_SPEED,
        SPEED_CHANGED,
        NO_NEXT_ITEM,
        NEXT_ITEM_CHANGED,
        RADIO,
        SLEEP_TIMER,
        SEEK,
        TRACK_CHANGED,
        REPEAT_MODE_CHANGED,
        SHUFFLE_MODE_CHANGED,
        REACHED_END,
        ENDED,
        STOPPED,
        ERROR,
        NO_LONGER_ELIGIBLE,
        MANUAL,
        TAIL_ITEM_GONE,
    }

    var state: State = State.IDLE
        private set

    var lastCancelReason: CancelReason? = null
        private set

    /** True while a fade owns the players (arming, fading or promoting). */
    val isFading: Boolean
        get() = state == State.ARMING || state == State.TAIL || state == State.PROMOTING

    /** Drift left when the resync limit was reached and the ramp started anyway. */
    var residualDriftMs: Long? = null
        private set

    /** Primary-minus-tail offset when the promotion ramp started. */
    var offsetAtRampStartMs: Long? = null
        private set

    /** Primary-minus-tail offset when the promotion ramp finished. */
    var offsetAtRampEndMs: Long? = null
        private set

    private var isPlaying = false
    private var hasNextItem = false
    private var nextItemMediaId: String? = null
    private var nextItemIsRadio = false
    private var isRadio = false
    private var sleepTimerActive = false
    private var playbackSpeed = 1f

    /** Wall clock when the promotion ramp started; null until the ramp runs. */
    private var promotionStartTimeMs: Long? = null

    /** Wall clock when promotion was entered, bounding how long we wait for a ready primary. */
    private var promotionEnteredAtMs: Long? = null

    /** Last primary position seen in promotion and how many ticks it grew in a row. */
    private var lastPromotionPositionMs: Long? = null
    private var advancingTicks = 0

    /** Seeks issued for the current promotion, capped by [maxResyncAttempts]. */
    private var resyncAttempts = 0

    private var lastTailVolume: Float? = null
    private var lastPrimaryVolume: Float? = null
    private var tailVolumeChanged = false
    private var primaryVolumeChanged = false

    init {
        require(fadeDurationMs > 0) { "fadeDurationMs must be positive" }
        require(promotionFadeMs > 0) { "promotionFadeMs must be positive" }
        require(driftToleranceMs >= 0) { "driftToleranceMs must not be negative" }
        require(maxResyncAttempts >= 0) { "maxResyncAttempts must not be negative" }
    }

    /** Applies a fact from the primary player, cancelling the fade when it invalidates it. */
    fun onPrimaryEvent(event: PrimaryEvent) {
        when (event) {
            is PrimaryEvent.PlayingChanged -> {
                isPlaying = event.isPlaying
                if (!event.isPlaying) cancel(CancelReason.PAUSED)
            }

            is PrimaryEvent.SpeedChanged -> {
                val changed = event.playbackSpeed != playbackSpeed
                playbackSpeed = event.playbackSpeed
                when {
                    !isStableSpeed(event.playbackSpeed) -> cancel(CancelReason.UNSTABLE_SPEED)
                    changed -> cancel(CancelReason.SPEED_CHANGED)
                }
            }

            is PrimaryEvent.NextItemChanged -> {
                val changed = event.mediaId != null &&
                    nextItemMediaId != null &&
                    event.mediaId != nextItemMediaId
                hasNextItem = event.hasNextItem
                nextItemMediaId = event.mediaId
                nextItemIsRadio = event.isRadio
                when {
                    !event.hasNextItem -> cancelIfFading(CancelReason.NO_NEXT_ITEM)
                    changed -> cancelIfFading(CancelReason.NEXT_ITEM_CHANGED)
                    event.isRadio -> cancelIfFading(CancelReason.RADIO)
                }
            }

            is PrimaryEvent.RadioChanged -> {
                isRadio = event.isRadio
                if (event.isRadio) cancelIfFading(CancelReason.RADIO)
            }

            is PrimaryEvent.SleepTimerChanged -> {
                sleepTimerActive = event.active
                if (event.active) cancel(CancelReason.SLEEP_TIMER)
            }

            is PrimaryEvent.Seek -> if (event.source == SeekSource.USER) cancel(CancelReason.SEEK)

            is PrimaryEvent.TrackTransition ->
                // While promoting, the coordinator itself moved the primary to
                // the tail's item, so a transition there is almost always that
                // handoff (it can arrive after the seek's discontinuity). A real
                // user skip still arrives as Seek(USER), a next-item change,
                // repeat/shuffle change, or a stop/end/error event.
                if (event.source == TransitionSource.USER && state != State.PROMOTING) {
                    cancel(CancelReason.TRACK_CHANGED)
                }

            PrimaryEvent.Boundary -> onBoundary()

            PrimaryEvent.Ended -> cancel(CancelReason.ENDED)

            PrimaryEvent.Stopped -> cancel(CancelReason.STOPPED)

            is PrimaryEvent.RepeatModeChanged -> cancel(CancelReason.REPEAT_MODE_CHANGED)

            is PrimaryEvent.ShuffleModeChanged -> cancel(CancelReason.SHUFFLE_MODE_CHANGED)

            is PrimaryEvent.Error -> cancel(CancelReason.ERROR)
        }
    }

    /** Advances the coordinator with the primary player's position. */
    fun tick(positionMs: Long, durationMs: Long) {
        when (state) {
            State.IDLE -> if (!nextItemIsRadio && shouldArmNow(positionMs, durationMs)) arm()
            State.ARMING -> tickArming(positionMs, durationMs)
            State.TAIL -> tickTail(positionMs, durationMs)
            State.PROMOTING -> tickPromoting(positionMs)
            State.DONE -> Unit
        }
    }

    /**
     * How long the service should wait before the next [tick], or -1 when no
     * tick is needed. The promotion ramp is driven by ticks, so active states
     * ask for a short interval.
     */
    fun nextTickDelayMs(): Long = when (state) {
        State.ARMING, State.TAIL, State.PROMOTING -> ACTIVE_TICK_INTERVAL_MS
        // DONE keeps ticking while playing: the owner replaces this finished
        // coordinator with a fresh one on the next tick, which re-arms the
        // fade for the following boundary. Stopping here skipped every other
        // transition.
        State.IDLE, State.DONE -> if (isPlaying) IDLE_TICK_INTERVAL_MS else -1L
    }

    /**
     * True when a fade may be armed at this position. Every gate lives here:
     *
     * - true crossfade is enabled in the preferences;
     * - the duration is known and longer than twice the fade;
     * - a next item exists, playback is running, the item is not radio and
     *   the sleep timer is not active;
     * - the playback speed is a stable, supported one;
     * - the remaining time fits in the arm window (up to twice the fade).
     */
    fun shouldArm(
        positionMs: Long,
        durationMs: Long,
        hasNextItem: Boolean,
        isPlaying: Boolean,
        isRadio: Boolean,
        sleepTimerActive: Boolean,
        playbackSpeed: Float,
    ): Boolean {
        if (!crossfadeEnabled()) return false
        if (durationMs <= 0) return false
        if (durationMs <= 2 * fadeDurationMs) return false
        if (!hasNextItem) return false
        if (!isPlaying) return false
        if (isRadio) return false
        if (sleepTimerActive) return false
        if (!isStableSpeed(playbackSpeed)) return false
        val remainingMs = durationMs - positionMs
        return remainingMs in 1..(2 * fadeDurationMs)
    }

    /**
     * Cancels the fade and returns to [State.IDLE]. Idempotent: from [State.IDLE]
     * and [State.DONE] it does nothing. Volumes are restored only when the fade
     * actually changed them; a cancelled promotion always leaves the primary at
     * full volume.
     */
    fun cancel(reason: CancelReason) {
        when (state) {
            State.ARMING -> {
                tail.stop()
                tail.release()
            }

            State.TAIL -> {
                if (tailVolumeChanged) tail.setVolume(TAIL_SILENT)
                if (primaryVolumeChanged) primaryVolume.setVolume(PRIMARY_FULL)
                tail.stop()
                tail.release()
            }

            State.PROMOTING -> {
                primaryVolume.setVolume(PRIMARY_FULL)
                tail.stop()
                tail.release()
            }

            State.IDLE, State.DONE -> return
        }
        clearFadeBookkeeping()
        lastCancelReason = reason
        state = State.IDLE
    }

    private fun onBoundary() {
        when (state) {
            State.ARMING -> cancel(CancelReason.REACHED_END)
            State.TAIL -> startPromotion()
            else -> Unit
        }
    }

    private fun cancelIfFading(reason: CancelReason) {
        if (state == State.ARMING || state == State.TAIL) cancel(reason)
    }

    private fun shouldArmNow(positionMs: Long, durationMs: Long): Boolean = shouldArm(
        positionMs = positionMs,
        durationMs = durationMs,
        hasNextItem = hasNextItem,
        isPlaying = isPlaying,
        isRadio = isRadio,
        sleepTimerActive = sleepTimerActive,
        playbackSpeed = playbackSpeed,
    )

    private fun arm() {
        if (nextItemIsRadio) return
        val item = nextItem() ?: return
        // A next track shorter than the fade would end before the boundary:
        // the tail would run out and the overlap would fade into silence.
        val nextDurationMs = nextItemDurationMs()
        if (nextDurationMs != null && nextDurationMs < fadeDurationMs) return
        nextItemMediaId = item.mediaId
        state = State.ARMING
        lastCancelReason = null
        tail.prepare(item, 0L)
    }

    private fun tickArming(positionMs: Long, durationMs: Long) {
        val remainingMs = durationMs - positionMs
        if (durationMs > 0 && remainingMs <= 0) {
            cancel(CancelReason.REACHED_END)
            return
        }
        if (!shouldArmNow(positionMs, durationMs)) {
            cancel(CancelReason.NO_LONGER_ELIGIBLE)
            return
        }
        if (remainingMs > fadeDurationMs || !tail.isReady()) return

        tail.start()
        state = State.TAIL
        // The tail starts silent by contract and the primary is at full volume:
        // record both baselines without calling the players.
        lastTailVolume = TAIL_SILENT
        lastPrimaryVolume = PRIMARY_FULL
        applyFade(fadeProgress(remainingMs))
    }

    private fun tickTail(positionMs: Long, durationMs: Long) {
        val remainingMs = durationMs - positionMs
        // The incoming item already played to its end before the boundary:
        // never hand over a seek into the future. Cancel so the primary stays
        // on the outgoing track and the next track starts normally.
        if (tail.hasEnded()) {
            cancel(CancelReason.REACHED_END)
            return
        }
        if (durationMs > 0 && remainingMs <= 0) {
            startPromotion()
            return
        }
        if (!shouldArmNow(positionMs, durationMs)) {
            cancel(CancelReason.NO_LONGER_ELIGIBLE)
            return
        }
        applyFade(fadeProgress(remainingMs))
    }

    /**
     * The overlap is over: hand the incoming item to the primary. The tail keeps
     * playing at full volume and the primary stays silent until the handoff is
     * ready.
     */
    private fun startPromotion() {
        state = State.PROMOTING
        promotionStartTimeMs = null
        promotionEnteredAtMs = nowMs()
        lastPromotionPositionMs = null
        advancingTicks = 0
        resyncAttempts = 0
        residualDriftMs = null
        offsetAtRampStartMs = null
        offsetAtRampEndMs = null
        setTailVolume(TAIL_FULL)
        setPrimaryVolume(PRIMARY_SILENT)
        handoff.seekTo(handoffSeekPositionMs(tail.positionMs()))
    }

    /**
     * Tail position to hand over at: the incoming item's duration minus the
     * lead the handoff adds, so the seek never lands past the item's end.
     * An unknown incoming duration leaves the tail position as is.
     */
    private fun handoffSeekPositionMs(tailPositionMs: Long): Long {
        val incomingDurationMs = nextItemDurationMs() ?: return tailPositionMs
        if (incomingDurationMs <= 0) return tailPositionMs
        val latestPositionMs = incomingDurationMs - seekLeadMs().coerceAtLeast(0L)
        return minOf(tailPositionMs, latestPositionMs).coerceAtLeast(0L)
    }

    private fun tickPromoting(positionMs: Long) {
        // Once the ramp runs it is driven by wall time, not by the primary's
        // position: a stalled primary must not stretch the 75 ms fade.
        val rampStartMs = promotionStartTimeMs
        if (rampStartMs != null) {
            val progress = ((nowMs() - rampStartMs).toFloat() / promotionFadeMs.toFloat())
                .coerceIn(0f, 1f)
            setPrimaryVolume(progress)
            setTailVolume(TAIL_FULL - progress)
            if (progress >= 1f) {
                offsetAtRampEndMs = positionMs - tail.positionMs()
                finishPromotion()
            }
            return
        }

        if (!handoff.isReady()) return

        val enteredAtMs = promotionEnteredAtMs ?: nowMs().also { promotionEnteredAtMs = it }
        val advancing = primaryAdvancing(positionMs)
        val deadlinePassed = nowMs() - enteredAtMs >= MAX_PROMOTION_WAIT_MS
        if (!advancing && !deadlinePassed) return

        val tailPositionMs = tail.positionMs()
        val driftMs = abs(positionMs - tailPositionMs)
        if (advancing && driftMs > driftToleranceMs && !deadlinePassed) {
            // The primary is moving but still off the tail (a seek that has
            // not landed yet). Give it until the deadline to settle instead of
            // ramping with the drift: a late seek often lands within tolerance.
            if (resyncAttempts < maxResyncAttempts) {
                resyncAttempts++
                resetAdvancing()
                handoff.seekTo(tailPositionMs)
            }
            return
        }
        if (driftMs > driftToleranceMs) residualDriftMs = driftMs

        offsetAtRampStartMs = positionMs - tailPositionMs
        promotionStartTimeMs = nowMs()
    }

    /** True after the primary position grew on [REQUIRED_ADVANCING_TICKS] ticks in a row. */
    private fun primaryAdvancing(positionMs: Long): Boolean {
        val last = lastPromotionPositionMs
        advancingTicks = if (last != null && positionMs > last) advancingTicks + 1 else 0
        lastPromotionPositionMs = positionMs
        return advancingTicks >= REQUIRED_ADVANCING_TICKS
    }

    private fun resetAdvancing() {
        lastPromotionPositionMs = null
        advancingTicks = 0
    }

    private fun finishPromotion() {
        // Hand the tail's final position to the primary before stopping the
        // tail, so the primary does not resume from an earlier point and replay
        // the overlap (see the Bluetooth repeat-on-crossfade bug).
        handoff.alignTo(tail.positionMs())
        tail.stop()
        tail.release()
        clearFadeBookkeeping()
        state = State.DONE
    }

    private fun applyFade(progress: Float) {
        setTailVolume(progress)
        setPrimaryVolume(PRIMARY_FULL - progress)
    }

    private fun setTailVolume(volume: Float) {
        if (lastTailVolume == volume) return
        lastTailVolume = volume
        tailVolumeChanged = true
        tail.setVolume(volume)
    }

    private fun setPrimaryVolume(volume: Float) {
        if (lastPrimaryVolume == volume) return
        lastPrimaryVolume = volume
        primaryVolumeChanged = true
        primaryVolume.setVolume(volume)
    }

    private fun fadeProgress(remainingMs: Long): Float {
        val elapsed = fadeDurationMs - remainingMs
        return (elapsed.toFloat() / fadeDurationMs.toFloat()).coerceIn(0f, 1f)
    }

    private fun isStableSpeed(speed: Float): Boolean =
        speed.isFinite() && speed in MIN_PLAYBACK_SPEED..MAX_PLAYBACK_SPEED

    private fun clearFadeBookkeeping() {
        lastTailVolume = null
        lastPrimaryVolume = null
        tailVolumeChanged = false
        primaryVolumeChanged = false
        promotionStartTimeMs = null
        promotionEnteredAtMs = null
        resetAdvancing()
        resyncAttempts = 0
    }

    companion object {
        const val DEFAULT_FADE_MS = 4_000L

        /** Short crossfade that brings the primary back after the handoff. */
        const val DEFAULT_PROMOTION_FADE_MS = 75L

        /** How far the primary may sit from the tail before the handoff is retried. */
        const val DEFAULT_DRIFT_TOLERANCE_MS = 50L

        /** Seeks allowed for one promotion before the ramp starts despite the drift. */
        const val DEFAULT_MAX_RESYNC_ATTEMPTS = 50

        /** Consecutive position-growth ticks needed before the promotion ramp. */
        const val REQUIRED_ADVANCING_TICKS = 2

        /** Longest wait for a ready, advancing primary before the ramp starts anyway. */
        const val MAX_PROMOTION_WAIT_MS = 10_000L

        /** Tick interval while arming, fading or promoting. */
        const val ACTIVE_TICK_INTERVAL_MS = 30L

        /** Tick interval while idle but playing, just to notice the arm window. */
        const val IDLE_TICK_INTERVAL_MS = 250L

        /** Speed range the player exposes; outside it the fade timing is not reliable. */
        const val MIN_PLAYBACK_SPEED = 0.25f
        const val MAX_PLAYBACK_SPEED = 2.0f

        private const val TAIL_SILENT = 0f
        private const val TAIL_FULL = 1f
        private const val PRIMARY_SILENT = 0f
        private const val PRIMARY_FULL = 1f
    }
}
