package com.eddyizm.tempus.viewmodel;

import android.app.Application;
import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;

import com.eddyizm.tempus.homemusic.HubTracks;
import com.eddyizm.tempus.homemusic.PlayerSkinColors;
import com.eddyizm.tempus.interfaces.StarCallback;
import com.eddyizm.tempus.model.Download;
import com.eddyizm.tempus.model.LyricsCache;
import com.eddyizm.tempus.model.Queue;
import com.eddyizm.tempus.repository.AlbumRepository;
import com.eddyizm.tempus.repository.ArtistRepository;
import com.eddyizm.tempus.repository.FavoriteRepository;
import com.eddyizm.tempus.repository.LyricsRepository;
import com.eddyizm.tempus.repository.OpenRepository;
import com.eddyizm.tempus.repository.DownloadRepository;
import com.eddyizm.tempus.repository.QueueRepository;
import com.eddyizm.tempus.repository.SongRepository;
import com.eddyizm.tempus.subsonic.models.AlbumID3;
import com.eddyizm.tempus.subsonic.models.ArtistID3;
import com.eddyizm.tempus.subsonic.models.Child;
import com.eddyizm.tempus.subsonic.models.LyricsList;
import com.eddyizm.tempus.subsonic.models.PlayQueue;
import com.eddyizm.tempus.util.Constants;
import com.eddyizm.tempus.util.DownloadUtil;
import com.eddyizm.tempus.util.LiveMediaResolver;
import com.eddyizm.tempus.util.LiveMediaTracker;
import com.eddyizm.tempus.util.MappingUtil;
import com.eddyizm.tempus.util.NetworkUtil;
import com.eddyizm.tempus.util.OfflineLyricsFetcher;
import com.eddyizm.tempus.util.OpenSubsonicExtensionsUtil;
import com.eddyizm.tempus.util.Preferences;
import com.eddyizm.tempus.util.FavoriteRegistry;
import com.google.gson.Gson;

import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.stream.Collectors;

@OptIn(markerClass = UnstableApi.class)
public class PlayerBottomSheetViewModel extends AndroidViewModel {
    private static final String TAG = "PlayerBottomSheetViewModel";

    private final SongRepository songRepository;
    private final AlbumRepository albumRepository;
    private final ArtistRepository artistRepository;
    private final QueueRepository queueRepository;
    private final DownloadRepository downloadRepository;
    private final FavoriteRepository favoriteRepository;
    private final OpenRepository openRepository;
    private final LyricsRepository lyricsRepository;
    public static final int LYRICS_STATUS_IDLE = 0;
    public static final int LYRICS_STATUS_SEARCHING = 1;
    public static final int LYRICS_STATUS_FOUND = 2;
    public static final int LYRICS_STATUS_NOT_FOUND = 3;
    public static final int LYRICS_STATUS_OFFLINE = 4;
    public static final int LYRICS_STATUS_ERROR = 5;
    public static final int LYRICS_STATUS_HIDDEN = 6;

    private final MutableLiveData<String> lyricsLiveData = new MutableLiveData<>(null);
    private final MutableLiveData<LyricsList> lyricsListLiveData = new MutableLiveData<>(null);
    private final MutableLiveData<Boolean> lyricsCachedLiveData = new MutableLiveData<>(false);
    private final MutableLiveData<Integer> lyricsStatusLiveData = new MutableLiveData<>(LYRICS_STATUS_IDLE);
    private final MutableLiveData<String> descriptionLiveData = new MutableLiveData<>(null);
    private final MutableLiveData<Child> liveMedia = new MutableLiveData<>(null);
    private final MutableLiveData<AlbumID3> liveAlbum = new MutableLiveData<>(null);
    private final MutableLiveData<ArtistID3> liveArtist = new MutableLiveData<>(null);
    private final MutableLiveData<List<Child>> instantMix = new MutableLiveData<>(null);
    // HomeMusic: the Yandex player derives its background from the cover art; the queue page reuses it as-is.
    private final MutableLiveData<Integer> yandexBackgroundColor =
            new MutableLiveData<>(PlayerSkinColors.FALLBACK_BACKGROUND);
    private final Gson gson = new Gson();
    private boolean lyricsSyncState = true;
    private LiveData<LyricsCache> cachedLyricsSource;
    private String currentSongId;
    private int lyricsGeneration = 0;
    private final LiveMediaTracker liveMediaTracker = new LiveMediaTracker();
    private final Observer<LyricsCache> cachedLyricsObserver = this::onCachedLyricsChanged;


