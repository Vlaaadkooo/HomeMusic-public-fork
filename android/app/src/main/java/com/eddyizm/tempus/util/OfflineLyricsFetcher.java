package com.eddyizm.tempus.util;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.Nullable;

import com.eddyizm.tempus.App;
import com.eddyizm.tempus.database.AppDatabase;
import com.eddyizm.tempus.homemusic.HubTracks;
import com.eddyizm.tempus.model.Download;
import com.eddyizm.tempus.model.LyricsCache;
import com.eddyizm.tempus.subsonic.Subsonic;
import com.eddyizm.tempus.subsonic.base.ApiResponse;
import com.eddyizm.tempus.subsonic.models.Child;
import com.eddyizm.tempus.subsonic.models.Lyrics;
import com.eddyizm.tempus.subsonic.models.LyricsList;
import com.google.gson.Gson;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.Set;

import retrofit2.Response;

/**
 * Fetches lyrics when a track finishes downloading and stores them in Room plus the offline package.
 * Prefers Subsonic songLyrics (or legacy getLyrics) and falls back to embedded audio tags.
 */
public final class OfflineLyricsFetcher {
    private static final String TAG = "OfflineLyricsFetcher";
    private static final Gson GSON = new Gson();
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Set<String> PENDING = ConcurrentHashMap.newKeySet();

    private OfflineLyricsFetcher() {
    }

    public static void fetchAsync(@Nullable Context context, @Nullable Child song, @Nullable Uri localUri) {
        if (context == null || song == null || isEmpty(song.getId())) return;
        String songId = song.getId();
        if (!PENDING.add(songId)) return;
        Context appContext = appContext(context);
        EXECUTOR.execute(() -> {
            try {
                fetchSync(appContext, songId, song, localUri, null);
            } finally {
                PENDING.remove(songId);
            }
        });
    }

    public static void fetchAsync(@Nullable Context context, @Nullable String songId, @Nullable File localFile) {
        if (context == null || isEmpty(songId)) return;
        if (!PENDING.add(songId)) return;
        Context appContext = appContext(context);
        EXECUTOR.execute(() -> {
            try {
                fetchSync(appContext, songId, null, null, localFile);
            } finally {
                PENDING.remove(songId);
            }
        });
    }

