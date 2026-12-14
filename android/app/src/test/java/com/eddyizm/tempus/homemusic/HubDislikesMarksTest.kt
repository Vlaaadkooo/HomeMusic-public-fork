package com.eddyizm.tempus.homemusic

import org.junit.Assert.assertEquals
import org.junit.Test

class HubDislikesMarksTest {
    private fun mark(kind: String, id: String, at: Long = 1_000L) =
        PlayEvent.of(kind, id, "app/test", at)

    @Test
    fun dislikeMarksLibraryAndCatalogTracks() {
        val catalogId = HubTracks.ID_PREFIX + "dz:1"
        val events = listOf(
            mark(PlayEvent.DISLIKE, "nd-song-1"),
            mark(PlayEvent.DISLIKE, catalogId),
        )

        assertEquals(setOf("nd-song-1", catalogId), dislikedIdsOf(events))
    }

    @Test
    fun undislikeRemovesTheMark() {
        val events = listOf(
            mark(PlayEvent.DISLIKE, "nd-song-1", 1),
            mark(PlayEvent.UNDISLIKE, "nd-song-1", 2),
        )

        assertEquals(emptySet<String>(), dislikedIdsOf(events))
    }

    @Test
    fun newestEventWins() {
        val dislikedAgain = listOf(
            mark(PlayEvent.UNDISLIKE, "nd-song-1", 1),
            mark(PlayEvent.DISLIKE, "nd-song-1", 2),
        )
        val takenBack = listOf(
            mark(PlayEvent.DISLIKE, "nd-song-1", 1),
            mark(PlayEvent.UNDISLIKE, "nd-song-1", 2),
        )

        assertEquals(setOf("nd-song-1"), dislikedIdsOf(dislikedAgain))
        assertEquals(emptySet<String>(), dislikedIdsOf(takenBack))
    }

    @Test
    fun rejectedAndOtherEventsAreIgnored() {
        val rejected = mark(PlayEvent.DISLIKE, "nd-song-2").apply { rejected = "old hub" }
        val events = listOf(
            rejected,
            mark(PlayEvent.START, "nd-song-3"),
            mark(PlayEvent.FINISH, "nd-song-4"),
            mark(PlayEvent.DISLIKE, "nd-song-5"),
        )

        assertEquals(setOf("nd-song-5"), dislikedIdsOf(events))
    }
}
