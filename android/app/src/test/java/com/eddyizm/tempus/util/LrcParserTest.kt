package com.eddyizm.tempus.util

import com.eddyizm.tempus.subsonic.models.Line
import com.eddyizm.tempus.subsonic.models.LyricsList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserTest {

    @Test
    fun parsesSimpleLrc() {
        val lrc = "[00:12.00]Hello\n[00:15.50]World"
        val list = OfflineLyricsFetcher.parseLrc(lrc)
        assertNotNull(list)
        val lines = list!!.structuredLyrics!![0].line!!
        assertEquals(2, lines.size)
        assertEquals(12000, lines[0].start)
        assertEquals("Hello", lines[0].value)
        assertEquals(15500, lines[1].start)
        assertEquals("World", lines[1].value)
        assertTrue(list.structuredLyrics!![0].synced)
    }

    @Test
    fun parsesMultipleTimestampsPerLine() {
        val lrc = "[00:01.00][00:02.00]twice"
        val lines = OfflineLyricsFetcher.parseLrc(lrc)!!.structuredLyrics!![0].line!!
        assertEquals(2, lines.size)
        assertEquals(1000, lines[0].start)
        assertEquals(2000, lines[1].start)
        assertEquals("twice", lines[0].value)
    }

    @Test
    fun appliesOffset() {
        val lrc = "[offset:500]\n[00:01.00]line"
        val line = OfflineLyricsFetcher.parseLrc(lrc)!!.structuredLyrics!![0].line!![0]
        assertEquals(1500, line.start)
        assertEquals(500, OfflineLyricsFetcher.parseLrc(lrc)!!.structuredLyrics!![0].offset)
    }

    @Test
    fun parsesThreeDigitMilliseconds() {
        val lrc = "[00:01.234]ms"
        val line = OfflineLyricsFetcher.parseLrc(lrc)!!.structuredLyrics!![0].line!![0]
        assertEquals(1234, line.start)
    }

    @Test
    fun keepsEmptyLines() {
        val lrc = "[00:01.00]\n[00:02.00]text"
        val lines = OfflineLyricsFetcher.parseLrc(lrc)!!.structuredLyrics!![0].line!!
        assertEquals(2, lines.size)
        assertEquals("", lines[0].value)
    }

    @Test
    fun returnsNullForPlain() {
        assertNull(OfflineLyricsFetcher.parseLrc("just plain lyrics"))
    }

    @Test
    fun returnsNullForEmpty() {
        assertNull(OfflineLyricsFetcher.parseLrc(""))
        assertNull(OfflineLyricsFetcher.parseLrc("   "))
    }
}