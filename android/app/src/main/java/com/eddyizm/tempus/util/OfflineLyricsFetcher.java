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
import com.eddyizm.tempus.repository.LyricsRepository;
import com.eddyizm.tempus.subsonic.Subsonic;
import com.eddyizm.tempus.subsonic.base.ApiResponse;
import com.eddyizm.tempus.subsonic.models.Child;
import com.eddyizm.tempus.subsonic.models.Lyrics;
import com.eddyizm.tempus.subsonic.models.LyricsList;
import com.eddyizm.tempus.subsonic.models.Line;
import com.eddyizm.tempus.subsonic.models.StructuredLyrics;
import com.eddyizm.tempus.util.OpenSubsonicExtensionsUtil;
import com.eddyizm.tempus.util.Preferences;
import com.google.gson.Gson;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import retrofit2.Response;

/**
 * Unified lyrics fetcher. Priority:
 * 1. Room / offline package cache by song id (and a secondary normalized artist/title lookup).
 * 2. OpenSubsonic getLyricsBySongId / legacy getLyrics (only when online and the track is not hub:/local).
 * 3. LRCLIB public API fallback (no tokens).
 * 4. Embedded audio tags for downloaded local files.
 *
 * Forced offline mode blocks all network access. Server-unreachable but internet-alive allows LRCLIB.
 */
public final class OfflineLyricsFetcher {
    private static final String TAG = "OfflineLyricsFetcher";
    private static final Gson GSON = new Gson();
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Set<String> PENDING = ConcurrentHashMap.newKeySet();

    private static final Pattern LRC_TAG = Pattern.compile("\\[(\\d{1,2}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]");
    private static final Pattern OFFSET_TAG = Pattern.compile("^\\s*\\[offset:\\s*([+-]?\\d+)\\s*\\]\\s*$", Pattern.CASE_INSENSITIVE);

    private OfflineLyricsFetcher() {
    }

    /** Pure decision helper: may we try the Navidrome/OpenSubsonic lyrics endpoints? */
    public static boolean canFetchFromServer(boolean forcedOffline, boolean serverOffline, boolean hub, boolean local) {
        return !forcedOffline && !hub && !local && !serverOffline;
    }

    /** Pure decision helper: may we try the public LRCLIB API? */
    public static boolean canUseLrclib(boolean forcedOffline, boolean hasInternet, boolean hub) {
        return canUseLrclib(forcedOffline, hasInternet, hub, !hub);
    }

    /** Pure decision helper: may we try the public LRCLIB API for a track with known metadata? */
    public static boolean canUseLrclib(boolean forcedOffline, boolean hasInternet, boolean hub, boolean hasMetadata) {
        if (forcedOffline || !hasInternet) return false;
        if (hub && !hasMetadata) return false;
        return true;
    }

    public enum FetchResult { FOUND, NOT_FOUND, ERROR, OFFLINE }

    public static void fetchAsync(@Nullable Context context, @Nullable Child song, @Nullable Uri localUri) {
        fetchAsync(context, song, localUri, (FetchCallback) null);
    }

    public static void fetchAsync(@Nullable Context context, @Nullable Child song, @Nullable Uri localUri, @Nullable Runnable onComplete) {
        fetchAsync(context, song, localUri, (FetchCallback) (result -> {
            if (onComplete != null) onComplete.run();
        }));
    }

    public static void fetchAsync(@Nullable Context context, @Nullable Child song, @Nullable Uri localUri, @Nullable FetchCallback onComplete) {
        fetchAsync(context, song, localUri, false, onComplete);
    }

