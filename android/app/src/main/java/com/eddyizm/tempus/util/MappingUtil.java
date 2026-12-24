package com.eddyizm.tempus.util;

import android.content.ContentResolver;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.util.Base64;

import androidx.annotation.OptIn;
import androidx.lifecycle.LifecycleOwner;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.HeartRating;

import com.eddyizm.tempus.App;
import com.eddyizm.tempus.glide.CustomGlideRequest;
import com.eddyizm.tempus.homemusic.HubTracks;
import com.eddyizm.tempus.model.Download;
import com.eddyizm.tempus.provider.AlbumArtContentProvider;
import com.eddyizm.tempus.repository.DownloadRepository;
import com.eddyizm.tempus.subsonic.models.Child;
import com.eddyizm.tempus.subsonic.models.InternetRadioStation;
import com.eddyizm.tempus.subsonic.models.PodcastEpisode;
import com.eddyizm.tempus.util.FavoriteRegistry;
import com.google.common.collect.ImmutableList;

import java.io.File;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.nio.charset.StandardCharsets;

@OptIn(markerClass = UnstableApi.class)
public class MappingUtil {
    public static List<MediaItem> mapMediaItems(List<Child> items) {
        ArrayList<MediaItem> mediaItems = new ArrayList<>();

        for (int i = 0; i < items.size(); i++) {
            Child item = items.get(i);
            try {
                mediaItems.add(mapMediaItem(item));
            } catch (Exception e) {
                // A single un-mappable saved song (e.g. a cached queue entry whose
                // Subsonic data lost fields after a server/library change) must not
                // abort the whole batch. This runs during play-queue restore in
                // MediaService.onCreate, so a thrown exception crashed the app on
                // launch. Skip the bad item and keep the rest. See issue #705.
                Log.e(TAG, "Skipping un-mappable song in queue restore: "
                        + (item != null ? item.getId() : "null"), e);
            }
        }

        return mediaItems;
    }

    private static final String TAG = "MappingUtil";

