package com.eddyizm.tempus.util

import com.eddyizm.tempus.subsonic.models.Line
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsTimelineTest {

    private fun line(start: Int, value: String): Line {
        val l = Line()
        l.start = start
        l.value = value
        return l
    }

    @Test
    fun activeLineIndexBasic() {
        val lines = listOf(line(0, "a"), line(5000, "b"), line(10000, "c"))
        assertEquals(-1, LyricsTimeline.activeLineIndex(emptyList(), 0))
        assertEquals(0, LyricsTimeline.activeLineIndex(lines, 0))
        assertEquals(0, LyricsTimeline.activeLineIndex(lines, 4999))
        assertEquals(1, LyricsTimeline.activeLineIndex(lines, 5000))
        assertEquals(2, LyricsTimeline.activeLineIndex(lines, 20000))
    }

    @Test
    fun sweepWeightsAndSweepAt() {
        val cum = LyricsTimeline.sweepWeights("ab")
        assertEquals(3, cum.size)
        val res = LyricsTimeline.sweepAt(cum, 0.5)
        assertEquals(true, res[0] >= 0)
    }

    @Test
    fun scrollTargetPlacesLineAtFraction() {
        val scroll = LyricsTimeline.scrollTarget(300, 340, 100, 0.28)
        val center = (300 + 340) / 2
        assertEquals(center - (100 * 0.28).toInt(), scroll)
    }

    @Test
    fun scrollTargetClampsNegative() {
        assertEquals(0, LyricsTimeline.scrollTarget(0, 10, 500, 0.28))
    }
}