package com.eddyizm.tempus.homemusic

import java.text.DateFormat
import java.util.Date

/** Pending counts as the sync center shows them: ♥ includes the catalog favorites queue. */
internal data class SyncCenterCounts(val likes: Int, val dislikes: Int, val listens: Int)

internal fun syncCenterCounts(status: SyncStatus): SyncCenterCounts = SyncCenterCounts(
    likes = status.pendingLikes + status.pendingCatalogFavorites,
    dislikes = status.pendingDislikes,
    listens = status.pendingListens,
)

/** Failed attempts of the listening outbox and the catalog favorites queue together. */
internal fun syncCenterFailures(status: SyncStatus): Int = status.playFailures + status.catalogFailures

/** A readable date and time, or null when the Hub has not accepted anything yet. */
internal fun syncCenterTime(at: Long): String? =
    if (at <= 0L) null
    else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(at))

/**
 * Runs both manual flush triggers (the listening events and the catalog favorite queue) even when the first one
 * fails, and returns the error so the screen can show it. Pure seam: the tests call it without a network.
 */
internal fun triggerSyncCenterFlush(flushPlays: () -> Unit, flushFavorites: () -> Unit): Throwable? {
    val playsError = runCatching(flushPlays).exceptionOrNull()
    val favoritesError = runCatching(flushFavorites).exceptionOrNull()
    return playsError ?: favoritesError
}