    /**
     * Where a stored queue row ended up in a mapped list, or -1 when it is not there.
     * mapMediaItems drops songs it cannot map, so a row's stored track order is not a
     * position in the list it returns.
     */
    public static int indexOfMediaId(List<MediaItem> items, String mediaId) {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).mediaId.equals(mediaId)) return i;
        }

        return -1;
    }

    /**
     * Subsonic durations are whole seconds; MediaMetadata wants milliseconds. Unknown or
     * non-positive lengths stay unset (null) so consumers see "unknown" instead of a bogus 0:
     * queue items without a duration are what SystemUI/AVRCP logs flag as duration=0 entries
     * that do not match the playing item (see issue #11).
     */
    public static Long durationMsOf(Integer durationSeconds) {
        return durationSeconds != null && durationSeconds > 0
                ? durationSeconds.longValue() * 1000L
                : null;
    }

    public static MediaItem mapMediaItem(Child media) {
        try {
            Download downloaded = getCachedDownloads().get(media.getId());
            Uri uri = getUri(media, downloaded);
            if (uri == null) {
                // A download row without its file is not a copy on the phone: map the server's
                // song and stream it instead of carrying the broken row's metadata.
                downloaded = null;
                uri = getUri(media, null);
            }
            Child effective = downloaded != null ? downloaded : media;

            String coverArtId = effective.getCoverArtId();
            Uri artworkUri = null;

            if (downloaded != null) {
                String localCoverId = OfflinePackageStore.bestLocalCoverId(App.getContext(), downloaded);
                if (localCoverId != null) {
                    coverArtId = localCoverId;
                    artworkUri = AlbumArtContentProvider.contentUri(localCoverId);
                }
            }
            if (artworkUri == null && coverArtId != null) {
                artworkUri = AlbumArtContentProvider.contentUri(coverArtId);
            }

            Bundle bundle = new Bundle();
            bundle.putString("id", effective.getId());
            bundle.putString("parentId", effective.getParentId());
            bundle.putBoolean("isDir", effective.isDir());
            
            bundle.putString("title", media.getTitle());
            bundle.putString("album", media.getAlbum());
            bundle.putString("artist", media.getArtist());

            bundle.putInt("track", media.getTrack() != null ? media.getTrack() : 0);
            bundle.putInt("year", media.getYear() != null ? media.getYear() : 0);
            bundle.putString("genre", media.getGenre());
            bundle.putString("coverArtId", coverArtId);
            bundle.putLong("size", effective.getSize() != null ? effective.getSize() : 0);
            bundle.putString("contentType", effective.getContentType());
            bundle.putString("suffix", effective.getSuffix());
            bundle.putString("transcodedContentType", effective.getTranscodedContentType());
            bundle.putString("transcodedSuffix", effective.getTranscodedSuffix());
            bundle.putInt("duration", effective.getDuration() != null ? effective.getDuration() : 0);
            bundle.putInt("bitrate", effective.getBitrate() != null ? effective.getBitrate() : 0);
            bundle.putInt("samplingRate", effective.getSamplingRate() != null ? effective.getSamplingRate() : 0);
            bundle.putInt("bitDepth", effective.getBitDepth() != null ? effective.getBitDepth() : 0);
            bundle.putString("path", effective.getPath());
            bundle.putBoolean("isVideo", effective.isVideo());
            bundle.putInt("userRating", media.getUserRating() != null ? media.getUserRating() : 0);
            bundle.putDouble("averageRating", media.getAverageRating() != null ? media.getAverageRating() : 0);
            bundle.putLong("playCount", media.getPlayCount() != null ? media.getPlayCount() : 0);
            bundle.putInt("discNumber", media.getDiscNumber() != null ? media.getDiscNumber() : 0);
            bundle.putLong("created", media.getCreated() != null ? media.getCreated().getTime() : 0);
            bundle.putLong("starred", media.getStarred() != null ? media.getStarred().getTime() : 0);
            bundle.putString("albumId", media.getAlbumId());
            bundle.putString("albumArtist", media.getAlbumArtist());
            bundle.putString("artistId", media.getArtistId());
            bundle.putString("type", Constants.MEDIA_TYPE_MUSIC);
            bundle.putLong("bookmarkPosition", media.getBookmarkPosition() != null ? media.getBookmarkPosition() : 0);
            bundle.putInt("originalWidth", media.getOriginalWidth() != null ? media.getOriginalWidth() : 0);
            bundle.putInt("originalHeight", media.getOriginalHeight() != null ? media.getOriginalHeight() : 0);
            bundle.putString("uri", uri.toString());

            // Pack ReplayGain data from the server response so ReplayGainUtil
            // can apply gain synchronously at track transitions without a
            // MetadataRetriever round-trip.
            ReplayGainBundleUtil.writeToBundle(bundle, media.getReplayGain());
            
            bundle.putString("assetLinkSong", media.getId() != null ? AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_SONG, media.getId()) : null);
            bundle.putString("assetLinkAlbum", media.getAlbumId() != null ? AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_ALBUM, media.getAlbumId()) : null);
            bundle.putString("assetLinkArtist", media.getArtistId() != null ? AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_ARTIST, media.getArtistId()) : null);
            bundle.putString("assetLinkGenre", AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_GENRE, media.getGenre()));
            Integer year = media.getYear();
            bundle.putString("assetLinkYear", year != null && year != 0 ? AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_YEAR, String.valueOf(year)) : null);

            return new MediaItem.Builder()
                    .setMediaId(media.getId())
                    .setMediaMetadata(
                            new MediaMetadata.Builder()
                                    .setTitle(media.getTitle())
                                    .setTrackNumber(media.getTrack() != null ? media.getTrack() : 0)
                                    .setDiscNumber(media.getDiscNumber() != null ? media.getDiscNumber() : 0)
                                    .setReleaseYear(media.getYear() != null ? media.getYear() : 0)
                                    .setAlbumTitle(media.getAlbum())
                                    .setArtist(media.getArtist())
                                    .setDurationMs(durationMsOf(effective.getDuration()))
                                    .setArtworkUri(artworkUri)
                                    .setUserRating(new HeartRating(FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, media.getId(), media.getStarred() != null && media.getStarred().getTime() > 0)))
                                    .setSupportedCommands(
                                        ImmutableList.of(
                                                Constants.CUSTOM_COMMAND_TOGGLE_HEART_ON,
                                                Constants.CUSTOM_COMMAND_TOGGLE_HEART_OFF
                                        )
                                    )
                                    .setExtras(bundle)
                                    .setIsBrowsable(false)
                                    .setIsPlayable(true)
                                    .build()
                    )
                    .setRequestMetadata(
                            new MediaItem.RequestMetadata.Builder()
                                    .setMediaUri(uri)
                                    .setExtras(bundle)
                                    .build()
                    )
                    .setMimeType(MimeTypes.BASE_TYPE_AUDIO)
                    .setUri(uri)
                    .build();

        } catch (Exception e) {
            String id = media != null ? media.getId() : "NULL_MEDIA_OBJECT";
            String title = media != null ? media.getTitle() : "N/A";
            
            Log.e(TAG, "Instant Mix CRASH! Failed to map song to MediaItem. " +
                       "Problematic Song ID: " + id + 
                       ", Title: " + title + 
                       ". Inspect this song's Subsonic data for missing fields.", e);
            throw new RuntimeException("Mapping failed for song ID: " + id, e);
        }
    }

    public static MediaItem mapMediaItem(MediaItem old) {
        String mediaId = null;
        if (old.requestMetadata.extras != null)
            mediaId = old.requestMetadata.extras.getString("id");

        if (mediaId != null) {
            // The tracker is the truth about what is on the phone; the Room row (from the
            // TTL-bounded memo) only carries the file's URI, and a row without one is not a copy.
            boolean tracked = DownloadUtil.getDownloadTracker(App.getContext()).isDownloaded(mediaId);
            if (isOnPhone(tracked, getCachedDownloads().get(mediaId))) {
                // If the track is downloaded, re-map it from its Child representation.
                // This ensures that the MediaItem picks up the downloaded metadata (bitrate, suffix)
                // and the local URI.
                return mapMediaItem(mapToChild(old));
            }
        }

        Uri uri = old.requestMetadata.mediaUri == null ? null : MusicUtil.updateStreamUri(old.requestMetadata.mediaUri);
        return new MediaItem.Builder()
                .setMediaId(old.mediaId)
                .setMediaMetadata(old.mediaMetadata)
                .setRequestMetadata(
                        new MediaItem.RequestMetadata.Builder()
                                .setMediaUri(uri)
                                .setExtras(old.requestMetadata.extras)
                                .build()
                )
                .setMimeType(MimeTypes.BASE_TYPE_AUDIO)
                .setUri(uri)
                .build();
    }
    public static List<MediaItem> mapMediaItems(List<Child> items, String parentId) {
        ArrayList<MediaItem> mediaItems = new ArrayList<>();

        for (int i = 0; i < items.size(); i++) {
            mediaItems.add(mapMediaItem(items.get(i), parentId));
        }

        return mediaItems;
    }
    public static MediaItem mapMediaItem(Child item, String parentId) {
        MediaItem mediaItem = mapMediaItem(item);

        Bundle extras = mediaItem.mediaMetadata.extras != null
                ? new Bundle(mediaItem.mediaMetadata.extras)
                : new Bundle();

        extras.putString("parent_id", parentId);

        MediaMetadata metadata = mediaItem.mediaMetadata
                .buildUpon()
                .setExtras(extras)
                .build();

        MediaItem.RequestMetadata requestMetadata = mediaItem.requestMetadata
                .buildUpon()
                .setExtras(extras)
                .build();

        return mediaItem.buildUpon()
                .setMediaId(item.getId())
                .setMediaMetadata(metadata)
                .setRequestMetadata(requestMetadata)
                .build();
    }

    public static List<MediaItem> mapDownloads(List<Child> items) {
        ArrayList<MediaItem> downloads = new ArrayList<>();

        for (int i = 0; i < items.size(); i++) {
            downloads.add(mapDownload(items.get(i)));
        }

        return downloads;
    }

    public static MediaItem mapDownload(Child media) {
        String coverArtId = media.getCoverArtId();
        Uri artworkUri = null;
        if (media instanceof Download) {
            String localCoverId = OfflinePackageStore.bestLocalCoverId(App.getContext(), (Download) media);
            if (localCoverId != null) {
                coverArtId = localCoverId;
                artworkUri = AlbumArtContentProvider.contentUri(localCoverId);
            }
        }
        if (artworkUri == null && coverArtId != null) {
            artworkUri = AlbumArtContentProvider.contentUri(coverArtId);
        }

        Bundle bundle = new Bundle();
        // The same keys as mapMediaItem: the download request shows the track's artwork too.
        bundle.putString("id", media.getId());
        bundle.putString("coverArtId", coverArtId);
        bundle.putString("type", Constants.MEDIA_TYPE_MUSIC);
        bundle.putInt("samplingRate", media.getSamplingRate() != null ? media.getSamplingRate() : 0);
        bundle.putInt("bitDepth", media.getBitDepth() != null ? media.getBitDepth() : 0);

        return new MediaItem.Builder()
                .setMediaId(media.getId())
                .setMediaMetadata(
                        new MediaMetadata.Builder()
                                .setTitle(media.getTitle())
                                .setTrackNumber(media.getTrack() != null ? media.getTrack() : 0)
                                .setDiscNumber(media.getDiscNumber() != null ? media.getDiscNumber() : 0)
                                .setReleaseYear(media.getYear() != null ? media.getYear() : 0)
                                .setAlbumTitle(media.getAlbum())
                                .setArtist(media.getArtist())
                                .setDurationMs(durationMsOf(media.getDuration()))
                                .setArtworkUri(artworkUri)
                                .setExtras(bundle)
                                .setIsBrowsable(false)
                                .setIsPlayable(true)
                                .build()
                )
                .setRequestMetadata(
                        new MediaItem.RequestMetadata.Builder()
                                .setExtras(bundle)
                                .setMediaUri(Preferences.preferTranscodedDownload() ? MusicUtil.getTranscodedDownloadUri(media.getId(), TrackVersion.of(media)) : MusicUtil.getDownloadUri(media.getId(), TrackVersion.of(media)))
                                .build()
                )
                .setMimeType(MimeTypes.BASE_TYPE_AUDIO)
                .setUri(Preferences.preferTranscodedDownload() ? MusicUtil.getTranscodedDownloadUri(media.getId(), TrackVersion.of(media)) : MusicUtil.getDownloadUri(media.getId(), TrackVersion.of(media)))
                .build();
    }

    public static MediaItem mapInternetRadioStation(InternetRadioStation internetRadioStation) {
        Uri uri = Uri.parse(internetRadioStation.getStreamUrl());
        Uri artworkUri = null;
        String coverArtId = null;

        if (internetRadioStation.getId() != null) {
            File localCover = RadioCoverArtDownloader.getLocalCoverFile(internetRadioStation.getId());
            if (localCover.exists()) {
                // Serve via the content provider (not a file:// uri into app-private storage) so
                // cross-process consumers (SystemUI media controls, Android Auto) can read it.
                // The ?v=<mtime> busts caches when the cover is edited. coverArtId stays null on
                // purpose: it drives server getCoverArt loads (e.g. the widget), and a local cover
                // has no server id — the artworkUri above already carries it.
                String localCoverId = "rl_" + internetRadioStation.getId();
                artworkUri = AlbumArtContentProvider.contentUri(localCoverId).buildUpon()
                        .appendQueryParameter("v", String.valueOf(localCover.lastModified()))
                        .build();
            }
        }

        if (artworkUri == null && internetRadioStation.getCoverArt() != null && !internetRadioStation.getCoverArt().isEmpty()) {
            coverArtId = internetRadioStation.getCoverArt();
            artworkUri = AlbumArtContentProvider.contentUri(coverArtId);
        }

        if (artworkUri == null) {
            String homePageUrl = internetRadioStation.getHomePageUrl();
            if (homePageUrl != null && !homePageUrl.isEmpty() && MusicUtil.isImageUrl(homePageUrl)) {
                    String encodedUrl = Base64.encodeToString(homePageUrl.getBytes(StandardCharsets.UTF_8),
                                    Base64.URL_SAFE | Base64.NO_WRAP);
                    coverArtId = "ir_" + encodedUrl;
                    artworkUri = AlbumArtContentProvider.contentUri(coverArtId);
            }
        }

        Bundle bundle = new Bundle();
        bundle.putString("id", internetRadioStation.getId());
        bundle.putString("title", internetRadioStation.getName());
        bundle.putString("stationName", internetRadioStation.getName());
        bundle.putString("uri", uri.toString());
        bundle.putString("type", Constants.MEDIA_TYPE_RADIO);
        bundle.putString("coverArtId", coverArtId);
        String homePageUrl = internetRadioStation.getHomePageUrl();
        if (homePageUrl != null) {
                bundle.putString("homepageUrl", homePageUrl);
        }

        return new MediaItem.Builder()
                .setMediaId(internetRadioStation.getId())
                .setMediaMetadata(
                        new MediaMetadata.Builder()
                                .setTitle(internetRadioStation.getName())
                                .setArtworkUri(artworkUri)
                                .setExtras(bundle)
                                .setIsBrowsable(false)
                                .setIsPlayable(true)
                                .build()
                )
                .setRequestMetadata(
                        new MediaItem.RequestMetadata.Builder()
                                .setMediaUri(uri)
                                .setExtras(bundle)
                                .build()
                )
                // .setMimeType(MimeTypes.BASE_TYPE_AUDIO)
                .setUri(uri)
                .build();
    }

    public static MediaItem mapMediaItem(PodcastEpisode podcastEpisode) {
        Uri uri = getUri(podcastEpisode);
        Uri artworkUri = AlbumArtContentProvider.contentUri(podcastEpisode.getCoverArtId());

        Bundle bundle = new Bundle();
        bundle.putString("id", podcastEpisode.getId());
        bundle.putString("parentId", podcastEpisode.getParentId());
        bundle.putBoolean("isDir", podcastEpisode.isDir());
        bundle.putString("title", podcastEpisode.getTitle());
        bundle.putString("album", podcastEpisode.getAlbum());
        bundle.putString("artist", podcastEpisode.getArtist());
        bundle.putInt("year", podcastEpisode.getYear() != null ? podcastEpisode.getYear() : 0);
        bundle.putString("coverArtId", podcastEpisode.getCoverArtId());
        bundle.putLong("size", podcastEpisode.getSize() != null ? podcastEpisode.getSize() : 0);
        bundle.putString("contentType", podcastEpisode.getContentType());
        bundle.putString("suffix", podcastEpisode.getSuffix());
        bundle.putInt("duration", podcastEpisode.getDuration() != null ? podcastEpisode.getDuration() : 0);
        bundle.putInt("bitrate", podcastEpisode.getBitrate() != null ? podcastEpisode.getBitrate() : 0);
        bundle.putBoolean("isVideo", podcastEpisode.isVideo());
        bundle.putLong("created", podcastEpisode.getCreated() != null ? podcastEpisode.getCreated().getTime() : 0);
        bundle.putString("artistId", podcastEpisode.getArtistId());
        bundle.putString("description", podcastEpisode.getDescription());
        bundle.putString("type", Constants.MEDIA_TYPE_PODCAST);
        bundle.putString("uri", uri.toString());

        MediaItem item = new MediaItem.Builder()
                .setMediaId(podcastEpisode.getId())
                .setMediaMetadata(
                        new MediaMetadata.Builder()
                                .setTitle(podcastEpisode.getTitle())
                                .setReleaseYear(podcastEpisode.getYear() != null ? podcastEpisode.getYear() : 0)
                                .setAlbumTitle(podcastEpisode.getAlbum())
                                .setArtist(podcastEpisode.getArtist())
                                .setDurationMs(durationMsOf(podcastEpisode.getDuration()))
                                .setArtworkUri(artworkUri)
                                .setExtras(bundle)
                                .setIsBrowsable(false)
                                .setIsPlayable(true)
                                .build()
                )
                .setRequestMetadata(
                        new MediaItem.RequestMetadata.Builder()
                                .setMediaUri(uri)
                                .setExtras(bundle)
                                .build()
                )
                .setMimeType(MimeTypes.BASE_TYPE_AUDIO)
                .setUri(uri)
                .build();

        return item;
    }

    public static Child mapToChild(MediaItem item) {
        if (item == null) return null;

        Bundle extras = item.mediaMetadata.extras;
        String id = (extras != null && extras.getString("id") != null) ? extras.getString("id") : item.mediaId;

        if (id == null) return null;

        Child child = new Child(id);

        if (extras != null) {
            child.setParentId(extras.getString("parentId"));
            child.setDir(extras.getBoolean("isDir"));
            child.setTitle(extras.getString("title"));
            child.setAlbum(extras.getString("album"));
            child.setArtist(extras.getString("artist"));
            child.setGenre(extras.getString("genre"));
            child.setCoverArtId(extras.getString("coverArtId"));
            child.setContentType(extras.getString("contentType"));
            child.setSuffix(extras.getString("suffix"));
            child.setTranscodedContentType(extras.getString("transcodedContentType"));
            child.setTranscodedSuffix(extras.getString("transcodedSuffix"));
            child.setPath(extras.getString("path"));
            child.setVideo(extras.getBoolean("isVideo"));
            child.setAlbumId(extras.getString("albumId"));
            child.setAlbumArtist(extras.getString("albumArtist"));
            child.setArtistId(extras.getString("artistId"));
            child.setType(extras.getString("type"));

            if (extras.containsKey("track")) child.setTrack(extras.getInt("track"));
            if (extras.containsKey("year")) child.setYear(extras.getInt("year"));
            if (extras.containsKey("size")) child.setSize(extras.getLong("size"));
            if (extras.containsKey("duration")) child.setDuration(extras.getInt("duration"));
            if (extras.containsKey("bitrate")) child.setBitrate(extras.getInt("bitrate"));
            if (extras.containsKey("samplingRate")) child.setSamplingRate(extras.getInt("samplingRate"));
            if (extras.containsKey("bitDepth")) child.setBitDepth(extras.getInt("bitDepth"));
            if (extras.containsKey("userRating")) child.setUserRating(extras.getInt("userRating"));
            if (extras.containsKey("averageRating")) child.setAverageRating(extras.getDouble("averageRating"));
            if (extras.containsKey("playCount")) child.setPlayCount(extras.getLong("playCount"));
            if (extras.containsKey("discNumber")) child.setDiscNumber(extras.getInt("discNumber"));
            if (extras.containsKey("bookmarkPosition")) child.setBookmarkPosition(extras.getLong("bookmarkPosition"));
            if (extras.containsKey("originalWidth")) child.setOriginalWidth(extras.getInt("originalWidth"));
            if (extras.containsKey("originalHeight")) child.setOriginalHeight(extras.getInt("originalHeight"));

            long createdTime = extras.getLong("created", 0);
            if (createdTime != 0) child.setCreated(new Date(createdTime));

            long starredTime = extras.getLong("starred", 0);
            if (starredTime != 0) child.setStarred(new Date(starredTime));

            // Rehydrate OpenSubsonic ReplayGain info if the bundle carries it.
            child.setReplayGain(ReplayGainBundleUtil.fromBundle(extras));
        }

        // Fallbacks
        if (child.getTitle() == null && item.mediaMetadata.title != null) {
            child.setTitle(item.mediaMetadata.title.toString());
        }
        if (child.getArtist() == null && item.mediaMetadata.artist != null) {
            child.setArtist(item.mediaMetadata.artist.toString());
        }
        if (child.getAlbum() == null && item.mediaMetadata.albumTitle != null) {
            child.setAlbum(item.mediaMetadata.albumTitle.toString());
        }
        if (child.getTrack() == null && item.mediaMetadata.trackNumber != null) {
            child.setTrack(item.mediaMetadata.trackNumber);
        }
        if (child.getDiscNumber() == null && item.mediaMetadata.discNumber != null) {
            child.setDiscNumber(item.mediaMetadata.discNumber);
        }
        if (child.getYear() == null && item.mediaMetadata.releaseYear != null) {
            child.setYear(item.mediaMetadata.releaseYear);
        }

        return child;
    }

    // One second memo of the download table so a mapping burst does one query instead of
    // a Thread spawn and join per song. A download finishing inside the window streams for it.
    private static final long DOWNLOAD_CACHE_TTL_MS = 1000;

    /**
     * A table of download rows memoized for [ttlMs]: a mapping burst reads it once, and a later
     * call (after the TTL) reads it again, so a download finished after a queue was built is seen
     * by a re-map.
     */
    public static final class DownloadMemo {
        private final long ttlMs;
        private Map<String, Download> cache;
        private long cachedAt = -1;

        public DownloadMemo(long ttlMs) {
            this.ttlMs = ttlMs;
        }

        public synchronized Map<String, Download> get(long now, Supplier<List<Download>> load) {
            if (cache != null && cachedAt >= 0 && now - cachedAt < ttlMs)
                return cache;

            Map<String, Download> map = new HashMap<>();
            for (Download download : load.get()) {
                if (download.getId() != null)
                    map.put(download.getId(), download);
            }
            cache = map;
            cachedAt = now;
            return map;
        }

        /** Drop the memoized table so a download that just finished is visible immediately. */
        public synchronized void invalidate() {
            cache = null;
            cachedAt = -1;
        }

        /** Alias kept for callers/tests that use a different verb. */
        public synchronized void clear() {
            invalidate();
        }

        /** Alias kept for callers/tests that use a different verb. */
        public synchronized void reset() {
            invalidate();
        }
    }

    private static final DownloadMemo DOWNLOAD_MEMO = new DownloadMemo(DOWNLOAD_CACHE_TTL_MS);

    public static Map<String, Download> getCachedDownloads() {
        return DOWNLOAD_MEMO.get(SystemClock.elapsedRealtime(), () -> new DownloadRepository().getAllDownloads());
    }

    /** Drop the memoized download table; call when a download finishes. */
    public static void invalidateCachedDownloads() {
        DOWNLOAD_MEMO.invalidate();
    }

    /** Alias kept for callers/tests that use a different verb. */
    public static void invalidateDownloads() {
        invalidateCachedDownloads();
    }

    /** Alias kept for callers/tests that use a different verb. */
    public static void invalidateDownloadsCache() {
        invalidateCachedDownloads();
    }

    /** Alias kept for callers/tests that use a different verb. */
    public static void clearCachedDownloads() {
        invalidateCachedDownloads();
    }

    /** Alias kept for callers/tests that use a different verb. */
    public static void resetCachedDownloads() {
        invalidateCachedDownloads();
    }

    public static String localDownloadUri(Download download) {
        String uri = download != null ? download.getDownloadUri() : null;
        return uri != null && !uri.isEmpty() ? uri : null;
    }

    /**
     * Whether a track is a copy on the phone: the download tracker has it and its row carries the
     * file's URI. A row without one (a failed or half-written download) is not on the phone.
     */
    public static boolean isOnPhone(boolean tracked, Download download) {
        return tracked && localDownloadUri(download) != null;
    }

    /** Whether [uri] points at a file on the phone (a download) rather than a stream. */
    public static boolean isLocalUri(String uri) {
        return uri != null && (uri.startsWith("content:") || uri.startsWith("file:"));
    }

    /**
     * The URI string a song plays from: a download row with a file URI wins; a row whose file URI
     * is blank is not a copy on the phone and resolves to null (no stream fallback for a
     * "downloaded" track, so callers treat it as not downloaded); with no row, [stream] answers.
     */
    public static String resolveUriString(Download downloaded, Supplier<String> stream) {
        String localUri = localDownloadUri(downloaded);
        if (localUri != null) {
            return localUri;
        }
        if (downloaded != null) {
            return null;
        }
        return stream != null ? stream.get() : null;
    }

    private static Uri getUri(Child media, Download downloaded) {
        String resolved = resolveUriString(downloaded, () -> streamUriString(media));
        return resolved != null ? Uri.parse(resolved) : null;
    }

    private static String streamUriString(Child media) {
        Uri hub = HubTracks.streamUri(media);
        if (hub != null) return hub.toString();

        // Legacy check for external directory, i think this was broken/buggy
        if (Preferences.getDownloadDirectoryUri() != null) {
            Uri local = ExternalAudioReader.getUri(media);
            if (local != null) return local.toString();
        }

        // Fallback to streaming
        Uri stream = MusicUtil.getStreamUri(media.getId(), 0, TrackVersion.of(media));
        return stream != null ? stream.toString() : null;
    }

    private static Uri getUri(PodcastEpisode podcastEpisode) {
        if (Preferences.getDownloadDirectoryUri() != null) {
            Uri local = ExternalAudioReader.getUri(podcastEpisode);
            return local != null ? local : MusicUtil.getStreamUri(podcastEpisode.getStreamId());
        }
        return DownloadUtil.getDownloadTracker(App.getContext()).isDownloaded(podcastEpisode.getStreamId())
                ? getDownloadUri(podcastEpisode.getStreamId())
                : MusicUtil.getStreamUri(podcastEpisode.getStreamId());
    }

    private static Uri getDownloadUri(String id) {
        Download download = new DownloadRepository().getDownload(id);
        return download != null && !download.getDownloadUri().isEmpty() ? Uri.parse(download.getDownloadUri()) : MusicUtil.getDownloadUri(id);
    }

    public static void observeExternalAudioRefresh(LifecycleOwner owner, Runnable onRefresh) {
        if (owner == null || onRefresh == null) {
            return;
        }
        ExternalAudioReader.getRefreshEvents().observe(owner, event -> onRefresh.run());
    }
}
