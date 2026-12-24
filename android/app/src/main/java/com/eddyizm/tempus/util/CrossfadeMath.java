package com.eddyizm.tempus.util;

/**
 * Pure math for the smart fade envelope and the quiet-tail decision.
 *
 * <p>This class deliberately has no Android or media3 dependencies so the
 * decision and envelope rules can be unit-tested on the JVM.
 */
public final class CrossfadeMath {

    /**
     * Tails quieter than about -40 dBFS are treated as already silent, so the
     * processor can hard-cut them instead of adding an inaudible fade.
     */
    public static final float QUIET_TAIL_THRESHOLD_DBFS = -40f;

    /** Linear RMS equivalent of {@link #QUIET_TAIL_THRESHOLD_DBFS}. */
    public static final float QUIET_TAIL_THRESHOLD_RMS = dbfsToRms(QUIET_TAIL_THRESHOLD_DBFS);

    private CrossfadeMath() {
    }

    public static float dbfsToRms(float dbfs) {
        return (float) Math.pow(10.0, dbfs / 20.0);
    }

    public static float rmsToDbfs(float rms) {
        if (rms <= 0f) return -120f;
        return (float) (20.0 * Math.log10(rms));
    }

    /** True when a tail with this RMS is already quiet enough to cut without a fade. */
    public static boolean isQuietTail(float rms) {
        return isQuietTail(rms, QUIET_TAIL_THRESHOLD_RMS);
    }

    public static boolean isQuietTail(float rms, float thresholdRms) {
        return rms < thresholdRms;
    }

    /**
     * Linear fade multiplier for a single frame.
     *
     * @param framesDone  frames already rendered in the fade
     * @param totalFrames length of the fade in frames
     * @param fadeIn      true for a 0 -&gt; 1 ramp, false for a 1 -&gt; 0 ramp
     */
    public static float fadeGain(int framesDone, int totalFrames, boolean fadeIn) {
        if (totalFrames <= 0) {
            // A zero-length fade is a hard cut / hard start.
            return fadeIn ? 1f : 0f;
        }
        float t = (float) framesDone / (float) totalFrames;
        if (t < 0f) t = 0f;
        if (t > 1f) t = 1f;
        return fadeIn ? t : 1f - t;
    }

    /**
     * True when the primary player's ReplayGain smart fade owns the boundary.
     *
     * <p>While the overlapping crossfade is enabled the coordinator owns both
     * sides of the fade (outgoing tail and incoming track), so the primary must
     * not fade as well. When the overlap is switched off the smart fade comes
     * back exactly as before.
     */
    public static boolean primarySmartFadeEnabled(
            boolean crossfadeEnabled, boolean trueCrossfadeEnabled) {
        return crossfadeEnabled && !trueCrossfadeEnabled;
    }
}
