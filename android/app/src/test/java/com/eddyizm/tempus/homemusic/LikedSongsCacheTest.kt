package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LikedSongsCacheTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val base = "https://hub.example"
    private val account = likedSongsAccountKey("listener", "https://music.example", base)!!
    private val file get() = File(tmp.root, "homemusic_liked_songs.json")

    private fun response(count: Int, offset: Int = 0): HubLikedSongs = HubLikedSongs().apply {
        songs = (0 until count).map { index ->
            val i = offset + index
            HubLikedSong().apply {
                ref = "dz:$i"
                songId = if (i % 2 == 0) "nd-$i" else null
                albumId = "al-$i"
                artistId = "ar-$i"
                title = "Track $i"
                artist = "Artist $i"
                album = "Album $i"
                coverUrl = "/api/nd/cover/art%3A$i?size=1000"
                duration = 180.0 + i % 60
                track = i % 20 + 1
                disc = i / 20 + 1
            }
        }
    }

    private fun expectedId(i: Int): String = if (i % 2 == 0) "nd-$i" else "hub:dz:$i"

    @Test
    fun fullLikedListSurvivesRestartWithOrderAndFields() {
        val count = 1200
        assertTrue(LikedSongsCache(file).save(account, base, response(count)))

        val restored = LikedSongsCache(file).load(account)
        assertNotNull(restored)
        assertEquals(count, restored!!.size)
        assertEquals((0 until count).map(::expectedId), restored.map { it.id })
        for (i in listOf(0, 49, 50, 51, 777, 1199)) {
            val song = restored[i]
            assertEquals("Track $i", song.title)
            assertEquals("Artist $i", song.artist)
            assertEquals("Album $i", song.album)
            assertEquals("al-$i", song.albumId)
            assertEquals("ar-$i", song.artistId)
            val expectedCover = if (i % 2 == 0) "art:$i" else "$base/api/nd/cover/art%3A$i?size=1000"
            assertEquals(expectedCover, song.coverArtId)
            assertEquals(180 + i % 60, song.duration)
            assertEquals(i % 20 + 1, song.track)
            assertEquals(i / 20 + 1, song.discNumber)
        }
    }

    @Test
    fun offlineUsesWholeSavedListWithoutDownloadFiltering() {
        val count = 80
        assertTrue(LikedSongsCache(file).save(account, base, response(count)))
        var delivered: List<Child>? = null
        var hubCalls = 0
        var fallbackCalls = 0

        loadLikedSongsWithCache(
            generation = 1,
            current = { 1 },
            cacheAccount = { account },
            offline = { true },
            hub = { hubCalls++; error("offline must not call Hub") },
            cache = LikedSongsCache(file),
            fallback = { fallbackCalls++; error("saved cache must win over fallback") },
        ) { delivered = it }

        assertEquals(0, hubCalls)
        assertEquals(0, fallbackCalls)
        assertEquals(count, delivered!!.size)
        assertEquals((0 until count).map(::expectedId), delivered!!.map { it.id })
    }

    @Test
    fun offlineCounterUsesFullCachedList() {
        val count = 1200
        assertTrue(LikedSongsCache(file).save(account, base, response(count)))
        var countShown = -1

        loadLikedSongsWithCache(
            generation = 1,
            current = { 1 },
            cacheAccount = { account },
            offline = { true },
            hub = { error("offline must not call Hub") },
            cache = LikedSongsCache(file),
            fallback = { error("saved cache must win over fallback") },
        ) { songs -> countShown = songs.size }

        assertEquals(count, countShown)
    }

    @Test
    fun successfulHubResponseReplacesCacheAndEmptyResponseClearsIt() {
        val cache = LikedSongsCache(file)
        assertTrue(cache.save(account, base, response(80)))
        var updated: List<Child>? = null

        loadLikedSongsWithCache(
            generation = 1,
            current = { 1 },
            cacheAccount = { account },
            offline = { false },
            hub = { response(5, offset = 100) to base },
            cache = cache,
            fallback = { error("online Hub must not use fallback") },
        ) { updated = it }

        assertEquals(5, updated!!.size)
        assertEquals((100 until 105).map(::expectedId), updated!!.map { it.id })
        assertEquals(updated!!.map { it.id }, cache.load(account)!!.map { it.id })

        var emptied: List<Child>? = null
        loadLikedSongsWithCache(
            generation = 1,
            current = { 1 },
            cacheAccount = { account },
            offline = { false },
            hub = { HubLikedSongs().apply { songs = emptyList() } to base },
            cache = cache,
            fallback = { error("empty Hub list is still a successful response") },
        ) { emptied = it }

        assertNotNull(emptied)
        assertTrue(emptied!!.isEmpty())
        assertNotNull(cache.load(account))
        assertTrue(cache.load(account)!!.isEmpty())
    }

    @Test
    fun hubFailureUsesSavedListBeforeOldFallback() {
        val cache = LikedSongsCache(file)
        assertTrue(cache.save(account, base, response(60)))
        var delivered: List<Child>? = null
        var fallbackCalls = 0

        loadLikedSongsWithCache(
            generation = 1,
            current = { 1 },
            cacheAccount = { account },
            offline = { false },
            hub = { throw java.io.IOException("Hub unavailable") },
            cache = cache,
            fallback = { fallbackCalls++; error("saved cache exists") },
        ) { delivered = it }

        assertEquals(0, fallbackCalls)
        assertEquals(60, delivered!!.size)
    }

    @Test
    fun cacheFromAnotherAccountOrServerIsIgnored() {
        val cache = LikedSongsCache(file)
        assertTrue(cache.save(account, base, response(80)))
        val otherUser = likedSongsAccountKey("other", "https://music.example", base)!!
        val otherServer = likedSongsAccountKey("listener", "https://other-music.example", base)!!

        assertNotEquals(account, otherUser)
        assertNotEquals(account, otherServer)
        assertNull(cache.load(otherUser))
        assertNull(cache.load(otherServer))

        var delivered: List<Child>? = null
        var fallbackCalls = 0
        loadLikedSongsWithCache(
            generation = 1,
            current = { 1 },
            cacheAccount = { otherUser },
            offline = { true },
            hub = { error("offline must not call Hub") },
            cache = cache,
            fallback = { fallbackCalls++; listOf(Child("nd-fallback")) },
        ) { delivered = it }

        assertEquals(1, fallbackCalls)
        assertEquals(listOf("nd-fallback"), delivered!!.map { it.id })
        assertEquals(80, cache.load(account)!!.size)
    }

    @Test
    fun missingCacheUsesOldFallback() {
        var delivered: List<Child>? = null
        var fallbackCalls = 0

        loadLikedSongsWithCache(
            generation = 1,
            current = { 1 },
            cacheAccount = { account },
            offline = { true },
            hub = { error("offline must not call Hub") },
            cache = LikedSongsCache(file),
            fallback = { fallbackCalls++; listOf(Child("nd-fallback")) },
        ) { delivered = it }

        assertEquals(1, fallbackCalls)
        assertEquals(listOf("nd-fallback"), delivered!!.map { it.id })
    }
}
