package com.eddyizm.tempus.util;

import android.util.Log;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.util.UnstableApi;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Optional true overlapping crossfade, applied after
 * {@link ReplayGainAudioProcessor} in the primary player's audio pipeline.
 *
 * <p>While a track plays, the processor keeps a rolling ring buffer with the
 * last {@code crossfadeDuration} seconds of outgoing (already
 * ReplayGain-adjusted) PCM. At a real track boundary - the same
 * end-of-stream/flush signature the ReplayGain processor uses for gapless
 * gain promotion - it mixes the buffered tail into the first
 * {@code crossfadeDuration} seconds of the incoming track, fading the tail
 * out and the incoming track in simultaneously. There is no second player
 * and no post-roll: the tail is heard exactly once, at the boundary,
 * sample-accurately.
 *
 * <p>Boundaries whose tail is too short, too quiet, or recorded under a
 * different format fall back to the ReplayGain processor's smart fade (a
 * quiet tail is hard-cut there). When this processor will handle a boundary
 * it suppresses that smart fade for exactly that boundary so the tail is not
 * faded twice and the incoming track is not faded in twice.
 *
 * <p>Seeks, manual track changes, playlist changes, repeats, pauses, stops
 * and non-boundary flushes discard the tail; the service reports those
 * through {@link #notifyBoundarySkip()}.
 */
@OptIn(markerClass = UnstableApi.class)
public final class CrossfadeAudioProcessor extends BaseAudioProcessor {

    private static final String TAG = "CrossfadeAudio";
    private static final float RMS_WINDOW_SECONDS = 2.0f;
    private static final float[] EMPTY = new float[0];

    // Process-wide settings, pushed from ReplayGainUtil when the Sound
    // settings change. Volatile: written on the main thread, read on the
    // audio thread.
    private volatile boolean enabled = false;
    private volatile int crossfadeDurationSeconds = 4;
    private volatile float quietTailThresholdRms = CrossfadeMath.QUIET_TAIL_THRESHOLD_RMS;

    // Rolling tail capture: a ring buffer over the last crossfadeDuration
    // seconds of outgoing PCM (normalized float, interleaved).
    private float[] tailBuffer = EMPTY;
    private int tailCapacityFrames = 0;
    private int tailFramesStored = 0;
    private int tailWriteFrame = 0;
    private int channelCount = 2;
    private AudioFormat tailFormat = null;

    // Boundary detection, mirroring ReplayGainAudioProcessor's signature.
    private boolean endOfStreamPending = false;
    private boolean hasProcessedAnyInput = false;

    // Decided at onQueueEndOfStream, confirmed at onFlush.
    private boolean crossfadePlanned = false;

    // Active crossfade state.
    private boolean crossfading = false;
    private float[] crossfadeTail = EMPTY;
    private int crossfadeTailFrames = 0;
    private int crossfadeTailSample = 0;
    private int crossfadeFrames = 0;
    private int crossfadeFramesDone = 0;

    private float[] frameScratch = new float[8];
    private short[] shortScratch = new short[8];

    /**
     * Pushes the true-crossfade settings into the processor.
     *
     * <p>When {@code enabled} is false the processor is a pure pass-through
     * and the ReplayGain processor's smart fade owns every boundary.
     */
    public void configureCrossfade(boolean enabled, int durationSeconds, float thresholdRms) {
        this.enabled = enabled;
        this.crossfadeDurationSeconds = Math.max(0, Math.min(30, durationSeconds));
        this.quietTailThresholdRms = thresholdRms > 0f
                ? thresholdRms
                : CrossfadeMath.QUIET_TAIL_THRESHOLD_RMS;
        if (!enabled) {
            cancelCrossfade();
            clearTailBuffer();
            crossfadePlanned = false;
            endOfStreamPending = false;
        }
        Log.d(TAG, "configureCrossfade enabled=" + enabled
                + " duration=" + crossfadeDurationSeconds + "s"
                + " thresholdRms=" + quietTailThresholdRms);
    }

    /**
     * Main-thread call whenever the pending boundary is no longer valid: a
     * seek, a manual track change, a playlist change, a repeat, a pause, or
     * the player stopping/ending. Drops the buffered tail and any active
     * crossfade so the next flush runs as a non-boundary and cannot replay
     * stale audio.
     */
    public void notifyBoundarySkip() {
        endOfStreamPending = false;
        crossfadePlanned = false;
        cancelCrossfade();
        clearTailBuffer();
        ReplayGainUtil.getAudioProcessor().restoreSmartFadeForBoundary();
        Log.d(TAG, "notifyBoundarySkip: tail discarded");
    }

    @Override
    protected AudioFormat onConfigure(AudioFormat inputAudioFormat)
            throws UnhandledAudioFormatException {
        int enc = inputAudioFormat.encoding;
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) {
            return AudioFormat.NOT_SET;
        }
        return inputAudioFormat;
    }

    @Override
    protected void onQueueEndOfStream() {
        endOfStreamPending = true;

        if (crossfading) {
            // The incoming track ended before the crossfade finished (a track
            // shorter than the fade): drop the remaining tail instead of
            // replaying it any further.
            cancelCrossfade();
            Log.d(TAG, "onQueueEndOfStream: incoming track ended mid-crossfade");
        }

        if (!enabled || tailCapacityFrames <= 0) return;
        if (tailFramesStored < tailCapacityFrames) {
            // The outgoing track is shorter than the crossfade duration: leave
            // the boundary to the ReplayGain processor's smart fade.
            Log.d(TAG, "onQueueEndOfStream: tail too short ("
                    + tailFramesStored + " < " + tailCapacityFrames + " frames)");
            return;
        }

        float rms = tailRms();
        if (CrossfadeMath.isQuietTail(rms, quietTailThresholdRms)) {
            // The outro is already (nearly) silent: hard-cut it and let the
            // smart fade run unchanged.
            Log.d(TAG, "onQueueEndOfStream: quiet tail rms=" + rms
                    + " (" + CrossfadeMath.rmsToDbfs(rms) + " dBFS) -> smart fade");
            return;
        }

        // This processor will handle the boundary: keep the smart fade from
        // fading the same audio twice.
        crossfadePlanned = true;
        ReplayGainUtil.getAudioProcessor().suppressSmartFadeForBoundary();
        Log.d(TAG, "onQueueEndOfStream: crossfade planned, tail rms=" + rms);
    }

    @Override
    protected void onFlush() {
        boolean trackBoundary = enabled && hasProcessedAnyInput && endOfStreamPending;

        if (trackBoundary && crossfadePlanned && tailFormatsMatch()) {
            armCrossfade();
        } else {
            // Startup, seek, stop, or a fallback boundary: no overlap.
            cancelCrossfade();
        }

        endOfStreamPending = false;
        hasProcessedAnyInput = false;
        crossfadePlanned = false;
        clearTailBuffer();
        tailFormat = inputAudioFormat;
        ensureTailCapacity();
    }

    @Override
    protected void onReset() {
        endOfStreamPending = false;
        hasProcessedAnyInput = false;
        crossfadePlanned = false;
        cancelCrossfade();
        clearTailBuffer();
        tailFormat = null;
        ReplayGainUtil.getAudioProcessor().restoreSmartFadeForBoundary();
        Log.d(TAG, "onReset");
    }

    @Override
    public void queueInput(ByteBuffer inputBuffer) {
        int remaining = inputBuffer.remaining();
        if (remaining == 0) return;

        hasProcessedAnyInput = true;

        if (!enabled && !crossfading) {
            ByteBuffer output = replaceOutputBuffer(remaining);
            output.put(inputBuffer);
            output.flip();
            return;
        }

        if (enabled && tailCapacityFrames <= 0) {
            // Enabled mid-stream: start capturing the tail from this point.
            ensureTailCapacity();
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

    // ------------------------------------------------------------------
    // Sample processing
    // ------------------------------------------------------------------

    private void process16Bit(ByteBuffer in, ByteBuffer out) {
        int bytesPerFrame = 2 * channelCount;
        while (in.remaining() >= bytesPerFrame) {
            for (int c = 0; c < channelCount; c++) {
                short sample = in.getShort();
                shortScratch[c] = sample;
                frameScratch[c] = sample / 32768f;
            }
            boolean mixed = crossfading;
            processFrame();
            for (int c = 0; c < channelCount; c++) {
                // Pass-through frames round-trip exactly; mixed frames are
                // clamped in mixFrame() and scaled for the signed range.
                out.putShort(mixed
                        ? (short) (frameScratch[c] * 32767f)
                        : shortScratch[c]);
            }
        }
    }

    private void processFloat(ByteBuffer in, ByteBuffer out) {
        int bytesPerFrame = 4 * channelCount;
        while (in.remaining() >= bytesPerFrame) {
            for (int c = 0; c < channelCount; c++) {
                frameScratch[c] = in.getFloat();
            }
            processFrame();
            for (int c = 0; c < channelCount; c++) {
                // Pass-through float frames stay bit-exact; only mixed frames
                // are clamped inside mixFrame().
                out.putFloat(frameScratch[c]);
            }
        }
    }

    /** One frame: either mix it with the tail or capture it for the next boundary. */
    private void processFrame() {
        if (crossfading) {
            mixFrame();
            crossfadeFramesDone++;
            if (crossfadeFramesDone >= crossfadeFrames) {
                crossfading = false;
                Log.d(TAG, "crossfade complete");
            }
        } else {
            bufferFrame();
        }
    }

    private void bufferFrame() {
        if (tailCapacityFrames <= 0) return;
        int base = tailWriteFrame * channelCount;
        for (int c = 0; c < channelCount; c++) {
            tailBuffer[base + c] = frameScratch[c];
        }
        tailWriteFrame++;
        if (tailWriteFrame >= tailCapacityFrames) tailWriteFrame = 0;
        if (tailFramesStored < tailCapacityFrames) tailFramesStored++;
    }

    /**
     * Mixes one incoming frame with the corresponding tail frame: the tail
     * fades out while the incoming track fades in over the same ramp.
     */
    private void mixFrame() {
        float fadeIn = CrossfadeMath.fadeGain(crossfadeFramesDone, crossfadeFrames, true);
        float fadeOut = CrossfadeMath.fadeGain(crossfadeFramesDone, crossfadeFrames, false);
        for (int c = 0; c < channelCount; c++) {
            float tail = crossfadeTailSample < crossfadeTail.length
                    ? crossfadeTail[crossfadeTailSample] : 0f;
            float mixed = frameScratch[c] * fadeIn + tail * fadeOut;
            frameScratch[c] = Math.max(-1f, Math.min(1f, mixed));
            crossfadeTailSample++;
        }
    }

    // ------------------------------------------------------------------
    // Crossfade state
    // ------------------------------------------------------------------

    private void armCrossfade() {
        crossfadeTail = snapshotTail();
        crossfadeTailFrames = tailFramesStored;
        crossfadeFrames = tailCapacityFrames;
        crossfadeFramesDone = 0;
        crossfadeTailSample = 0;
        crossfading = true;
        Log.d(TAG, "crossfade armed: " + crossfadeFrames + " frames (tail "
                + crossfadeTailFrames + " frames)");
    }

    private void cancelCrossfade() {
        crossfading = false;
        crossfadeTail = EMPTY;
        crossfadeTailFrames = 0;
        crossfadeFrames = 0;
        crossfadeFramesDone = 0;
        crossfadeTailSample = 0;
    }

    /** Copies the ring buffer into a contiguous, chronological snapshot. */
    private float[] snapshotTail() {
        float[] snapshot = new float[tailFramesStored * channelCount];
        int start = (tailWriteFrame - tailFramesStored + tailCapacityFrames)
                % tailCapacityFrames;
        int first = Math.min(tailFramesStored, tailCapacityFrames - start);
        System.arraycopy(tailBuffer, start * channelCount, snapshot, 0,
                first * channelCount);
        if (first < tailFramesStored) {
            System.arraycopy(tailBuffer, 0, snapshot, first * channelCount,
                    (tailFramesStored - first) * channelCount);
        }
        return snapshot;
    }

    private void clearTailBuffer() {
        tailWriteFrame = 0;
        tailFramesStored = 0;
    }

    private void ensureTailCapacity() {
        int frames = enabled && inputAudioFormat.sampleRate > 0
                ? crossfadeDurationSeconds * inputAudioFormat.sampleRate : 0;
        int channels = inputAudioFormat.channelCount;
        if (frames != tailCapacityFrames || channels != channelCount) {
            tailCapacityFrames = frames;
            channelCount = channels;
            tailBuffer = frames > 0 ? new float[frames * channels] : EMPTY;
            tailWriteFrame = 0;
            tailFramesStored = 0;
        }
        if (frameScratch.length < channelCount) {
            frameScratch = new float[channelCount];
        }
        if (shortScratch.length < channelCount) {
            shortScratch = new short[channelCount];
        }
    }

    /** RMS over the trailing ~2 seconds of the captured tail. */
    private float tailRms() {
        if (tailFramesStored <= 0) return 0f;
        int windowFrames = Math.min(tailFramesStored,
                Math.max(1, (int) (inputAudioFormat.sampleRate * RMS_WINDOW_SECONDS)));
        double sumSquares = 0.0;
        int count = 0;
        for (int frame = tailFramesStored - windowFrames;
                frame < tailFramesStored; frame++) {
            int start = (tailWriteFrame - tailFramesStored + frame + tailCapacityFrames)
                    % tailCapacityFrames;
            int base = start * channelCount;
            for (int c = 0; c < channelCount; c++) {
                double sample = tailBuffer[base + c];
                sumSquares += sample * sample;
            }
            count += channelCount;
        }
        if (count <= 0) return 0f;
        return (float) Math.sqrt(sumSquares / count);
    }

    /**
     * True when the outgoing tail was recorded under the exact same format
     * the incoming track will use (sample rate, channels and encoding).
     */
    private boolean tailFormatsMatch() {
        return tailFormat != null && tailFormat.equals(inputAudioFormat);
    }
}
