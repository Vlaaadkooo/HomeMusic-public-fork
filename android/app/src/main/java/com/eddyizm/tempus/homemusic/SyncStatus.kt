package com.eddyizm.tempus.homemusic

import android.util.Log
import com.eddyizm.tempus.App
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import java.io.File

/**
 * What the sync center shows without changing anything: the queues waiting on the phone, the last time the Hub
 * took something, and the last failure. Read-only; no UI here.
 */
data class SyncStatus(
    val pendingPlayEvents: Int,
    val pendingLikes: Int,
    val pendingDislikes: Int,
    val pendingListens: Int,
    val quarantinedPlayEvents: Int,
    val playFailures: Int,
    val pendingCatalogFavorites: Int,
    val catalogFailures: Int,
    /** Epoch milliseconds of the last event or catalog command the Hub accepted; 0 — never. */
    val lastSyncAt: Long,
    val lastError: String?,
    val lastErrorAt: Long,
)

/**
 * The sync center's read-only view of the listening outbox ([HubPlays]) and the catalog favorite queue
 * ([CatalogFavorites]). Counts are read live; the last sync time and the last error are persisted in a small
 * JSON file, so a restart keeps them.
 */
object HomeMusicSync {
    private const val TAG = "HomeMusicSync"
    private const val FILE = "homemusic_sync_status.json"
    private const val MAX_ERROR = 300

    private val store by lazy { SyncStatusStore(File(App.getContext().filesDir, FILE)) }

    /** The queues and the last result; the file is read once and cached by [SyncStatusStore]. */
    @JvmStatic
    fun status(): SyncStatus = buildSyncStatus(
        counts = HubPlays.pendingEventCounts(),
        quarantinedPlayEvents = HubPlays.quarantinedEventCount(),
        playFailures = HubPlays.consecutiveFailures(),
        pendingCatalogFavorites = CatalogFavorites.pendingCount(),
        catalogFailures = CatalogFavorites.consecutiveFailures(),
        saved = store.read(),
    )

    /** Something reached the Hub: the sync center's clock. */
    internal fun synced(at: Long = System.currentTimeMillis()) {
        runCatching { store.synced(at) }.onFailure { Log.w(TAG, "could not save sync time", it) }
    }

    /** The Hub refused or did not answer; the last one is kept for the sync center. */
    internal fun failed(message: String?, at: Long = System.currentTimeMillis()) {
        val text = message?.takeIf { it.isNotBlank() } ?: return
        runCatching { store.failed(text.take(MAX_ERROR), at) }
            .onFailure { Log.w(TAG, "could not save sync error", it) }
    }
}

/** Combines the live queue counts with the persisted last result; pure, so the sync center is unit-tested. */
internal fun buildSyncStatus(
    counts: PlayEventCounts,
    quarantinedPlayEvents: Int,
    playFailures: Int,
    pendingCatalogFavorites: Int,
    catalogFailures: Int,
    saved: SyncStatusStore.Stored,
): SyncStatus = SyncStatus(
    pendingPlayEvents = counts.total,
    pendingLikes = counts.likes,
    pendingDislikes = counts.dislikes,
    pendingListens = counts.listens,
    quarantinedPlayEvents = quarantinedPlayEvents,
    playFailures = playFailures,
    pendingCatalogFavorites = pendingCatalogFavorites,
    catalogFailures = catalogFailures,
    lastSyncAt = saved.lastSyncAt,
    lastError = saved.lastError,
    lastErrorAt = saved.lastErrorAt,
)

/** The part of [SyncStatus] that outlives the process: the last successful sync and the last failure. */
internal class SyncStatusStore(private val file: File) {
    private val gson = Gson()
    private var state: Stored? = null

    internal data class Stored(
        @SerializedName("last_sync_at") val lastSyncAt: Long = 0L,
        @SerializedName("last_error") val lastError: String? = null,
        @SerializedName("last_error_at") val lastErrorAt: Long = 0L,
    )

    @Synchronized
    fun read(): Stored {
        state?.let { return it }
        // A status file is best-effort: a broken one starts empty instead of breaking the sync center.
        val loaded = try {
            if (file.exists()) gson.fromJson(file.readText(), Stored::class.java) ?: Stored() else Stored()
        } catch (_: Exception) {
            Stored()
        }
        state = loaded
        return loaded
    }

    /** Remembers the newest successful sync; an older time never replaces a newer one. */
    @Synchronized
    fun synced(at: Long) {
        val current = read()
        if (at <= current.lastSyncAt) return
        save(current.copy(lastSyncAt = at))
    }

    @Synchronized
    fun failed(message: String, at: Long) {
        save(read().copy(lastError = message, lastErrorAt = at))
    }

    private fun save(next: Stored) {
        writeAtomically(file, gson.toJson(next), "Could not replace sync status")
        state = next
    }
}
