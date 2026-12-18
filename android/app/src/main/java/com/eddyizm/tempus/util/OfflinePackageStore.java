package com.eddyizm.tempus.util;

import android.content.Context;
import android.util.Log;

import androidx.annotation.Nullable;

import com.eddyizm.tempus.database.AppDatabase;
import com.eddyizm.tempus.database.dao.OfflinePackageDao;
import com.eddyizm.tempus.model.Download;
import com.eddyizm.tempus.model.LyricsCache;
import com.eddyizm.tempus.model.OfflinePackage;
import com.eddyizm.tempus.subsonic.models.Child;
import com.google.gson.Gson;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Stores one self-contained offline sidecar package per downloaded track under
 * filesDir/offline_packages/<safe id>: cover, metadata.json and lyrics.json.
 * The package size is indexed in Room (offline_package).
 */
public final class OfflinePackageStore {
    private static final String TAG = "OfflinePackageStore";
    public static final String DIRECTORY = "offline_packages";
    public static final String LOCAL_COVER_PREFIX = "op_";
    private static final String COVER_FILE = "cover";
    private static final String METADATA_FILE = "metadata.json";
    private static final String LYRICS_FILE = "lyrics.json";
    private static final Gson GSON = new Gson();
    private static final Object LOCK = new Object();
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    private OfflinePackageStore() {
    }

    /** Root of all packages: filesDir/offline_packages. */
    public static File packagesRoot(File filesDir) {
        return new File(filesDir, DIRECTORY);
    }

    @Nullable
    public static File packageDir(@Nullable File packagesRoot, @Nullable String songId) {
        String safe = OfflineCoverArt.safeKey(songId);
        if (packagesRoot == null || safe == null) return null;
        return new File(packagesRoot, safe);
    }

    @Nullable
    public static File coverFile(@Nullable File packagesRoot, @Nullable String songId) {
        File dir = packageDir(packagesRoot, songId);
        return dir != null ? new File(dir, COVER_FILE) : null;
    }

    @Nullable
    public static File metadataFile(@Nullable File packagesRoot, @Nullable String songId) {
        File dir = packageDir(packagesRoot, songId);
        return dir != null ? new File(dir, METADATA_FILE) : null;
    }

    @Nullable
    public static File lyricsFile(@Nullable File packagesRoot, @Nullable String songId) {
        File dir = packageDir(packagesRoot, songId);
        return dir != null ? new File(dir, LYRICS_FILE) : null;
    }

    /** Writes metadata, lyrics (when cached) and a copy of the local cover; returns the package size in bytes. */
    public static long writePackage(@Nullable File packagesRoot,
                                    @Nullable Download download,
                                    @Nullable LyricsCache lyrics,
                                    @Nullable File coverSource) {
        if (packagesRoot == null || download == null || download.getId() == null) return 0;
        File dir = packageDir(packagesRoot, download.getId());
        if (dir == null) return 0;
        if (!dir.exists() && !dir.mkdirs()) return 0;

        try {
            // Serialize as Child: Download redeclares id, which Gson rejects as a duplicate field.
            Child snapshot = metadataSnapshot(download);
            if (!writeText(new File(dir, METADATA_FILE), GSON.toJson(snapshot, Child.class))) return 0;

            File lyricsTarget = new File(dir, LYRICS_FILE);
            if (hasLyrics(lyrics)) {
                if (!writeText(lyricsTarget, GSON.toJson(lyrics))) return 0;
            } else if (lyricsTarget.exists()) {
                lyricsTarget.delete();
            }

            if (isUsable(coverSource)) {
                File coverTarget = new File(dir, COVER_FILE);
                if (!coverSource.equals(coverTarget) && !copyFile(coverSource, coverTarget)) return 0;
            }
            return dirSize(dir);
        } catch (Exception e) {
            Log.w(TAG, "Failed to write offline package for " + download.getId(), e);
            return 0;
        }
    }

    @Nullable
    public static Download readMetadata(@Nullable File packagesRoot, @Nullable String songId) {
        File file = metadataFile(packagesRoot, songId);
        if (!isUsable(file)) return null;
        try {
            Child child = GSON.fromJson(readText(file), Child.class);
            if (child == null || !hasText(child.getId())) return null;
            return new Download(child);
        } catch (Exception e) {
            return null;
        }
    }

