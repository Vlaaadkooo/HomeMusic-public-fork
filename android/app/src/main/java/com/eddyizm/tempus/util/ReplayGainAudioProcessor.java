package com.eddyizm.tempus.util;

import android.util.Log;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.util.UnstableApi;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * An AudioProcessor that applies ReplayGain adjustment directly to
 * PCM samples.
 *
 * Unlike player.setVolume() or LoudnessEnhancer, this
 * processor operates inside ExoPlayer's audio pipeline, which means
 * gain changes are sample-accurate during gapless transitions.
 */
@OptIn(markerClass = UnstableApi.class)
public final class ReplayGainAudioProcessor extends BaseAudioProcessor {

    private static final String TAG = "RGAudioProcessor";
    private static final float RAMP_DURATION_SECONDS = 0.01f; // 10 ms
    private static final int DEFAULT_CHANNEL_COUNT = 2;

    private volatile float targetGainLinear = 1.0f;

    private volatile float pendingFlushGainLinear = 1.0f;

    private volatile float baselineGainLinear = 1.0f;
    
    private volatile boolean hasPendingFlushGain = false;

    // --- True-crossfade coordination --------------------------------------
    // When the optional overlap crossfade (CrossfadeAudioProcessor) will
    // handle a boundary itself it calls suppressSmartFadeForBoundary() at
    // end-of-stream time; this processor then skips its own fade envelopes
    // for exactly that boundary so the outgoing tail is not faded twice and
    // the incoming track is not faded in twice. The flag is consumed in
    // onFlush() and cleared in onReset(); restoreSmartFadeForBoundary()
    // lets the crossfade processor back out (seek, pause, stop).
    private volatile boolean suppressNextFadeIn = false;

    /**
     * Called by {@link CrossfadeAudioProcessor} when it will handle the
     * current boundary itself: un-arms an already-armed fade-out (the
     * end-of-stream handler ran just before this call) and skips the
     * fade-in that {@code onFlush()} would otherwise arm.
     */
    public void suppressSmartFadeForBoundary() {
        resetFadeOut();
        suppressNextFadeIn = true;
    }

    /**
     * Called by {@link CrossfadeAudioProcessor} when it backs out of a
     * planned crossfade (seek, pause, stop, reset).
     */
    public void restoreSmartFadeForBoundary() {
        suppressNextFadeIn = false;
    }

    /** Test observability for the crossfade coordination. */
    boolean isSmartFadeSuppressedForBoundary() {
        return suppressNextFadeIn;
    }

    private float activeGainLinear = 1.0f;

    private float rampFromGain = 1.0f;

    private float rampToGain = 1.0f;

    private int rampTotalFrames = 441;

    private int rampFramesDone = 0;

    private boolean ramping = false;

    // Tracks whether any samples have been processed since the last flush.
    // onFlush() is called both at initial audio-sink configuration (before
    // any audio has played) AND at mid-stream format-change transitions.
    // We only want to consume the pending gain in the second case - at
    // startup, pending was queued for the NEXT track and must not be
    // applied to the first track. Flipped true in queueInput and reset
    // to false in onFlush / onReset.
    private boolean hasProcessedAnyInput = false;

    private boolean endOfStreamPending = false;

    // Set to true in onConfigure() and cleared in onFlush() / onReset().
    // onConfigure() is only called by ExoPlayer when the audio format
    // actually changes — which happens for format-change gapless track
    // transitions, but NOT for seeks within the same track. Using this as
    // an additional gate in onFlush() ensures we never promote a pending
    // gain during a seek, even if endOfStreamPending was left true by the
    // decoder running ahead of the playhead before the seek was issued.
    // Set to true in onConfigure() only when endOfStreamPending is already
    // true — the exact signature of a format-changing gapless transition.
    // See full explanation in onConfigure() and onFlush() below.
    private boolean configAfterEos = false;

    // --- Smart fade state -------------------------------------------------
    // The fade is a gain envelope inside this processor: no overlapping
    // crossfade, no second player. When disabled every code path below keeps
    // the previous behaviour (including the unity-gain fast path).
    private volatile boolean crossfadeEnabled = false;

