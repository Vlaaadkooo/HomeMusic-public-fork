package com.eddyizm.tempus.service;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.offline.Download;
import androidx.media3.exoplayer.offline.DownloadManager;
import androidx.media3.exoplayer.scheduler.PlatformScheduler;
import androidx.media3.exoplayer.scheduler.Requirements;
import androidx.media3.exoplayer.scheduler.Scheduler;

import com.eddyizm.tempus.R;
import com.eddyizm.tempus.util.DownloadUtil;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

@UnstableApi
public class DownloaderService extends androidx.media3.exoplayer.offline.DownloadService {

    private static final int JOB_ID = 1;

    // Foreground service notification — managed by Media3, must stay ID 1
    private static final int FOREGROUND_NOTIFICATION_ID = 1;

    // Persistent completion/failure notification — fixed ID so updates replace the same one
    static final int TERMINAL_NOTIFICATION_ID = 2;

    // Shared speed tracking — updated by TerminalStateNotificationHelper, read by getForegroundNotification
    static volatile float currentSpeedBytesPerSec = 0f;

    // Stable batch counters — updated by TerminalStateNotificationHelper, read by getForegroundNotification
    static volatile int batchMaxTotal = 0;
    static volatile int batchCompletedCount = 0;

    // Speed sampling baseline — guarded by SPEED_LOCK, sampled from both listener and service threads
    private static final Object SPEED_LOCK = new Object();
    private static long speedSampleBytes = 0;
    private static long speedSampleMs = 0;

    // Bytes and size of each manual download of the batch, at their largest seen. Media3 drops a finished download
    // from the active list, so summing only that list fell back to zero at every track change; these keep counting.
    private static final ConcurrentHashMap<String, Long> batchBytesById = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> batchLengthById = new ConcurrentHashMap<>();

    // Cache: mediaId → track title, populated lazily in TerminalStateNotificationHelper
    private static final ConcurrentHashMap<String, String> trackTitlesCache = new ConcurrentHashMap<>();

    /** Tracks of the current manual Media3 batch; 0 when no batch is running. */
    public static int getBatchProgressTotal() {
        return batchMaxTotal;
    }

    /** Resolved tracks of the current manual Media3 batch. */
    public static int getBatchProgressCompleted() {
        return batchCompletedCount;
    }

    public DownloaderService() {
        super(
                FOREGROUND_NOTIFICATION_ID,
                DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
                DownloadUtil.DOWNLOAD_NOTIFICATION_CHANNEL_ID,
                R.string.exo_download_notification_channel_name,
                0
        );
    }

    @NonNull
    @Override
    protected DownloadManager getDownloadManager() {
        DownloadManager downloadManager = DownloadUtil.getDownloadManager(this);
        downloadManager.addListener(new TerminalStateNotificationHelper(this));
        return downloadManager;
    }

    @NonNull
    @Override
    protected Scheduler getScheduler() {
        return new PlatformScheduler(this, JOB_ID);
    }

