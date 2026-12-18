package com.eddyizm.tempus.homemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Undislike from the «Не нравятся» screen: durable mark removal and online/outbox choices, no network. */
class DislikedSongsActionTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val marksFile get() = File(tmp.root, "homemusic_dislike_marks.json")
    private val outboxFile get() = File(tmp.root, "homemusic_play_events.json")

    private fun event(kind: String, id: String, at: Long = 1_000L) =
        PlayEvent.of(kind, id, "app/test", at)

    private fun hasPendingDislike(outbox: PlayEventStore, id: String): Boolean =
        outbox.head(Int.MAX_VALUE).any { event ->
            event.rejected == null && event.kind == PlayEvent.DISLIKE &&
                (event.ref?.let { HubTracks.ID_PREFIX + it } ?: event.ndSongId) == id
        }

    @Test
    fun onlineUndislikeRemovesTheWholeMarkAndSendsDeleteWithoutQueueing() {
        val marks = DislikeMarkStore(marksFile)
        marks.merge(listOf(DislikeMark(setOf("hub:dz:1", "nd-1"), 1_000L)))

        val targets = removeDislikeMark(marks, "nd-1")

        assertEquals(setOf("hub:dz:1", "nd-1"), targets)
        assertEquals(emptySet<String>(), DislikeMarkStore(marksFile).all())
        val sent = mutableListOf<String>()
        val queued = mutableListOf<String>()
        val outcome = undislikeAction(
            id = "nd-1",
            targets = targets,
            offline = false,
            hasPendingDislike = { false },
            sendOnline = { sent += it },
            queueUndislike = { queued += it },
        )

        assertEquals(UndislikeOutcome.SENT, outcome)
        assertEquals(listOf("nd-1"), sent)
        assertTrue(queued.isEmpty())
        assertEquals(0, PlayEventStore(outboxFile).size())
    }

    @Test
    fun offlineUndislikeRemovesTheMarkAndQueuesTheUndislikeEvent() {
        val marks = DislikeMarkStore(marksFile)
        marks.set("nd-1", true, 1_000L)
        val outbox = PlayEventStore(outboxFile)

        val targets = removeDislikeMark(marks, "nd-1")
        val sent = mutableListOf<String>()
        val outcome = undislikeAction(
            id = "nd-1",
            targets = targets,
            offline = true,
            hasPendingDislike = { false },
            sendOnline = { sent += it },
            queueUndislike = { id -> outbox.add(event(PlayEvent.UNDISLIKE, id, 2_000L)) },
        )

        assertEquals(UndislikeOutcome.QUEUED, outcome)
        assertTrue(sent.isEmpty())
        assertEquals(emptySet<String>(), DislikeMarkStore(marksFile).all())
        val queued = PlayEventStore(outboxFile).head(Int.MAX_VALUE).single()
        assertEquals(PlayEvent.UNDISLIKE, queued.kind)
        assertEquals("nd-1", queued.ndSongId)
    }

    @Test
    fun failedOnlineUndislikeFallsBackToTheOutbox() {
        val queued = mutableListOf<String>()
        val outcome = undislikeAction(
            id = "hub:dz:5",
            targets = setOf("hub:dz:5"),
            offline = false,
            hasPendingDislike = { false },
            sendOnline = { throw IOException("Hub unreachable") },
            queueUndislike = { queued += it },
        )

        assertEquals(UndislikeOutcome.QUEUED, outcome)
        assertEquals(listOf("hub:dz:5"), queued)
    }

    @Test
    fun pendingDislikeOfAnAliasIsTakenBackInTheOutboxNotOnline() {
        val marks = DislikeMarkStore(marksFile)
        marks.merge(listOf(DislikeMark(setOf("nd-1", "hub:dz:1"), 1_000L)))
        val outbox = PlayEventStore(outboxFile)
        outbox.add(event(PlayEvent.DISLIKE, "hub:dz:1"))

        val targets = removeDislikeMark(marks, "nd-1")
        val sent = mutableListOf<String>()
        val outcome = undislikeAction(
            id = "nd-1",
            targets = targets,
            offline = false,
            hasPendingDislike = { id -> hasPendingDislike(outbox, id) },
            sendOnline = { sent += it },
            queueUndislike = { id -> outbox.add(event(PlayEvent.UNDISLIKE, id, 2_000L)) },
        )

        assertEquals(UndislikeOutcome.QUEUED, outcome)
        assertTrue(sent.isEmpty())
        assertEquals(emptySet<String>(), DislikeMarkStore(marksFile).all())
        val pending = PlayEventStore(outboxFile).head(Int.MAX_VALUE)
        assertEquals(1, pending.size)
        assertEquals(PlayEvent.UNDISLIKE, pending.single().kind)
        assertEquals("dz:1", pending.single().ref)
    }
}