    private volatile int crossfadeDurationSeconds = 4;

    private volatile float quietTailThresholdRms = CrossfadeMath.QUIET_TAIL_THRESHOLD_RMS;

    private int sampleRateHz = 44100;

    private int channelCount = DEFAULT_CHANNEL_COUNT;

    // Fade-out envelope (1 -> 0), armed when the current stream ends loudly.
    private boolean fadeOutActive = false;
    private int fadeOutFramesDone = 0;
    private int fadeOutTotalFrames = 0;
    // Holds the envelope at zero after a completed fade-out until the next
    // flush, so an imprecise remaining-length estimate cannot jump back to 1.
    private boolean fadeOutHeldAtZero = false;
    // Set once a fade-out has been scheduled from the known remaining track
    // length. It stays set after the ramp completes so onQueueEndOfStream()
    // does not arm a second fade for the same track.
    private boolean fadeOutArmedForTrackEnd = false;

    // Fade-in envelope (0 -> 1), armed on a real track boundary.
    private boolean fadeInActive = false;
    private int fadeInFramesDone = 0;
    private int fadeInTotalFrames = 0;

    // Rolling RMS over the last ~2 seconds of PCM, kept in 50 ms blocks so
    // the per-sample work stays a single multiply-add.
    private static final float RMS_WINDOW_SECONDS = 2.0f;
    private static final float RMS_BLOCK_SECONDS = 0.05f;
    private static final int RMS_BLOCK_COUNT =
            Math.round(RMS_WINDOW_SECONDS / RMS_BLOCK_SECONDS);
    private int rmsBlockFrames = 1;
    private final double[] rmsBlockSquares = new double[RMS_BLOCK_COUNT];
    private int rmsBlockIndex = 0;
    private int rmsBlockStored = 0;
    private double rmsWindowSum = 0.0;
    private double rmsCurrentBlockSum = 0.0;
    private int rmsCurrentBlockFrames = 0;

    public void setPendingGain(float gainDb) {
        pendingFlushGainLinear = dbToLinear(gainDb);
        hasPendingFlushGain = true;
    }

    public void setGainImmediate(float gainDb) {
        float linear = dbToLinear(gainDb);
        targetGainLinear = linear;
        baselineGainLinear = linear;
        hasPendingFlushGain = false;
        Log.d(TAG, "setGainImmediate: " + gainDb + " dB -> linear=" + linear);
    }

    /**
     * Sets the gain from an already linear multiplier. Used by the crossfade
     * tail player, which is configured with the incoming track's effective
     * linear gain instead of a dB value.
     */
    public void setGainImmediateLinear(float linearGain) {
        float linear = Math.max(dbToLinear(-60f), Math.min(dbToLinear(15f), linearGain));
        targetGainLinear = linear;
        baselineGainLinear = linear;
        hasPendingFlushGain = false;
        Log.d(TAG, "setGainImmediateLinear: linear=" + linear);
    }

    /** Current target gain as a linear multiplier, for crossfade diagnostics. */
    public float getTargetGainLinear() {
        return targetGainLinear;
    }

    public void clearPendingGain() {
        hasPendingFlushGain = false;
    }

    /**
     * Pushes the user's crossfade preferences into the processor.
     *
     * <p>When {@code enabled} is false the processor behaves exactly as it did
     * before smart fades existed: the duration and threshold are ignored.
     */
    public void configureCrossfade(boolean enabled, int durationSeconds, float thresholdRms) {
        crossfadeEnabled = enabled;
        crossfadeDurationSeconds = Math.max(0, Math.min(30, durationSeconds));
        quietTailThresholdRms = thresholdRms > 0f
                ? thresholdRms
                : CrossfadeMath.QUIET_TAIL_THRESHOLD_RMS;
        if (!enabled) {
            resetFadeEnvelopes();
            resetRollingRms();
        }
        Log.d(TAG, "configureCrossfade enabled=" + enabled
                + " duration=" + crossfadeDurationSeconds + "s"
                + " thresholdRms=" + quietTailThresholdRms);
    }

