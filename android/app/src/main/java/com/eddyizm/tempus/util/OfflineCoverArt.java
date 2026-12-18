package com.eddyizm.tempus.util;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.Nullable;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.eddyizm.tempus.glide.CustomGlideRequest;
import com.eddyizm.tempus.model.Download;
import com.eddyizm.tempus.repository.DownloadRepository;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Stores one cover image file per cover id under filesDir/offline_covers so downloaded tracks keep
 * their artwork without the server. Cover ids are shared by tracks of the same album.
 */
public final class OfflineCoverArt {
    private static final String TAG = "OfflineCoverArt";
    public static final String LOCAL_PREFIX = "oc_";
    private static final String DIRECTORY = "offline_covers";
    private static final int MAX_KEY_LENGTH = 128;
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    private OfflineCoverArt() {
    }

    private static File directory(Context context) {
        return new File(context.getApplicationContext().getFilesDir(), DIRECTORY);
    }

    private static File writableDirectory(Context context) {
        File dir = directory(context);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /**
     * A file name for a cover id. Ordinary ids stay readable; anything with path separators or
     * other unsafe characters is hashed so an id can never escape the covers directory.
     */
    @Nullable
    public static String safeKey(@Nullable String key) {
        if (key == null) return null;
        String value = key.trim();
        if (value.isEmpty()) return null;
        if (isSafeStoredKey(value)) return value;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder("h_");
            for (byte b : hash) {
                result.append(String.format("%02x", b & 0xff));
            }
            return result.toString();
        } catch (Exception e) {
            Log.w(TAG, "Could not hash cover id", e);
            return null;
        }
    }

