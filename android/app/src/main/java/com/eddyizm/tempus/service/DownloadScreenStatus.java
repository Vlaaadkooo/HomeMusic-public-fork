package com.eddyizm.tempus.service;

/**
 * Snapshot of everything that keeps the «Downloads» screen busy: a folder refresh, external
 * (SAF) downloads and Media3 downloads. Pure Java without Android types so the visibility and
 * percentage rules can be unit-tested on the JVM.
 */
public final class DownloadScreenStatus {
    public static final int INDETERMINATE = -1;

    private static final DownloadScreenStatus IDLE = new DownloadScreenStatus(false, 0, 0, null);

    private final boolean refreshing;
    private final int total;
    private final int completed;
    private final String currentTitle;

    public DownloadScreenStatus(boolean refreshing, int total, int completed, String currentTitle) {
        this.refreshing = refreshing;
        this.total = Math.max(0, total);
        this.completed = Math.max(0, Math.min(total, completed));
        this.currentTitle = currentTitle;
    }

    public static DownloadScreenStatus idle() {
        return IDLE;
    }

    /**
     * Combines the two download paths. A path reports enqueued and resolved tracks; a resolved
     * track may have failed or been skipped, but for the screen it is no longer in flight.
     * Negative counts are clamped so a partially observed batch cannot produce a negative bar.
     */
    public static DownloadScreenStatus combine(
            boolean refreshing,
            int externalTotal,
            int externalResolved,
            String externalTitle,
            int mediaTotal,
            int mediaResolved) {
        int safeExternalTotal = Math.max(0, externalTotal);
        int safeExternalResolved = Math.max(0, Math.min(safeExternalTotal, externalResolved));
        int safeMediaTotal = Math.max(0, mediaTotal);
        int safeMediaResolved = Math.max(0, Math.min(safeMediaTotal, mediaResolved));

        return new DownloadScreenStatus(
                refreshing,
                safeExternalTotal + safeMediaTotal,
                safeExternalResolved + safeMediaResolved,
                externalTitle);
    }

    public boolean isRefreshing() {
        return refreshing;
    }

    public int getTotal() {
        return total;
    }

    public int getCompleted() {
        return completed;
    }

    public int getInFlight() {
        return total - completed;
    }

    public String getCurrentTitle() {
        return currentTitle;
    }

    /** True while a refresh runs or at least one download is still unfinished. */
    public boolean isActive() {
        return refreshing || getInFlight() > 0;
    }

    /** True only when a real percentage can be shown; a refresh alone is indeterminate. */
    public boolean isDeterminate() {
        return total > 0 && getInFlight() > 0;
    }

    /** 0..100 for a determinate batch, or {@link #INDETERMINATE}. */
    public int getPercent() {
        if (!isDeterminate()) return INDETERMINATE;
        return (int) Math.min(100, Math.max(0, Math.round(completed * 100f / total)));
    }
}
