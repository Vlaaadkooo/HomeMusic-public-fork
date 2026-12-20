package com.eddyizm.tempus.service

import android.content.Context
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import com.eddyizm.tempus.service.CrossfadeController.CrossfadeState
import com.eddyizm.tempus.service.CrossfadeController.OverlapSettings
import com.eddyizm.tempus.service.CrossfadeController.RampMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * State-machine and ramp tests for the true overlapping crossfade. The
 * players, handler, clock and preference/prompt-1 seams are all faked, so the
 * tests run on the JVM without Android or ExoPlayer implementations.
 */
class CrossfadeControllerTest {

    private val primary = mock<Player>()
    private val tail = mock<Player>()
    private val context = mock<Context>()
    private val handler = mock<Handler>()
    private val itemA = MediaItem.Builder().setMediaId("out-1").build()

    private var positionMs = 0L
    private var nowMs = 0L
    private var tailState = Player.STATE_READY
    private var rms = 0.5f
    private var scalar = 1f
    private val gateCalls = mutableListOf<Boolean>()

    @Before
    fun playingTrackNearItsEnd() {
        whenever(primary.playWhenReady).thenReturn(true)
        whenever(primary.isPlaying).thenReturn(true)
        whenever(primary.hasNextMediaItem()).thenReturn(true)
        whenever(primary.duration).thenReturn(200_000L)
        whenever(primary.currentPosition).thenAnswer { positionMs }
        whenever(primary.currentMediaItem).thenReturn(itemA)
        whenever(primary.playbackParameters).thenReturn(PlaybackParameters(1f))
        whenever(tail.playbackState).thenAnswer { tailState }
    }

    private fun controller(
        enabled: Boolean = true,
        durationMs: Int = 4000,
        guardMs: Int = 2000,
    ) = CrossfadeController(
        primary = primary,
        context = context,
        handler = handler,
        clock = { nowMs },
        settings = { OverlapSettings(enabled, durationMs, guardMs) },
        tailFactory = { tail },
        rmsSource = { rms },
        tailScalar = { scalar },
        prompt1Gate = { gateCalls += it },
    )

    /** Drives IDLE -> PRELOADING and starts the tail muted at the guard boundary. */
    private fun armAndStart(c: CrossfadeController) {
        positionMs = 195_000L // duration 200s: preload window starts at 194s
        c.poll()
        assertEquals(CrossfadeState.PRELOADING, c.state)
        tailState = Player.STATE_READY
        positionMs = 198_100L // guard boundary at 198s
        c.poll()
        assertEquals(CrossfadeState.PRELOADING, c.state)
        assertTrue(gateCalls == listOf(true))
    }

    @Test
    fun preloadStartsInTheLastFadePlusGuardWindow() {
        val c = controller()
        positionMs = 193_000L
        c.poll()
        assertEquals(CrossfadeState.IDLE, c.state)
        verify(tail, never()).setMediaItem(any())

        positionMs = 194_500L
        c.poll()
        assertEquals(CrossfadeState.PRELOADING, c.state)
        verify(tail).setMediaItem(itemA)
        verify(tail).seekTo(194_000L) // last fadeMs + guardMs seconds
        verify(tail).prepare()
        verify(tail).setVolume(0f)
        verify(tail).setPlayWhenReady(false)
    }

    @Test
    fun tailStartsMutedAtTheGuardBoundaryAndSuppressesPrompt1() {
        val c = controller()
        positionMs = 194_500L
        c.poll()
        tailState = Player.STATE_READY

        positionMs = 197_900L
        c.poll()
        verify(tail, never()).setPlayWhenReady(true)

        positionMs = 198_050L
        c.poll()
        assertEquals(CrossfadeState.PRELOADING, c.state)
        verify(tail).setPlayWhenReady(true)
        verify(tail, atLeastOnce()).setPlaybackParameters(PlaybackParameters(1f))
        assertEquals(listOf(true), gateCalls)
    }

