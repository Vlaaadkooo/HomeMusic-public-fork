package com.eddyizm.tempus.util;

import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Looper;
import android.os.SystemClock;

import androidx.documentfile.provider.DocumentFile;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.eddyizm.tempus.App;
import com.eddyizm.tempus.subsonic.models.Child;
import com.eddyizm.tempus.subsonic.models.PodcastEpisode;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

public class ExternalAudioReader {

    private static final Map<String, DocumentFile> cache = new ConcurrentHashMap<>();
    private static final Map<String, Uri> downloadedIds = new ConcurrentHashMap<>();
    private static final Object LOCK = new Object();
    private static final ExecutorService REFRESH_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final MutableLiveData<Long> refreshEvents = new MutableLiveData<>();

    private static volatile String cachedDirUri;
    private static volatile boolean refreshInProgress = false;
    private static volatile boolean refreshQueued = false;

    private static final Pattern UNSAFE_FILE_NAME_CHARS = Pattern.compile("[\\/:*?\\\"<>|]");
    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");

    private static String sanitizeFileName(String name) {
        String sanitized = UNSAFE_FILE_NAME_CHARS.matcher(name).replaceAll("_");
        sanitized = WHITESPACE_RUN.matcher(sanitized).replaceAll(" ").trim();
        return sanitized;
    }

    private static String normalizeForComparison(String name) {
        return ExternalAudioMatch.normalize(sanitizeFileName(name));
    }

    public static void ensureCache() {
        String uriString = Preferences.getDownloadDirectoryUri();
        if (uriString == null) {
            synchronized (LOCK) {
                cache.clear();
                downloadedIds.clear();
                cachedDirUri = null;
            }
            ExternalDownloadMetadataStore.clear();
            return;
        }

        if (uriString.equals(cachedDirUri)) {
            return;
        }

        boolean runSynchronously = false;
        synchronized (LOCK) {
            if (refreshInProgress) {
                return;
            }

            if (Looper.myLooper() == Looper.getMainLooper()) {
                scheduleRefreshLocked();
                return;
            }

            refreshInProgress = true;
            runSynchronously = true;
        }

        if (runSynchronously) {
            try {
                rebuildCache();
            } finally {
                onRefreshFinished();
            }
        }
    }

    public static void refreshCache() {
        refreshCacheAsync();
    }

    public static void refreshCacheAsync() {
        synchronized (LOCK) {
            String selectedUri = Preferences.getDownloadDirectoryUri();
            if (!java.util.Objects.equals(cachedDirUri, selectedUri)) {
                cache.clear();
                downloadedIds.clear();
            }
            cachedDirUri = null;
        }
        requestRefresh();
    }

    public static LiveData<Long> getRefreshEvents() {
        return refreshEvents;
    }

    private static String buildKey(String artist, String title, String album) {
        String name = artist != null && !artist.isEmpty() ? artist + " - " + title : title;
        if (album != null && !album.isEmpty()) name += " (" + album + ")";
        return normalizeForComparison(name);
    }

    private static Uri findUri(String artist, String title, String album) {
        ensureCache();
        if (cachedDirUri == null && cache.isEmpty()) return null;

        DocumentFile file = cache.get(buildKey(artist, title, album));
        if (file == null) file = cache.get(buildKey(artist, title, null));
        if (file == null) file = cache.get(buildKey(null, title, null));
        return file != null && file.exists() ? file.getUri() : null;
    }

    public static Uri getUri(Child media) {
        if (media != null) {
            ensureCache();
            Uri indexedUri = downloadedIds.get(media.getId());
            if (indexedUri != null) {
                DocumentFile file = DocumentFile.fromSingleUri(App.getContext(), indexedUri);
                if (file != null && file.exists()) return indexedUri;
            }
        }
        if (media == null) return null;
        return findUri(media.getArtist(), media.getTitle(), media.getAlbum());
    }

    public static Uri getUri(PodcastEpisode episode) {
        return findUri(episode.getArtist(), episode.getTitle(), episode.getAlbum());
    }

    public static synchronized void removeMetadata(Child media) {
        if (media == null) {
            return;
        }

        String key = buildKey(media.getArtist(), media.getTitle(), media.getAlbum());
        cache.remove(key);
        ExternalDownloadMetadataStore.remove(key);
    }

