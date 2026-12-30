package com.eddyizm.tempus.service

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.eddyizm.tempus.service.CrossfadeCoordinator.CancelReason
import com.eddyizm.tempus.service.CrossfadeCoordinator.PrimaryEvent
import com.eddyizm.tempus.service.CrossfadeCoordinator.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossfadeCoordinatorTest {

    private class FakeTailPlayback : TailPlayback {
        var prepared = 0
        var started = 0
        var stopped = 0
        var released = 0
        var ready = false
        var ended = false
        var reportedPositionMs = 0L
        val preparedItems = mutableListOf<MediaItem>()
        val preparedStartPositions = mutableListOf<Long>()
        val volumes = mutableListOf<Float>()

        override fun prepare(item: MediaItem, startPositionMs: Long) {
            prepared++
            preparedItems.add(item)
            preparedStartPositions.add(startPositionMs)
        }

        override fun start() {
            started++
        }

        override fun isReady() = ready

        override fun hasEnded() = ended

        override fun setVolume(volume: Float) {
            volumes.add(volume)
        }

        override fun stop() {
            stopped++
        }

        override fun release() {
            released++
        }

        override fun positionMs() = reportedPositionMs
    }

    private class RecordingPrimaryVolume : PrimaryVolume {
        val volumes = mutableListOf<Float>()

        override fun setVolume(volume: Float) {
            volumes.add(volume)
        }
    }

    private class FakePrimaryHandoff : PrimaryHandoff {
        var ready = true
        val seeks = mutableListOf<Long>()

        override fun seekTo(positionMs: Long) {
            seeks.add(positionMs)
        }

        override fun isReady() = ready
    }

    private class TestFixture(
        maxResyncAttempts: Int = CrossfadeCoordinator.DEFAULT_MAX_RESYNC_ATTEMPTS,
        nextItemDurationMs: () -> Long? = { null },
        seekLeadMs: () -> Long = { 0L },
    ) {
        val tail = FakeTailPlayback()
        val primary = RecordingPrimaryVolume()
        val handoff = FakePrimaryHandoff()
        private val nextItem = MediaItem.Builder().setMediaId("next").build()
        private var nowMs = 0L
        val coordinator = CrossfadeCoordinator(
            tail = tail,
            fadeDurationMs = FADE_MS,
            crossfadeEnabled = { true },
            primaryVolume = primary,
            handoff = handoff,
            nextItem = { nextItem },
            nextItemDurationMs = nextItemDurationMs,
            seekLeadMs = seekLeadMs,
            maxResyncAttempts = maxResyncAttempts,
            nowMs = { nowMs },
        )

        fun advance(ms: Long) {
            nowMs += ms
        }

        fun reach(state: State) {
            when (state) {
                State.IDLE -> Unit
                State.ARMING -> armAt()
                State.TAIL -> tailAt()
                State.PROMOTING -> promoting()
                State.DONE -> done()
            }
        }

        fun armAt(positionMs: Long = TRACK_MS - 5_000) {
            coordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(true))
            coordinator.onPrimaryEvent(PrimaryEvent.NextItemChanged(true, nextItem.mediaId))
            coordinator.tick(positionMs, TRACK_MS)
            assertEquals(State.ARMING, coordinator.state)
        }

        fun tailAt(positionMs: Long = TRACK_MS - 2_000) {
            armAt()
            tail.ready = true
            coordinator.tick(positionMs, TRACK_MS)
            assertEquals(State.TAIL, coordinator.state)
        }

        fun promoting() {
            tailAt()
            tail.reportedPositionMs = TAIL_POSITION_MS
            coordinator.tick(TRACK_MS, TRACK_MS)
            assertEquals(State.PROMOTING, coordinator.state)
        }

        fun done() {
            promoting()
            coordinator.tick(TAIL_POSITION_MS, TRACK_MS)
            coordinator.tick(TAIL_POSITION_MS + 10, TRACK_MS)
            coordinator.tick(TAIL_POSITION_MS + 20, TRACK_MS)
            nowMs += CrossfadeCoordinator.DEFAULT_PROMOTION_FADE_MS
            coordinator.tick(TAIL_POSITION_MS + 20, TRACK_MS)
            assertEquals(State.DONE, coordinator.state)
        }
    }

    private val nextMediaItem = MediaItem.Builder().setMediaId("next").build()
    private val tail = FakeTailPlayback()
    private val primary = RecordingPrimaryVolume()
    private val handoff = FakePrimaryHandoff()
    private var nowMs = 0L
    private val coordinator = CrossfadeCoordinator(
        tail = tail,
        fadeDurationMs = FADE_MS,
        crossfadeEnabled = { true },
        primaryVolume = primary,
        handoff = handoff,
        nextItem = { nextMediaItem },
        nowMs = { nowMs },
    )

    // --- gates -----------------------------------------------------------

    @Test
    fun armsWhenEveryGateHolds() {
        assertTrue(shouldArm())
    }

    @Test
    fun doesNotArmWhenCrossfadeIsDisabled() {
        val disabled = CrossfadeCoordinator(
            tail = FakeTailPlayback(),
            fadeDurationMs = FADE_MS,
            crossfadeEnabled = { false },
            primaryVolume = PrimaryVolume { },
        )

        assertFalse(shouldArm(coordinator = disabled))
    }

    @Test
    fun doesNotArmWithoutAKnownDuration() {
        assertFalse(shouldArm(durationMs = 0))
        assertFalse(shouldArm(durationMs = -1))
        assertFalse(shouldArm(durationMs = Long.MIN_VALUE + 1))
    }

    @Test
    fun doesNotArmWhenTheTrackIsTooShortForTheFade() {
        assertFalse(shouldArm(positionMs = FADE_MS, durationMs = 2 * FADE_MS))
        assertFalse(shouldArm(positionMs = FADE_MS, durationMs = 2 * FADE_MS - 1))
    }

    @Test
    fun doesNotArmWithoutANextItem() {
        assertFalse(shouldArm(hasNextItem = false))
    }

    @Test
    fun doesNotArmWhilePaused() {
        assertFalse(shouldArm(isPlaying = false))
    }

    @Test
    fun doesNotArmForRadio() {
        assertFalse(shouldArm(isRadio = true))
    }

    @Test
    fun doesNotArmWhileTheSleepTimerIsActive() {
        assertFalse(shouldArm(sleepTimerActive = true))
    }

    @Test
    fun doesNotArmWhenThePlaybackSpeedIsNotStable() {
        assertFalse(shouldArm(playbackSpeed = 0f))
        assertFalse(shouldArm(playbackSpeed = Float.NaN))
        assertFalse(shouldArm(playbackSpeed = Float.POSITIVE_INFINITY))
        assertFalse(shouldArm(playbackSpeed = 0.24f))
        assertFalse(shouldArm(playbackSpeed = 2.01f))
        assertTrue(shouldArm(playbackSpeed = 0.25f))
        assertTrue(shouldArm(playbackSpeed = 2f))
    }

    @Test
    fun doesNotArmBeforeTheArmWindow() {
        assertTrue(shouldArm(positionMs = TRACK_MS - 2 * FADE_MS))
        assertFalse(shouldArm(positionMs = TRACK_MS - 2 * FADE_MS - 1))
    }

    @Test
    fun doesNotArmWhenTheTrackIsOver() {
        assertFalse(shouldArm(positionMs = TRACK_MS))
        assertFalse(shouldArm(positionMs = TRACK_MS + 1))
    }

    // --- transitions -----------------------------------------------------

    @Test
    fun fadesFromIdleThroughArmingTailAndPromotingToDone() {
        armAt()
        assertEquals(1, tail.prepared)
        assertEquals(0, tail.started)
        assertEquals(listOf(0L), tail.preparedStartPositions)

        tail.ready = true
        coordinator.tick(TRACK_MS - FADE_MS, TRACK_MS)
        assertEquals(State.TAIL, coordinator.state)
        assertEquals(1, tail.started)
        assertTrue(tail.volumes.isEmpty())

        coordinator.tick(TRACK_MS - FADE_MS / 2, TRACK_MS)
        assertEquals(listOf(0.5f), tail.volumes)
        assertEquals(listOf(0.5f), primary.volumes)

        tail.reportedPositionMs = FADE_MS
        coordinator.tick(TRACK_MS, TRACK_MS)
        assertEquals(State.PROMOTING, coordinator.state)
        assertEquals(listOf(FADE_MS), handoff.seeks)
        assertEquals(listOf(0.5f, 1f), tail.volumes)
        assertEquals(listOf(0.5f, 0f), primary.volumes)

        coordinator.tick(FADE_MS, TRACK_MS)
        coordinator.tick(FADE_MS + 10, TRACK_MS)
        coordinator.tick(FADE_MS + 20, TRACK_MS)
        nowMs += PROMOTION_MS / 2
        coordinator.tick(FADE_MS + 20, TRACK_MS)
        assertEquals(0.5f, primary.volumes.last(), 0.01f)

        nowMs += PROMOTION_MS - PROMOTION_MS / 2
        coordinator.tick(FADE_MS + 20, TRACK_MS)
        assertEquals(State.DONE, coordinator.state)
        assertEquals(1f, primary.volumes.last())
        assertEquals(0f, tail.volumes.last())
        assertEquals(1, tail.stopped)
        assertEquals(1, tail.released)
    }

    @Test
    fun theTailStartsOnlyWhenItIsReady() {
        armAt()
        coordinator.tick(TRACK_MS - 1_000, TRACK_MS)
        assertEquals(State.ARMING, coordinator.state)
        assertEquals(0, tail.started)

        tail.ready = true
        coordinator.tick(TRACK_MS - 1_000, TRACK_MS)
        assertEquals(State.TAIL, coordinator.state)
        assertEquals(1, tail.started)
    }

    @Test
    fun aBoundaryEventStartsThePromotion() {
        tailAt()
        tail.reportedPositionMs = 1_000

        coordinator.onPrimaryEvent(PrimaryEvent.Boundary)
        coordinator.onPrimaryEvent(PrimaryEvent.Boundary)

        assertEquals(State.PROMOTING, coordinator.state)
        assertEquals(listOf(1_000L), handoff.seeks)
        assertEquals(1f, tail.volumes.last())
        assertEquals(0f, primary.volumes.last())
    }

    @Test
    fun aBoundaryWhileArmingCancels() {
        armAt()

        coordinator.onPrimaryEvent(PrimaryEvent.Boundary)

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.REACHED_END, coordinator.lastCancelReason)
    }

    @Test
    fun promotionWaitsForThePrimaryHandoff() {
        handoff.ready = false
        promoting()

        coordinator.tick(TAIL_POSITION_MS, TRACK_MS)
        assertEquals(State.PROMOTING, coordinator.state)
        assertEquals(0f, primary.volumes.last())

        handoff.ready = true
        startRamp()
        finishRamp()
        assertEquals(State.DONE, coordinator.state)
        assertEquals(1f, primary.volumes.last())
    }

    @Test
    fun promotionResyncIsCappedAndThePrimaryIsNeverLeftMuted() {
        promoting()

        // The drift never shrinks. Each pair of growing ticks allows one more
        // (capped) seek, then the ramp starts from where the primary is.
        coordinator.tick(3_000, TRACK_MS)
        coordinator.tick(3_010, TRACK_MS)
        coordinator.tick(3_020, TRACK_MS)
        coordinator.tick(3_030, TRACK_MS)
        coordinator.tick(3_040, TRACK_MS)
        coordinator.tick(3_050, TRACK_MS)
        coordinator.tick(3_060, TRACK_MS)
        coordinator.tick(3_070, TRACK_MS)
        coordinator.tick(3_080, TRACK_MS)

        assertEquals(3, handoff.seeks.size)
        // The drift never shrinks: the ramp now waits for the deadline.
        assertNull(coordinator.offsetAtRampStartMs)
        assertNull(coordinator.residualDriftMs)

        nowMs += CrossfadeCoordinator.MAX_PROMOTION_WAIT_MS
        coordinator.tick(3_080, TRACK_MS)
        assertEquals(1_080L, coordinator.residualDriftMs)
        assertEquals(1_080L, coordinator.offsetAtRampStartMs)

        nowMs += PROMOTION_MS
        coordinator.tick(3_080, TRACK_MS)
        assertEquals(State.DONE, coordinator.state)
        assertEquals(1f, primary.volumes.last())
        assertEquals(1, tail.stopped)
        assertEquals(1, tail.released)
    }

    @Test
    fun rampWaitsForTheDriftToSettle() {
        val fixture = TestFixture(maxResyncAttempts = 0)
        fixture.reach(State.PROMOTING)

        val ahead = TAIL_POSITION_MS + 90
        fixture.tail.reportedPositionMs = ahead - 90
        fixture.coordinator.tick(ahead, TRACK_MS)
        fixture.coordinator.tick(ahead + 10, TRACK_MS)
        fixture.coordinator.tick(ahead + 20, TRACK_MS)
        assertNull(fixture.coordinator.offsetAtRampStartMs)

        // The tail catches up: the drift is now inside the tolerance and the
        // ramp starts before the deadline.
        fixture.tail.reportedPositionMs = ahead + 30 - 20
        fixture.coordinator.tick(ahead + 30, TRACK_MS)
        assertEquals(20L, fixture.coordinator.offsetAtRampStartMs)
        assertNull(fixture.coordinator.residualDriftMs)
    }

    @Test
    fun rampStartsWithResidualOnlyAtTheDeadline() {
        val fixture = TestFixture(maxResyncAttempts = 0)
        fixture.reach(State.PROMOTING)

        val ahead = TAIL_POSITION_MS + 90
        fixture.tail.reportedPositionMs = ahead - 90
        fixture.coordinator.tick(ahead, TRACK_MS)
        fixture.coordinator.tick(ahead + 10, TRACK_MS)
        fixture.coordinator.tick(ahead + 20, TRACK_MS)
        assertNull(fixture.coordinator.offsetAtRampStartMs)

        fixture.advance(CrossfadeCoordinator.MAX_PROMOTION_WAIT_MS)
        fixture.tail.reportedPositionMs = ahead + 20 - 90
        fixture.coordinator.tick(ahead + 20, TRACK_MS)
        assertEquals(90L, fixture.coordinator.residualDriftMs)
        assertEquals(90L, fixture.coordinator.offsetAtRampStartMs)
    }

    @Test
    fun thePromotionRampWaitsForThePrimaryToAdvance() {
        promoting()

        coordinator.tick(TAIL_POSITION_MS, TRACK_MS)
        coordinator.tick(TAIL_POSITION_MS, TRACK_MS)
        assertNull(coordinator.offsetAtRampStartMs)

        coordinator.tick(TAIL_POSITION_MS + 10, TRACK_MS)
        assertNull(coordinator.offsetAtRampStartMs)

        coordinator.tick(TAIL_POSITION_MS + 20, TRACK_MS)
        assertEquals(20L, coordinator.offsetAtRampStartMs)
    }

    @Test
    fun theRampFinishesOnTimeWhileThePrimaryStandsStill() {
        promoting()
        startRamp()

        nowMs += PROMOTION_MS / 2
        coordinator.tick(TAIL_POSITION_MS + 20, TRACK_MS)
        assertEquals(0.5f, primary.volumes.last(), 0.01f)
        assertEquals(State.PROMOTING, coordinator.state)

        nowMs += PROMOTION_MS - PROMOTION_MS / 2
        coordinator.tick(TAIL_POSITION_MS + 20, TRACK_MS)
        assertEquals(State.DONE, coordinator.state)
    }

    @Test
    fun aChangedNextItemWhileArmingCancels() {
        armAt()

        coordinator.onPrimaryEvent(PrimaryEvent.NextItemChanged(true, "another"))

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.NEXT_ITEM_CHANGED, coordinator.lastCancelReason)
    }

    @Test
    fun aChangedNextItemWhileFadingCancels() {
        tailAt()

        coordinator.onPrimaryEvent(PrimaryEvent.NextItemChanged(true, "another"))

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.NEXT_ITEM_CHANGED, coordinator.lastCancelReason)
    }

    @Test
    fun doesNotArmWhenTheNextItemIsRadio() {
        coordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(true))
        coordinator.onPrimaryEvent(PrimaryEvent.NextItemChanged(true, "next", isRadio = true))

        coordinator.tick(TRACK_MS - 5_000, TRACK_MS)

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(0, tail.prepared)
    }

    @Test
    fun nextTickDelayFollowsTheState() {
        assertEquals(-1L, coordinator.nextTickDelayMs())

        coordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(true))
        assertEquals(CrossfadeCoordinator.IDLE_TICK_INTERVAL_MS, coordinator.nextTickDelayMs())

        armAt()
        assertEquals(CrossfadeCoordinator.ACTIVE_TICK_INTERVAL_MS, coordinator.nextTickDelayMs())

        done()
        // DONE keeps the idle tick alive so the owner can replace the finished
        // coordinator and arm the fade for the following boundary.
        assertEquals(CrossfadeCoordinator.IDLE_TICK_INTERVAL_MS, coordinator.nextTickDelayMs())

        coordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(false))
        assertEquals(-1L, coordinator.nextTickDelayMs())
    }

    @Test
    fun doesNotArmWhenTheNextTrackIsShorterThanTheFade() {
        val shortTail = FakeTailPlayback()
        val shortNext = MediaItem.Builder().setMediaId("short").build()
        val shortCoordinator = CrossfadeCoordinator(
            tail = shortTail,
            fadeDurationMs = FADE_MS,
            crossfadeEnabled = { true },
            nextItem = { shortNext },
            nextItemDurationMs = { FADE_MS - 1 },
            nowMs = { nowMs },
        )
        shortCoordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(true))
        shortCoordinator.onPrimaryEvent(PrimaryEvent.NextItemChanged(true, shortNext.mediaId))
        shortCoordinator.tick(TRACK_MS - FADE_MS, TRACK_MS)

        assertEquals(State.IDLE, shortCoordinator.state)
        assertEquals(0, shortTail.prepared)
    }

    @Test
    fun tailEndingBeforeTheBoundaryCancelsWithoutHandoff() {
        tailAt()
        tail.ended = true
        tail.reportedPositionMs = TAIL_POSITION_MS
        coordinator.tick(TRACK_MS - 1_000, TRACK_MS)

        // The incoming item is already over: never seek the primary past the
        // end. Cancel so the primary stays on the outgoing track and the next
        // track starts normally.
        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.REACHED_END, coordinator.lastCancelReason)
        assertTrue(handoff.seeks.isEmpty())
        assertEquals(1f, primary.volumes.last())
        assertEquals(0f, tail.volumes.last())
        assertEquals(1, tail.stopped)
        assertEquals(1, tail.released)
    }

    @Test
    fun promotionHandoffSeekIsClampedToIncomingDurationMinusLead() {
        val fixture = TestFixture(
            nextItemDurationMs = { 10_000L },
            seekLeadMs = { 130L },
        )
        fixture.tailAt()
        fixture.tail.reportedPositionMs = 10_200L
        fixture.coordinator.tick(TRACK_MS, TRACK_MS)

        assertEquals(State.PROMOTING, fixture.coordinator.state)
        assertEquals(listOf(10_000L - 130L), fixture.handoff.seeks)
    }

    @Test
    fun promotionHandoffSeekKeepsTailPositionBeforeTheClamp() {
        val fixture = TestFixture(
            nextItemDurationMs = { 10_000L },
            seekLeadMs = { 130L },
        )
        fixture.tailAt()
        fixture.tail.reportedPositionMs = 5_000L
        fixture.coordinator.tick(TRACK_MS, TRACK_MS)

        assertEquals(State.PROMOTING, fixture.coordinator.state)
        assertEquals(listOf(5_000L), fixture.handoff.seeks)
    }

    @Test
    fun promotionHandoffSeekUsesTailPositionWhenIncomingDurationIsUnknown() {
        val fixture = TestFixture(seekLeadMs = { 130L })
        fixture.tailAt()
        fixture.tail.reportedPositionMs = 10_500L
        fixture.coordinator.tick(TRACK_MS, TRACK_MS)

        assertEquals(State.PROMOTING, fixture.coordinator.state)
        assertEquals(listOf(10_500L), fixture.handoff.seeks)
    }

    @Test
    fun transitionSourcePrefersTheReasonAndOnlyExemptsTheHandoffSeek() {
        assertEquals(
            TransitionSource.AUTO,
            transitionSourceFor(isAutoReason = true, promotionSeekPending = false),
        )
        assertEquals(
            TransitionSource.AUTO,
            transitionSourceFor(isAutoReason = true, promotionSeekPending = true),
        )
        assertEquals(
            TransitionSource.AUTO,
            transitionSourceFor(isAutoReason = false, promotionSeekPending = true),
        )
        assertEquals(
            TransitionSource.USER,
            transitionSourceFor(isAutoReason = false, promotionSeekPending = false),
        )
    }

    @Test
    fun repeatedTicksDoNotRepeatActions() {
        armAt()
        coordinator.tick(TRACK_MS - 5_000, TRACK_MS)
        assertEquals(1, tail.prepared)

        tail.ready = true
        coordinator.tick(TRACK_MS - 3_000, TRACK_MS)
        coordinator.tick(TRACK_MS - 3_000, TRACK_MS)
        assertEquals(1, tail.started)
        assertEquals(listOf(0.25f), tail.volumes)
        assertEquals(listOf(0.75f), primary.volumes)

        tail.reportedPositionMs = TAIL_POSITION_MS
        coordinator.tick(TRACK_MS, TRACK_MS)
        coordinator.tick(TAIL_POSITION_MS, TRACK_MS)
        coordinator.tick(TAIL_POSITION_MS, TRACK_MS)
        assertEquals(1, handoff.seeks.size)
        assertEquals(1f, tail.volumes.last())
        assertEquals(0f, primary.volumes.last())

        coordinator.tick(TAIL_POSITION_MS + 10, TRACK_MS)
        coordinator.tick(TAIL_POSITION_MS + 20, TRACK_MS)
        nowMs += PROMOTION_MS
        coordinator.tick(TAIL_POSITION_MS + 20, TRACK_MS)
        coordinator.tick(TAIL_POSITION_MS + 20, TRACK_MS)
        assertEquals(State.DONE, coordinator.state)
        assertEquals(1, tail.stopped)
        assertEquals(1, tail.released)
        assertEquals(1f, primary.volumes.last())
    }

    // --- cancel ----------------------------------------------------------

    @Test
    fun cancelFromIdleChangesNothing() {
        coordinator.cancel(CancelReason.MANUAL)

        assertEquals(State.IDLE, coordinator.state)
        assertNull(coordinator.lastCancelReason)
        assertEquals(0, tail.stopped)
        assertEquals(0, tail.released)
        assertTrue(tail.volumes.isEmpty())
        assertTrue(primary.volumes.isEmpty())
    }

    @Test
    fun cancelFromArmingStopsThePreparedTailWithoutTouchingVolume() {
        armAt()

        coordinator.cancel(CancelReason.MANUAL)

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.MANUAL, coordinator.lastCancelReason)
        assertEquals(1, tail.stopped)
        assertEquals(1, tail.released)
        assertTrue(tail.volumes.isEmpty())
        assertTrue(primary.volumes.isEmpty())
    }

    @Test
    fun cancelFromTailRestoresTheVolumesItChanged() {
        tailAt()

        coordinator.cancel(CancelReason.MANUAL)

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(listOf(0.5f, 0f), tail.volumes)
        assertEquals(listOf(0.5f, 1f), primary.volumes)
        assertEquals(1, tail.stopped)
        assertEquals(1, tail.released)
    }

    @Test
    fun cancelBeforeAnyVolumeChangeRestoresNothing() {
        tailAt(positionMs = TRACK_MS - FADE_MS)

        coordinator.cancel(CancelReason.MANUAL)

        assertTrue(tail.volumes.isEmpty())
        assertTrue(primary.volumes.isEmpty())
        assertEquals(1, tail.stopped)
        assertEquals(1, tail.released)
    }

    @Test
    fun cancelFromPromotingRestoresThePrimaryVolume() {
        promoting()

        coordinator.cancel(CancelReason.MANUAL)

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.MANUAL, coordinator.lastCancelReason)
        assertEquals(1f, primary.volumes.last())
        assertEquals(1, tail.stopped)
        assertEquals(1, tail.released)
    }

    @Test
    fun doneLeavesThePrimaryAtFullVolumeAndTheTailStopped() {
        done()
        assertEquals(1f, primary.volumes.last())
        assertEquals(0f, tail.volumes.last())
        assertEquals(1, tail.stopped)
        assertEquals(1, tail.released)

        val tailVolumes = tail.volumes.toList()
        val primaryVolumes = primary.volumes.toList()
        coordinator.tick(TAIL_POSITION_MS + PROMOTION_MS, TRACK_MS)
        coordinator.cancel(CancelReason.MANUAL)

        assertEquals(State.DONE, coordinator.state)
        assertEquals(tailVolumes, tail.volumes)
        assertEquals(primaryVolumes, primary.volumes)
        assertEquals(1, tail.stopped)
        assertEquals(1, tail.released)
    }

    @Test
    fun cancelIsIdempotent() {
        tailAt()

        coordinator.cancel(CancelReason.MANUAL)
        coordinator.cancel(CancelReason.MANUAL)

        assertEquals(listOf(0.5f, 0f), tail.volumes)
        assertEquals(listOf(0.5f, 1f), primary.volumes)
        assertEquals(1, tail.stopped)
        assertEquals(1, tail.released)
    }

    // --- events ----------------------------------------------------------

    @Test
    fun pausingWhileArmedCancels() {
        armAt()

        coordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(false))

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.PAUSED, coordinator.lastCancelReason)
        assertEquals(1, tail.stopped)
    }

    @Test
    fun seekingWhileFadingCancels() {
        tailAt()

        coordinator.onPrimaryEvent(PrimaryEvent.Seek())

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.SEEK, coordinator.lastCancelReason)
    }

    @Test
    fun aPromotionSeekDoesNotCancelTheFade() {
        promoting()

        coordinator.onPrimaryEvent(PrimaryEvent.Seek(SeekSource.PROMOTION))

        assertEquals(State.PROMOTING, coordinator.state)
        assertEquals(0, tail.stopped)
        assertEquals(0, tail.released)
    }

    @Test
    fun aUserSeekWhilePromotingCancels() {
        promoting()

        coordinator.onPrimaryEvent(PrimaryEvent.Seek(SeekSource.USER))

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.SEEK, coordinator.lastCancelReason)
        assertEquals(1f, primary.volumes.last())
        assertEquals(1, tail.stopped)
        assertEquals(1, tail.released)
    }

    @Test
    fun aUserTrackTransitionWhilePromotingDoesNotCancel() {
        promoting()

        // The handoff seek can deliver its media-item transition after the
        // seek's discontinuity, classified as USER. It must not cancel; the
        // real user skip arrives as Seek(USER).
        coordinator.onPrimaryEvent(PrimaryEvent.TrackTransition(TransitionSource.USER))

        assertEquals(State.PROMOTING, coordinator.state)
        assertEquals(0, tail.stopped)
        assertEquals(0, tail.released)
    }

    @Test
    fun anAutomaticTrackTransitionDoesNotCancel() {
        tailAt()

        coordinator.onPrimaryEvent(PrimaryEvent.TrackTransition(TransitionSource.AUTO))

        assertEquals(State.TAIL, coordinator.state)
        assertEquals(0, tail.stopped)
    }

    @Test
    fun aUserTrackTransitionCancels() {
        tailAt()

        coordinator.onPrimaryEvent(PrimaryEvent.TrackTransition(TransitionSource.USER))

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.TRACK_CHANGED, coordinator.lastCancelReason)
    }

    @Test
    fun startingTheSleepTimerWhileArmedCancels() {
        armAt()

        coordinator.onPrimaryEvent(PrimaryEvent.SleepTimerChanged(true))

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.SLEEP_TIMER, coordinator.lastCancelReason)
    }

    @Test
    fun startingTheSleepTimerWhileFadingTailCancelsAndRestoresVolume() {
        tailAt()

        coordinator.onPrimaryEvent(PrimaryEvent.SleepTimerChanged(true))

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.SLEEP_TIMER, coordinator.lastCancelReason)
        assertEquals(1f, primary.volumes.last())
        assertEquals(1, tail.stopped)
        assertEquals(1, tail.released)
    }

    @Test
    fun startingTheSleepTimerWhilePromotingCancelsAndRestoresVolume() {
        promoting()

        coordinator.onPrimaryEvent(PrimaryEvent.SleepTimerChanged(true))

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.SLEEP_TIMER, coordinator.lastCancelReason)
        assertEquals(1f, primary.volumes.last())
        assertEquals(1, tail.stopped)
        assertEquals(1, tail.released)
    }

    @Test
    fun losingTheNextItemWhileArmedCancels() {
        armAt()

        coordinator.onPrimaryEvent(PrimaryEvent.NextItemChanged(false))

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.NO_NEXT_ITEM, coordinator.lastCancelReason)
    }

    @Test
    fun becomingRadioWhileArmedCancels() {
        armAt()

        coordinator.onPrimaryEvent(PrimaryEvent.RadioChanged(true))

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.RADIO, coordinator.lastCancelReason)
    }

    @Test
    fun anUnsupportedSpeedWhileFadingCancels() {
        tailAt()

        coordinator.onPrimaryEvent(PrimaryEvent.SpeedChanged(3f))

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.UNSTABLE_SPEED, coordinator.lastCancelReason)
    }

    @Test
    fun aStableSpeedChangeWhileFadingCancels() {
        tailAt()

        coordinator.onPrimaryEvent(PrimaryEvent.SpeedChanged(1.5f))

        assertEquals(State.IDLE, coordinator.state)
        assertEquals(CancelReason.SPEED_CHANGED, coordinator.lastCancelReason)
    }

    // --- cancel matrix ---------------------------------------------------

    @Test
    fun stoppedCancelsFromEveryState() {
        assertCancelMatrix("Stopped", { PrimaryEvent.Stopped }, CancelReason.STOPPED)
    }

    @Test
    fun endedCancelsFromEveryState() {
        assertCancelMatrix("Ended", { PrimaryEvent.Ended }, CancelReason.ENDED)
    }

    @Test
    fun repeatModeChangeCancelsFromEveryState() {
        assertCancelMatrix(
            "RepeatModeChanged",
            { PrimaryEvent.RepeatModeChanged(1) },
            CancelReason.REPEAT_MODE_CHANGED,
        )
    }

    @Test
    fun shuffleModeChangeCancelsFromEveryState() {
        assertCancelMatrix(
            "ShuffleModeChanged",
            { PrimaryEvent.ShuffleModeChanged(true) },
            CancelReason.SHUFFLE_MODE_CHANGED,
        )
    }

    @Test
    fun stableSpeedChangeCancelsFromEveryState() {
        assertCancelMatrix(
            "SpeedChanged",
            { PrimaryEvent.SpeedChanged(1.5f) },
            CancelReason.SPEED_CHANGED,
        )
    }

    @Test
    fun unstableSpeedChangeCancelsFromEveryState() {
        assertCancelMatrix(
            "UnstableSpeedChanged",
            { PrimaryEvent.SpeedChanged(3f) },
            CancelReason.UNSTABLE_SPEED,
        )
    }

    @Test
    fun bufferingAndAutoTransitionDoNotCancelActiveFades() {
        for (state in listOf(State.ARMING, State.TAIL, State.PROMOTING)) {
            val buffering = TestFixture()
            buffering.reach(state)
            buffering.coordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(true))
            assertEquals("buffering in $state", state, buffering.coordinator.state)
            assertEquals("buffering stop in $state", 0, buffering.tail.stopped)
            assertEquals("buffering release in $state", 0, buffering.tail.released)

            val auto = TestFixture()
            auto.reach(state)
            auto.coordinator.onPrimaryEvent(PrimaryEvent.TrackTransition(TransitionSource.AUTO))
            assertEquals("auto in $state", state, auto.coordinator.state)
            assertEquals("auto stop in $state", 0, auto.tail.stopped)
            assertEquals("auto release in $state", 0, auto.tail.released)
        }
    }

    private fun assertCancelMatrix(
        eventName: String,
        event: () -> PrimaryEvent,
        expectedReason: CancelReason,
    ) {
        for (state in listOf(State.IDLE, State.ARMING, State.TAIL, State.PROMOTING)) {
            val fixture = TestFixture()
            fixture.reach(state)

            fixture.coordinator.onPrimaryEvent(event())

            if (state == State.IDLE) {
                assertEquals("$eventName in IDLE state", State.IDLE, fixture.coordinator.state)
                assertNull("$eventName in IDLE reason", fixture.coordinator.lastCancelReason)
                assertEquals("$eventName in IDLE stop", 0, fixture.tail.stopped)
                assertEquals("$eventName in IDLE release", 0, fixture.tail.released)
                assertTrue("$eventName in IDLE tail volumes", fixture.tail.volumes.isEmpty())
                assertTrue("$eventName in IDLE primary volumes", fixture.primary.volumes.isEmpty())
                continue
            }

            assertEquals("$eventName in $state state", State.IDLE, fixture.coordinator.state)
            assertEquals(
                "$eventName in $state reason",
                expectedReason,
                fixture.coordinator.lastCancelReason,
            )
            assertEquals(
                "$eventName in $state primary volume",
                1f,
                fixture.primary.volumes.lastOrNull() ?: 1f,
                0.0001f,
            )
            assertEquals("$eventName in $state stop", 1, fixture.tail.stopped)
            assertEquals("$eventName in $state release", 1, fixture.tail.released)

            val primaryVolumes = fixture.primary.volumes.toList()
            val tailVolumes = fixture.tail.volumes.toList()
            fixture.coordinator.onPrimaryEvent(event())

            assertEquals("$eventName in $state repeated state", State.IDLE, fixture.coordinator.state)
            assertEquals(
                "$eventName in $state repeated reason",
                expectedReason,
                fixture.coordinator.lastCancelReason,
            )
            assertEquals("$eventName in $state repeated stop", 1, fixture.tail.stopped)
            assertEquals("$eventName in $state repeated release", 1, fixture.tail.released)
            assertEquals(
                "$eventName in $state repeated primary volumes",
                primaryVolumes,
                fixture.primary.volumes,
            )
            assertEquals(
                "$eventName in $state repeated tail volumes",
                tailVolumes,
                fixture.tail.volumes,
            )
        }
    }

    // --- edge cases ------------------------------------------------------

    @Test
    fun lastTrackInQueueNeverArms() {
        val fixture = TestFixture()
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(true))
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.NextItemChanged(false))

        // Ticks inside and past the fade window: no next item, no tail.
        fixture.coordinator.tick(TRACK_MS - FADE_MS, TRACK_MS)
        fixture.coordinator.tick(TRACK_MS - 1, TRACK_MS)
        fixture.coordinator.tick(TRACK_MS, TRACK_MS)

        assertEquals(State.IDLE, fixture.coordinator.state)
        assertFalse(fixture.coordinator.isFading)
        assertEquals(0, fixture.tail.prepared)
        assertEquals(0, fixture.tail.started)
        assertEquals(0, fixture.tail.stopped)
        assertEquals(0, fixture.tail.released)
        assertTrue(fixture.tail.volumes.isEmpty())
        assertTrue(fixture.primary.volumes.isEmpty())
        assertNull(fixture.coordinator.lastCancelReason)
    }

    @Test
    fun repeatOneIsArmedLikeAnyReportedNextItem() {
        // Conscious decision: the coordinator is repeat-agnostic. Repeat mode
        // is only a cancel trigger while fading, never an arm gate; the owner
        // reports the next item and a same-id next item (repeat-one) is armed
        // like any other, so the fade rolls into the track's own beginning.
        val sameTrackTail = FakeTailPlayback()
        val sameTrackItem = MediaItem.Builder().setMediaId("same-track").build()
        val sameTrackCoordinator = CrossfadeCoordinator(
            tail = sameTrackTail,
            fadeDurationMs = FADE_MS,
            crossfadeEnabled = { true },
            primaryVolume = PrimaryVolume { },
            nextItem = { sameTrackItem },
            nowMs = { nowMs },
        )
        sameTrackCoordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(true))
        sameTrackCoordinator.onPrimaryEvent(
            PrimaryEvent.NextItemChanged(true, sameTrackItem.mediaId),
        )
        // Switching to repeat-one while IDLE cancels nothing and records nothing.
        sameTrackCoordinator.onPrimaryEvent(
            PrimaryEvent.RepeatModeChanged(Player.REPEAT_MODE_ONE),
        )
        assertEquals(State.IDLE, sameTrackCoordinator.state)
        assertNull(sameTrackCoordinator.lastCancelReason)

        sameTrackCoordinator.tick(TRACK_MS - 5_000, TRACK_MS)

        assertEquals(State.ARMING, sameTrackCoordinator.state)
        assertEquals(1, sameTrackTail.prepared)
        assertEquals("same-track", sameTrackTail.preparedItems.single().mediaId)
        assertEquals(listOf(0L), sameTrackTail.preparedStartPositions)
    }

    @Test
    fun unknownDurationNeverArms() {
        // C.TIME_UNSET == Long.MIN_VALUE + 1 in Media3; the service also
        // coerces "unset" durations to 0 before ticking.
        for (durationMs in listOf(0L, -1L, Long.MIN_VALUE + 1)) {
            val fixture = TestFixture()
            fixture.coordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(true))
            fixture.coordinator.onPrimaryEvent(PrimaryEvent.NextItemChanged(true, "next"))

            fixture.coordinator.tick(0, durationMs)
            fixture.coordinator.tick(TRACK_MS - FADE_MS, durationMs)

            assertEquals("duration=$durationMs state", State.IDLE, fixture.coordinator.state)
            assertEquals("duration=$durationMs prepared", 0, fixture.tail.prepared)
            assertEquals("duration=$durationMs started", 0, fixture.tail.started)
            assertTrue("duration=$durationMs tail volumes", fixture.tail.volumes.isEmpty())
            assertTrue("duration=$durationMs primary volumes", fixture.primary.volumes.isEmpty())
        }
    }

    @Test
    fun halfAndDoubleSpeedArmAndFadeByMediaTime() {
        // Speed is set before arming (a mid-fade change cancels by design);
        // the fade progress follows remaining media time, not wall time.
        for (speed in listOf(0.5f, 2.0f)) {
            val fixture = TestFixture()
            fixture.coordinator.onPrimaryEvent(PrimaryEvent.SpeedChanged(speed))
            assertEquals("speed=$speed", State.IDLE, fixture.coordinator.state)
            fixture.coordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(true))
            fixture.coordinator.onPrimaryEvent(PrimaryEvent.NextItemChanged(true, "next"))

            fixture.coordinator.tick(TRACK_MS - 5_000, TRACK_MS)
            assertEquals("speed=$speed armed", State.ARMING, fixture.coordinator.state)
            assertEquals("speed=$speed prepared", 1, fixture.tail.prepared)

            fixture.tail.ready = true
            fixture.coordinator.tick(TRACK_MS - FADE_MS, TRACK_MS)
            assertEquals("speed=$speed tail", State.TAIL, fixture.coordinator.state)
            assertTrue("speed=$speed no volume at fade start", fixture.tail.volumes.isEmpty())

            fixture.coordinator.tick(TRACK_MS - FADE_MS / 2, TRACK_MS)
            assertEquals("speed=$speed tail mid", listOf(0.5f), fixture.tail.volumes)
            assertEquals("speed=$speed primary mid", listOf(0.5f), fixture.primary.volumes)

            fixture.coordinator.tick(TRACK_MS - FADE_MS / 4, TRACK_MS)
            assertEquals("speed=$speed tail 3/4", listOf(0.5f, 0.75f), fixture.tail.volumes)
            assertEquals("speed=$speed primary 3/4", listOf(0.5f, 0.25f), fixture.primary.volumes)
        }
    }

    @Test
    fun pausingDuringTailRestoresPrimaryAndReleasesTailOnce() {
        val fixture = TestFixture()
        fixture.tailAt()

        fixture.coordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(false))

        assertEquals(State.IDLE, fixture.coordinator.state)
        assertEquals(CancelReason.PAUSED, fixture.coordinator.lastCancelReason)
        assertEquals(listOf(0.5f, 0f), fixture.tail.volumes)
        assertEquals(listOf(0.5f, 1f), fixture.primary.volumes)
        assertEquals(1, fixture.tail.stopped)
        assertEquals(1, fixture.tail.released)

        // A repeated pause event must not stop/release the tail a second time.
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(false))
        assertEquals(1, fixture.tail.stopped)
        assertEquals(1, fixture.tail.released)
        assertEquals(listOf(0.5f, 1f), fixture.primary.volumes)
    }

    @Test
    fun seekingDuringTailRestoresPrimaryAndReleasesTailOnce() {
        val fixture = TestFixture()
        fixture.tailAt()

        fixture.coordinator.onPrimaryEvent(PrimaryEvent.Seek(SeekSource.USER))

        assertEquals(State.IDLE, fixture.coordinator.state)
        assertEquals(CancelReason.SEEK, fixture.coordinator.lastCancelReason)
        assertEquals(listOf(0.5f, 0f), fixture.tail.volumes)
        assertEquals(listOf(0.5f, 1f), fixture.primary.volumes)
        assertEquals(1, fixture.tail.stopped)
        assertEquals(1, fixture.tail.released)

        fixture.coordinator.onPrimaryEvent(PrimaryEvent.Seek(SeekSource.USER))
        assertEquals(1, fixture.tail.stopped)
        assertEquals(1, fixture.tail.released)
        assertEquals(listOf(0.5f, 1f), fixture.primary.volumes)
    }

    @Test
    fun queueEditDuringArmingAndTailCancelsWithVolumesRestored() {
        val arming = TestFixture()
        arming.armAt()
        arming.coordinator.onPrimaryEvent(PrimaryEvent.NextItemChanged(true, "another"))

        assertEquals(State.IDLE, arming.coordinator.state)
        assertEquals(CancelReason.NEXT_ITEM_CHANGED, arming.coordinator.lastCancelReason)
        assertEquals(1, arming.tail.stopped)
        assertEquals(1, arming.tail.released)
        assertTrue(arming.tail.volumes.isEmpty())
        assertTrue(arming.primary.volumes.isEmpty())

        val fading = TestFixture()
        fading.tailAt()
        fading.coordinator.onPrimaryEvent(PrimaryEvent.NextItemChanged(true, "another"))

        assertEquals(State.IDLE, fading.coordinator.state)
        assertEquals(CancelReason.NEXT_ITEM_CHANGED, fading.coordinator.lastCancelReason)
        assertEquals(listOf(0.5f, 0f), fading.tail.volumes)
        assertEquals(listOf(0.5f, 1f), fading.primary.volumes)
        assertEquals(1, fading.tail.stopped)
        assertEquals(1, fading.tail.released)

        // Re-reporting the same next item must not tear down a later fade.
        val stable = TestFixture()
        stable.tailAt()
        stable.coordinator.onPrimaryEvent(PrimaryEvent.NextItemChanged(true, "next"))
        assertEquals(State.TAIL, stable.coordinator.state)
        assertEquals(0, stable.tail.stopped)
        assertEquals(0, stable.tail.released)
    }

    @Test
    fun repeatModeChangeDuringPromotingCancelsAndRestoresPrimary() {
        val fixture = TestFixture()
        fixture.promoting()

        fixture.coordinator.onPrimaryEvent(
            PrimaryEvent.RepeatModeChanged(Player.REPEAT_MODE_ONE),
        )

        assertEquals(State.IDLE, fixture.coordinator.state)
        assertEquals(CancelReason.REPEAT_MODE_CHANGED, fixture.coordinator.lastCancelReason)
        assertEquals(1f, fixture.primary.volumes.last())
        assertEquals(1, fixture.tail.stopped)
        assertEquals(1, fixture.tail.released)
    }

    @Test
    fun shuffleModeChangeDuringPromotingCancelsAndRestoresPrimary() {
        val fixture = TestFixture()
        fixture.promoting()

        fixture.coordinator.onPrimaryEvent(PrimaryEvent.ShuffleModeChanged(true))

        assertEquals(State.IDLE, fixture.coordinator.state)
        assertEquals(CancelReason.SHUFFLE_MODE_CHANGED, fixture.coordinator.lastCancelReason)
        assertEquals(1f, fixture.primary.volumes.last())
        assertEquals(1, fixture.tail.stopped)
        assertEquals(1, fixture.tail.released)
    }

    @Test
    fun doneIsTerminalAgainstTicksEventsAndCancel() {
        val fixture = TestFixture()
        fixture.done()
        val tailVolumes = fixture.tail.volumes.toList()
        val primaryVolumes = fixture.primary.volumes.toList()
        val seeks = fixture.handoff.seeks.toList()

        // New ticks do nothing.
        fixture.coordinator.tick(TRACK_MS, TRACK_MS)
        fixture.coordinator.tick(0, TRACK_MS)

        // Every flavour of event does nothing observable.
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(false))
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.Seek(SeekSource.USER))
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.TrackTransition(TransitionSource.USER))
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.NextItemChanged(false))
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.RepeatModeChanged(Player.REPEAT_MODE_OFF))
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.ShuffleModeChanged(true))
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.SpeedChanged(3f))
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.SleepTimerChanged(true))
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.Boundary)
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.Ended)
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.Stopped)
        fixture.coordinator.onPrimaryEvent(PrimaryEvent.Error("late error"))
        fixture.coordinator.cancel(CancelReason.MANUAL)

        assertEquals(State.DONE, fixture.coordinator.state)
        assertFalse(fixture.coordinator.isFading)
        assertNull(fixture.coordinator.lastCancelReason)
        assertEquals(-1L, fixture.coordinator.nextTickDelayMs())
        assertEquals(tailVolumes, fixture.tail.volumes)
        assertEquals(primaryVolumes, fixture.primary.volumes)
        assertEquals(seeks, fixture.handoff.seeks)
        assertEquals(1, fixture.tail.prepared)
        assertEquals(1, fixture.tail.stopped)
        assertEquals(1, fixture.tail.released)

        // The owner creates a fresh coordinator for the next boundary, and
        // that one arms and fades normally.
        val fresh = TestFixture()
        fresh.armAt()
        assertEquals(State.ARMING, fresh.coordinator.state)
        assertEquals(1, fresh.tail.prepared)
    }

    // --- helpers ---------------------------------------------------------

    private fun shouldArm(
        coordinator: CrossfadeCoordinator = this.coordinator,
        positionMs: Long = TRACK_MS - FADE_MS,
        durationMs: Long = TRACK_MS,
        hasNextItem: Boolean = true,
        isPlaying: Boolean = true,
        isRadio: Boolean = false,
        sleepTimerActive: Boolean = false,
        playbackSpeed: Float = 1f,
    ): Boolean = coordinator.shouldArm(
        positionMs = positionMs,
        durationMs = durationMs,
        hasNextItem = hasNextItem,
        isPlaying = isPlaying,
        isRadio = isRadio,
        sleepTimerActive = sleepTimerActive,
        playbackSpeed = playbackSpeed,
    )

    private fun armAt(positionMs: Long = TRACK_MS - 5_000) {
        coordinator.onPrimaryEvent(PrimaryEvent.PlayingChanged(true))
        coordinator.onPrimaryEvent(PrimaryEvent.NextItemChanged(true, nextMediaItem.mediaId))
        coordinator.tick(positionMs, TRACK_MS)
        assertEquals(State.ARMING, coordinator.state)
    }

    private fun tailAt(positionMs: Long = TRACK_MS - 2_000) {
        armAt()
        tail.ready = true
        coordinator.tick(positionMs, TRACK_MS)
        assertEquals(State.TAIL, coordinator.state)
    }

    private fun promoting() {
        tailAt()
        tail.reportedPositionMs = TAIL_POSITION_MS
        coordinator.tick(TRACK_MS, TRACK_MS)
        assertEquals(State.PROMOTING, coordinator.state)
        assertEquals(listOf(TAIL_POSITION_MS), handoff.seeks)
    }

    private fun done() {
        promoting()
        startRamp()
        finishRamp()
    }

    /** Two consecutive position-growth ticks let the ramp start. */
    private fun startRamp(startPositionMs: Long = TAIL_POSITION_MS) {
        coordinator.tick(startPositionMs, TRACK_MS)
        coordinator.tick(startPositionMs + 10, TRACK_MS)
        coordinator.tick(startPositionMs + 20, TRACK_MS)
        assertEquals(20L, coordinator.offsetAtRampStartMs)
    }

    /** The ramp is wall-clock driven: the primary may stand still. */
    private fun finishRamp(positionMs: Long = TAIL_POSITION_MS + 20) {
        nowMs += CrossfadeCoordinator.DEFAULT_PROMOTION_FADE_MS
        coordinator.tick(positionMs, TRACK_MS)
        assertEquals(State.DONE, coordinator.state)
    }

    private companion object {
        const val FADE_MS = 4_000L
        const val TRACK_MS = 200_000L
        const val TAIL_POSITION_MS = 2_000L
        const val PROMOTION_MS = CrossfadeCoordinator.DEFAULT_PROMOTION_FADE_MS
    }
}
