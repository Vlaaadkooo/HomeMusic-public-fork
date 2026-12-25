package com.eddyizm.tempus.util;

import com.eddyizm.tempus.subsonic.models.Child;

import java.util.Objects;

/**
 * Tracks the currently playing media id and a generation counter so that stale network responses
 * cannot overwrite a newer track. Pure, JVM-testable logic.
 */
public class LiveMediaTracker {

    private String currentSongId;
    private int generation;
    private Child liveMedia;

    public String getCurrentSongId() {
        return currentSongId;
    }

    public int getGeneration() {
        return generation;
    }

    public Child getLiveMedia() {
        return liveMedia;
    }

    /** Begin tracking a new track; increments the generation and stores the local fallback. */
    public int beginTrack(String mediaId, Child localCandidate) {
        currentSongId = mediaId;
        generation++;
        liveMedia = localCandidate;
        return generation;
    }

    /** Apply a network enrichment result only if it still matches the current track/generation. */
    public boolean applyNetworkResult(int requestGeneration, String mediaId, Child song) {
        if (requestGeneration != generation) {
            return false;
        }
        if (!Objects.equals(currentSongId, mediaId)) {
            return false;
        }
        if (song == null) {
            return false;
        }
        liveMedia = song;
        return true;
    }

    public void clear() {
        currentSongId = null;
        liveMedia = null;
    }
}