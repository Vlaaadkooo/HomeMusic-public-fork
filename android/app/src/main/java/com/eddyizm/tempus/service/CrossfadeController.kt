package com.eddyizm.tempus.service

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.eddyizm.tempus.util.Constants
import com.eddyizm.tempus.util.CrossfadeMath
import com.eddyizm.tempus.util.DynamicMediaSourceFactory
import com.eddyizm.tempus.util.Preferences
import com.eddyizm.tempus.util.ReplayGainUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Arrays
import kotlin.math.max
import kotlin.math.sqrt

/**
 * True overlapping crossfade (Prompt 2A): a lazily built, audio-only tail
 * player replays the outgoing track's last [crossfadeDuration + guard] seconds
 * while the primary player already plays the incoming track, and both are
 * ramped over the crossfade duration.
 *
 * The primary player ([BaseMediaService.exoplayer]) stays the media-session
 * source of truth; the tail player has no session, no audio focus and no wake
 * mode, and plays muted until the overlap begins.
 *
 * State machine: IDLE -> PRELOADING -> OVERLAPPING -> HANDOFF -> IDLE.
 *
 * Prompt 1's smart fade stays the fallback path and is untouched: only when
 * the tail is armed and started on time is its fade-out/fade-in suppressed for
 * that one boundary (via the existing [ReplayGainAudioProcessor] API), so a
 * loud outgoing tail is not faded twice. If the tail is not ready in time or
 * the tail RMS is quiet, the controller backs off and Prompt 1 handles the
 * boundary exactly as before.
 *
 * Known limitation: the tail player has its own audio session and the
 * [EqualizerManager] stays attached to the primary session, so the tail audio
 * is not EQ-processed during the overlap.
 * TODO(homemusic): attach the equalizer to the tail session during the
 * overlap, or accept the difference and remove this note.
 */
