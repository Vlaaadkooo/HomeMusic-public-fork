package com.eddyizm.tempus.homemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueRemapTest {
    private val stream = "https://192.0.2.10/rest/stream?id=s1&u=user&t=token&s=salt&v=1.16.1&c=tempus"
    private val local = "content://example.com/tree/track.flac"

    @Test
    fun aDownloadedTrackInAnOnlineQueueSwitchesToItsFile() {
        // The queue item was built online (stream URL); the track is on the phone when offline.
        assertTrue(QueueRemap.replaces(queuedUri = stream, mappedUri = local))
        assertEquals(listOf(0), QueueRemap.replaceOffsets(listOf(stream), listOf(local)))
    }

    @Test
    fun aTrackWithoutACopyStaysAsItIs() {
        assertFalse("nothing on the phone maps to no URI", QueueRemap.replaces(stream, null))
        assertFalse("still a stream", QueueRemap.replaces(stream, "https://192.0.2.11/rest/stream?id=s1"))
        assertFalse(QueueRemap.replaces(null, null))
        assertEquals(
            emptyList<Int>(),
            QueueRemap.replaceOffsets(listOf(stream), listOf("https://192.0.2.11/rest/stream?id=s1")),
        )
    }

    @Test
    fun aTrackAlreadyPlayingFromItsFileIsNotReplaced() {
        assertFalse(QueueRemap.replaces(queuedUri = local, mappedUri = local))
        assertTrue(QueueRemap.replaces(queuedUri = "file:///storage/emulated/0/old.flac", mappedUri = local))
    }

    @Test
    fun onlyTheDownloadedItemsOfTheSliceAreReplaced() {
        // The slice starts at the playing item; the second item has no copy on the phone.
        val queued = listOf(stream, stream, local, null)
        val mapped = listOf(local, null, local, local)

        assertEquals(listOf(0, 3), QueueRemap.replaceOffsets(queued, mapped))
    }

    @Test
    fun aDownloadFinishedAfterTheQueueWasBuiltIsPickedUp() {
        // The queue was built before the download: it still carries the stream URL. The re-map
        // reads the downloads again and gives the file URI, so the item is replaced.
        val queuedBeforeDownload = listOf(stream)
        assertTrue(QueueRemap.replaces(queuedBeforeDownload.single(), local))
        assertEquals(listOf(0), QueueRemap.replaceOffsets(queuedBeforeDownload, listOf(local)))
    }

    @Test
    fun skipDislikedOnAutoAdvance() {
        assertTrue(QueueRemap.shouldSkip("t1", setOf("t1")))
        assertFalse(QueueRemap.shouldSkip("t2", setOf("t1")))
    }

    @Test
    fun playOnManualTap() {
        assertTrue(QueueRemap.shouldPlayOnManualTap(true))
    }

    @Test
    fun stopAutoAdvanceWhenAllDisliked() {
        assertTrue(QueueRemap.shouldStopAutoAdvance(3, 3))
        assertFalse(QueueRemap.shouldStopAutoAdvance(1, 3))
    }
}