    public static void fetchAsync(@Nullable Context context, @Nullable Child song, @Nullable Uri localUri, boolean bypassCache, @Nullable FetchCallback onComplete) {
        if (context == null || song == null || isEmpty(song.getId())) {
            if (onComplete != null) onComplete.onComplete(FetchResult.NOT_FOUND);
            return;
        }
        String songId = song.getId();
        // Do not drop a later request that carries better metadata: always schedule it.
        Context appContext = appContext(context);
        EXECUTOR.execute(() -> {
            FetchResult result = FetchResult.NOT_FOUND;
            try {
                result = fetchSync(appContext, songId, song, localUri, null, bypassCache);
            } catch (Exception e) {
                result = FetchResult.ERROR;
            } finally {
                if (onComplete != null) {
                    try {
                        onComplete.onComplete(result);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    public interface FetchCallback {
        void onComplete(FetchResult result);
    }

    public static void fetchAsync(@Nullable Context context, @Nullable String songId, @Nullable File localFile) {
        fetchAsync(context, songId, localFile, null);
    }

    public static void fetchAsync(@Nullable Context context, @Nullable String songId, @Nullable File localFile, @Nullable Runnable onComplete) {
        if (context == null || isEmpty(songId)) {
            if (onComplete != null) onComplete.run();
            return;
        }
        Context appContext = appContext(context);
        EXECUTOR.execute(() -> {
            try {
                fetchSync(appContext, songId, null, null, localFile);
            } finally {
                if (onComplete != null) {
                    try {
                        onComplete.run();
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    static FetchResult fetchSync(Context context,
                                  String songId,
                                  @Nullable Child knownSong,
                                  @Nullable Uri localUri,
                                  @Nullable File localFile) {
        return fetchSync(context, songId, knownSong, localUri, localFile, false);
    }

    static FetchResult fetchSync(Context context,
                                  String songId,
                                  @Nullable Child knownSong,
                                  @Nullable Uri localUri,
                                  @Nullable File localFile,
                                  boolean bypassCache) {
        boolean[] networkError = {false};
        try {
            AppDatabase database = AppDatabase.getInstance();
            LyricsCache existing = bypassCache ? null : database.lyricsDao().getOne(songId);
            Child song = knownSong;

            if (song == null && localFile == null && localUri == null) {
                // Resolve song lazily only when needed; cheap enough for cache lookup by artist/title.
            }

            // Secondary lookup by normalized artist/title when no direct cache hit.
            if (existing == null && !bypassCache) {
                if (song == null) {
                    Download download = database.downloadDao().getOne(songId);
                    for (int attempt = 0; download == null && attempt < 20; attempt++) {
                        try {
                            Thread.sleep(25);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return FetchResult.ERROR;
                        }
                        download = database.downloadDao().getOne(songId);
                    }
                    song = download;
                }
                if (song != null && !isEmpty(song.getArtist()) && !isEmpty(song.getTitle())) {
                    LyricsCache secondary = database.lyricsDao().getByArtistTitle(song.getArtist(), song.getTitle());
                    if (secondary != null) {
                        // Cache under the current song id without a schema change.
                        if (!songId.equals(secondary.getSongId())) {
                            secondary.setSongId(songId);
                            secondary.setUpdatedAt(System.currentTimeMillis());
                            database.lyricsDao().insert(secondary);
                        }
                        existing = secondary;
                    }
                }
            }

            if (hasLyrics(existing)) {
                OfflinePackageStore.writeSync(context, songId);
                return FetchResult.FOUND;
            }

            if (song == null) {
                Download download = database.downloadDao().getOne(songId);
                for (int attempt = 0; download == null && attempt < 20; attempt++) {
                    try {
                        Thread.sleep(25);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return FetchResult.ERROR;
                    }
                    download = database.downloadDao().getOne(songId);
                }
                song = download;
            }

            LyricsPayload payload = null;
            boolean forcedOffline = Preferences.isForcedOfflineActive();
            boolean hub = HubTracks.isHub(songId);
            boolean local = (localUri != null || localFile != null);

            boolean hasMetadata = song != null && !isEmpty(song.getTitle()) && !isEmpty(song.getArtist());

            // b) OpenSubsonic / legacy server lyrics (online server required).
            if (payload == null && !forcedOffline && !hub && !local && !NetworkUtil.isOffline() && OfflineLyricsFetcher.canFetchFromServer(forcedOffline, NetworkUtil.isOffline(), hub, local)) {
                payload = fetchFromServer(songId, song, networkError);
            }

            // c) LRCLIB public API (internet required; allowed for hub tracks with metadata).
            if (payload == null && !forcedOffline && NetworkUtil.hasInternet() && canUseLrclib(forcedOffline, NetworkUtil.hasInternet(), hub, hasMetadata)) {
                String artist = song != null ? song.getArtist() : null;
                String title = song != null ? song.getTitle() : null;
                String album = song != null ? song.getAlbum() : null;
                Integer duration = song != null ? song.getDuration() : null;
                payload = fetchFromLrclib(artist, title, album, duration, networkError);
            }

            // d) Embedded tags for local files.
            if (payload == null) {
                String embedded = readEmbeddedLyrics(context, localUri, localFile);
                if (hasText(embedded)) {
                    LyricsList parsed = parseLrc(embedded);
                    if (parsed != null) {
                        payload = LyricsPayload.structured(parsed);
                    } else {
                        payload = LyricsPayload.text(embedded);
                    }
                }
            }

            if (payload != null) {
                LyricsCache cache = buildCache(songId, song, payload, System.currentTimeMillis());
                storeAndWritePackage(context, database, cache);
                return FetchResult.FOUND;
            }
            if (forcedOffline || !NetworkUtil.hasInternet()) {
                return FetchResult.OFFLINE;
            }
            if (networkError[0]) {
                return FetchResult.ERROR;
            }
            return FetchResult.NOT_FOUND;
        } catch (Exception e) {
            Log.w(TAG, "Failed to fetch lyrics for " + songId, e);
            return FetchResult.ERROR;
        }
    }

    @Nullable
    private static LyricsPayload fetchFromServer(String songId, @Nullable Child song, boolean[] errorFlag) {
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
                    LyricsList parsed = parseLrc(lyrics.getValue());
                    if (parsed != null) {
                        return LyricsPayload.structured(parsed);
                    }
                    return LyricsPayload.text(lyrics.getValue());
                }
            }
        } catch (Exception e) {
            Log.d(TAG, "Lyrics request failed for " + songId, e);
            if (errorFlag != null) errorFlag[0] = true;
        }
        return null;
    }

    @Nullable
    private static LyricsPayload fetchFromLrclib(String artist, String title, String album, Integer durationSeconds) {
        return fetchFromLrclib(artist, title, album, durationSeconds, null);
    }

    public static List<LrclibTrack> searchLrclibCandidates(@Nullable String artist, @Nullable String title, @Nullable String album, @Nullable Integer durationSeconds) {
        List<LrclibTrack> out = new ArrayList<>();
        if (isEmpty(title)) return out;
        try {
            StringBuilder url = new StringBuilder("https://lrclib.net/api/search?");
            url.append("track_name=").append(URLEncoder.encode(title, "UTF-8"));
            if (!isEmpty(artist)) url.append("&artist_name=").append(URLEncoder.encode(artist, "UTF-8"));
            if (!isEmpty(album)) url.append("&album_name=").append(URLEncoder.encode(album, "UTF-8"));
            if (durationSeconds != null && durationSeconds > 0) url.append("&duration=").append(durationSeconds);
            out.addAll(fetchLrclibArray(url.toString()));
            if (!isEmpty(artist)) {
                String fallbackUrl = "https://lrclib.net/api/search?track_name=" + URLEncoder.encode(title, "UTF-8");
                for (LrclibTrack t : fetchLrclibArray(fallbackUrl)) {
                    boolean dup = false;
                    for (LrclibTrack e : out) {
                        if (e != null && t != null && e.id == t.id && e.id != 0) { dup = true; break; }
                    }
                    if (!dup) out.add(t);
                }
            }
        } catch (Exception ignored) {
        }
        LrclibTrack ovh = fetchFromLyricsOvh(artist, title);
        if (ovh != null) out.add(ovh);
        return out;
    }

    private static List<LrclibTrack> fetchLrclibArray(String url) {
        List<LrclibTrack> out = new ArrayList<>();
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setRequestProperty("User-Agent", "HomeMusic/1.0");
            if (conn.getResponseCode() == 200) {
                BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) sb.append(line).append('\n');
                reader.close();
                LrclibTrack[] arr = GSON.fromJson(sb.toString(), LrclibTrack[].class);
                if (arr != null) out.addAll(Arrays.asList(arr));
            }
            conn.disconnect();
        } catch (Exception ignored) {
        }
        return out;
    }

    public static boolean applyLrclibCandidate(@Nullable Context context, @Nullable String songId, @Nullable Child song, @Nullable LrclibTrack track) {
        if (context == null || isEmpty(songId) || track == null) return false;
        LyricsPayload payload = payloadFromLrclibTrack(track);
        if (payload == null) return false;
        LyricsCache cache = buildCache(songId, song, payload, System.currentTimeMillis());
        storeAndWritePackage(appContext(context), AppDatabase.getInstance(), cache);
        return true;
    }

    @Nullable
    public static LyricsPayload payloadFromLrclibTrack(@Nullable LrclibTrack chosen) {
        if (chosen == null) return null;
        if (chosen.instrumental && !hasText(chosen.syncedLyrics) && !hasText(chosen.plainLyrics)) return null;
        if (hasText(chosen.syncedLyrics)) {
            LyricsList parsed = parseLrc(chosen.syncedLyrics);
            if (parsed != null) return LyricsPayload.structured(parsed);
            return LyricsPayload.text(chosen.syncedLyrics);
        }
        if (hasText(chosen.plainLyrics)) return LyricsPayload.text(chosen.plainLyrics);
        return null;
    }

    @Nullable
    private static LyricsPayload fetchFromLrclib(String artist, String title, String album, Integer durationSeconds, boolean[] errorFlag) {
        if (isEmpty(title)) return null;
        try {
            StringBuilder url = new StringBuilder("https://lrclib.net/api/search?");
            url.append("track_name=").append(URLEncoder.encode(title, "UTF-8"));
            if (!isEmpty(artist)) url.append("&artist_name=").append(URLEncoder.encode(artist, "UTF-8"));
            if (!isEmpty(album)) url.append("&album_name=").append(URLEncoder.encode(album, "UTF-8"));
            if (durationSeconds != null && durationSeconds > 0) url.append("&duration=").append(durationSeconds);

            HttpURLConnection conn = (HttpURLConnection) new URL(url.toString()).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setRequestProperty("User-Agent", "HomeMusic/1.0");
            int code = conn.getResponseCode();
            if (code != 200) {
                conn.disconnect();
                if (code != 404 && errorFlag != null) errorFlag[0] = true;
                return null;
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line).append('\n');
            reader.close();
            conn.disconnect();

            LrclibTrack[] arr = GSON.fromJson(sb.toString(), LrclibTrack[].class);
            List<LrclibTrack> candidates = (arr == null) ? null : Arrays.asList(arr);
            LrclibTrack chosen = chooseBest(candidates, title, artist, album, durationSeconds);
            if (chosen == null && !isEmpty(artist)) {
                // Soft fallback: retry with title only, merging candidates.
                try {
                    String fallbackUrl = "https://lrclib.net/api/search?track_name=" + URLEncoder.encode(title, "UTF-8");
                    HttpURLConnection c2 = (HttpURLConnection) new URL(fallbackUrl).openConnection();
                    c2.setRequestMethod("GET");
                    c2.setConnectTimeout(4000);
                    c2.setReadTimeout(4000);
                    c2.setRequestProperty("User-Agent", "HomeMusic/1.0");
                    if (c2.getResponseCode() == 200) {
                        BufferedReader r2 = new BufferedReader(new InputStreamReader(c2.getInputStream(), StandardCharsets.UTF_8));
                        StringBuilder sb2 = new StringBuilder();
                        String ln;
                        while ((ln = r2.readLine()) != null) sb2.append(ln).append('\n');
                        r2.close();
                        LrclibTrack[] arr2 = GSON.fromJson(sb2.toString(), LrclibTrack[].class);
                        if (arr2 != null) {
                            List<LrclibTrack> merged = new ArrayList<>();
                            if (candidates != null) merged.addAll(candidates);
                            merged.addAll(Arrays.asList(arr2));
                            chosen = chooseBest(merged, title, artist, album, durationSeconds);
                        }
                    }
                    c2.disconnect();
                } catch (Exception e) {
                    if (errorFlag != null) errorFlag[0] = true;
                }
            }
            if (chosen == null) {
                chosen = fetchFromLyricsOvh(artist, title);
            }
            if (chosen == null) return null;
            if (chosen.instrumental && !hasText(chosen.syncedLyrics) && !hasText(chosen.plainLyrics)) {
                return null;
            }
            if (hasText(chosen.syncedLyrics)) {
                LyricsList parsed = parseLrc(chosen.syncedLyrics);
                if (parsed != null) {
                    return LyricsPayload.structured(parsed);
                }
                return LyricsPayload.text(chosen.syncedLyrics);
            }
            if (hasText(chosen.plainLyrics)) {
                return LyricsPayload.text(chosen.plainLyrics);
            }
            return null;
        } catch (Exception e) {
            Log.d(TAG, "LRCLIB request failed", e);
            if (errorFlag != null) errorFlag[0] = true;
            return null;
        }
    }

    public static LyricsList parseLrc(@Nullable String text) {
        if (text == null || text.trim().isEmpty()) return null;

        // First pass: detect any offset directive.
        int offsetMs = 0;
        for (String raw : text.split("\\r?\\n")) {
            Matcher om = OFFSET_TAG.matcher(raw);
            if (om.matches()) {
                try {
                    offsetMs = Integer.parseInt(om.group(1));
                } catch (NumberFormatException ignored) {
                }
            }
        }

        List<Line> lines = new ArrayList<>();
        boolean hasTimestamp = false;
        for (String raw : text.split("\\r?\\n")) {
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) continue;
            if (OFFSET_TAG.matcher(trimmed).matches()) continue;

            Matcher m = LRC_TAG.matcher(trimmed);
            List<Integer> starts = new ArrayList<>();
            int lastEnd = 0;
            while (m.find()) {
                hasTimestamp = true;
                int mm = Integer.parseInt(m.group(1));
                int ss = Integer.parseInt(m.group(2));
                String frac = m.group(3);
                int ms = 0;
                if (frac != null) {
                    if (frac.length() == 1) ms = Integer.parseInt(frac) * 100;
                    else if (frac.length() == 2) ms = Integer.parseInt(frac) * 10;
                    else if (frac.length() == 3) ms = Integer.parseInt(frac);
                }
                int start = mm * 60000 + ss * 1000 + ms + offsetMs;
                if (start < 0) start = 0;
                starts.add(start);
                lastEnd = m.end();
            }
            if (starts.isEmpty()) continue;
            String content = trimmed.substring(lastEnd).trim();
            for (int s : starts) {
                Line line = new Line();
                line.setStart(s);
                line.value = content;
                lines.add(line);
            }
        }

        if (!hasTimestamp || lines.isEmpty()) return null;

        StructuredLyrics sl = new StructuredLyrics();
        sl.setDisplayArtist(null);
        sl.setDisplayTitle(null);
        sl.setLang(null);
        sl.setOffset(offsetMs);
        sl.setSynced(true);
        sl.setLine(lines);

        LyricsList list = new LyricsList();
        list.setStructuredLyrics(Arrays.asList(sl));
        return list;
    }

    public static LrclibTrack chooseBest(@Nullable List<LrclibTrack> candidates,
                                          @Nullable String trackName,
                                          @Nullable String artistName,
                                          @Nullable String albumName,
                                          @Nullable Integer durationSeconds) {
        if (candidates == null || candidates.isEmpty()) return null;
        LrclibTrack best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (LrclibTrack c : candidates) {
            if (c == null) continue;
            double score = 0;
            if (eq(c.trackName, trackName)) score += 50;
            else if (contains(c.trackName, trackName)) score += 20;
            if (eq(c.artistName, artistName)) score += 40;
            else if (contains(c.artistName, artistName)) score += 15;
            if (!isEmpty(albumName) && eq(c.albumName, albumName)) score += 20;
            if (durationSeconds != null && durationSeconds > 0 && c.duration > 0) {
                double diff = Math.abs(c.duration - durationSeconds);
                if (diff <= 5) score += 30 - diff * 2;
                else if (diff <= 15) score += 10 - diff;
                else score -= Math.min(diff, 50);
            }
            boolean hasSynced = hasText(c.syncedLyrics);
            boolean hasPlain = hasText(c.plainLyrics);
            if (hasSynced) score += 15;
            else if (hasPlain) score += 5;
            if (c.instrumental && !hasSynced && !hasPlain) score -= 5;

            if (score > bestScore) {
                bestScore = score;
                best = c;
            }
        }
        if (best == null) return null;
        // Require at least some match.
        if (bestScore < 20) return null;
        // Duration sanity check when provided.
        if (durationSeconds != null && durationSeconds > 0 && best.duration > 0) {
            double diff = Math.abs(best.duration - durationSeconds);
            if (diff > 30) return null;
        }
        // Instrumental tracks have no textual lyrics.
        if (best.instrumental && !hasText(best.syncedLyrics) && !hasText(best.plainLyrics)) {
            return null;
        }
        // Require at least a track or artist match; duration alone is not enough.
        boolean nameMatch = eq(best.trackName, trackName) || contains(best.trackName, trackName);
        boolean artistMatch = eq(best.artistName, artistName) || contains(best.artistName, artistName);
        if (!nameMatch && !artistMatch) {
            return null;
        }
        // If no lyrics at all and not instrumental, useless.
        if (!best.instrumental && !hasText(best.syncedLyrics) && !hasText(best.plainLyrics)) {
            return null;
        }
        return best;
    }

    @Nullable
    private static String readEmbeddedLyrics(Context context, @Nullable Uri localUri, @Nullable File localFile) {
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

    private static boolean eq(@Nullable String a, @Nullable String b) {
        if (a == null || b == null) return false;
        return a.trim().equalsIgnoreCase(b.trim());
    }

    private static boolean contains(@Nullable String haystack, @Nullable String needle) {
        if (haystack == null || needle == null) return false;
        return haystack.toLowerCase().contains(needle.trim().toLowerCase());
    }

    private static Context appContext(Context context) {
        Context app = context.getApplicationContext();
        return app != null ? app : context;
    }

    @Nullable
    private static LrclibTrack fetchFromLyricsOvh(@Nullable String artist, @Nullable String title) {
        if (isEmpty(artist) || isEmpty(title)) return null;
        try {
            String url = "https://api.lyrics.ovh/v1/" + URLEncoder.encode(artist.trim(), "UTF-8") + "/" + URLEncoder.encode(title.trim(), "UTF-8");
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("User-Agent", "HomeMusic/1.0");
            int code = conn.getResponseCode();
            if (code == 200) {
                BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) sb.append(line);
                reader.close();
                conn.disconnect();
                org.json.JSONObject json = new org.json.JSONObject(sb.toString());
                String lyrics = json.optString("lyrics", null);
                if (hasText(lyrics)) {
                    LrclibTrack t = new LrclibTrack();
                    t.id = -1;
                    t.artistName = artist;
                    t.trackName = title;
                    t.albumName = "lyrics.ovh";
                    t.plainLyrics = lyrics.trim();
                    t.syncedLyrics = null;
                    return t;
                }
            } else {
                conn.disconnect();
            }
        } catch (Exception ignored) {
        }
        return null;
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

    public static final class LrclibTrack {
        public long id;
        public String trackName;
        public String artistName;
        public String albumName;
        public double duration;
        public boolean instrumental;
        public String plainLyrics;
        public String syncedLyrics;
    }
}