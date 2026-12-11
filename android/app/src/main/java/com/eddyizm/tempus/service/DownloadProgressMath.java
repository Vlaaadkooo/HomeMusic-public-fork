package com.eddyizm.tempus.service;

import java.util.Collection;

/**
 * Pure calculations for download notifications: byte speed sampling and overall percent.
 * No Android or Media3 dependencies, so it can be unit-tested on the JVM.
 */
final class DownloadProgressMath {

    static final long MIN_SAMPLE_WINDOW_MS = 500;

    private DownloadProgressMath() {
    }

    static boolean isSampleDue(long lastSampleMs, long nowMs) {
        return nowMs - lastSampleMs >= MIN_SAMPLE_WINDOW_MS;
    }

    /**
     * Returns the average speed over the window since the previous sample. If the window is
     * shorter than {@link #MIN_SAMPLE_WINDOW_MS} or the byte counter went backwards, the last
     * known speed is kept instead of dropping to zero.
     */
    static float speedBytesPerSec(long prevBytes, long prevMs, long nowBytes, long nowMs, float lastSpeed) {
        long elapsed = nowMs - prevMs;
        if (elapsed < MIN_SAMPLE_WINDOW_MS || nowBytes < prevBytes) {
            return lastSpeed;
        }
        return (nowBytes - prevBytes) * 1000f / elapsed;
    }

    /** Bytes of a whole batch: the sum over its downloads, each counted once at its largest seen value. */
    static long sumBytes(Collection<Long> bytesPerDownload) {
        long sum = 0;
        for (long bytes : bytesPerDownload) sum += bytes;
        return sum;
    }

    /** Size of a whole batch, or -1 while any download's size is still unknown (percent then counts tracks). */
    static long sumLengths(Collection<Long> lengthPerDownload) {
        long sum = 0;
        for (long length : lengthPerDownload) {
            if (length <= 0) return -1;
            sum += length;
        }
        return lengthPerDownload.isEmpty() ? -1 : sum;
    }

    /**
     * Overall percent by bytes when the total size is known ({@code totalBytes > 0}),
     * otherwise by finished tracks out of total tracks.
     */
    static int bytePercent(long downloadedBytes, long totalBytes, int doneTracks, int totalTracks) {
        if (totalBytes > 0) {
            return clampPercent(downloadedBytes * 100.0 / totalBytes);
        }
        if (totalTracks > 0) {
            return clampPercent(doneTracks * 100.0 / totalTracks);
        }
        return 0;
    }

    /**
     * Overall percent where finished tracks count as whole units and the current track
     * contributes its byte fraction when its total size is known ({@code currentTotal > 0}).
     */
    static int trackPercent(int doneTracks, int totalTracks, long currentDownloaded, long currentTotal) {
        if (totalTracks <= 0) {
            return 0;
        }
        double currentFraction = currentTotal > 0
                ? Math.min(1.0, (double) currentDownloaded / currentTotal)
                : 0.0;
        return clampPercent((doneTracks + currentFraction) * 100.0 / totalTracks);
    }

    private static int clampPercent(double percent) {
        return (int) Math.max(0, Math.min(100, Math.floor(percent)));
    }
}
