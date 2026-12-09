package com.eddyizm.tempus.service

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class PrewarmWindowIndicesTest {

    private fun timelineOf(vararg next: Pair<Int, Int>): Timeline {
        val timeline = mock<Timeline>()
        whenever(timeline.windowCount).thenReturn(10)
        next.forEach { (from, to) ->
            whenever(timeline.getNextWindowIndex(from, Player.REPEAT_MODE_OFF, true)).thenReturn(to)
        }
        return timeline
    }

    @Test
    fun theCurrentWindowAndTheNextTwoInPlaybackOrderArePrewarmed() {
        // Playback order under shuffle is not window order: 2 -> 7 -> 4, and no further.
        val timeline = timelineOf(2 to 7, 7 to 4, 4 to 9)

        assertEquals(listOf(2, 7, 4), prewarmWindowIndices(timeline, 2))
    }

    @Test
    fun theLastTrackPrewarmsOnlyItself() {
        val timeline = timelineOf(9 to C.INDEX_UNSET)

        assertEquals(listOf(9), prewarmWindowIndices(timeline, 9))
    }

    @Test
    fun withoutACurrentWindowNothingIsPrewarmed() {
        val timeline = timelineOf()

        assertTrue(prewarmWindowIndices(timeline, C.INDEX_UNSET).isEmpty())
        assertTrue(prewarmWindowIndices(timeline, 10).isEmpty())
    }
}