    /**
     * Overrides the foreground (progress) notification to show "Downloading TrackName" with
     * "X of N • speed" and stable batch counters that don't shrink as Media3 removes completed
     * downloads from its active list (see bug #11).
     *
     * <p>Called by Media3 on the service thread each time the download queue changes.
     * {@code downloads} is the current Media3 snapshot; we prefer static batch counters
     * ({@link #batchMaxTotal}, {@link #batchCompletedCount}) maintained by
     * {@link TerminalStateNotificationHelper} for accurate "X of N" across removal events.
     */
    @NonNull
    @Override
    protected Notification getForegroundNotification(
            @NonNull List<Download> downloads,
            @Requirements.RequirementFlags int notMetRequirements) {

        List<Download> manual = downloads.stream()
                .filter(d -> !DownloaderManager.isAutomatic(d.request.data))
                .collect(Collectors.toList());
        if (manual.isEmpty()) {
            // Android requires a foreground notification while Media3 is running.
            return new NotificationCompat.Builder(this, DownloadUtil.DOWNLOAD_NOTIFICATION_CHANNEL_ID)
                    .setContentTitle(getString(R.string.homemusic_offline_sync_notification))
                    .setSmallIcon(R.drawable.ic_download)
                    .setOngoing(true)
                    .setSilent(true)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .build();
        }

        int total = Math.max(batchMaxTotal, manual.size());
        int completed = batchCompletedCount;
        long downloadedBytes = recordBatchProgress(manual);
        long totalBytes = DownloadProgressMath.sumLengths(batchLengthById.values());
        sampleSpeed(downloadedBytes);

        // Find the currently downloading (or next queued) track title from cache
        String currentTrack = null;
        for (Download d : manual) {
            if (d.state == Download.STATE_DOWNLOADING) {
                currentTrack = trackTitlesCache.get(d.request.id);
                break;
            }
        }
        if (currentTrack == null) {
            for (Download d : manual) {
                if (d.state != Download.STATE_COMPLETED) {
                    currentTrack = trackTitlesCache.get(d.request.id);
                    if (currentTrack != null) break;
                }
            }
        }

        String contentTitle = currentTrack != null
                ? getString(R.string.notification_downloading_title, currentTrack)
                : getString(R.string.notification_downloading);

        String contentText;
        int percent = 0;
        if (total > 0) {
            int currentIndex = Math.min(completed + 1, total);
            percent = DownloadProgressMath.bytePercent(downloadedBytes, totalBytes, completed, total);
            contentText = getString(R.string.notification_download_progress_format, currentIndex, total);
            contentText += " • " + percent + "%";
            float speed = currentSpeedBytesPerSec;
            if (speed > 0f) {
                contentText += " • " + formatSpeed(speed);
            }
        } else {
            contentText = getString(R.string.notification_downloading_progress);
        }

        return new NotificationCompat.Builder(this, DownloadUtil.DOWNLOAD_NOTIFICATION_CHANNEL_ID)
                .setContentTitle(contentTitle)
                .setContentText(contentText)
                .setSmallIcon(R.drawable.ic_download)
                .setProgress(100, percent, /* indeterminate= */ false)
                .setOngoing(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .build();
    }

    /**
     * Updates {@link #currentSpeedBytesPerSec} from a byte counter sample. Samples closer than
     * the minimum window are ignored, and the last non-zero speed is kept between samples.
     */
    static void sampleSpeed(long downloadedBytes) {
        synchronized (SPEED_LOCK) {
            long now = SystemClock.elapsedRealtime();
            if (speedSampleMs == 0) {
                speedSampleBytes = downloadedBytes;
                speedSampleMs = now;
                return;
            }
            if (!DownloadProgressMath.isSampleDue(speedSampleMs, now)) {
                return;
            }
            currentSpeedBytesPerSec = DownloadProgressMath.speedBytesPerSec(
                    speedSampleBytes, speedSampleMs, downloadedBytes, now, currentSpeedBytesPerSec);
            speedSampleBytes = downloadedBytes;
            speedSampleMs = now;
        }
    }

    static void resetSpeed() {
        synchronized (SPEED_LOCK) {
            currentSpeedBytesPerSec = 0f;
            speedSampleBytes = 0;
            speedSampleMs = 0;
            batchBytesById.clear();
            batchLengthById.clear();
        }
    }

    /**
     * Records the manual downloads in [downloads] into the batch and returns the bytes of the whole batch so far,
     * which only grow until the batch is reset.
     */
    private static long recordBatchProgress(List<Download> downloads) {
        for (Download d : downloads) {
            if (DownloaderManager.isAutomatic(d.request.data)) continue;
            batchBytesById.merge(d.request.id, d.getBytesDownloaded(), Long::max);
            batchLengthById.merge(d.request.id, d.contentLength, Long::max);
        }
        return DownloadProgressMath.sumBytes(batchBytesById.values());
    }

    private static String formatSpeed(float bytesPerSec) {
        if (bytesPerSec >= 1_000_000f) {
            return String.format(Locale.US, "%.1f MB/s", bytesPerSec / 1_000_000f);
        } else if (bytesPerSec >= 1_000f) {
            return String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1_000f);
        } else {
            return String.format(Locale.US, "%.0f B/s", bytesPerSec);
        }
    }

