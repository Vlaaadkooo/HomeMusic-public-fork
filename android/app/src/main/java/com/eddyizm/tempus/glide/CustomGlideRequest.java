package com.eddyizm.tempus.glide;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;

import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.RequestManager;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.resource.bitmap.CenterCrop;
import com.bumptech.glide.load.resource.bitmap.RoundedCorners;
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.signature.ObjectKey;
import com.eddyizm.tempus.App;
import com.eddyizm.tempus.R;
import com.eddyizm.tempus.homemusic.HomeServerStatus;
import com.eddyizm.tempus.homemusic.HubTracks;
import com.eddyizm.tempus.provider.AlbumArtContentProvider;
import com.eddyizm.tempus.util.OfflineCoverArt;
import com.eddyizm.tempus.util.OfflinePackageStore;
import com.eddyizm.tempus.util.Preferences;
import com.eddyizm.tempus.util.Util;
import com.google.android.material.elevation.SurfaceColors;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class CustomGlideRequest {
    private static final String TAG = "CustomGlideRequest";

    public static final int CORNER_RADIUS = Preferences.isCornerRoundingEnabled() ? Preferences.getRoundedCornerSize() : 1;

    public static final DiskCacheStrategy DEFAULT_DISK_CACHE_STRATEGY = DiskCacheStrategy.ALL;

    /**
     * One cover size for every URL, so changing the image size setting does not orphan cached covers.
     * Matches HomeDefaults.COVER_SIZE.
     */
    private static final int CANONICAL_COVER_SIZE = 500;

    private static final ExecutorService PREFETCH_EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "cover-prefetch");
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private static final Set<String> PREFETCH_QUEUED = ConcurrentHashMap.newKeySet();

    public enum ResourceType {
        Unknown,
        Album,
        Artist,
        Folder,
        Directory,
        Playlist,
        Podcast,
        Radio,
        Song,
    }

    public static RequestOptions createRequestOptions(Context context, String item, ResourceType type) {
        return new RequestOptions()
                .placeholder(new ColorDrawable(SurfaceColors.SURFACE_5.getColor(context)))
                .fallback(getPlaceholder(context, type))
                .error(getPlaceholder(context, type))
                .diskCacheStrategy(DEFAULT_DISK_CACHE_STRATEGY)
                .signature(coverSignature(item))
                .transform(new CenterCrop(), new RoundedCorners(CustomGlideRequest.CORNER_RADIUS));
    }

    /** The stable cache identity of a cover, shared by UI loads, prefetches and local fetches. */
    public static ObjectKey coverSignature(@Nullable String item) {
        return new ObjectKey(item != null ? item : 0);
    }

    @Nullable
    private static Drawable getPlaceholder(Context context, ResourceType type) {
        switch (type) {
            case Album:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_album);
            case Artist:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_artist);
            case Folder:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_folder);
            case Directory:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_directory);
            case Playlist:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_playlist);
            case Podcast:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_podcast);
            case Radio:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_radio);
            case Song:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_song);
            default:
            case Unknown:
                return new ColorDrawable(SurfaceColors.SURFACE_5.getColor(context));
        }
    }

    public static String createUrl(String item, int size) {
        if (item != null && (item.startsWith("ea_") || item.startsWith(OfflineCoverArt.LOCAL_PREFIX)
                || item.startsWith(OfflinePackageStore.LOCAL_COVER_PREFIX))) {
            return AlbumArtContentProvider.contentUri(item).toString();
        }

        // HomeMusic: a Hub catalog track carries its cover's own address.
        if (item != null && (item.startsWith("https://") || item.startsWith("http://"))) return item;

        // TODO Removed log statement but we should considering caching cover art using a hash
        Map<String, String> params = App.getSubsonicClientInstance(false).getParams();

        StringBuilder uri = new StringBuilder();

        uri.append(App.getSubsonicClientInstance(false).getUrl());
        uri.append("getCoverArt");

        if (params.containsKey("u") && params.get("u") != null)
            uri.append("?u=").append(Util.encode(params.get("u")));
        if (params.containsKey("p") && params.get("p") != null)
            uri.append("&p=").append(params.get("p"));
        if (params.containsKey("s") && params.get("s") != null)
            uri.append("&s=").append(params.get("s"));
        if (params.containsKey("t") && params.get("t") != null)
            uri.append("&t=").append(params.get("t"));
        if (params.containsKey("v") && params.get("v") != null)
            uri.append("&v=").append(params.get("v"));
        if (params.containsKey("c") && params.get("c") != null)
            uri.append("&c=").append(params.get("c"));
        // Ignore the caller's size: one cache entry per cover survives a settings change.
        uri.append("&size=").append(CANONICAL_COVER_SIZE);

        uri.append("&id=").append(item);

        return uri.toString();
    }

    public static void loadAlbumArtBitmap(Context context,
                                          String coverId,
                                          int size,
                                          CustomTarget<Bitmap> target) {
        String url = createUrl(coverId, size);
        var builder = Glide.with(context)
                .asBitmap()
                .load(url)
                .apply(createRequestOptions(context, coverId, ResourceType.Album));
        if (shouldOnlyRetrieveFromCache(url)) {
            builder = builder.onlyRetrieveFromCache(true);
        }
        builder.into(target);
    }

    /** Shared cover request for song artwork: one URL, signature and cache policy everywhere. */
    public static void loadCoverBitmap(Context context,
                                       String coverId,
                                       CustomTarget<Bitmap> target) {
        String url = createUrl(coverId, Preferences.getImageSize());
        var builder = Glide.with(context)
                .asBitmap()
                .load(url)
                .apply(createRequestOptions(context, coverId, ResourceType.Song));
        if (shouldOnlyRetrieveFromCache(url)) {
            builder = builder.onlyRetrieveFromCache(true);
        }
        builder.into(target);
    }

    /**
     * Best-effort background fetch of {@code coverId} into Glide's disk cache under the same URL and
     * signature as the UI loads, so downloaded albums and mixes keep their covers offline.
     */
    public static void prefetchCover(@Nullable Context context, @Nullable String coverId) {
        if (context == null || coverId == null || coverId.trim().isEmpty()) return;
        final Context appContext = context.getApplicationContext();
        if (!PREFETCH_QUEUED.add(coverId)) return;
        PREFETCH_EXECUTOR.execute(() -> {
            try {
                String url = createUrl(coverId, Preferences.getImageSize());
                if (shouldOnlyRetrieveFromCache(url)) return;
                Glide.with(appContext)
                        .asBitmap()
                        .load(url)
                        .apply(createRequestOptions(appContext, coverId, ResourceType.Song))
                        .preload();
            } catch (Exception e) {
                Log.d(TAG, "Cover prefetch failed for " + coverId, e);
            } finally {
                PREFETCH_QUEUED.remove(coverId);
            }
        });
    }

    /** Covers stored on the phone (`ea_` embedded artwork) are read through this address. */
    private static final String LOCAL_ARTWORK_URI_PREFIX = AlbumArtContentProvider.contentUri("ea_").toString();
    /** Covers saved alongside downloads (`oc_`) are local files too. */
    private static final String OFFLINE_ARTWORK_URI_PREFIX =
            AlbumArtContentProvider.contentUri(OfflineCoverArt.LOCAL_PREFIX).toString();
    /** Covers stored in an offline package (`op_`) are local files too. */
    private static final String PACKAGE_ARTWORK_URI_PREFIX =
            AlbumArtContentProvider.contentUri(OfflinePackageStore.LOCAL_COVER_PREFIX).toString();

    /**
     * Data saving, forced offline and effective offline (the server does not answer) take a cover from
     * the Glide cache only. A cover that is a file on the phone is read anyway: its address is not the
     * network.
     */
    static boolean shouldOnlyRetrieveFromCache(String url) {
        if (!Preferences.isDataSavingMode()
                && !HomeServerStatus.isForcedOffline()
                && !HomeServerStatus.isEffectiveOffline()) {
            return false;
        }
        return url == null
                || (!url.startsWith(LOCAL_ARTWORK_URI_PREFIX)
                    && !url.startsWith(OFFLINE_ARTWORK_URI_PREFIX)
                    && !url.startsWith(PACKAGE_ARTWORK_URI_PREFIX));
    }

    public static class Builder {
        private final RequestManager requestManager;
        private String item;

        private Builder(Context context, String item, ResourceType type) {
            this.requestManager = Glide.with(context);

            if (item != null) {
                this.item = createUrl(item, Preferences.getImageSize());
            }

            requestManager.applyDefaultRequestOptions(createRequestOptions(context, item, type));
        }

        public static Builder from(Context context, String item, ResourceType type) {
            return new Builder(context, item, type);
        }

        public RequestBuilder<Drawable> build() {
            RequestBuilder<Drawable> builder = requestManager
                    .load(item)
                    .transition(DrawableTransitionOptions.withCrossFade());
            if (shouldOnlyRetrieveFromCache(item)) {
                builder = builder.onlyRetrieveFromCache(true);
            }
            return builder;
        }
    }
}