    public static boolean delete(Child media) {
        ensureCache();
        if (cachedDirUri == null) return false;

        String key = buildKey(media.getArtist(), media.getTitle(), media.getAlbum());
        DocumentFile file = cache.get(key);
        if (file == null) file = cache.get(buildKey(media.getArtist(), media.getTitle(), null));
        if (file == null) file = cache.get(buildKey(null, media.getTitle(), null));
        if (file == null || !file.exists()) return false;

        String fileUri = file.getUri().toString();
        if (!file.delete()) return false;

        cache.remove(key);
        ExternalDownloadMetadataStore.remove(key);
        new com.eddyizm.tempus.repository.DownloadRepository().deleteByDownloadUri(fileUri);
        refreshCacheAsync();
        return true;
    }

    private static void requestRefresh() {
        synchronized (LOCK) {
            scheduleRefreshLocked();
        }
    }

    private static void scheduleRefreshLocked() {
        if (refreshInProgress) {
            refreshQueued = true;
            return;
        }

        refreshInProgress = true;
        REFRESH_EXECUTOR.execute(() -> {
            try {
                rebuildCache();
            } finally {
                onRefreshFinished();
            }
        });
    }

    private static void rebuildCache() {
        String uriString = Preferences.getDownloadDirectoryUri();
        if (uriString == null) {
            synchronized (LOCK) {
                cache.clear();
                downloadedIds.clear();
                cachedDirUri = null;
            }
            ExternalDownloadMetadataStore.clear();
            return;
        }

        DocumentFile directory = DocumentFile.fromTreeUri(App.getContext(), Uri.parse(uriString));
        if (directory == null || !directory.canRead()) {
            return;
        }
        Set<String> availableUris = new HashSet<>();
        Map<String, DocumentFile> newEntries = new HashMap<>();
        Set<String> ambiguousKeys = new HashSet<>();

        for (DocumentFile file : directory.listFiles()) {
            if (file == null || file.isDirectory()) continue;
            String existing = file.getName();
            if (existing == null) continue;

            String base = ExternalAudioMatch.stripLastExtension(existing);
            String key = normalizeForComparison(base);
            addUniqueEntry(newEntries, ambiguousKeys, key, file);
            availableUris.add(file.getUri().toString());
            AudioMatchMetadata fileNameMetadata = ExternalAudioMatch.fromFileName(existing);
            if (fileNameMetadata.getTitle() != null) {
                addUniqueEntry(newEntries, ambiguousKeys,
                        buildKey(fileNameMetadata.getArtist(), fileNameMetadata.getTitle(), fileNameMetadata.getAlbum()), file);
                addUniqueEntry(newEntries, ambiguousKeys,
                        buildKey(fileNameMetadata.getArtist(), fileNameMetadata.getTitle(), null), file);
                addUniqueEntry(newEntries, ambiguousKeys,
                        buildKey(null, fileNameMetadata.getTitle(), null), file);
            }

            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(App.getContext(), file.getUri());
                String title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
                String artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
                String album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
                if (title != null && !title.trim().isEmpty()) {
                    addUniqueEntry(newEntries, ambiguousKeys, buildKey(artist, title, album), file);
                    addUniqueEntry(newEntries, ambiguousKeys, buildKey(artist, title, null), file);
                    addUniqueEntry(newEntries, ambiguousKeys, buildKey(null, title, null), file);
                }
            } catch (Exception ignored) {
            } finally {
                try {
                    retriever.release();
                } catch (Exception ignored) {
                }
            }
        }

        Map<String, Uri> newDownloadedIds = new HashMap<>();
        try {
            for (com.eddyizm.tempus.model.Download download :
                    new com.eddyizm.tempus.repository.DownloadRepository().getAllDownloads()) {
                String uri = download.getDownloadUri();
                if (uri != null && availableUris.contains(uri)) {
                    newDownloadedIds.put(download.getId(), Uri.parse(uri));
                }
            }
        } catch (Exception ignored) {
        }

        synchronized (LOCK) {
            for (String key : ambiguousKeys) newEntries.remove(key);
            cache.clear();
            cache.putAll(newEntries);
            downloadedIds.clear();
            downloadedIds.putAll(newDownloadedIds);
            cachedDirUri = uriString;
        }
    }

    private static void addUniqueEntry(Map<String, DocumentFile> entries, Set<String> ambiguous, String key, DocumentFile file) {
        if (key == null || key.isEmpty() || ambiguous.contains(key)) return;
        DocumentFile current = entries.get(key);
        if (current == null) {
            entries.put(key, file);
        } else if (!current.getUri().equals(file.getUri())) {
            entries.remove(key);
            ambiguous.add(key);
        }
    }

    private static void onRefreshFinished() {
        boolean runAgain;
        synchronized (LOCK) {
            refreshInProgress = false;
            runAgain = refreshQueued;
            refreshQueued = false;
        }

        refreshEvents.postValue(SystemClock.elapsedRealtime());

        if (runAgain) {
            requestRefresh();
        }
    }
}