    // -------------------------------------------------------------------------
    // Terminal-state listener — consolidates completed/failed into ONE notification
    // -------------------------------------------------------------------------

    private static final class TerminalStateNotificationHelper implements DownloadManager.Listener {

        private final Context context;

        // Counters reset at start of each "batch" (when queue goes from empty → non-empty)
        private final AtomicInteger completedCount = new AtomicInteger(0);
        private final AtomicInteger failedCount = new AtomicInteger(0);
        private volatile String lastFailedTitle = null;

        TerminalStateNotificationHelper(Context context) {
            this.context = context.getApplicationContext();
        }

        @Override
        public void onDownloadChanged(
                @NonNull DownloadManager downloadManager,
                @NonNull Download download,
                @Nullable Exception finalException) {

            if (DownloaderManager.isAutomatic(download.request.data)) {
                if (download.state == Download.STATE_COMPLETED) {
                    DownloaderManager.updateRequestDownload(download);
                } else if (download.state == Download.STATE_FAILED) {
                    DownloaderManager.forgetRequest(download);
                }
                return;
            }

            recordBatchProgress(Collections.singletonList(download));
            switch (download.state) {
                case Download.STATE_DOWNLOADING:
                    updateMaxTotal(downloadManager);
                    updateSpeed(downloadManager);
                    primeTrackTitle(download);
                    return;

                case Download.STATE_QUEUED:
                    updateMaxTotal(downloadManager);
                    updateSpeed(downloadManager);
                    primeTrackTitle(download);
                    return;

                case Download.STATE_RESTARTING:
                case Download.STATE_STOPPED:
                    // Not terminal — nothing to do
                    return;

                case Download.STATE_COMPLETED:
                    completedCount.incrementAndGet();
                    DownloaderService.batchCompletedCount = completedCount.get();
                    DownloaderManager.updateRequestDownload(download);
                    new DownloadErrorStore(context.getFilesDir() != null
                            ? new java.io.File(context.getFilesDir(), "download_errors.json")
                            : new java.io.File("download_errors.json"))
                            .remove(download.request.id);
                    break;

                case Download.STATE_FAILED:
                    DownloaderManager.forgetRequest(download);
                    failedCount.incrementAndGet();
                    DownloaderService.batchCompletedCount = completedCount.get() + failedCount.get();
                    String failedTitle = DownloaderService.trackTitlesCache.get(download.request.id);
                    if (failedTitle == null) {
                        failedTitle = DownloaderManager.getDownloadNotificationMessage(download.request.id);
                    }
                    lastFailedTitle = failedTitle;
                    String failedMessage = finalException != null ? finalException.getMessage() : null;
                    new DownloadErrorStore(context.getFilesDir() != null
                            ? new java.io.File(context.getFilesDir(), "download_errors.json")
                            : new java.io.File("download_errors.json"))
                            .record(download.request.id, failedTitle, null, failedMessage, "Media3");
                    android.util.Log.w("DownloaderService", "download failed id=" + download.request.id + " reason=" + failedMessage);
                    break;

                case Download.STATE_REMOVING:
                    // Handled in onDownloadRemoved
                    return;

                default:
                    return;
            }

            // After a terminal state, check if the entire queue is done
            List<Download> currentDownloads = downloadManager.getCurrentDownloads();
            boolean queueEmpty = currentDownloads.stream().noneMatch(
                    d -> !DownloaderManager.isAutomatic(d.request.data)
                            && (d.state == Download.STATE_QUEUED
                            || d.state == Download.STATE_DOWNLOADING
                            || d.state == Download.STATE_RESTARTING)
            );

            if (queueEmpty) {
                postFinalNotification();
                completedCount.set(0);
                failedCount.set(0);
                lastFailedTitle = null;
                DownloaderService.batchMaxTotal = 0;
                DownloaderService.batchCompletedCount = 0;
                DownloaderService.trackTitlesCache.clear();
                DownloaderService.resetSpeed();
            }

        }

