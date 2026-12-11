package com.eddyizm.tempus.ui.adapter;

import com.eddyizm.tempus.model.Download;
import com.eddyizm.tempus.model.DownloadStack;
import com.eddyizm.tempus.subsonic.models.Child;
import com.eddyizm.tempus.util.Constants;
import com.eddyizm.tempus.util.ExternalAudioMatch;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Groups downloaded songs for {@link DownloadHorizontalAdapter} in a single pass.
 * Pure Java with no Android types, so it runs off the main thread and in JVM tests.
 */
public final class DownloadGrouping {

    public static final class Result {
        public final List<Child> grouped;
        public final List<Child> shuffling;
        public final Map<String, Integer> counts;

        Result(List<Child> grouped, List<Child> shuffling, Map<String, Integer> counts) {
            this.grouped = grouped;
            this.shuffling = shuffling;
            this.counts = counts;
        }
    }

    private DownloadGrouping() {
    }

    public static Result compute(String view, String filterKey, String filterValue, List<Child> songs) {
        String resolvedView = normalizeView(view);
        List<Child> uniqueSongs = deduplicateTracks(songs);
        // Filter first: with a filter, a group must be represented by a matching song. Filtering after
        // picking the first song of each group would hide an album when its first track does not match.
        List<Child> filteredSongs = filter(filterKey, filterValue, uniqueSongs);

        List<Child> grouped = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Child song : filteredSongs) {
            String key = groupKey(resolvedView, song);
            if (key == null || !seen.add(key)) continue;
            grouped.add(song);
        }

        if (Constants.DOWNLOAD_TYPE_ARTIST.equals(resolvedView)) {
            grouped.sort(Comparator.comparing(Child::getArtist, Comparator.nullsLast(Comparator.naturalOrder())));
        }

