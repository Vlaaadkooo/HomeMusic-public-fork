package com.eddyizm.tempus.util

import com.eddyizm.tempus.subsonic.models.Child
import com.eddyizm.tempus.subsonic.models.Line
import com.eddyizm.tempus.subsonic.models.LyricsList
import com.eddyizm.tempus.subsonic.models.StructuredLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class EmbeddedLyricsReaderTest {

    @Test
    fun readsId3v23UsltUtf8() {
        val lyrics = "Line one\nLine two"
        val data = id3v23Uslt(lyrics)

        assertEquals(lyrics, EmbeddedLyricsReader.parse(data))
    }

    @Test
    fun readsFlacVorbisCommentLyrics() {
        val data = flacWithComment("LYRICS=Hello from FLAC")

        assertEquals("Hello from FLAC", EmbeddedLyricsReader.parse(data))
    }

    @Test
    fun readsOggOpusTagsLyrics() {
        val data = opusTagsComment("UNSYNCEDLYRICS=Hello from Opus")

        assertEquals("Hello from Opus", EmbeddedLyricsReader.parse(data))
    }

    @Test
    fun readsMp4LyricAtom() {
        val data = mp4Lyrics("Hello from MP4")

        assertEquals("Hello from MP4", EmbeddedLyricsReader.parse(data))
    }

    @Test
    fun returnsNullWhenNoLyricsTagExists() {
        val noLyrics = flacWithComment("ARTIST=Someone")
        assertNull(EmbeddedLyricsReader.parse(noLyrics))
        assertNull(EmbeddedLyricsReader.parse(ByteArray(0)))
    }

    @Test
    fun buildsTextAndStructuredLyricsCaches() {
        val song = Child("s1").apply {
            artist = "Artist"
            title = "Title"
        }

        val text = OfflineLyricsFetcher.buildTextCache("s1", song, "one\ntwo", 42L)
        assertEquals("s1", text.songId)
        assertEquals("Artist", text.artist)
        assertEquals("Title", text.title)
        assertEquals("one\ntwo", text.lyrics)
        assertNull(text.structuredLyrics)
        assertEquals(42L, text.updatedAt)

        val list = LyricsList().apply {
            structuredLyrics = listOf(StructuredLyrics().apply {
                line = listOf(Line().apply { value = "synced line" })
                synced = true
            })
        }
        assertTrue(OfflineLyricsFetcher.hasStructuredLyrics(list))

        val structured = OfflineLyricsFetcher.buildCache(
            "s1", song, OfflineLyricsFetcher.LyricsPayload.structured(list), 99L
        )
        assertNull(structured.lyrics)
        assertNotNull(structured.structuredLyrics)
        assertTrue(structured.structuredLyrics!!.contains("synced line"))

        assertFalse(OfflineLyricsFetcher.hasStructuredLyrics(LyricsList()))
    }

    private fun id3v23Uslt(lyrics: String): ByteArray {
        val text = lyrics.toByteArray(StandardCharsets.UTF_8)
        val payload = ByteArrayOutputStream()
        payload.write(3) // UTF-8
        payload.write("eng".toByteArray(StandardCharsets.ISO_8859_1))
        payload.write(0) // empty content descriptor
        payload.write(text)

        val frame = ByteArrayOutputStream()
        frame.write("USLT".toByteArray(StandardCharsets.ISO_8859_1))
        frame.write(intBE(payload.size()))
        frame.write(0) // frame flags byte 1
        frame.write(0) // frame flags byte 2
        frame.write(payload.toByteArray())

        val tagBody = frame.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(3) // version 2.3
        out.write(0)
        out.write(0) // flags
        out.write(syncSafe(tagBody.size))
        out.write(tagBody)
        return out.toByteArray()
    }

    private fun flacWithComment(comment: String): ByteArray {
        val body = vorbisComment(comment)
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(0x84) // last metadata block, type 4 (Vorbis comment)
        out.write((body.size ushr 16) and 0xff)
        out.write((body.size ushr 8) and 0xff)
        out.write(body.size and 0xff)
        out.write(body)
        return out.toByteArray()
    }

    private fun opusTagsComment(comment: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("OggS".toByteArray(StandardCharsets.ISO_8859_1))
        out.write("OpusTags".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(vorbisComment(comment))
        return out.toByteArray()
    }

    private fun vorbisComment(comment: String): ByteArray {
        val out = ByteArrayOutputStream()
        val vendor = "test".toByteArray(StandardCharsets.UTF_8)
        out.write(intLE(vendor.size))
        out.write(vendor)
        out.write(intLE(1))
        val c = comment.toByteArray(StandardCharsets.UTF_8)
        out.write(intLE(c.size))
        out.write(c)
        return out.toByteArray()
    }

    private fun mp4Lyrics(lyrics: String): ByteArray {
        val text = lyrics.toByteArray(StandardCharsets.UTF_8)
        val childSize = 16 + text.size
        val out = ByteArrayOutputStream()
        out.write(intBE(childSize + 8))
        out.write(byteArrayOf(0xa9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte()))
        out.write(intBE(childSize))
        out.write("data".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(intBE(1)) // UTF-8 data type
        out.write(intBE(0)) // locale
        out.write(text)
        return out.toByteArray()
    }

    private fun syncSafe(value: Int): ByteArray = byteArrayOf(
        ((value ushr 21) and 0x7f).toByte(),
        ((value ushr 14) and 0x7f).toByte(),
        ((value ushr 7) and 0x7f).toByte(),
        (value and 0x7f).toByte(),
    )

    private fun intBE(value: Int): ByteArray = byteArrayOf(
        ((value ushr 24) and 0xff).toByte(),
        ((value ushr 16) and 0xff).toByte(),
        ((value ushr 8) and 0xff).toByte(),
        (value and 0xff).toByte(),
    )

    private fun intLE(value: Int): ByteArray = byteArrayOf(
        (value and 0xff).toByte(),
        ((value ushr 8) and 0xff).toByte(),
        ((value ushr 16) and 0xff).toByte(),
        ((value ushr 24) and 0xff).toByte(),
    )
}