        @Override
        public void onDownloadRemoved(
                @NonNull DownloadManager downloadManager,
                @NonNull Download download) {
            DownloaderManager.removeRequestDownload(download);
        }

        private void updateSpeed(@NonNull DownloadManager downloadManager) {
            sampleSpeed(recordBatchProgress(downloadManager.getCurrentDownloads()));
        }

        /**
         * Updates the stable {@link DownloaderService#batchMaxTotal} so that
         * {@link #getForegroundNotification(List, int)} shows the correct total
         * even after Media3 removes completed items from its active list.
         */
        private void updateMaxTotal(@NonNull DownloadManager downloadManager) {
            int currentSize = (int) downloadManager.getCurrentDownloads().stream()
                    .filter(d -> !DownloaderManager.isAutomatic(d.request.data)).count();
            if (currentSize > DownloaderService.batchMaxTotal) {
                DownloaderService.batchMaxTotal = currentSize;
            } else if (DownloaderService.batchMaxTotal > 0
                    && DownloaderService.batchCompletedCount >= DownloaderService.batchMaxTotal
                    && currentSize == 1) {
                // New batch detected: previous batch's items all resolved but reset didn't fire
                DownloaderService.batchMaxTotal = 0;
                DownloaderService.batchCompletedCount = 0;
                completedCount.set(0);
                failedCount.set(0);
                DownloaderService.trackTitlesCache.clear();
                DownloaderService.resetSpeed();
            }
        }

        /**
         * Resolves a Media3 download ID to a human-readable track title and caches
         * it in {@link DownloaderService#trackTitlesCache} so the progress notification
         * can display which track is currently being downloaded
         *
         * <p>Called on the Media3 listener thread (background), so blocking DB lookups
         * via {@link DownloaderManager#getDownloadNotificationMessage} are acceptable.
         */
        private void primeTrackTitle(Download download) {
            String id = download.request.id;
            if (!DownloaderService.trackTitlesCache.containsKey(id)) {
                String title = DownloaderManager.getDownloadNotificationMessage(id);
                if (title != null) {
                    DownloaderService.trackTitlesCache.put(id, title);
                }
            }
        }

        private void postFinalNotification() {
            int done = completedCount.get();
            int failed = failedCount.get();

            Notification notification;

            String failedName = lastFailedTitle;
            if (done > 0 && failed == 0) {
                String msg = context.getResources().getQuantityString(
                        R.plurals.notification_tracks_downloaded, done, done);
                notification = buildSummaryNotification(
                        context.getString(R.string.notification_downloads_complete), msg, R.drawable.ic_check_circle);
            } else if (done > 0) {
                String msg = context.getString(R.string.notification_download_mixed_result, done, failed);
                if (failedName != null) msg = msg + " (" + failedName + ")";
                notification = buildSummaryNotification(
                        context.getString(R.string.notification_downloads_complete), msg, R.drawable.ic_check_circle);
            } else {
                String msg = context.getResources().getQuantityString(
                        R.plurals.notification_tracks_failed, failed, failed);
                if (failedName != null) msg = msg + " (" + failedName + ")";
                notification = buildSummaryNotification(
                        context.getString(R.string.notification_download_failed), msg, R.drawable.ic_error);
            }

            NotificationManager nm = (NotificationManager)
                    context.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(TERMINAL_NOTIFICATION_ID, notification);
        }

        private Notification buildSummaryNotification(String title, String text, int iconRes) {
            android.content.Intent intent = new android.content.Intent(context, com.eddyizm.tempus.ui.activity.MainActivity.class);
            intent.putExtra("open_download_errors", true);
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(
                    context, TERMINAL_NOTIFICATION_ID, intent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
            return new NotificationCompat.Builder(context, DownloadUtil.DOWNLOAD_NOTIFICATION_CHANNEL_ID)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setSmallIcon(iconRes)
                    .setContentIntent(pi)
                    .setOngoing(false)
                    .setAutoCancel(false)   // stays until user swipes it
                    .setSilent(true)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setOnlyAlertOnce(true)
                    .build();
        }
    }
}
