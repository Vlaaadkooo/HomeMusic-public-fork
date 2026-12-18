package com.eddyizm.tempus.homemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SyncCenterModelTest {
    private fun status(
        playLikes: Int = 0,
        playDislikes: Int = 0,
        listens: Int = 0,
        catalogFavorites: Int = 0,
        playFailures: Int = 0,
        catalogFailures: Int = 0,
        quarantined: Int = 0,
        lastSyncAt: Long = 0L,
        lastError: String? = null,
        lastErrorAt: Long = 0L,
    ) = SyncStatus(
        pendingPlayEvents = playLikes + playDislikes + listens,
        pendingLikes = playLikes,
        pendingDislikes = playDislikes,
        pendingListens = listens,
        quarantinedPlayEvents = quarantined,
        playFailures = playFailures,
        pendingCatalogFavorites = catalogFavorites,
        catalogFailures = catalogFailures,
        lastSyncAt = lastSyncAt,
        lastError = lastError,
        lastErrorAt = lastErrorAt,
    )

    @Test
    fun heartsIncludeTheCatalogFavoritesQueue() {
        val counts = syncCenterCounts(status(
            playLikes = 2, playDislikes = 1, listens = 3, catalogFavorites = 4,
        ))
        assertEquals(SyncCenterCounts(likes = 6, dislikes = 1, listens = 3), counts)
    }

    @Test
    fun failuresAddUpAcrossBothQueues() {
        assertEquals(5, syncCenterFailures(status(playFailures = 2, catalogFailures = 3)))
    }

    @Test
    fun aMissingSyncTimeHasNoDate() {
        assertNull(syncCenterTime(0L))
        assertNotNull(syncCenterTime(1_700_000_000_000L))
    }

    @Test
    fun manualSendTriggersBothQueues() {
        val calls = mutableListOf<String>()
        val error = triggerSyncCenterFlush(
            flushPlays = { calls += "plays" },
            flushFavorites = { calls += "favorites" },
        )
        assertNull(error)
        assertEquals(listOf("plays", "favorites"), calls)
    }

    @Test
    fun manualSendStillFlushesFavoritesWhenPlaysFail() {
        val calls = mutableListOf<String>()
        val error = triggerSyncCenterFlush(
            flushPlays = { calls += "plays"; throw IllegalStateException("offline") },
            flushFavorites = { calls += "favorites" },
        )
        assertEquals("offline", error?.message)
        assertEquals(listOf("plays", "favorites"), calls)
    }

    @Test
    fun manualSendReportsAFavoriteFailureAfterPlaysWereTriggered() {
        val calls = mutableListOf<String>()
        val error = triggerSyncCenterFlush(
            flushPlays = { calls += "plays" },
            flushFavorites = { calls += "favorites"; throw IllegalStateException("signed out") },
        )
        assertEquals("signed out", error?.message)
        assertEquals(listOf("plays", "favorites"), calls)
    }
}