    public PlayerBottomSheetViewModel(@NonNull Application application) {
        super(application);

        songRepository = new SongRepository();
        albumRepository = new AlbumRepository();
        artistRepository = new ArtistRepository();
        queueRepository = new QueueRepository();
        downloadRepository = new DownloadRepository();
        favoriteRepository = new FavoriteRepository();
        openRepository = new OpenRepository();
        lyricsRepository = new LyricsRepository();
    }

    public LiveData<List<Queue>> getQueueSong() {
        return queueRepository.getLiveQueue();
    }

    public void setFavorite(Context context, Child media) {
        if (media != null && HubTracks.isHub(media.getId())) {
            HubTracks.like(context, media);
        } else if (media != null) {
            if (FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, media.getId(), media.getStarred() != null)) {
                if (NetworkUtil.isOffline()) {
                    removeFavoriteOffline(media);
                } else {
                    removeFavoriteOnline(media);
                }
            } else {
                if (NetworkUtil.isOffline()) {
                    setFavoriteOffline(media);
                } else {
                    setFavoriteOnline(context, media);
                }
            }
        }
    }

    private void removeFavoriteOffline(Child media) {
        favoriteRepository.starLater(media.getId(), null, null, false);
        media.setStarred(null);
    }

    private void removeFavoriteOnline(Child media) {
        favoriteRepository.unstar(media.getId(), null, null, new StarCallback() {
            @Override
            public void onError() {
                favoriteRepository.starLater(media.getId(), null, null, false);
            }
        });
        media.setStarred(null);
    }

    private void setFavoriteOffline(Child media) {
        favoriteRepository.starLater(media.getId(), null, null, true);
        media.setStarred(new Date());
    }

    private void setFavoriteOnline(Context context, Child media) {
        favoriteRepository.star(media.getId(), null, null, new StarCallback() {
            @Override
            public void onError() {
                favoriteRepository.starLater(media.getId(), null, null, true);
            }
        });

        media.setStarred(new Date());

        if (Preferences.isStarredSyncEnabled() && Preferences.getDownloadDirectoryUri() == null) {
            DownloadUtil.getDownloadTracker(context).download(
                    MappingUtil.mapDownload(media),
                    new Download(media)
            );
        }
    }

     public LiveData<String> getLiveLyrics() {
        return lyricsLiveData;
    }

    public LiveData<LyricsList> getLiveLyricsList() {
        return lyricsListLiveData;
    }

    public void refreshMediaInfo(LifecycleOwner owner, Child media) {
        refreshMediaInfo(owner, media, false, false);
    }

    public void refreshMediaInfo(LifecycleOwner owner, Child media, boolean force) {
        refreshMediaInfo(owner, media, force, force);
    }

    public void refreshMediaInfo(LifecycleOwner owner, Child media, boolean force, boolean clearHidden) {
        String songId = media != null ? media.getId() : currentSongId;

        if (TextUtils.isEmpty(songId) || owner == null) {
            lyricsStatusLiveData.postValue(LYRICS_STATUS_IDLE);
            return;
        }

        boolean sameSong = songId.equals(currentSongId);
        boolean hasLyrics = lyricsLiveData.getValue() != null || lyricsListLiveData.getValue() != null;
        // Idempotency: do not reset already found lyrics for the same track unless forced.
        if (!force && sameSong && hasLyrics) {
            return;
        }

        if (Preferences.isLyricsHidden(songId)) {
            if (clearHidden) {
                Preferences.setLyricsHidden(songId, false);
            } else {
                clearCachedLyricsObserver();
                lyricsLiveData.postValue(null);
                lyricsListLiveData.postValue(null);
                lyricsCachedLiveData.postValue(false);
                lyricsStatusLiveData.postValue(LYRICS_STATUS_HIDDEN);
                currentSongId = songId;
                return;
            }
        }

        // For a new track, always reset visible state so previous lyrics never leak.
        if (!sameSong || force) {
            lyricsLiveData.postValue(null);
            lyricsListLiveData.postValue(null);
            lyricsCachedLiveData.postValue(false);
            lyricsStatusLiveData.postValue(LYRICS_STATUS_SEARCHING);
        }

        clearCachedLyricsObserver();

        currentSongId = songId;
        final int generation = ++lyricsGeneration;

        observeCachedLyrics(owner, songId);

        LyricsCache cachedLyrics = lyricsRepository.getLyrics(songId);
        if (cachedLyrics != null) {
            onCachedLyricsChanged(cachedLyrics);
        }

        if (media == null) {
            if (cachedLyrics == null || !hasLyricsCache(cachedLyrics)) {
                if (Preferences.isForcedOfflineActive() || !NetworkUtil.hasInternet()) {
                    lyricsStatusLiveData.postValue(LYRICS_STATUS_OFFLINE);
                } else {
                    lyricsStatusLiveData.postValue(LYRICS_STATUS_NOT_FOUND);
                }
            }
            return;
        }

        final String finalSongId = songId;
        OfflineLyricsFetcher.fetchAsync(getApplication().getApplicationContext(), media, null, (OfflineLyricsFetcher.FetchCallback) result -> {
            if (generation != lyricsGeneration) return;
            if (!finalSongId.equals(currentSongId)) return;
            LyricsCache found = lyricsRepository.getLyrics(finalSongId);
            if (found != null && hasLyricsCache(found)) {
                onCachedLyricsChanged(found);
                lyricsStatusLiveData.postValue(LYRICS_STATUS_FOUND);
            } else if (result == OfflineLyricsFetcher.FetchResult.OFFLINE || Preferences.isForcedOfflineActive() || !NetworkUtil.hasInternet()) {
                lyricsStatusLiveData.postValue(LYRICS_STATUS_OFFLINE);
            } else if (result == OfflineLyricsFetcher.FetchResult.ERROR) {
                lyricsStatusLiveData.postValue(LYRICS_STATUS_ERROR);
            } else {
                lyricsStatusLiveData.postValue(LYRICS_STATUS_NOT_FOUND);
            }
        });
    }

    private boolean hasLyricsCache(LyricsCache cache) {
        return cache != null && (!TextUtils.isEmpty(cache.getLyrics()) || !TextUtils.isEmpty(cache.getStructuredLyrics()));
    }

    public LiveData<Child> getLiveMedia() {
        return liveMedia;
    }

    public LiveData<Integer> getYandexBackgroundColor() {
        return yandexBackgroundColor;
    }

    public void setYandexBackgroundColor(int color) {
        Integer current = yandexBackgroundColor.getValue();
        if (current != null && current == color) return;
        yandexBackgroundColor.setValue(color);
    }

    public void setLiveMedia(LifecycleOwner owner, String mediaType, String mediaId) {
        setLiveMedia(owner, mediaType, mediaId, null);
    }

    public void setLiveMedia(LifecycleOwner owner, String mediaType, String mediaId, MediaItem mediaItem) {
        // Resolve the best locally available representation first, so the track menu and other
        // liveMedia consumers never keep showing the previous track when the server is unreachable.
        java.util.List<Child> queue = null;
        Download download = null;
        if (!TextUtils.isEmpty(mediaId)) {
            try {
                queue = queueRepository.getMedia();
            } catch (Exception ignored) {
            }
            try {
                download = downloadRepository.getDownload(mediaId);
            } catch (Exception ignored) {
            }
        }
        Child local = LiveMediaResolver.resolveLocal(mediaType, mediaId, mediaItem, queue, download);

        int generation = liveMediaTracker.beginTrack(mediaId, local);
        boolean trackChanged = !TextUtils.equals(currentSongId, mediaId);

        if (!TextUtils.isEmpty(mediaId)) {
            refreshMediaInfo(owner, local, trackChanged, false);
        } else {
            currentSongId = null;
            clearCachedLyricsObserver();
            lyricsLiveData.postValue(null);
            lyricsListLiveData.postValue(null);
            lyricsCachedLiveData.postValue(false);
            lyricsStatusLiveData.postValue(LYRICS_STATUS_IDLE);
        }

        if (mediaType != null) {
            switch (mediaType) {
                case Constants.MEDIA_TYPE_MUSIC:
                    if (HubTracks.isHub(mediaId)) {
                        liveMedia.postValue(HubTracks.song(mediaId));
                        descriptionLiveData.postValue(null);
                    } else if (!TextUtils.isEmpty(mediaId)) {
                        // Immediate local fallback; never leave the previous track in place.
                        liveMedia.postValue(local);
                        descriptionLiveData.postValue(null);
                        if (!NetworkUtil.isOffline()) {
                            songRepository.getSong(mediaId).observe(owner, song -> {
                                if (liveMediaTracker.applyNetworkResult(generation, mediaId, song)) {
                                    liveMedia.postValue(song);
                                    if (song != null && !TextUtils.isEmpty(song.getTitle()) && !TextUtils.isEmpty(song.getArtist())) {
                                        refreshMediaInfo(owner, song);
                                    }
                                }
                            });
                        }
                    } else {
                        liveMedia.postValue(null);
                        descriptionLiveData.postValue(null);
                    }
                    break;
                case Constants.MEDIA_TYPE_PODCAST:
                    liveMedia.postValue(null);
                    break;
                default:
                    liveMedia.postValue(null);
                    break;
            }
        } else {
            liveMedia.postValue(null);
        }

        if (TextUtils.isEmpty(mediaId)) {
            liveMedia.postValue(null);
        }
    }

    public LiveData<AlbumID3> getLiveAlbum() {
        return liveAlbum;
    }

    public void setLiveAlbum(LifecycleOwner owner, String mediaType, String AlbumId) {
        if (mediaType != null) {
            switch (mediaType) {
                case Constants.MEDIA_TYPE_MUSIC:
                    albumRepository.getAlbum(AlbumId).observe(owner, liveAlbum::postValue);
                    break;
                case Constants.MEDIA_TYPE_PODCAST:
                    liveAlbum.postValue(null);
                    break;
            }
        }
    }

    public LiveData<ArtistID3> getLiveArtist() {
        return liveArtist;
    }

    public void setLiveArtist(LifecycleOwner owner, String mediaType, String ArtistId) {
        if (mediaType != null) {
            switch (mediaType) {
                case Constants.MEDIA_TYPE_MUSIC:
                    artistRepository.getArtist(ArtistId).observe(owner, liveArtist::postValue);
                    break;
                case Constants.MEDIA_TYPE_PODCAST:
                    liveArtist.postValue(null);
                    break;
            }
        }
    }

    public void setLiveDescription(String description) {
        descriptionLiveData.postValue(description);
    }

    public LiveData<String> getLiveDescription() {
        return descriptionLiveData;
    }

    public LiveData<List<Child>> getMediaInstantMix(LifecycleOwner owner, Child media) {
        instantMix.setValue(Collections.emptyList());

        songRepository.getInstantMix(media.getId(), Constants.SeedType.TRACK, 20).observe(owner, instantMix::postValue);

        return instantMix;
    }

    public LiveData<PlayQueue> getPlayQueue() {
        return queueRepository.getPlayQueue();
    }

    public boolean savePlayQueue() {
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive()) {
            com.eddyizm.tempus.lan.LanRemoteState state = com.eddyizm.tempus.lan.LanRemoteSession.current();
            if (!com.eddyizm.tempus.lan.LanRemoteSession.queueIsCurrent() || state.getMediaId().isEmpty()) return false;
            List<String> ids = com.eddyizm.tempus.lan.LanRemoteSession.queueItems().stream().map(Child::getId).collect(Collectors.toList());
            queueRepository.savePlayQueue(ids, state.getMediaId(), state.positionAt(android.os.SystemClock.elapsedRealtime()));
            return true;
        }
        Child media = getLiveMedia().getValue();
        List<Child> queue = queueRepository.getMedia();
        List<String> ids = queue.stream().map(Child::getId).collect(Collectors.toList());

        if (media != null) {
            long position = Preferences.getResumePoint(media.getId());
            Log.d(TAG, "Saving play queue - Current: " + media.getId() + ", Items: " + ids.size() + ", Position: " + position);
            queueRepository.savePlayQueue(ids, media.getId(), position);
            return true;
        }
        return false;
    }
    private void observeCachedLyrics(LifecycleOwner owner, String songId) {
        if (TextUtils.isEmpty(songId)) {
            return;
        }

        cachedLyricsSource = lyricsRepository.observeLyrics(songId);
        cachedLyricsSource.observe(owner, cachedLyricsObserver);
    }

    private void clearCachedLyricsObserver() {
        if (cachedLyricsSource != null) {
            cachedLyricsSource.removeObserver(cachedLyricsObserver);
            cachedLyricsSource = null;
        }
    }

    private void onCachedLyricsChanged(LyricsCache lyricsCache) {
        if (lyricsCache == null) {
            if (TextUtils.isEmpty(lyricsLiveData.getValue()) && lyricsListLiveData.getValue() == null) {
                lyricsCachedLiveData.postValue(false);
            }
            return;
        }

        lyricsCachedLiveData.postValue(true);
        lyricsStatusLiveData.postValue(LYRICS_STATUS_FOUND);

        if (!TextUtils.isEmpty(lyricsCache.getStructuredLyrics())) {
            try {
                LyricsList cachedList = gson.fromJson(lyricsCache.getStructuredLyrics(), LyricsList.class);
                lyricsListLiveData.postValue(cachedList);
                lyricsLiveData.postValue(null);
            } catch (Exception exception) {
                lyricsListLiveData.postValue(null);
                lyricsLiveData.postValue(lyricsCache.getLyrics());
            }
        } else {
            lyricsListLiveData.postValue(null);
            lyricsLiveData.postValue(lyricsCache.getLyrics());
        }
    }

    private void saveLyricsToCache(Child media, String lyrics, LyricsList lyricsList) {
        if (media == null) {
            return;
        }

        if ((lyricsList == null || !hasStructuredLyrics(lyricsList)) && TextUtils.isEmpty(lyrics)) {
            return;
        }

        LyricsCache lyricsCache = new LyricsCache(media.getId());
        lyricsCache.setArtist(media.getArtist());
        lyricsCache.setTitle(media.getTitle());
        lyricsCache.setUpdatedAt(System.currentTimeMillis());

        if (lyricsList != null && hasStructuredLyrics(lyricsList)) {
            lyricsCache.setStructuredLyrics(gson.toJson(lyricsList));
            lyricsCache.setLyrics(null);
        } else {
            lyricsCache.setLyrics(lyrics);
            lyricsCache.setStructuredLyrics(null);
        }

        lyricsRepository.insert(lyricsCache);
        lyricsCachedLiveData.postValue(true);
    }

    private boolean hasStructuredLyrics(LyricsList lyricsList) {
        return lyricsList != null
                && lyricsList.getStructuredLyrics() != null
                && !lyricsList.getStructuredLyrics().isEmpty()
                && lyricsList.getStructuredLyrics().get(0) != null
                && lyricsList.getStructuredLyrics().get(0).getLine() != null
                && !lyricsList.getStructuredLyrics().get(0).getLine().isEmpty();
    }

    private boolean shouldAutoDownloadLyrics() {
        return Preferences.isAutoDownloadLyricsEnabled();
    }

    public boolean downloadCurrentLyrics() {
        Child media = getLiveMedia().getValue();
        if (media == null) {
            return false;
        }

        LyricsList lyricsList = lyricsListLiveData.getValue();
        String lyrics = lyricsLiveData.getValue();

        if ((lyricsList == null || !hasStructuredLyrics(lyricsList)) && TextUtils.isEmpty(lyrics)) {
            return false;
        }

        saveLyricsToCache(media, lyrics, lyricsList);
        return true;
    }

    public interface LyricsCandidatesCallback {
        void onResult(List<OfflineLyricsFetcher.LrclibTrack> candidates);
    }

    public void searchLyricsCandidates(String artist, String title, String album, Integer duration, LyricsCandidatesCallback cb) {
        new Thread(() -> {
            List<OfflineLyricsFetcher.LrclibTrack> result = OfflineLyricsFetcher.searchLrclibCandidates(artist, title, album, duration);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> cb.onResult(result));
        }).start();
    }

    public void applyLyricsCandidate(LifecycleOwner owner, OfflineLyricsFetcher.LrclibTrack track) {
        Child media = getLiveMedia().getValue();
        String songId = media != null ? media.getId() : currentSongId;
        if (TextUtils.isEmpty(songId) || owner == null || track == null) return;
        final String finalSongId = songId;
        final Child finalMedia = media;
        clearCachedLyricsObserver();
        lyricsLiveData.postValue(null);
        lyricsListLiveData.postValue(null);
        lyricsCachedLiveData.postValue(false);
        lyricsStatusLiveData.postValue(LYRICS_STATUS_SEARCHING);
        currentSongId = songId;
        final int generation = ++lyricsGeneration;
        observeCachedLyrics(owner, songId);
        new Thread(() -> {
            try {
                Preferences.setLyricsHidden(finalSongId, false);
                com.eddyizm.tempus.database.AppDatabase.getInstance().lyricsDao().delete(finalSongId);
            } catch (Exception ignored) {
            }
            boolean ok = OfflineLyricsFetcher.applyLrclibCandidate(getApplication().getApplicationContext(), finalSongId, finalMedia, track);
            if (generation != lyricsGeneration || !finalSongId.equals(currentSongId)) return;
            LyricsCache found = lyricsRepository.getLyrics(finalSongId);
            if (ok && found != null && hasLyricsCache(found)) {
                onCachedLyricsChanged(found);
                lyricsStatusLiveData.postValue(LYRICS_STATUS_FOUND);
            } else {
                lyricsStatusLiveData.postValue(LYRICS_STATUS_NOT_FOUND);
            }
        }).start();
    }

    public void clearLyricsCacheAndRefresh(LifecycleOwner owner) {
        clearLyricsCacheAndRefresh(owner, null, null);
    }

    public void hideLyricsForCurrentMedia() {
        Child media = getLiveMedia().getValue();
        String songId = media != null ? media.getId() : currentSongId;
        if (TextUtils.isEmpty(songId)) return;
        final String finalSongId = songId;
        clearCachedLyricsObserver();
        lyricsRepository.delete(songId);
        lyricsLiveData.postValue(null);
        lyricsListLiveData.postValue(null);
        lyricsCachedLiveData.postValue(false);
        lyricsStatusLiveData.postValue(LYRICS_STATUS_HIDDEN);
        currentSongId = songId;
        new Thread(() -> {
            try {
                com.eddyizm.tempus.database.AppDatabase.getInstance().lyricsDao().delete(finalSongId);
                Preferences.setLyricsHidden(finalSongId, true);
            } catch (Exception ignored) {
            }
        }).start();
    }

    public void clearLyricsCacheAndRefresh(LifecycleOwner owner, @androidx.annotation.Nullable String overrideArtist, @androidx.annotation.Nullable String overrideTitle) {
        Child media = getLiveMedia().getValue();
        String songId = media != null ? media.getId() : currentSongId;
        if (TextUtils.isEmpty(songId) || owner == null) {
            return;
        }

        final String finalSongId = songId;
        Child queryMedia = media;
        if (!TextUtils.isEmpty(overrideArtist) || !TextUtils.isEmpty(overrideTitle)) {
            Child custom = new Child(finalSongId);
            if (media != null) {
                custom.setArtist(media.getArtist());
                custom.setTitle(media.getTitle());
                custom.setAlbum(media.getAlbum());
                custom.setDuration(media.getDuration());
            }
            if (!TextUtils.isEmpty(overrideArtist)) custom.setArtist(overrideArtist);
            if (!TextUtils.isEmpty(overrideTitle)) custom.setTitle(overrideTitle);
            queryMedia = custom;
        }
        final Child finalMedia = queryMedia;
        clearCachedLyricsObserver();
        lyricsLiveData.postValue(null);
        lyricsListLiveData.postValue(null);
        lyricsCachedLiveData.postValue(false);
        lyricsStatusLiveData.postValue(LYRICS_STATUS_SEARCHING);
        currentSongId = songId;
        final int generation = ++lyricsGeneration;
        observeCachedLyrics(owner, songId);

        new Thread(() -> {
            try {
                Preferences.setLyricsHidden(finalSongId, false);
                com.eddyizm.tempus.database.AppDatabase.getInstance().lyricsDao().delete(finalSongId);
            } catch (Exception ignored) {
            }
            OfflineLyricsFetcher.fetchAsync(getApplication().getApplicationContext(), finalMedia, null, true, (OfflineLyricsFetcher.FetchCallback) result -> {
                if (generation != lyricsGeneration) return;
                if (!finalSongId.equals(currentSongId)) return;
                LyricsCache found = lyricsRepository.getLyrics(finalSongId);
                if (found != null && hasLyricsCache(found)) {
                    onCachedLyricsChanged(found);
                    lyricsStatusLiveData.postValue(LYRICS_STATUS_FOUND);
                } else if (result == OfflineLyricsFetcher.FetchResult.OFFLINE || Preferences.isForcedOfflineActive() || !NetworkUtil.hasInternet()) {
                    lyricsStatusLiveData.postValue(LYRICS_STATUS_OFFLINE);
                } else if (result == OfflineLyricsFetcher.FetchResult.ERROR) {
                    lyricsStatusLiveData.postValue(LYRICS_STATUS_ERROR);
                } else {
                    lyricsStatusLiveData.postValue(LYRICS_STATUS_NOT_FOUND);
                }
            });
        }).start();
    }

    public LiveData<Boolean> getLyricsCachedState() {
        return lyricsCachedLiveData;
    }

    public LiveData<Integer> getLyricsStatus() {
        return lyricsStatusLiveData;
    }

    public void changeSyncLyricsState() {
        lyricsSyncState = !lyricsSyncState;
    }

    public boolean getSyncLyricsState() {
        return lyricsSyncState;
    }
}
