package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future

class HubPlayerTest {
    private val fetched = mutableListOf<String>()

    private fun item(songId: String?, ref: String? = null) = HubTracks.Item().apply {
        this.songId = songId
        this.ref = ref
        title = "title-$songId"
    }

    private fun resolve(
        items: List<HubTracks.Item>,
        offline: Boolean = false,
        onPhone: Map<String, Child> = emptyMap(),
        navidrome: Map<String, Child> = emptyMap(),
    ): List<Child?> = HubPlayer.resolveWith(items, offline, { onPhone[it] }) { id ->
        fetched += id
        CompletableFuture.completedFuture<Child?>(navidrome[id])
    }

    @Test
    fun aSongOnThePhoneIsTakenFromThereWithoutAskingNavidrome() {
        val local = Child("a")
        val songs = resolve(listOf(item("a")), onPhone = mapOf("a" to local), navidrome = mapOf("a" to Child("a-server")))
        assertTrue(songs.single() === local)
        assertTrue("Navidrome was asked for a song on the phone", fetched.isEmpty())
    }

    @Test
    fun aSongNotOnThePhoneIsFetchedFromNavidrome() {
        val server = Child("b")
        val songs = resolve(listOf(item("b")), navidrome = mapOf("b" to server))
        assertTrue(songs.single() === server)
        assertEquals(listOf("b"), fetched)
    }

    @Test
    fun aSongNavidromeDoesNotGiveFallsBackToTheCatalogRef() {
        val songs = resolve(listOf(item("c", ref = "catalog-1")))
        assertNotNull(songs.single())
        assertEquals(listOf("c"), fetched)
    }

    @Test
    fun offlineNothingIsRequestedAndOnlyTheSongsOnThePhoneStay() {
        val local = Child("a")
        val songs = resolve(
            listOf(item("a"), item("b"), item(null, ref = "catalog-2")),
            offline = true,
            onPhone = mapOf("a" to local),
            navidrome = mapOf("b" to Child("b")),
        )
        assertTrue(songs[0] === local)
        assertNull(songs[1])
        assertNull(songs[2])
        assertTrue("offline must not ask Navidrome", fetched.isEmpty())
    }

    @Test
    fun aQueueKeepsItsOrderAcrossLocalAndRemoteSongs() {
        val first = Child("1")
        val third = Child("3")
        val songs = resolve(
            listOf(item("1"), item("2"), item("3")),
            onPhone = mapOf("1" to first, "3" to third),
            navidrome = mapOf("2" to Child("2")),
        )
        assertEquals(listOf("1", "2", "3"), songs.map { it?.id })
        assertEquals(listOf("2"), fetched)
    }

    @Test
    fun aFailedFetchFallsBackToTheCatalogOnlineButNotOffline() {
        val failed: Future<Child?> = CompletableFuture<Child?>().apply { completeExceptionally(RuntimeException("no route")) }
        val songs = HubPlayer.resolveWith(listOf(item("d", ref = "catalog-4")), false, { null }) { failed }
        assertTrue("an online failure falls back to the catalog ref", songs.single() != null)
        val offline = HubPlayer.resolveWith(listOf(item("d", ref = "catalog-4")), true, { null }) { failed }
        assertNull(offline.single())
    }
}