    @Test
    fun overlapStartsOnAutoTransitionWhenTailIsReadyAndLoud() {
        val c = controller()
        armAndStart(c)

        c.onMediaItemTransition(itemA, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        assertEquals(CrossfadeState.OVERLAPPING, c.state)
        assertEquals(RampMode.OVERLAP, c.rampMode)
        verify(primary).setVolume(0f)
        verify(tail).setVolume(1f) // scalar * fadeGain(0, total, fadeOut=false)
    }

    @Test
    fun rampUsesCrossfadeMathGainsAndHandsOffAtTheEnd() {
        val c = controller()
        armAndStart(c)
        c.onMediaItemTransition(itemA, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)

        nowMs = 2000 // half of the 4 s ramp
        c.onRampTick()
        verify(primary).setVolume(0.5f)
        verify(tail).setVolume(0.5f)

        nowMs = 3999
        c.onRampTick()
        assertEquals(CrossfadeState.OVERLAPPING, c.state)

        nowMs = 4000
        c.onRampTick()
        assertEquals(CrossfadeState.IDLE, c.state)
        verify(primary, atLeastOnce()).setVolume(1f)
        verify(tail).stop()
        verify(tail).clearMediaItems()
        assertEquals(listOf(true, false), gateCalls)
    }

    @Test
    fun tailVolumeIsScaledByTheReplayGainPeek() {
        scalar = 0.5f
        val c = controller()
        armAndStart(c)
        c.onMediaItemTransition(itemA, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        verify(tail).setVolume(0.5f)

        nowMs = 2000
        c.onRampTick()
        verify(tail).setVolume(0.25f)
    }

    @Test
    fun seekAbortsAndRestoresVolumeAndPrompt1() {
        val c = controller()
        armAndStart(c)

        c.onPositionDiscontinuity(0, 0, Player.DISCONTINUITY_REASON_SEEK)
        assertEquals(CrossfadeState.IDLE, c.state)
        verify(primary).setVolume(1f)
        verify(tail).stop()
        verify(tail).clearMediaItems()
        assertEquals(listOf(true, false), gateCalls)
    }

    @Test
    fun manualTrackChangeAbortsThePreparedBoundary() {
        val c = controller()
        armAndStart(c)

        c.onMediaItemTransition(itemA, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        assertEquals(CrossfadeState.IDLE, c.state)
        verify(primary).setVolume(1f)
        verify(tail).stop()
        assertEquals(listOf(true, false), gateCalls)
    }

    @Test
    fun queueEndTransitionAbortsTheArmedBoundary() {
        val c = controller()
        armAndStart(c)

        c.onMediaItemTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        assertEquals(CrossfadeState.IDLE, c.state)
        verify(primary).setVolume(1f)
        assertEquals(listOf(true, false), gateCalls)
    }

    @Test
    fun pauseAbortsButTransientBufferingDoesNot() {
        val c = controller()
        armAndStart(c)
        c.onMediaItemTransition(itemA, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        assertEquals(CrossfadeState.OVERLAPPING, c.state)

        // Buffering: isPlaying flips false while playWhenReady stays true.
        c.onIsPlayingChanged(false, true)
        assertEquals(CrossfadeState.OVERLAPPING, c.state)

        c.onIsPlayingChanged(false, false)
        assertEquals(CrossfadeState.IDLE, c.state)
        verify(primary).setVolume(1f)
        assertEquals(listOf(true, false), gateCalls)
    }

    @Test
    fun quietTailFallsBackToFadeInOnly() {
        val c = controller()
        armAndStart(c)
        rms = 0.001f // below the -40 dBFS threshold

        c.onMediaItemTransition(itemA, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        assertEquals(CrossfadeState.OVERLAPPING, c.state)
        assertEquals(RampMode.FADE_IN, c.rampMode)
        verify(primary).setVolume(0f)
        // The tail is dropped, never ramped up.
        verify(tail, never()).setVolume(1f)
        verify(tail).stop()

        nowMs = 2000
        c.onRampTick()
        verify(primary).setVolume(0.5f)

        nowMs = 4000
        c.onRampTick()
        assertEquals(CrossfadeState.IDLE, c.state)
        verify(primary, atLeastOnce()).setVolume(1f)
        assertEquals(listOf(true, false), gateCalls)
    }

    @Test
    fun tailNotReadyAtTheGuardBoundaryLeavesPrompt1InCharge() {
        val c = controller()
        positionMs = 195_000L
        c.poll()
        assertEquals(CrossfadeState.PRELOADING, c.state)

        tailState = Player.STATE_BUFFERING
        positionMs = 199_000L
        c.poll()
        assertEquals(CrossfadeState.IDLE, c.state)
        assertTrue(gateCalls.isEmpty()) // never suppressed
        verify(tail).stop()
        verify(tail).clearMediaItems()

        // The boundary then runs as plain Prompt 1: the controller must not
        // touch any volume.
        c.onMediaItemTransition(itemA, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        verify(primary, never()).setVolume(any())
        assertEquals(CrossfadeState.IDLE, c.state)
    }

    @Test
    fun overlapModeOffIsInert() {
        val c = controller(enabled = false)
        positionMs = 199_000L
        c.poll()
        assertEquals(CrossfadeState.IDLE, c.state)

        c.onMediaItemTransition(itemA, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        c.onPositionDiscontinuity(0, 0, Player.DISCONTINUITY_REASON_SEEK)
        c.onIsPlayingChanged(false, false)
        verify(tail, never()).setMediaItem(any())
        verify(primary, never()).setVolume(any())
        assertTrue(gateCalls.isEmpty())
    }

    @Test
    fun radioAndUnknownDurationTracksAreSkipped() {
        whenever(primary.currentMediaItem).thenReturn(
            MediaItem.Builder().setMediaId("ir-station").build()
        )
        positionMs = 199_000L
        val radio = controller()
        radio.poll()
        assertEquals(CrossfadeState.IDLE, radio.state)

        whenever(primary.currentMediaItem).thenReturn(itemA)
        whenever(primary.duration).thenReturn(C.TIME_UNSET)
        val unknown = controller()
        unknown.poll()
        assertEquals(CrossfadeState.IDLE, unknown.state)

        verify(tail, never()).setMediaItem(any())
    }

    @Test
    fun lastQueueItemIsNeverPreloaded() {
        whenever(primary.hasNextMediaItem()).thenReturn(false)
        val c = controller()
        positionMs = 199_000L
        c.poll()
        assertEquals(CrossfadeState.IDLE, c.state)
        verify(tail, never()).setMediaItem(any())
    }
}
