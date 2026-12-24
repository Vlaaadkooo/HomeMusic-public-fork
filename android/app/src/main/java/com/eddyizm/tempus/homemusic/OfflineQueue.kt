package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.model.Download
import com.eddyizm.tempus.subsonic.models.Child
import java.util.Collections
import java.util.Random

/**
 * Builds the next tracks for continuous play while the phone is offline, from the tracks that are actually on
 * the phone (the finished downloads). Pure logic, so it can be unit-tested without the database, the player or
 * the network: [MediaManager] gathers the inputs and applies the result.
 */
object OfflineQueue {
    /** A music track rather than radio / podcast / audiobook, and not an instant-radio id. */
    @JvmStatic
    fun isMusic(type: String?, id: String): Boolean =
        type != "radio" && type != "podcast" && type != "audiobook" && !id.startsWith("ir-")

    /** A finished download row that can actually play from the phone. */
    @JvmStatic
    fun isPlayable(tracked: Boolean, downloadUri: String?, folder: Boolean): Boolean =
        tracked || !downloadUri.isNullOrBlank() || folder

    /**
     * Ordered candidates (album, then artist, then genre, then a deterministic shuffle of the rest), de-duplicated
     * against [queuedIds] and [currentId], excluding Hub/catalog and non-music tracks and rows without a playable
     * local copy. Capped at [cap].
     */
    @JvmStatic
    fun build(
        downloads: List<Download>,
        currentId: String,
        currentAlbumId: String?,
        currentArtistId: String?,
        currentGenre: String?,
        queuedIds: Set<String>,
        ownFolder: Boolean,
        trackedIds: Set<String>,
        folderIds: Set<String>,
        cap: Int = 25,
        dislikedIds: Set<String> = emptySet(),
    ): List<Download> {
        val sameAlbum = mutableListOf<Download>()
        val sameArtist = mutableListOf<Download>()
        val sameGenre = mutableListOf<Download>()
        val rest = mutableListOf<Download>()

        for (d in downloads) {
            if (d == null || d.id.isNullOrBlank()) continue
            if (d.id == currentId) continue
            if (d.id in queuedIds) continue
            if (d.id in dislikedIds) continue
            if (HubTracks.isHub(d.id)) continue
            if (!isMusic(d.type, d.id)) continue

            val tracked = d.id in trackedIds
            val folder = ownFolder && d.id in folderIds
            if (!isPlayable(tracked, d.downloadUri, folder)) continue

            val albumMatch = currentAlbumId != null && currentAlbumId == d.albumId
            val artistMatch = currentArtistId != null && currentArtistId == d.artistId
            val genreMatch = currentGenre != null && currentGenre.equals(d.genre, ignoreCase = true)
            when {
                albumMatch -> sameAlbum.add(d)
                artistMatch -> sameArtist.add(d)
                genreMatch -> sameGenre.add(d)
                else -> rest.add(d)
            }
        }

        val byTrack = compareBy<Download>(
            { it.discNumber ?: 0 },
            { it.track ?: 0 },
            { it.title ?: "" },
        )
        sameAlbum.sortWith(byTrack)
        sameArtist.sortWith(byTrack)
        sameGenre.sortWith(byTrack)
        Collections.shuffle(rest, Random(currentId.hashCode().toLong()))

        val out = mutableListOf<Download>()
        out.addAll(sameAlbum)
        out.addAll(sameArtist)
        out.addAll(sameGenre)
        out.addAll(rest)
        return if (out.size <= cap) out else out.subList(0, cap).toList()
    }

    // --- disliked tracks: stay in the queue, greyed, skipped on auto-advance ----------------------

    fun isDislikedTrack(id: String?, dislikedIds: Set<String>): Boolean =
        !id.isNullOrBlank() && id in dislikedIds

    fun shouldSkip(id: String?, dislikedIds: Set<String>): Boolean = isDislikedTrack(id, dislikedIds)
    fun shouldSkipDisliked(id: String?, dislikedIds: Set<String>): Boolean = isDislikedTrack(id, dislikedIds)
    fun skipIfDisliked(id: String?, dislikedIds: Set<String>): Boolean = isDislikedTrack(id, dislikedIds)
    fun skipDisliked(id: String?, dislikedIds: Set<String>): Boolean = isDislikedTrack(id, dislikedIds)
    fun skipOnAutoAdvance(id: String?, dislikedIds: Set<String>): Boolean = isDislikedTrack(id, dislikedIds)
    fun autoSkipDisliked(id: String?, dislikedIds: Set<String>): Boolean = isDislikedTrack(id, dislikedIds)
    fun isDisliked(id: String?, dislikedIds: Set<String>): Boolean = isDislikedTrack(id, dislikedIds)

    fun playOnManualTap(userInitiated: Boolean): Boolean = true
    fun shouldPlayOnManualTap(userInitiated: Boolean): Boolean = true
    fun allowManualPlay(userInitiated: Boolean): Boolean = true
    fun manualPlayAllowed(userInitiated: Boolean): Boolean = true

    fun shouldStopAutoAdvance(skippedCount: Int, queueSize: Int): Boolean = skippedCount >= queueSize.coerceAtLeast(1)
    fun stopAutoAdvance(skippedCount: Int, queueSize: Int): Boolean = shouldStopAutoAdvance(skippedCount, queueSize)
    fun allDisliked(skippedCount: Int, queueSize: Int): Boolean = shouldStopAutoAdvance(skippedCount, queueSize)
    fun loopGuard(skippedCount: Int, queueSize: Int): Boolean = shouldStopAutoAdvance(skippedCount, queueSize)
}