    @Override
    protected AudioFormat onConfigure(AudioFormat inputAudioFormat)
            throws UnhandledAudioFormatException {
        int enc = inputAudioFormat.encoding;
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) {
            return AudioFormat.NOT_SET;
        }
        rampTotalFrames = Math.max(1,
                (int) (inputAudioFormat.sampleRate * RAMP_DURATION_SECONDS));
        sampleRateHz = inputAudioFormat.sampleRate;
        channelCount = Math.max(1, inputAudioFormat.channelCount);
        // accumulateRms() sees one value per channel sample, so the block
        // length must be counted in samples too, not in frames.
        rmsBlockFrames = Math.max(1,
                Math.round(sampleRateHz * RMS_BLOCK_SECONDS * channelCount));
        resetRollingRms();
        // Only arm the gapless-promotion flag when an end-of-stream is already
        // pending. This is the signature of a format-changing gapless transition:
        //
        //   onQueueEndOfStream()  ← decoder finished Track A (endOfStreamPending=true)
        //   onConfigure()         ← new format arrives for Track B → configAfterEos=true
        //   onFlush()             ← sink resets for new format    → promotion fires
        //
        // A post-seek onConfigure() (some DefaultAudioSink versions re-issue
        // configure() after flush()) always fires when endOfStreamPending is
        // already false (onFlush() resets it before any new configure()), so
        // configAfterEos is never set and the next flush will not promote.
        if (endOfStreamPending) {
            configAfterEos = true;
        }
        return inputAudioFormat;
    }

    @Override
    protected void onFlush() {
        // A real track boundary is the same signature the gapless gain
        // promotion already uses: audio flowed through this processor and the
        // decoder reported end-of-stream. Startup and plain seeks do not match
        // (hasProcessedAnyInput/endOfStreamPending are reset below), so they
        // must not arm a fade.
        boolean trackBoundary = crossfadeEnabled && hasProcessedAnyInput && endOfStreamPending;

        if (hasPendingFlushGain && hasProcessedAnyInput
                && endOfStreamPending && configAfterEos) {
            activeGainLinear = pendingFlushGainLinear;
            targetGainLinear = pendingFlushGainLinear;
            hasPendingFlushGain = false;
            ramping = false;
            Log.d(TAG, "onFlush: GAPLESS PROMOTION -> active/target=" + activeGainLinear);
        } else if (hasPendingFlushGain && hasProcessedAnyInput && endOfStreamPending) {
            // Same-format gapless transition: onConfigure was not called (same format),
            // so configAfterEos is false and the branch above didn't fire. But we have
            // a real track boundary — apply the pending gain now so Track B's first
            // sample plays at the correct level rather than inheriting Track A's gain.
            //
            // Risk: on cached streams the decoder can set endOfStreamPending=true
            // mid-track before a seek. We mitigate this by calling clearPendingGain()
            // early in onPositionDiscontinuity (same-track seeks) so hasPendingFlushGain
            // is false by the time onFlush fires. If the race is lost and onFlush fires
            // first, reapplyCurrentTrackGain will correct the gain within ~50ms.
            activeGainLinear = pendingFlushGainLinear;
            targetGainLinear = pendingFlushGainLinear;
            baselineGainLinear = pendingFlushGainLinear;
            hasPendingFlushGain = false;
            ramping = false;
            Log.d(TAG, "onFlush: SAME-FORMAT GAPLESS PROMOTION -> active/target/baseline=" + activeGainLinear);
        } else {
            Log.d(TAG, "onFlush: SEEK/STARTUP branch, restoring to baseline=" + baselineGainLinear
                    + " (was active=" + activeGainLinear + ")");
            activeGainLinear = baselineGainLinear;
            targetGainLinear = baselineGainLinear;
            ramping = false;
            hasPendingFlushGain = false;
        }

        if (trackBoundary) {
            if (suppressNextFadeIn) {
                // The true overlapping crossfade owns this boundary: it fades
                // Track B in itself, so skip ours.
                suppressNextFadeIn = false;
                resetFadeIn();
                Log.d(TAG, "onFlush: fade-in suppressed by true crossfade");
            } else {
                // Track B starts at 0 and ramps up to the (already promoted) gain.
                armFadeIn();
            }
        } else {
            // A seek/startup flush also consumes any stale suppression flag.
            suppressNextFadeIn = false;
            resetFadeEnvelopes();
        }

        endOfStreamPending = false;
        hasProcessedAnyInput = false;
        configAfterEos = false;
        resetRollingRms();
    }

    @Override
    protected void onQueueEndOfStream() {
        endOfStreamPending = true;

        if (!crossfadeEnabled) return;

        if (fadeOutArmedForTrackEnd) {
            // A fade-out was already scheduled from the remaining track length;
            // do not re-arm it or restart its ramp at end-of-stream.
            Log.d(TAG, "onQueueEndOfStream: fade-out already armed for track end");
            return;
        }

        float rms = getRollingRms();
        if (!CrossfadeMath.isQuietTail(rms, quietTailThresholdRms)) {
            armFadeOut(rms);
        } else {
            // The outro is already silent (or nearly so). A fade would be
            // inaudible, so hard-cut it and do not touch the gain envelope.
            Log.d(TAG, "onQueueEndOfStream: quiet tail rms=" + rms
                    + " (" + CrossfadeMath.rmsToDbfs(rms) + " dBFS) -> hard cut");
            resetFadeOut();
        }
    }

    @Override
    protected void onReset() {
        activeGainLinear = baselineGainLinear;
        targetGainLinear = baselineGainLinear;
        pendingFlushGainLinear = 1.0f;
        hasPendingFlushGain = false;
        endOfStreamPending = false;
        configAfterEos = false;
        ramping = false;
        hasProcessedAnyInput = false;
        suppressNextFadeIn = false;
        resetFadeEnvelopes();
        resetRollingRms();
        Log.d(TAG, "onReset: gain reset to baseline=" + baselineGainLinear);
    }

    @Override
    public void queueInput(ByteBuffer inputBuffer) {
        int remaining = inputBuffer.remaining();
        if (remaining == 0) return;

        // Mark that real audio has flowed through the processor, so a
        // subsequent onFlush() knows it's a mid-stream boundary (safe to
        // consume pending) rather than the initial startup flush.
        hasProcessedAnyInput = true;

        // NOTE: Same-format gapless gain promotion was intentionally removed from
        // queueInput. On cached streams the decoder runs far ahead of playback,
        // so endOfStreamPending becomes true long before audio actually reaches
        // the track boundary. Triggering the promotion here caused a volume spike
        // mid-track after every seek. Gain changes at track boundaries are now
        // handled exclusively by applyGain() called from onMediaItemTransition,
        // which fires at the correct playback time.

        float target = targetGainLinear;
        if (!ramping && Math.abs(target - activeGainLinear) > 0.0001f) {
            Log.d(TAG, "queueInput: RAMP START active=" + activeGainLinear
                    + " -> target=" + target);
            rampFromGain = activeGainLinear;
            rampToGain = target;
            rampFramesDone = 0;
            ramping = true;
        }

        if (!crossfadeEnabled && !ramping
                && Math.abs(activeGainLinear - 1.0f) < 0.0001f) {
            ByteBuffer output = replaceOutputBuffer(remaining);
            output.put(inputBuffer);
            output.flip();
            return;
        }

        ByteBuffer output = replaceOutputBuffer(remaining);
        output.order(ByteOrder.nativeOrder());

        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) {
            process16Bit(inputBuffer, output);
        } else {
            processFloat(inputBuffer, output);
        }

        output.flip();
    }

    private void process16Bit(ByteBuffer in, ByteBuffer out) {
        int bytesPerFrame = channelCount * 2;
        while (in.remaining() >= bytesPerFrame) {
            float frameGain = advanceGain();
            if (crossfadeEnabled) {
                frameGain *= advanceCrossfadeEnvelope();
            }
            for (int channel = 0; channel < channelCount; channel++) {
                short sample = in.getShort();
                if (crossfadeEnabled) {
                    accumulateRms(sample / 32768f);
                }
                float adjusted = sample * frameGain;
                if (adjusted > Short.MAX_VALUE) adjusted = Short.MAX_VALUE;
                else if (adjusted < Short.MIN_VALUE) adjusted = Short.MIN_VALUE;
                out.putShort((short) adjusted);
            }
        }
        // Drop a trailing partial frame: Input must be fully consumed, or
        // DefaultAudioSink re-queues the same buffer and spins forever.
        in.position(in.limit());
    }

    private void processFloat(ByteBuffer in, ByteBuffer out) {
        int bytesPerFrame = channelCount * 4;
        while (in.remaining() >= bytesPerFrame) {
            float frameGain = advanceGain();
            if (crossfadeEnabled) {
                frameGain *= advanceCrossfadeEnvelope();
            }
            for (int channel = 0; channel < channelCount; channel++) {
                float sample = in.getFloat();
                if (crossfadeEnabled) {
                    accumulateRms(sample);
                }
                out.putFloat(sample * frameGain);
            }
        }
        // Drop a trailing partial frame (see process16Bit).
        in.position(in.limit());
    }

    /**
     * Arms a fade-out that fits within the frames remaining in the current
     * track. If the track has more frames left than the configured fade
     * duration, the call is ignored: fading too early would finish before the
     * track does and let the gain return to unity. Repeated calls are no-ops,
     * so the ramp is not restarted and {@link #onQueueEndOfStream()} does not
     * arm a second fade for the same track.
     */
    public void armFadeOutForRemaining(long remainingFramesInMediaFrames) {
        if (fadeOutArmedForTrackEnd || fadeOutActive
                || !crossfadeEnabled || remainingFramesInMediaFrames <= 0) {
            return;
        }

        int fadeFrames = fadeFramesForDuration();
        if (fadeFrames <= 0 || remainingFramesInMediaFrames > fadeFrames) {
            return;
        }
        int totalFrames = (int) remainingFramesInMediaFrames;
        if (totalFrames <= 0) return;

        fadeInActive = false;
        fadeInFramesDone = 0;
        fadeInTotalFrames = 0;
        fadeOutArmedForTrackEnd = true;
        fadeOutHeldAtZero = false;
        fadeOutActive = true;
        fadeOutFramesDone = 0;
        fadeOutTotalFrames = totalFrames;
        Log.d(TAG, "armFadeOutForRemaining: remaining="
                + remainingFramesInMediaFrames + " frames, fade="
                + totalFrames + " frames");
    }

    /**
     * Millisecond overload of {@link #armFadeOutForRemaining(long)}: the frames
     * are derived from the configured sample rate.
     */
    public void armFadeOutForRemainingMs(long remainingMs) {
        if (remainingMs <= 0 || sampleRateHz <= 0) {
            return;
        }
        long remainingFrames = remainingMs * sampleRateHz / 1000L;
        if (remainingFrames <= 0) {
            return;
        }
        armFadeOutForRemaining(remainingFrames);
    }

    private float advanceCrossfadeEnvelope() {
        float envelope = 1.0f;

        if (fadeOutHeldAtZero) {
            envelope = 0.0f;
        } else if (fadeOutActive) {
            envelope *= CrossfadeMath.fadeGain(fadeOutFramesDone, fadeOutTotalFrames, false);
            fadeOutFramesDone++;
            if (fadeOutFramesDone >= fadeOutTotalFrames) {
                fadeOutActive = false;
                fadeOutHeldAtZero = true;
            }
        }

        if (fadeInActive) {
            envelope *= CrossfadeMath.fadeGain(fadeInFramesDone, fadeInTotalFrames, true);
            fadeInFramesDone++;
            if (fadeInFramesDone >= fadeInTotalFrames) {
                fadeInActive = false;
            }
        }

        return envelope;
    }

    private void armFadeIn() {
        resetFadeOut();

        int totalFrames = fadeFramesForDuration();
        if (totalFrames <= 0) {
            resetFadeIn();
            return;
        }
        fadeInActive = true;
        fadeInFramesDone = 0;
        fadeInTotalFrames = totalFrames;
        Log.d(TAG, "armFadeIn: " + crossfadeDurationSeconds + "s (" + totalFrames + " frames)");
    }

    private void armFadeOut(float rms) {
        fadeInActive = false;
        fadeInFramesDone = 0;
        fadeInTotalFrames = 0;

        int totalFrames = fadeFramesForDuration();
        if (totalFrames <= 0) {
            resetFadeOut();
            return;
        }
        fadeOutHeldAtZero = false;
        fadeOutActive = true;
        fadeOutFramesDone = 0;
        fadeOutTotalFrames = totalFrames;
        Log.d(TAG, "armFadeOut: " + crossfadeDurationSeconds + "s (" + totalFrames
                + " frames), tail rms=" + rms);
    }

    private int fadeFramesForDuration() {
        if (crossfadeDurationSeconds <= 0) return 0;
        return Math.max(1, (int) (sampleRateHz * (float) crossfadeDurationSeconds));
    }

    private void resetFadeEnvelopes() {
        resetFadeOut();
        resetFadeIn();
    }

    private void resetFadeOut() {
        fadeOutActive = false;
        fadeOutFramesDone = 0;
        fadeOutTotalFrames = 0;
        fadeOutHeldAtZero = false;
        fadeOutArmedForTrackEnd = false;
    }

    private void resetFadeIn() {
        fadeInActive = false;
        fadeInFramesDone = 0;
        fadeInTotalFrames = 0;
    }

    private void accumulateRms(float sample) {
        double square = (double) sample * sample;
        rmsCurrentBlockSum += square;
        rmsCurrentBlockFrames++;
        if (rmsCurrentBlockFrames < rmsBlockFrames) return;

        double blockMeanSquare = rmsCurrentBlockSum / rmsCurrentBlockFrames;
        if (rmsBlockStored == rmsBlockSquares.length) {
            rmsWindowSum -= rmsBlockSquares[rmsBlockIndex];
        } else {
            rmsBlockStored++;
        }
        rmsBlockSquares[rmsBlockIndex] = blockMeanSquare;
        rmsWindowSum += blockMeanSquare;
        rmsBlockIndex = (rmsBlockIndex + 1) % rmsBlockSquares.length;

        rmsCurrentBlockSum = 0.0;
        rmsCurrentBlockFrames = 0;
    }

    /** RMS of the last ~2 seconds, including the partially filled current block. */
    private float getRollingRms() {
        double sum = rmsWindowSum;
        int blocks = rmsBlockStored;
        if (rmsCurrentBlockFrames > 0) {
            sum += rmsCurrentBlockSum / rmsCurrentBlockFrames;
            blocks++;
        }
        if (blocks <= 0) return 0f;
        return (float) Math.sqrt(sum / blocks);
    }

    private void resetRollingRms() {
        Arrays.fill(rmsBlockSquares, 0.0);
        rmsBlockIndex = 0;
        rmsBlockStored = 0;
        rmsWindowSum = 0.0;
        rmsCurrentBlockSum = 0.0;
        rmsCurrentBlockFrames = 0;
    }

    private float advanceGain() {
        if (!ramping) return activeGainLinear;

        float t = (float) rampFramesDone / rampTotalFrames;
        float gain = rampFromGain + (rampToGain - rampFromGain) * t;
        rampFramesDone++;
        if (rampFramesDone >= rampTotalFrames) {
            activeGainLinear = rampToGain;
            ramping = false;
            Log.d(TAG, "advanceGain: RAMP COMPLETE -> active=" + activeGainLinear);
        }
        return gain;
    }

    private static float dbToLinear(float db) {
        db = Math.max(-60f, Math.min(15f, db));
        return (float) Math.pow(10.0, db / 20.0);
    }
}