    @Nullable
    public static LyricsCache readLyrics(@Nullable File packagesRoot, @Nullable String songId) {
        File file = lyricsFile(packagesRoot, songId);
        if (!isUsable(file)) return null;
        try {
            return GSON.fromJson(readText(file), LyricsCache.class);
        } catch (Exception e) {
            return null;
        }
    }

    @Nullable
    public static LyricsCache readLyrics(@Nullable Context context, @Nullable String songId) {
        if (songId == null || songId.trim().isEmpty()) return null;
        File filesDir = filesDir(appContext(context));
        if (filesDir == null) return null;
        return readLyrics(packagesRoot(filesDir), songId);
    }

    public static long packageSize(@Nullable File packagesRoot, @Nullable String songId) {
        File dir = packageDir(packagesRoot, songId);
        return dir != null ? dirSize(dir) : 0;
    }

    public static boolean deletePackageDir(@Nullable File packagesRoot, @Nullable String songId) {
        File dir = packageDir(packagesRoot, songId);
        return dir != null && deleteRecursively(dir);
    }

    public static void eraseAll(@Nullable File packagesRoot) {
        if (packagesRoot == null) return;
        File[] children = packagesRoot.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        packagesRoot.delete();
    }

    /** Async write after a download completes or its cover/lyrics change. */
    public static void writeAsync(@Nullable Context context, @Nullable String songId) {
        if (context == null || songId == null) return;
        Context appContext = appContext(context);
        EXECUTOR.execute(() -> writeSync(appContext, songId));
    }

