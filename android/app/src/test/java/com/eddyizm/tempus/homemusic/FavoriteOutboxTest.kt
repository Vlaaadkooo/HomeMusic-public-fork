package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.model.Favorite
import org.junit.Assert.assertEquals
import org.junit.Test

class FavoriteOutboxTest {
    private fun row(ts: Long, song: String? = null, album: String? = null, artist: String? = null, star: Boolean = true) =
        Favorite(ts, song, album, artist, star)

    @Test
    fun onlyTheNewestDecisionOfEachItemIsSentOldestFirst() {
        val rows = listOf(row(3, song = "s1", star = false), row(1, song = "s1"), row(2, album = "al"))
        val (keep, superseded) = FavoriteOutbox.newestPerKey(rows)
        assertEquals(listOf(2L, 3L), keep.map { it.timestamp })
        assertEquals(listOf(1L), superseded.map { it.timestamp })
    }

    @Test
    fun aRepeatedDecisionOfTheSameItemLeavesNothingDuplicated() {
        val rows = listOf(row(5, artist = "ar"), row(6, artist = "ar"), row(7, artist = "ar", star = false))
        val (keep, superseded) = FavoriteOutbox.newestPerKey(rows)
        assertEquals(listOf(7L), keep.map { it.timestamp })
        assertEquals(listOf(5L, 6L), superseded.map { it.timestamp })
        assertEquals(emptyList<Favorite>(), FavoriteOutbox.newestPerKey(keep).second)
    }
}