        return new Result(grouped, new ArrayList<>(filteredSongs), countGroups(resolvedView, filteredSongs));
    }

    /**
     * Grouping result for one level of the stack, as the downloads screen shows it. The level is the
     * single input the screen and the adapter share, so a filter change recomputes from the same
     * list instead of from a snapshot taken when the screen was first opened.
     */
    public static Result computeForLevel(DownloadStack level, List<Child> songs) {
        if (level == null) {
            return compute(Constants.DOWNLOAD_TYPE_TRACK, Constants.DOWNLOAD_TYPE_TRACK, null, songs);
        }
        return compute(displayView(level), level.getId(), level.getView(), songs);
    }

    /**
     * Layout for a stack level. With a filter value the screen shows tracks, except inside an artist
     * where it shows the artist's albums.
     */
    public static String displayView(DownloadStack level) {
        if (level == null) return Constants.DOWNLOAD_TYPE_TRACK;

        boolean topLevel = level.getView() == null;
        switch (normalizeView(level.getId())) {
            case Constants.DOWNLOAD_TYPE_ALBUM:
                return topLevel ? Constants.DOWNLOAD_TYPE_ALBUM : Constants.DOWNLOAD_TYPE_TRACK;
            case Constants.DOWNLOAD_TYPE_ARTIST:
                return topLevel ? Constants.DOWNLOAD_TYPE_ARTIST : Constants.DOWNLOAD_TYPE_ALBUM;
            case Constants.DOWNLOAD_TYPE_GENRE:
                return topLevel ? Constants.DOWNLOAD_TYPE_GENRE : Constants.DOWNLOAD_TYPE_TRACK;
            case Constants.DOWNLOAD_TYPE_YEAR:
                return topLevel ? Constants.DOWNLOAD_TYPE_YEAR : Constants.DOWNLOAD_TYPE_TRACK;
            case Constants.DOWNLOAD_TYPE_PLAYLIST:
                return topLevel ? Constants.DOWNLOAD_TYPE_PLAYLIST : Constants.DOWNLOAD_TYPE_TRACK;
            case Constants.DOWNLOAD_TYPE_TRACK:
            default:
                return Constants.DOWNLOAD_TYPE_TRACK;
        }
    }

    /** A known grouping type, falling back to tracks for a missing or stale preference. */
    public static String normalizeView(String view) {
        if (view == null) return Constants.DOWNLOAD_TYPE_TRACK;
        switch (view) {
            case Constants.DOWNLOAD_TYPE_TRACK:
            case Constants.DOWNLOAD_TYPE_ALBUM:
            case Constants.DOWNLOAD_TYPE_ARTIST:
            case Constants.DOWNLOAD_TYPE_GENRE:
            case Constants.DOWNLOAD_TYPE_YEAR:
            case Constants.DOWNLOAD_TYPE_PLAYLIST:
                return view;
            default:
                return Constants.DOWNLOAD_TYPE_TRACK;
        }
    }

    /**
     * Reconcile a legacy local: row with its server-ID row if indexing previously failed between
     * creating the local row and attaching the matched library row. Never collapse two server
     * records, since two library IDs may represent distinct versions with identical tags.
     */
    private static List<Child> deduplicateTracks(List<Child> songs) {
        List<Child> unique = new ArrayList<>();
        if (songs == null) return unique;
        Set<String> ids = new HashSet<>();
        for (Child song : songs) {
            if (song == null || !ids.add(song.getId())) continue;
            int duplicateIndex = findLocalLibraryDuplicate(unique, song);
            if (duplicateIndex >= 0) {
                if (isLocalId(unique.get(duplicateIndex).getId()) && !isLocalId(song.getId())) {
                    unique.set(duplicateIndex, song);
                }
                continue;
            }
            unique.add(song);
        }
        return unique;
    }

    private static int findLocalLibraryDuplicate(List<Child> songs, Child candidate) {
        for (int i = 0; i < songs.size(); i++) {
            Child current = songs.get(i);
            if (isLocalId(current.getId()) == isLocalId(candidate.getId())) continue;
            if (sameTrackMetadata(current, candidate)) return i;
        }
        return -1;
    }

    private static boolean sameTrackMetadata(Child one, Child other) {
        String oneTitle = ExternalAudioMatch.normalize(one.getTitle());
        String oneArtist = ExternalAudioMatch.normalize(one.getArtist());
        String otherArtist = ExternalAudioMatch.normalize(other.getArtist());
        if (oneTitle.isEmpty() || !oneTitle.equals(ExternalAudioMatch.normalize(other.getTitle()))) {
            return false;
        }
        if (!oneArtist.isEmpty() && !otherArtist.isEmpty() && !oneArtist.equals(otherArtist)) return false;

        String oneAlbum = ExternalAudioMatch.normalize(one.getAlbum());
        String otherAlbum = ExternalAudioMatch.normalize(other.getAlbum());
        if (!oneAlbum.isEmpty() && !otherAlbum.isEmpty() && !oneAlbum.equals(otherAlbum)) return false;

        Integer oneDuration = one.getDuration();
        Integer otherDuration = other.getDuration();
        if (oneDuration != null && oneDuration > 0 && otherDuration != null && otherDuration > 0) {
            return Math.abs(oneDuration - otherDuration) <= Math.max(3, (int) (oneDuration * 0.02));
        }
        return !oneArtist.isEmpty() && oneArtist.equals(otherArtist) && !oneAlbum.isEmpty() && oneAlbum.equals(otherAlbum);
    }

    private static boolean isLocalId(String id) {
        return id != null && id.startsWith("local:");
    }

    /** Songs matching the filter, as the detail views expect; a null value keeps everything. */
    public static List<Child> filter(String filterKey, String filterValue, List<Child> songs) {
        if (songs == null) return new ArrayList<>();
        if (filterValue == null) return new ArrayList<>(songs);
        List<Child> matches = new ArrayList<>();
        for (Child song : songs) {
            if (matchesFilter(filterKey, filterValue, song)) matches.add(song);
        }
        return matches;
    }

    /** Count of songs in a group, 0 for a missing key. */
    public static int countOf(Map<String, Integer> counts, String key) {
        if (key == null) return 0;
        Integer count = counts.get(key);
        return count == null ? 0 : count;
    }

    static String groupKey(String view, Child song) {
        return groupValue(view, song);
    }

    /**
     * Value that identifies a group and can also be used as a filter value. Ids fall back to
     * names because external files and old rows may have no library id at all.
     */
    public static String groupValue(String view, Child song) {
        if (song == null) return null;
        switch (normalizeView(view)) {
            case Constants.DOWNLOAD_TYPE_TRACK:
                return song.getId();
            case Constants.DOWNLOAD_TYPE_ALBUM:
                return firstNonEmpty(song.getAlbumId(), song.getAlbum());
            case Constants.DOWNLOAD_TYPE_ARTIST:
                return firstNonEmpty(song.getArtistId(), song.getArtist());
            case Constants.DOWNLOAD_TYPE_GENRE:
                return song.getGenre();
            case Constants.DOWNLOAD_TYPE_YEAR:
                return song.getYear() == null ? null : String.valueOf(song.getYear());
            case Constants.DOWNLOAD_TYPE_PLAYLIST:
                return song instanceof Download ? ((Download) song).getPlaylistId() : null;
            default:
                return null;
        }
    }

    private static String firstNonEmpty(String preferred, String fallback) {
        return preferred != null && !preferred.isEmpty() ? preferred : fallback;
    }

    private static Map<String, Integer> countGroups(String view, List<Child> songs) {
        if (Constants.DOWNLOAD_TYPE_TRACK.equals(view)) return Collections.emptyMap();

        Map<String, Integer> counts = new HashMap<>();
        for (Child song : songs) {
            String key = groupKey(view, song);
            if (key != null) counts.merge(key, 1, Integer::sum);
        }
        return counts;
    }

    static boolean matchesFilter(String filterKey, String filterValue, Child song) {
        if (filterKey == null || filterValue == null || song == null) return true;
        switch (filterKey) {
            case Constants.DOWNLOAD_TYPE_TRACK:
                return Objects.equals(song.getId(), filterValue);
            case Constants.DOWNLOAD_TYPE_ALBUM:
                return Objects.equals(song.getAlbumId(), filterValue)
                        || Objects.equals(song.getAlbum(), filterValue);
            case Constants.DOWNLOAD_TYPE_GENRE:
                return Objects.equals(song.getGenre(), filterValue);
            case Constants.DOWNLOAD_TYPE_YEAR:
                return Objects.equals(song.getYear(), parseYear(filterValue));
            case Constants.DOWNLOAD_TYPE_ARTIST:
                return Objects.equals(song.getArtistId(), filterValue)
                        || Objects.equals(song.getArtist(), filterValue);
            case Constants.DOWNLOAD_TYPE_PLAYLIST:
                return song instanceof Download && Objects.equals(((Download) song).getPlaylistId(), filterValue);
            default:
                return true;
        }
    }

    private static Integer parseYear(String value) {
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException exception) {
            return null;
        }
    }
}