    private static void fetchSync(Context context,
                                  String songId,
                                  @Nullable Child knownSong,
                                  @Nullable Uri localUri,
                                  @Nullable File localFile) {
        try {
            AppDatabase database = AppDatabase.getInstance();
            LyricsCache existing = database.lyricsDao().getOne(songId);
            if (hasLyrics(existing)) {
                OfflinePackageStore.writeSync(context, songId);
                return;
            }

            Child song = knownSong;
            if (song == null) {
                Download download = database.downloadDao().getOne(songId);
                for (int attempt = 0; download == null && attempt < 20; attempt++) {
                    try {
                        Thread.sleep(25);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    download = database.downloadDao().getOne(songId);
                }
                song = download;
            }

            LyricsPayload payload = null;
            if (!NetworkUtil.isOffline() && !HubTracks.isHub(songId)) {
                payload = fetchFromServer(songId, song);
            }

            if (payload != null) {
                LyricsCache cache = buildCache(songId, song, payload, System.currentTimeMillis());
                storeAndWritePackage(context, database, cache);
                return;
            }

            String embedded = readEmbeddedLyrics(context, localUri, localFile);
            if (hasText(embedded)) {
                LyricsCache cache = buildTextCache(songId, song, embedded, System.currentTimeMillis());
                storeAndWritePackage(context, database, cache);
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to fetch lyrics for " + songId, e);
        }
    }

    @Nullable
    private static LyricsPayload fetchFromServer(String songId, @Nullable Child song) {
        try {
            Subsonic client = App.getSubsonicClientInstance(false);
            if (client == null) return null;

            if (OpenSubsonicExtensionsUtil.isSongLyricsExtensionAvailable()) {
                Response<ApiResponse> response = client.getOpenClient().getLyricsBySongId(songId).execute();
                if (response.isSuccessful() && response.body() != null) {
                    LyricsList list = response.body().getSubsonicResponse().getLyricsList();
                    if (hasStructuredLyrics(list)) {
                        return LyricsPayload.structured(list);
                    }
                }
            }

            String artist = song != null ? song.getArtist() : null;
            String title = song != null ? song.getTitle() : null;
            if (isEmpty(artist) || isEmpty(title)) return null;

            Response<ApiResponse> response = client.getMediaRetrievalClient().getLyrics(artist, title).execute();
            if (response.isSuccessful() && response.body() != null) {
                Lyrics lyrics = response.body().getSubsonicResponse().getLyrics();
                if (lyrics != null && hasText(lyrics.getValue())) {
                    return LyricsPayload.text(lyrics.getValue());
                }
            }
        } catch (Exception e) {
            Log.d(TAG, "Lyrics request failed for " + songId, e);
        }
        return null;
    }

    @Nullable
    private static String readEmbeddedLyrics(Context context,
                                             @Nullable Uri localUri,
                                             @Nullable File localFile) {
        InputStream input = null;
        try {
            if (localFile != null && localFile.isFile()) {
                input = new FileInputStream(localFile);
            } else if (localUri != null) {
                if ("file".equalsIgnoreCase(localUri.getScheme())) {
                    String path = localUri.getPath();
                    if (path != null) input = new FileInputStream(path);
                } else {
                    input = context.getContentResolver().openInputStream(localUri);
                }
            }
            if (input == null) return null;
            try (InputStream stream = input) {
                return EmbeddedLyricsReader.read(stream);
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static void storeAndWritePackage(Context context, AppDatabase database, LyricsCache cache) {
        database.lyricsDao().insert(cache);
        if (!OfflinePackageStore.writeSync(context, cache.getSongId())) {
            OfflinePackageStore.writeAsync(context, cache.getSongId());
        }
    }

    static LyricsCache buildCache(String songId, @Nullable Child song, LyricsPayload payload, long now) {
        LyricsCache cache = new LyricsCache(songId);
        cache.setArtist(song != null ? song.getArtist() : null);
        cache.setTitle(song != null ? song.getTitle() : null);
        cache.setUpdatedAt(now);
        if (payload.structured != null) {
            cache.setStructuredLyrics(GSON.toJson(payload.structured));
            cache.setLyrics(null);
        } else {
            cache.setLyrics(payload.text);
            cache.setStructuredLyrics(null);
        }
        return cache;
    }

    static LyricsCache buildTextCache(String songId, @Nullable Child song, String lyrics, long now) {
        return buildCache(songId, song, LyricsPayload.text(lyrics), now);
    }

    static boolean hasStructuredLyrics(@Nullable LyricsList lyricsList) {
        return lyricsList != null
                && lyricsList.getStructuredLyrics() != null
                && !lyricsList.getStructuredLyrics().isEmpty()
                && lyricsList.getStructuredLyrics().get(0) != null
                && lyricsList.getStructuredLyrics().get(0).getLine() != null
                && !lyricsList.getStructuredLyrics().get(0).getLine().isEmpty();
    }

    private static boolean hasLyrics(@Nullable LyricsCache lyrics) {
        return lyrics != null && (hasText(lyrics.getLyrics()) || hasText(lyrics.getStructuredLyrics()));
    }

    private static boolean hasText(@Nullable String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static boolean isEmpty(@Nullable String value) {
        return value == null || value.trim().isEmpty();
    }

    private static Context appContext(Context context) {
        Context app = context.getApplicationContext();
        return app != null ? app : context;
    }

    static final class LyricsPayload {
        @Nullable
        final String text;
        @Nullable
        final LyricsList structured;

        private LyricsPayload(@Nullable String text, @Nullable LyricsList structured) {
            this.text = text;
            this.structured = structured;
        }

        static LyricsPayload text(String text) {
            return new LyricsPayload(text, null);
        }

        static LyricsPayload structured(LyricsList structured) {
            return new LyricsPayload(null, structured);
        }
    }
}
