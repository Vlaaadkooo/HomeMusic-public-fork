package com.eddyizm.tempus.homemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SyncStatusTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun theLastSyncTimeAndErrorSurviveARestart() {
        val file = tmp.root.resolve("sync.json")
        SyncStatusStore(file).apply {
            synced(1_000)
            failed("Hub did not answer", 2_000)
        }
        val again = SyncStatusStore(file).read()
        assertEquals(1_000, again.lastSyncAt)
        assertEquals("Hub did not answer", again.lastError)
        assertEquals(2_000, again.lastErrorAt)
    }

    @Test
    fun anOlderSyncDoesNotMoveTheClockBack() {
        val file = tmp.root.resolve("sync.json")
        val store = SyncStatusStore(file)
        store.synced(5_000)
        store.synced(3_000)
        assertEquals(5_000, SyncStatusStore(file).read().lastSyncAt)
    }

    @Test
    fun aLaterErrorKeepsTheLastSyncTime() {
        val file = tmp.root.resolve("sync.json")
        SyncStatusStore(file).apply {
            synced(5_000)
            failed("Hub refused the event (400)", 6_000)
        }
        val stored = SyncStatusStore(file).read()
        assertEquals(5_000, stored.lastSyncAt)
        assertEquals("Hub refused the event (400)", stored.lastError)
        assertEquals(6_000, stored.lastErrorAt)
    }

    @Test
    fun anUnreadableStatusFileStartsEmpty() {
        val file = tmp.root.resolve("sync.json").apply { writeText("{not json") }
        val stored = SyncStatusStore(file).read()
        assertEquals(0L, stored.lastSyncAt)
        assertNull(stored.lastError)
        assertEquals(0L, stored.lastErrorAt)
    }

    @Test
    fun theStatusCombinesLiveAccessorsWithThePersistedResult() {
        val saved = SyncStatusStore.Stored(
            lastSyncAt = 9_000L,
            lastError = "Hub refused the event (400)",
            lastErrorAt = 10_000L,
        )
        val status = buildSyncStatus(
            counts = PlayEventCounts(likes = 2, dislikes = 3, listens = 4),
            quarantinedPlayEvents = 1,
            playFailures = 2,
            pendingCatalogFavorites = 5,
            catalogFailures = 1,
            saved = saved,
        )
        assertEquals(9, status.pendingPlayEvents)
        assertEquals(2, status.pendingLikes)
        assertEquals(3, status.pendingDislikes)
        assertEquals(4, status.pendingListens)
        assertEquals(1, status.quarantinedPlayEvents)
        assertEquals(2, status.playFailures)
        assertEquals(5, status.pendingCatalogFavorites)
        assertEquals(1, status.catalogFailures)
        assertEquals(9_000L, status.lastSyncAt)
        assertEquals("Hub refused the event (400)", status.lastError)
        assertEquals(10_000L, status.lastErrorAt)
    }

    @Test
    fun aFreshStatusHasNothingPendingAndNeverSynced() {
        val status = buildSyncStatus(
            counts = PlayEventCounts(0, 0, 0),
            quarantinedPlayEvents = 0,
            playFailures = 0,
            pendingCatalogFavorites = 0,
            catalogFailures = 0,
            saved = SyncStatusStore.Stored(),
        )
        assertEquals(0, status.pendingPlayEvents)
        assertEquals(0L, status.lastSyncAt)
        assertNull(status.lastError)
        assertEquals(0L, status.lastErrorAt)
    }
}
