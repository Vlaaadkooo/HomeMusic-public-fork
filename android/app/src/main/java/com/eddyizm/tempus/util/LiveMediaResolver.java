package com.eddyizm.tempus.util;

import androidx.media3.common.MediaItem;

import com.eddyizm.tempus.homemusic.HubTracks;
import com.eddyizm.tempus.model.Download;
import com.eddyizm.tempus.subsonic.models.Child;

import java.util.List;

/**
 * Pure helper that picks the best locally available {@link Child} for a given media id, so the player
 * screen never has to wait for (or depend solely on) a network request to {@code SongRepository.getSong}.
 */
public final class LiveMediaResolver {

    private LiveMediaResolver() {
    }

    public static Child resolveLocal(String mediaType, String mediaId,
                                    MediaItem mediaItem,
                                    List<Child> queue,
                                    Download download) {
        if (mediaId == null || mediaId.isEmpty()) {
            return null;
        }
        if (mediaType != null && !Constants.MEDIA_TYPE_MUSIC.equals(mediaType)) {
            return null;
        }
        if (HubTracks.isHub(mediaId)) {
            return HubTracks.song(mediaId);
        }
        if (queue != null) {
            for (Child candidate : queue) {
                if (candidate != null && mediaId.equals(candidate.getId())) {
                    return candidate;
                }
            }
        }
        if (download != null && mediaId.equals(download.getId())) {
            return download;
        }
        if (mediaItem != null) {
            Child mapped = MappingUtil.mapToChild(mediaItem);
            if (mapped != null && mediaId.equals(mapped.getId())) {
                return mapped;
            }
        }
        // Last resort: at least a stub carrying the id, never the previous track.
        return new Child(mediaId);
    }
}