    /**
     * Writes the package from the current Room row and cached lyrics. Runs on a background thread.
     * Retries briefly when the download row insert is still in flight (the repository inserts async).
     */
    public static boolean writeSync(@Nullable Context context, @Nullable String songId) {
        synchronized (LOCK) {
            Context appContext = appContext(context);
            File filesDir = filesDir(appContext);
            if (filesDir == null || songId == null) return false;
            try {
                AppDatabase database = AppDatabase.getInstance();
                Download download = database.downloadDao().getOne(songId);
                for (int attempt = 0; download == null && attempt < 20; attempt++) {
                    try {
                        Thread.sleep(25);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                    download = database.downloadDao().getOne(songId);
                }
                if (download == null) return false;

                File coverSource = OfflineCoverArt.getLocalCoverFile(appContext, download.getOfflineCoverId());
                if (!isUsable(coverSource)) coverSource = null;
                LyricsCache lyrics = database.lyricsDao().getOne(songId);
                long size = writePackage(packagesRoot(filesDir), download, lyrics, coverSource);
                if (size <= 0) return false;

                OfflinePackageDao packageDao = database.offlinePackageDao();
                OfflinePackage existing = packageDao.getOne(songId);
                long lastPlayedAt = existing != null ? existing.getLastPlayedAt() : 0L;
                if (lastPlayedAt <= 0) {
                    Long chronology = database.chronologyDao().getLastPlayedTimestamp(songId);
                    if (chronology != null) lastPlayedAt = chronology;
                }
                packageDao.insert(new OfflinePackage(songId, size, System.currentTimeMillis(), lastPlayedAt));
                // Keep the package store within the configured budget right after a download completes.
                evictLocked(packagesRoot(filesDir), Preferences.getOfflineStorageLimitBytes());
                return true;
            } catch (Exception e) {
                Log.w(TAG, "Failed to store offline package for " + songId, e);
                return false;
            }
        }
    }

    public static boolean hasPackage(@Nullable Context context, @Nullable String songId) {
        File filesDir = filesDir(appContext(context));
        if (filesDir == null || songId == null) return false;
        File dir = packageDir(packagesRoot(filesDir), songId);
        return dir != null && dir.isDirectory();
    }

    /** Removes the package directory and its Room size row. */
    public static void deleteSync(@Nullable Context context, @Nullable String songId) {
        synchronized (LOCK) {
            Context appContext = appContext(context);
            File filesDir = filesDir(appContext);
            if (filesDir == null || songId == null) return;
            deletePackageDir(packagesRoot(filesDir), songId);
            try {
                AppDatabase.getInstance().offlinePackageDao().delete(songId);
            } catch (Exception e) {
                Log.w(TAG, "Failed to delete offline package row for " + songId, e);
            }
        }
    }

    public static void eraseAll(@Nullable Context context) {
        synchronized (LOCK) {
            Context appContext = appContext(context);
            File filesDir = filesDir(appContext);
            if (filesDir == null) return;
            eraseAll(packagesRoot(filesDir));
            try {
                AppDatabase.getInstance().offlinePackageDao().deleteAll();
            } catch (Exception e) {
                Log.w(TAG, "Failed to clear offline package rows", e);
            }
        }
    }

    /** Total size of the indexed packages in bytes; 0 when unavailable. */
    public static long totalSize(@Nullable Context context) {
        if (context == null) return 0;
        try {
            return AppDatabase.getInstance().offlinePackageDao().getTotalSize();
        } catch (Exception e) {
            Log.w(TAG, "Failed to read offline package size", e);
            return 0;
        }
    }

    public static int count(@Nullable Context context) {
        if (context == null) return 0;
        try {
            return AppDatabase.getInstance().offlinePackageDao().getCount();
        } catch (Exception e) {
            Log.w(TAG, "Failed to count offline packages", e);
            return 0;
        }
    }

    /** Marks a package as recently played so LRU eviction keeps it longer. */
    public static void markPlayed(@Nullable Context context, @Nullable String songId) {
        if (songId == null || songId.trim().isEmpty()) return;
        synchronized (LOCK) {
            try {
                AppDatabase.getInstance().offlinePackageDao()
                        .setLastPlayedAt(songId, System.currentTimeMillis());
            } catch (Exception e) {
                Log.w(TAG, "Failed to update last played for " + songId, e);
            }
        }
    }

    public static void markPlayedAsync(@Nullable Context context, @Nullable String songId) {
        if (context == null || songId == null) return;
        EXECUTOR.execute(() -> markPlayed(context, songId));
    }

    /**
     * Removes the oldest-played packages until their indexed size fits in the configured limit.
     * 0 or a negative limit means no limit. Runs synchronously; call on a background thread.
     */
    public static int evictToLimit(@Nullable Context context) {
        return evictToLimit(context, Preferences.getOfflineStorageLimitBytes());
    }

    public static int evictToLimit(@Nullable Context context, long limitBytes) {
        if (context == null || limitBytes <= 0) return 0;
        synchronized (LOCK) {
            File filesDir = filesDir(appContext(context));
            if (filesDir == null) return 0;
            return evictLocked(packagesRoot(filesDir), limitBytes);
        }
    }

    /**
     * Picks packages to evict: oldest last-played first, then oldest update time, then song id.
     * Packages never played (lastPlayedAt == 0) go before played ones. Pure, for tests and callers.
     */
    public static List<OfflinePackage> selectForEviction(@Nullable List<OfflinePackage> packages, long limitBytes) {
        List<OfflinePackage> victims = new ArrayList<>();
        if (packages == null || packages.isEmpty() || limitBytes <= 0) return victims;

        long total = 0;
        List<OfflinePackage> sorted = new ArrayList<>();
        for (OfflinePackage item : packages) {
            if (item == null) continue;
            sorted.add(item);
            if (item.getPackageSize() > 0) total += item.getPackageSize();
        }
        if (total <= limitBytes) return victims;

        Collections.sort(sorted, new Comparator<OfflinePackage>() {
            @Override
            public int compare(OfflinePackage a, OfflinePackage b) {
                int byPlayed = Long.compare(a.getLastPlayedAt(), b.getLastPlayedAt());
                if (byPlayed != 0) return byPlayed;
                int byUpdated = Long.compare(a.getUpdatedAt(), b.getUpdatedAt());
                if (byUpdated != 0) return byUpdated;
                return a.getSongId().compareTo(b.getSongId());
            }
        });
        for (OfflinePackage item : sorted) {
            if (total <= limitBytes) break;
            victims.add(item);
            if (item.getPackageSize() > 0) total -= item.getPackageSize();
        }
        return victims;
    }

    private static int evictLocked(File packagesRoot, long limitBytes) {
        if (packagesRoot == null || limitBytes <= 0) return 0;
        try {
            OfflinePackageDao packageDao = AppDatabase.getInstance().offlinePackageDao();
            List<OfflinePackage> victims = selectForEviction(packageDao.getAll(), limitBytes);
            for (OfflinePackage victim : victims) {
                deletePackageDir(packagesRoot, victim.getSongId());
                packageDao.delete(victim.getSongId());
            }
            return victims.size();
        } catch (Exception e) {
            Log.w(TAG, "Failed to evict offline packages", e);
            return 0;
        }
    }

    /** A local id for the package cover, or null when the package has no cover file. */
    @Nullable
    public static String localCoverId(@Nullable Context context, @Nullable String songId) {
        File filesDir = filesDir(appContext(context));
        if (filesDir == null || songId == null) return null;
        String safe = OfflineCoverArt.safeKey(songId);
        if (safe == null) return null;
        File cover = coverFile(packagesRoot(filesDir), songId);
        if (!isUsable(cover)) return null;
        return LOCAL_COVER_PREFIX + safe;
    }

    @Nullable
    public static File getLocalCoverFile(@Nullable Context context, @Nullable String localId) {
        Context appContext = appContext(context);
        File filesDir = filesDir(appContext);
        if (filesDir == null || localId == null || !localId.startsWith(LOCAL_COVER_PREFIX)) return null;
        String key = localId.substring(LOCAL_COVER_PREFIX.length());
        if (key.isEmpty() || !key.equals(OfflineCoverArt.safeKey(key))) return null;
        return new File(new File(packagesRoot(filesDir), key), COVER_FILE);
    }

    public static boolean hasLocalCover(@Nullable Context context, @Nullable String localId) {
        File file = getLocalCoverFile(context, localId);
        return isUsable(file);
    }

    /**
     * The best local cover for a downloaded track: the shared cover when present, otherwise the
     * cover stored inside the track's package.
     */
    @Nullable
    public static String bestLocalCoverId(@Nullable Context context, @Nullable Download download) {
        if (context == null || download == null) return null;
        String existing = download.getOfflineCoverId();
        if (OfflineCoverArt.hasLocalCover(context, existing)) return existing;
        return localCoverId(context, download.getId());
    }

    private static Download metadataSnapshot(Download download) {
        Download copy = new Download(download);
        copy.setPlaylistId(download.getPlaylistId());
        copy.setPlaylistName(download.getPlaylistName());
        copy.setDownloadState(download.getDownloadState());
        copy.setOfflineCoverId(download.getOfflineCoverId());
        // Never persist the stream URL: it can carry server credentials/tokens.
        copy.setDownloadUri(null);
        return copy;
    }

    private static boolean hasLyrics(@Nullable LyricsCache lyrics) {
        if (lyrics == null) return false;
        return hasText(lyrics.getLyrics()) || hasText(lyrics.getStructuredLyrics());
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static boolean isUsable(@Nullable File file) {
        return file != null && file.isFile() && file.length() > 0;
    }

    private static long dirSize(@Nullable File dir) {
        if (dir == null || !dir.isDirectory()) return 0;
        long size = 0;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isFile()) size += file.length();
            }
        }
        return size;
    }

    private static boolean deleteRecursively(@Nullable File file) {
        if (file == null || !file.exists()) return true;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        return file.delete();
    }

    private static boolean writeText(File target, String text) throws Exception {
        File temp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (OutputStream out = new FileOutputStream(temp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return commit(temp, target);
    }

    private static String readText(File source) throws Exception {
        try (InputStream in = new FileInputStream(source)) {
            byte[] data = new byte[(int) source.length()];
            int offset = 0;
            int read;
            while (offset < data.length && (read = in.read(data, offset, data.length - offset)) != -1) {
                offset += read;
            }
            return new String(data, 0, offset, StandardCharsets.UTF_8);
        }
    }

    private static boolean copyFile(File source, File target) throws Exception {
        File temp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (InputStream in = new FileInputStream(source);
             OutputStream out = new FileOutputStream(temp)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
        }
        return commit(temp, target);
    }

    private static boolean commit(File temp, File target) {
        if (!isUsable(temp)) {
            temp.delete();
            return false;
        }
        if (target.exists()) target.delete();
        if (!temp.renameTo(target)) {
            temp.delete();
            return false;
        }
        return true;
    }

    private static Context appContext(@Nullable Context context) {
        if (context == null) return null;
        Context app = context.getApplicationContext();
        return app != null ? app : context;
    }

    @Nullable
    private static File filesDir(@Nullable Context context) {
        if (context == null) return null;
        try {
            return context.getFilesDir();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
