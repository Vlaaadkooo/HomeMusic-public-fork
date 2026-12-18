package com.eddyizm.tempus.homemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HubDislikesMarksTest {
    @get:Rule
    val tmp = TemporaryFolder()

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

    // --- the marks file: the outbox only delivers a mark, so a flush cannot clear it ------------------

    private val outboxFile get() = File(tmp.root, "homemusic_play_events.json")
    private val marksFile get() = File(tmp.root, "homemusic_dislike_marks.json")

    @Test
    fun sentMarkSurvivesTheFlushAndARestart() {
        val id = "nd-song-1"
        val outbox = PlayEventStore(outboxFile)

        // offline: the mark is written by the tap, the event waits in the outbox
        DislikeMarkStore(marksFile).set(id, true)
        outbox.add(mark(PlayEvent.DISLIKE, id))

        // the Hub takes the event and the outbox drops it
        outbox.remove(outbox.head(Int.MAX_VALUE))
        assertEquals(0, outbox.size())

        // restart: the mark is read from its own file, which the flush never touched
        assertEquals(setOf(id), DislikeMarkStore(marksFile).all())
    }

    @Test
    fun undoneMarkStaysUndoneAfterARestart() {
        val id = "nd-song-1"
        DislikeMarkStore(marksFile).set(id, true)
        DislikeMarkStore(marksFile).set(id, false)

        assertEquals(emptySet<String>(), DislikeMarkStore(marksFile).all())
    }

    // --- syncing the Hub's dislike rows into the durable marks ----------------------------------

    @Test
    fun serverRowsAreParsedAndKeepBothTrackIds() {
        val json = """
            [
              {"id": 7, "ref": "dz:1", "nd_song_id": "nd-1", "artist_ref": null,
               "artist": "Artist", "title": "Track", "source": "pwa",
               "created_at": "2026-01-02T03:04:05.678901"},
              {"id": 8, "ref": null, "nd_song_id": null, "artist_ref": "dz:artist:5",
               "artist": "Artist", "title": null, "source": "pwa",
               "created_at": "2026-01-02T03:04:06Z"}
            ]
        """.trimIndent()
        val rows = HubClient.gson.fromJson(json, Array<DislikeOut>::class.java).toList()

        assertEquals(2, rows.size)
        assertEquals(7L, rows[0].id)
        assertEquals("nd-1", rows[0].ndSongId)
        val marks = dislikeMarksOf(rows)
        assertEquals(1, marks.size)
        assertEquals(setOf("hub:dz:1", "nd-1"), marks.single().targets)
        assertEquals(parseHubTime("2026-01-02T03:04:05.678Z"), marks.single().createdAt)
    }

    @Test
    fun timestampsWithFractionsAndZonesAreComparable() {
        val utc = parseHubTime("2026-01-02T03:04:05.5Z")
        assertEquals(utc, parseHubTime("2026-01-02T06:04:05.500+03:00"))
        assertEquals(utc, parseHubTime("2026-01-02T03:04:05.5"))
        assertEquals(0L, parseHubTime("not a date"))
    }

    @Test
    fun mergingKeepsLocalMarksAndTheNewestCreatedAt() {
        val local = listOf(DislikeMark("nd-local", 100L), DislikeMark("nd-1", 100L))
        val server = dislikeMarksOf(listOf(
            DislikeOut().apply {
                ref = "dz:1"
                ndSongId = "nd-1"
                createdAt = "1970-01-01T00:00:02Z"
            },
        ))

        val merged = mergeDislikeMarks(local, server)

        assertEquals(2, merged.size)
        val track = merged.first { "nd-1" in it.targets }
        assertEquals(setOf("nd-1", "hub:dz:1"), track.targets)
        assertEquals(2_000L, track.createdAt)
        assertEquals(setOf("nd-local"), merged.first { "nd-local" in it.targets }.targets)
    }

    @Test
    fun aNewerLocalMarkKeepsItsCreatedAt() {
        val local = listOf(DislikeMark("nd-1", 3_000L))
        val server = listOf(DislikeMark(setOf("nd-1", "hub:dz:1"), 2_000L))

        val merged = mergeDislikeMarks(local, server)

        assertEquals(1, merged.size)
        assertEquals(3_000L, merged.single().createdAt)
        assertEquals(setOf("nd-1", "hub:dz:1"), merged.single().targets)
    }

    @Test
    fun mergedServerMarksSurviveARestartAndClear() {
        val store = DislikeMarkStore(marksFile)
        assertTrue(store.merge(listOf(DislikeMark(setOf("hub:dz:1", "nd-1"), 2_000L))))
        assertFalse(store.merge(listOf(DislikeMark("hub:dz:1", 1_000L))))

        val restarted = DislikeMarkStore(marksFile)
        assertEquals(setOf("hub:dz:1", "nd-1"), restarted.all())
        assertEquals(2_000L, restarted.createdAt("nd-1"))

        restarted.set("nd-1", false)
        assertEquals(emptySet<String>(), DislikeMarkStore(marksFile).all())

        restarted.merge(listOf(DislikeMark("nd-2", 1L)))
        restarted.clear()
        assertEquals(emptySet<String>(), DislikeMarkStore(marksFile).all())
    }

    @Test
    fun oldMarksFileWithPlainIdsStillLoads() {
        marksFile.writeText("""["nd-old","hub:dz:2"]""")

        assertEquals(setOf("nd-old", "hub:dz:2"), DislikeMarkStore(marksFile).all())
    }
}