@UnstableApi
internal class CrossfadeController(
    private val primary: Player,
    private val context: Context,
    // Test seams; the production values are chosen in the property
    // initializers below (constructor default arguments cannot reference
    // instance members in Kotlin).
    handler: Handler? = null,
    clock: (() -> Long)? = null,
    settings: (() -> OverlapSettings)? = null,
    tailFactory: ((Context) -> Player)? = null,
    rmsSource: (() -> Float)? = null,
    tailScalar: ((String?) -> Float)? = null,
    prompt1Gate: ((Boolean) -> Unit)? = null,
) {

    private val handler: Handler = handler ?: Handler(Looper.getMainLooper())
    private val clock: () -> Long = clock ?: SystemClock::elapsedRealtime
    private val settings: () -> OverlapSettings = settings ?: ::overlapSettingsFromPreferences
    private val tailFactory: (Context) -> Player = tailFactory ?: ::buildTailPlayer
    private val rmsSource: () -> Float = rmsSource ?: { tailRmsProcessor?.currentRms() ?: 0f }
    private val tailScalar: (String?) -> Float =
        tailScalar ?: { ReplayGainUtil.peekEffectiveGainLinear(it) }
    private val prompt1Gate: (Boolean) -> Unit = prompt1Gate ?: ::suppressPrompt1Fade

    internal enum class CrossfadeState { IDLE, PRELOADING, OVERLAPPING, HANDOFF }

    /** How the ramp is executed while [CrossfadeState.OVERLAPPING]. */
    internal enum class RampMode { OVERLAP, FADE_IN }

    internal data class OverlapSettings(
        val enabled: Boolean,
        val durationMs: Int,
        val guardMs: Int = GUARD_MS,
    )

    @Volatile
    internal var state: CrossfadeState = CrossfadeState.IDLE
        private set

    @Volatile
    internal var rampMode: RampMode = RampMode.OVERLAP
        private set

    private var tailPlayer: Player? = null
    private var tailRmsProcessor: TailRmsProcessor? = null
    private var tailArmed = false
    private var tailStarted = false
    private var prompt1Suppressed = false
    private var outgoingMediaId: String? = null
    private var scalar = 1f
    private var rampStartMs = 0L
    private var totalRampMs = 0
    private var pollScheduled = false
    private var released = false

    /** Starts the position poller; safe to call repeatedly. */
    internal fun start() {
        schedulePoll()
    }

    internal fun onMediaItemTransition(item: MediaItem?, reason: Int) {
        if (released) return
        if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || item == null) {
            // Seek, manual track change, playlist change, repeat wrap or the
            // end of the queue: no overlap for this boundary.
            abort()
            return
        }

        if (state == CrossfadeState.OVERLAPPING) {
            // The incoming track itself ended within the ramp; cut it short.
            abort()
            return
        }
        if (state != CrossfadeState.PRELOADING) return

        val s = settings()
        if (!s.enabled) {
            abort()
            return
        }

        val tail = tailPlayer
        val tailReady = tail != null && tailStarted && playbackReady(tail)
        val quiet = CrossfadeMath.isQuietTail(rmsSource())

        if (tailReady && !quiet) {
            beginOverlap(s)
        } else if (prompt1Suppressed) {
            // Prompt 1 was suppressed for this boundary but the overlap cannot
            // run (tail not ready any more, or a quiet outro). Reproduce the
            // smart-fade result with the same linear ramp on the primary
            // volume: a quiet tail is a hard cut plus a fade-in of B.
            beginFallbackFadeIn(s)
        } else {
            // Prompt 1 was never suppressed and has already faded this
            // boundary; just drop the unused tail.
            stopAndClearTail()
        }
    }

    internal fun onPositionDiscontinuity(oldItemIndex: Int, newItemIndex: Int, reason: Int) {
        if (released) return
        if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) return
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            abort()
            return
        }
        // Queue edits that move the playhead onto another item also invalidate
        // the prepared tail.
        if (oldItemIndex != newItemIndex) abort()
    }

    internal fun onIsPlayingChanged(isPlaying: Boolean, playWhenReady: Boolean) {
        if (released) return
        if (isPlaying) {
            schedulePoll()
            return
        }
        // Buffering briefly flips isPlaying to false while playWhenReady stays
        // true; only a real pause aborts the boundary.
        if (!playWhenReady) abort()
    }

    internal fun onPlaybackStateChanged(playbackState: Int) {
        if (released) return
        when (playbackState) {
            Player.STATE_READY -> schedulePoll()
            Player.STATE_IDLE, Player.STATE_ENDED -> abort()
            else -> {}
        }
    }

    /**
     * One poll step. Drives PRELOADING and the tail start from the primary
     * position; reschedules itself while the primary is actually playing.
     */
    internal fun poll() {
        if (released) return
        pollScheduled = false
        if (!primary.playWhenReady) return
        when (state) {
            CrossfadeState.IDLE -> maybeArm()
            CrossfadeState.PRELOADING -> maybeStartTail()
            else -> {}
        }
        // Do not reschedule while buffering or ended; playback resuming fires
        // onIsPlayingChanged(true), which restarts the chain.
        if (primary.isPlaying) schedulePoll()
    }

    /** One ramp step while OVERLAPPING; finishes with HANDOFF at the end. */
    internal fun onRampTick() {
        if (released || state != CrossfadeState.OVERLAPPING) return
        val elapsedMs = (clock() - rampStartMs).coerceAtLeast(0L)
        val total = totalRampMs
        when (rampMode) {
            RampMode.OVERLAP -> {
                primary.volume = CrossfadeMath.fadeGain(elapsedMs.toInt(), total, true)
                tailPlayer?.volume = (scalar *
                    CrossfadeMath.fadeGain(elapsedMs.toInt(), total, false)).coerceIn(0f, 1f)
            }
            RampMode.FADE_IN -> {
                primary.volume = CrossfadeMath.fadeGain(elapsedMs.toInt(), total, true)
            }
        }
        if (elapsedMs >= total) finishHandoff()
        else handler.postDelayed({ onRampTick() }, RAMP_TICK_MS)
    }

    internal fun release() {
        if (released) return
        released = true
        handler.removeCallbacksAndMessages(null)
        if (state != CrossfadeState.IDLE) {
            primary.volume = 1f
            stopAndClearTail()
            restorePrompt1()
            state = CrossfadeState.IDLE
        }
        tailPlayer?.release()
        tailPlayer = null
        tailRmsProcessor = null
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private fun schedulePoll() {
        if (pollScheduled || released) return
        pollScheduled = true
        handler.postDelayed({ poll() }, POLL_INTERVAL_MS)
    }

    private fun maybeArm() {
        val s = settings()
        if (!s.enabled) return
        if (!primary.isPlaying) return
        if (!primary.hasNextMediaItem()) return
        val item = primary.currentMediaItem ?: return
        if (isRadio(item)) return
        val durationMs = primary.duration
        if (durationMs == C.TIME_UNSET || durationMs <= 0L) return

        val preloadAtMs = durationMs - s.durationMs - s.guardMs
        if (primary.currentPosition < preloadAtMs) return

        state = CrossfadeState.PRELOADING
        outgoingMediaId = item.mediaId
        armTail(item, durationMs, s)
    }

    private fun armTail(item: MediaItem, durationMs: Long, s: OverlapSettings) {
        val tail = tailPlayer ?: tailFactory(context).also { tailPlayer = it }
        val seekToMs = (durationMs - s.durationMs - s.guardMs).coerceAtLeast(0L)
        tail.volume = 0f
        tail.playWhenReady = false
        tail.playbackParameters = primary.playbackParameters
        tail.setMediaItem(item)
        tail.seekTo(seekToMs)
        tail.prepare()
        tailArmed = true
        Log.d(TAG, "PRELOADING: tail seek=" + seekToMs + " fadeMs=" + s.durationMs
            + " guardMs=" + s.guardMs + " mediaId=" + outgoingMediaId)
    }

    private fun maybeStartTail() {
        val s = settings()
        if (!s.enabled) {
            abort()
            return
        }
        val durationMs = primary.duration
        if (durationMs == C.TIME_UNSET || durationMs <= 0L) {
            abort()
            return
        }
        val tail = tailPlayer
        if (tail == null || !tailArmed || tailStarted) return
        val startAtMs = durationMs - s.guardMs
        if (primary.currentPosition < startAtMs) return

        if (playbackReady(tail)) {
            // Start the muted tail G seconds before the boundary: it has
            // played exactly G seconds of the preloaded F+G window when the
            // boundary arrives, leaving the last F seconds for the overlap.
            // The guard also absorbs poll latency and metadata drift.
            tailStarted = true
            tail.playbackParameters = primary.playbackParameters
            tail.playWhenReady = true
            scalar = tailScalar(outgoingMediaId)
            prompt1Gate(true)
            prompt1Suppressed = true
            Log.d(TAG, "tail started muted, scalar=" + scalar)
        } else {
            // Too late to arm: Prompt 1 stays in charge for this boundary.
            Log.d(TAG, "tail not ready at guard boundary - Prompt 1 will fade")
            stopAndClearTail()
            state = CrossfadeState.IDLE
        }
    }

    private fun beginOverlap(s: OverlapSettings) {
        val tail = tailPlayer
        if (tail == null || !tailStarted) {
            beginFallbackFadeIn(s)
            return
        }
        state = CrossfadeState.OVERLAPPING
        rampMode = RampMode.OVERLAP
        rampStartMs = clock()
        totalRampMs = s.durationMs
        primary.volume = 0f
        tail.playWhenReady = true
        tail.volume = scalar // fade-out starts at full scalar gain
        Log.d(TAG, "OVERLAPPING: " + s.durationMs + "ms, scalar=" + scalar)
        handler.postDelayed({ onRampTick() }, RAMP_TICK_MS)
    }

    private fun beginFallbackFadeIn(s: OverlapSettings) {
        state = CrossfadeState.OVERLAPPING
        rampMode = RampMode.FADE_IN
        rampStartMs = clock()
        totalRampMs = s.durationMs
        primary.volume = 0f
        stopAndClearTail()
        Log.d(TAG, "OVERLAPPING(fade-in only): " + s.durationMs + "ms")
        handler.postDelayed({ onRampTick() }, RAMP_TICK_MS)
    }

    private fun finishHandoff() {
        state = CrossfadeState.HANDOFF
        primary.volume = 1f
        stopAndClearTail()
        restorePrompt1()
        state = CrossfadeState.IDLE
        Log.d(TAG, "HANDOFF complete")
    }

    private fun abort() {
        if (released || state == CrossfadeState.IDLE) return
        state = CrossfadeState.HANDOFF
        primary.volume = 1f
        stopAndClearTail()
        restorePrompt1()
        state = CrossfadeState.IDLE
        Log.d(TAG, "aborted")
    }

    private fun stopAndClearTail() {
        val tail = tailPlayer ?: return
        tail.stop()
        tail.clearMediaItems()
        tail.volume = 0f
        tailArmed = false
        tailStarted = false
    }

    private fun restorePrompt1() {
        if (prompt1Suppressed) {
            prompt1Gate(false)
            prompt1Suppressed = false
        }
    }

    private fun playbackReady(player: Player): Boolean =
        player.playbackState == Player.STATE_READY

    private fun isRadio(item: MediaItem): Boolean {
        val extras = item.mediaMetadata.extras
        return extras?.getString("type") == Constants.MEDIA_TYPE_RADIO ||
            item.mediaId?.startsWith("ir-") == true
    }

    // ------------------------------------------------------------------
    // Tail player construction (production path; tests inject a factory)
    // ------------------------------------------------------------------

    private fun buildTailPlayer(context: Context): Player {
        val rmsProcessor = TailRmsProcessor()
        tailRmsProcessor = rmsProcessor
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildVideoRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: Handler,
                eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: ArrayList<Renderer>,
            ) {
                // Audio-only tail: deliberately no video renderers.
            }

            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf<AudioProcessor>(rmsProcessor))
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
            }
        }
        return ExoPlayer.Builder(context)
            .setRenderersFactory(renderersFactory)
            .setMediaSourceFactory(DynamicMediaSourceFactory(context))
            .setAudioAttributes(AudioAttributes.DEFAULT, false)
            .setHandleAudioBecomingNoisy(false)
            .setWakeMode(C.WAKE_MODE_NONE)
            .build()
    }

    // ------------------------------------------------------------------
    // Prompt 1 gate
    // ------------------------------------------------------------------

    private fun suppressPrompt1Fade(suppress: Boolean) {
        if (suppress) {
            // Disable only the fade envelopes for this boundary; the
            // processor keeps applying ReplayGain exactly as before.
            ReplayGainUtil.getAudioProcessor().configureCrossfade(
                false, 0, CrossfadeMath.QUIET_TAIL_THRESHOLD_RMS
            )
        } else {
            ReplayGainUtil.configureCrossfadeFromPreferences()
        }
    }

    private fun overlapSettingsFromPreferences(): OverlapSettings {
        val seconds = Preferences.getCrossfadeDurationSeconds()
        return OverlapSettings(
            enabled = Preferences.getCrossfadeEnabled() &&
                Preferences.isCrossfadeOverlapEnabled() &&
                seconds > 0,
            durationMs = seconds * 1000,
        )
    }

    /**
     * Measures a rolling RMS of the tail player's PCM (last ~2 s, 50 ms
     * blocks) so the quiet-tail decision can reuse [CrossfadeMath.isQuietTail].
     * The tail plays muted, but audio processors still see the samples.
     */
    private class TailRmsProcessor : BaseAudioProcessor() {

        private val blockSquares = DoubleArray(RMS_BLOCK_COUNT)
        private var blockIndex = 0
        private var blockStored = 0
        private var windowSum = 0.0
        private var currentBlockSum = 0.0
        private var currentBlockFrames = 0
        private var blockFrames = 1

        override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
            val encoding = inputAudioFormat.encoding
            if (encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT) {
                return AudioFormat.NOT_SET
            }
            blockFrames = max(1, (inputAudioFormat.sampleRate * RMS_BLOCK_SECONDS).toInt())
            resetRms()
            return inputAudioFormat
        }

        override fun onFlush() {
            resetRms()
        }

        override fun onReset() {
            resetRms()
        }

        override fun queueInput(inputBuffer: ByteBuffer) {
            val remaining = inputBuffer.remaining()
            if (remaining == 0) return
            val output = replaceOutputBuffer(remaining)
            output.order(ByteOrder.nativeOrder())
            if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
                while (inputBuffer.remaining() >= 4) {
                    val sample = inputBuffer.float
                    accumulate(sample)
                    output.putFloat(sample)
                }
            } else {
                while (inputBuffer.remaining() >= 2) {
                    val sample = inputBuffer.short
                    accumulate(sample / 32768f)
                    output.putShort(sample)
                }
            }
            output.flip()
        }

        fun currentRms(): Float {
            var sum = windowSum
            var blocks = blockStored
            if (currentBlockFrames > 0) {
                sum += currentBlockSum / currentBlockFrames
                blocks++
            }
            if (blocks <= 0) return 0f
            return sqrt(sum / blocks).toFloat()
        }

        private fun accumulate(sample: Float) {
            currentBlockSum += (sample.toDouble() * sample)
            currentBlockFrames++
            if (currentBlockFrames < blockFrames) return

            val blockMeanSquare = currentBlockSum / currentBlockFrames
            if (blockStored == blockSquares.size) {
                windowSum -= blockSquares[blockIndex]
            } else {
                blockStored++
            }
            blockSquares[blockIndex] = blockMeanSquare
            windowSum += blockMeanSquare
            blockIndex = (blockIndex + 1) % blockSquares.size

            currentBlockSum = 0.0
            currentBlockFrames = 0
        }

        private fun resetRms() {
            Arrays.fill(blockSquares, 0.0)
            blockIndex = 0
            blockStored = 0
            windowSum = 0.0
            currentBlockSum = 0.0
            currentBlockFrames = 0
        }
    }

    private companion object {
        const val TAG = "CrossfadeController"
        const val GUARD_MS = 2000
        const val POLL_INTERVAL_MS = 200L
        const val RAMP_TICK_MS = 33L
        const val RMS_WINDOW_SECONDS = 2.0f
        const val RMS_BLOCK_SECONDS = 0.05f
        const val RMS_BLOCK_COUNT = 40 // RMS_WINDOW_SECONDS / RMS_BLOCK_SECONDS
    }
}