    private static boolean isSafeStoredKey(String key) {
        if (key.isEmpty() || key.length() > MAX_KEY_LENGTH) return false;
        if (key.equals(".") || key.equals("..")) return false;
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            boolean safe = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.';
            if (!safe) return false;
        }
        return true;
    }

    @Nullable
    public static String localIdForKey(@Nullable String key) {
        String safe = safeKey(key);
        return safe != null ? LOCAL_PREFIX + safe : null;
    }

    @Nullable
    public static File getLocalCoverFile(@Nullable Context context, @Nullable String localId) {
        if (context == null || localId == null || !localId.startsWith(LOCAL_PREFIX)) return null;
        String key = localId.substring(LOCAL_PREFIX.length());
        if (!isSafeStoredKey(key)) return null;
        return new File(directory(context), key);
    }

    public static boolean hasLocalCover(@Nullable Context context, @Nullable String localId) {
        File file = getLocalCoverFile(context, localId);
        return file != null && file.isFile() && file.length() > 0;
    }

    @Nullable
    public static String findExisting(@Nullable Context context, @Nullable String coverArtId, @Nullable String fallbackKey) {
        if (context == null) return null;
        String key = hasText(coverArtId) ? coverArtId : fallbackKey;
        String localId = localIdForKey(key);
        return hasLocalCover(context, localId) ? localId : null;
    }

    /**
     * Fetches the cover into memory on the calling (background) thread and returns its local id,
     * or null when no server cover and no embedded artwork could be found.
     */
    @Nullable
    public static String ensureCoverSync(Context context,
                                         @Nullable String coverArtId,
                                         @Nullable String fallbackKey,
                                         @Nullable Uri localMediaUri) {
        if (context == null) return null;
        Context appContext = context.getApplicationContext();
        String key = hasText(coverArtId) ? coverArtId : fallbackKey;
        String safe = safeKey(key);
        if (safe == null) return null;
        String localId = LOCAL_PREFIX + safe;
        File target = new File(writableDirectory(appContext), safe);
        if (isUsable(target)) return localId;

        if (hasText(coverArtId)) {
            try {
                String url = CustomGlideRequest.createUrl(coverArtId, Preferences.getImageSize());
                if (downloadViaGlide(appContext, coverArtId, url, target)) return localId;
            } catch (Exception e) {
                Log.w(TAG, "Failed to fetch cover " + coverArtId, e);
            }
        }

        if (localMediaUri != null && extractEmbeddedArtwork(appContext, localMediaUri, target)) {
            return localId;
        }
        return null;
    }

    /** Fetches the cover in the background and stores its local id on the download row. */
    public static void fetchAsync(@Nullable Context context,
                                  @Nullable final String downloadId,
                                  @Nullable final String coverArtId,
                                  @Nullable final Uri localMediaUri) {
        if (context == null || downloadId == null) return;
        final Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            String localId = ensureCoverSync(appContext, coverArtId, downloadId, localMediaUri);
            if (localId == null) return;
            DownloadRepository repository = new DownloadRepository();
            if (!repository.updateOfflineCoverId(downloadId, localId)) {
                // The row was removed while the cover was fetched; drop an unused file.
                repository.deleteOfflineCoverIfUnused(localId);
                return;
            }
            OfflinePackageStore.writeAsync(appContext, downloadId);
        });
    }

    /**
     * Best-effort background prefetch of a finished download's cover: keeps the local offline copy
     * up to date and warms Glide's disk cache under the stable cover key.
     */
    public static void prefetchForDownload(@Nullable Context context, @Nullable final String downloadId) {
        if (context == null || downloadId == null) return;
        final Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                DownloadRepository repository = new DownloadRepository();
                Download download = repository.getDownload(downloadId);
                if (download == null || !hasText(download.getCoverArtId())) return;
                String coverArtId = download.getCoverArtId();
                if (!hasLocalCover(appContext, download.getOfflineCoverId())) {
                    String localId = ensureCoverSync(appContext, coverArtId, downloadId, null);
                    if (localId != null) repository.updateOfflineCoverId(downloadId, localId);
                }
                OfflinePackageStore.writeAsync(appContext, downloadId);
                CustomGlideRequest.prefetchCover(appContext, coverArtId);
            } catch (Exception e) {
                Log.w(TAG, "Failed to prefetch cover for download " + downloadId, e);
            }
        });
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static boolean isUsable(File file) {
        return file.isFile() && file.length() > 0;
    }

    private static boolean downloadViaGlide(Context context, String coverId, String url, File target) {
        File temp = null;
        try {
            File cached = Glide.with(context)
                    .asFile()
                    .load(url)
                    .signature(CustomGlideRequest.coverSignature(coverId))
                    .diskCacheStrategy(DiskCacheStrategy.DATA)
                    .submit()
                    .get(20, TimeUnit.SECONDS);
            if (cached == null || !isUsable(cached)) return false;
            temp = new File(target.getParentFile(), target.getName() + ".tmp");
            try (InputStream in = new FileInputStream(cached);
                 OutputStream out = new FileOutputStream(temp)) {
                copy(in, out);
            }
            return commit(temp, target);
        } catch (Exception e) {
            Log.w(TAG, "Failed to download cover from " + url, e);
            if (temp != null) temp.delete();
            return false;
        }
    }

    private static boolean extractEmbeddedArtwork(Context context, Uri mediaUri, File target) {
        String scheme = mediaUri.getScheme();
        if (!"content".equals(scheme) && !"file".equals(scheme)) return false;
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            if ("content".equals(scheme)) {
                retriever.setDataSource(context, mediaUri);
            } else {
                String path = mediaUri.getPath();
                if (path == null || path.isEmpty()) return false;
                retriever.setDataSource(path);
            }
            byte[] picture = retriever.getEmbeddedPicture();
            if (picture == null || picture.length == 0) return false;
            File temp = new File(target.getParentFile(), target.getName() + ".tmp");
            try (OutputStream out = new FileOutputStream(temp)) {
                out.write(picture);
            }
            return commit(temp, target);
        } catch (Exception e) {
            Log.d(TAG, "No embedded artwork available from " + mediaUri, e);
            return false;
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
    }

    private static void copy(InputStream in, OutputStream out) throws Exception {
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
    }

    private static boolean commit(File temp, File target) {
        if (!isUsable(temp)) {
            temp.delete();
            return false;
        }
        if (isUsable(target)) {
            temp.delete();
            return true;
        }
        if (target.exists()) target.delete();
        if (!temp.renameTo(target)) {
            temp.delete();
            return false;
        }
        return true;
    }

    public static void deleteLocalCover(@Nullable Context context, @Nullable String localId) {
        File file = getLocalCoverFile(context, localId);
        if (file != null && file.exists()) file.delete();
    }

    public static void eraseAll(@Nullable Context context) {
        if (context == null) return;
        File[] files = directory(context).listFiles();
        if (files == null) return;
        for (File file : files) {
            file.delete();
        }
    }
}
