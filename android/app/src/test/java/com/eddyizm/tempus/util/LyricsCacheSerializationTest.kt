package com.eddyizm.tempus.util

import com.eddyizm.tempus.model.LyricsCache
import com.eddyizm.tempus.subsonic.models.Line
import com.eddyizm.tempus.subsonic.models.LyricsList
import com.eddyizm.tempus.subsonic.models.StructuredLyrics
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsCacheSerializationTest {

    @Test
    fun structuredCacheRoundTrips() {
        val song = com.eddyizm.tempus.subsonic.models.Child("s1").apply {
            artist = "Artist"
            title = "Title"
        }
        val list = LyricsList().apply {
            structuredLyrics = listOf(StructuredLyrics().apply {
                line = listOf(Line().apply { value = "hi"; start = 1200 })
                synced = true
            })
        }
        val cache = OfflineLyricsFetcher.buildCache("s1", song, OfflineLyricsFetcher.LyricsPayload.structured(list), 42L)
        assertEquals("s1", cache.songId)
        assertEquals("Artist", cache.artist)
        assertEquals("Title", cache.title)

        val gson = Gson()
        val json = gson.toJson(cache)
        val restored = gson.fromJson(json, LyricsCache::class.java)
        assertEquals(cache.songId, restored.songId)
        assertEquals(cache.artist, restored.artist)
        assertEquals(cache.title, restored.title)
        assertNotNull(restored.structuredLyrics)
        assertTrue(restored.structuredLyrics!!.contains("hi"))
    }

    @Test
    fun textCacheRoundTrips() {
        val song = com.eddyizm.tempus.subsonic.models.Child("s2").apply {
            artist = "A"
            title = "T"
        }
        val cache = OfflineLyricsFetcher.buildTextCache("s2", song, "plain text", 7L)
        val gson = Gson()
        val restored = gson.fromJson(gson.toJson(cache), LyricsCache::class.java)
        assertEquals("plain text", restored.lyrics)
        assertEquals(null, restored.structuredLyrics)
    }
}