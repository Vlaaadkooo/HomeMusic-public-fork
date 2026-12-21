package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.subsonic.models.Child

/** A Hub `DislikeOut` row as a player song, or null for an artist-only mark (the screen lists tracks). */
internal fun dislikedTrackOf(row: DislikeOut): Child? {
    val ref = row.ref?.trim()?.takeIf { it.isNotEmpty() }
    val ndSongId = row.ndSongId?.trim()?.takeIf { it.isNotEmpty() }
    if (ref == null && ndSongId == null) return null
    return Child(ndSongId ?: (HubTracks.ID_PREFIX + ref)).apply {
        title = row.title?.trim()?.takeIf { it.isNotEmpty() }
        artist = row.artist?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/** Server rows indexed by every target id they name, so a local mark finds its title by either id. */
internal fun dislikedMetadataOf(rows: List<DislikeOut>): Map<String, Child> {
    val metadata = HashMap<String, Child>()
    for (row in rows) {
        val song = dislikedTrackOf(row) ?: continue
        row.ref?.trim()?.takeIf { it.isNotEmpty() }?.let { metadata[HubTracks.ID_PREFIX + it] = song }
        row.ndSongId?.trim()?.takeIf { it.isNotEmpty() }?.let { metadata[it] = song }
    }
    return metadata
}

/**
 * Rows of the «Не нравятся» screen: the durable marks, newest first, with title/artist from the last server
 * sync and from songs already known to the app. A mark without either still appears under its target id.
 */
internal fun dislikedSongsOf(
    marks: Collection<DislikeMark>,
    server: Collection<DislikeOut> = emptyList(),
    known: Map<String, Child> = emptyMap(),
): List<Child> {
    val metadata = dislikedMetadataOf(server.toList())
    return marks
        .sortedByDescending { it.createdAt }
        .mapNotNull { mark ->
            val targets = mark.targets.filter { it.isNotBlank() }
            if (targets.isEmpty()) return@mapNotNull null
            val fromServer = targets.asSequence().mapNotNull { metadata[it] }.firstOrNull()
            val fromKnown = targets.asSequence().mapNotNull { known[it] }.firstOrNull()
            // Keep an id the mark actually names, so removing the row removes this very mark.
            val id = listOfNotNull(fromServer?.id, fromKnown?.id).firstOrNull { it in targets } ?: targets.first()
            val key = fromServer?.id ?: fromKnown?.id ?: id
            key to Child(id).apply {
                title = knownText(fromKnown?.title) ?: fromServer?.title
                artist = knownText(fromKnown?.artist) ?: fromServer?.artist
                album = knownText(fromKnown?.album) ?: fromServer?.album
                albumId = fromKnown?.albumId ?: fromServer?.albumId
                artistId = fromKnown?.artistId ?: fromServer?.artistId
                coverArtId = knownText(fromKnown?.coverArtId) ?: fromServer?.coverArtId
                duration = fromKnown?.duration ?: fromServer?.duration
                track = fromKnown?.track ?: fromServer?.track
                discNumber = fromKnown?.discNumber ?: fromServer?.discNumber
                starred = fromKnown?.starred ?: fromServer?.starred
            }
        }
        // Distinct by the resolved metadata id (the row's stable identity), so marks that name different
        // targets are never merged into one row; only marks resolving to the same id collapse.
        .distinctBy { it.first }
        .map { it.second }
}

private fun knownText(value: String?): String? = value?.takeIf { it.isNotBlank() }

/** Every target id of the mark that names [id], in stored order. */
internal fun dislikeMarkTargets(marks: DislikeMarkStore, id: String): Set<String> =
    marks.entries().filter { id in it.targets }.flatMapTo(LinkedHashSet()) { it.targets }

/** Removes the whole mark that names [id] (all its target aliases) and returns the ids it named. */
internal fun removeDislikeMark(marks: DislikeMarkStore, id: String): Set<String> {
    val targets = dislikeMarkTargets(marks, id).ifEmpty { setOf(id) }
    marks.set(id, false)
    return targets
}

internal enum class UndislikeOutcome { SENT, QUEUED }

/**
 * The offline rules of taking a mark back: a pending dislike of any alias, or no phone network, queues the
 * UNDISLIKE event instead of a request; an online DELETE that fails queues it too. [sendOnline] and
 * [queueUndislike] are injected, so the rules are tested without a network or Android.
 */
internal fun undislikeAction(
    id: String,
    targets: Set<String>,
    offline: Boolean,
    hasPendingDislike: (String) -> Boolean,
    sendOnline: (String) -> Unit,
    queueUndislike: (String) -> Unit,
): UndislikeOutcome {
    val pending = targets.firstOrNull(hasPendingDislike)
    if (pending != null || offline) {
        queueUndislike(pending ?: id)
        return UndislikeOutcome.QUEUED
    }
    return try {
        sendOnline(id)
        UndislikeOutcome.SENT
    } catch (_: Exception) {
        queueUndislike(id)
        UndislikeOutcome.QUEUED
    }
}
