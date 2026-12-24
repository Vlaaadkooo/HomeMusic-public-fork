package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.model.Download
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineQueueTest {
    private fun dl(
        id: String,
        albumId: String? = null,
        artistId: String? = null,
        genre: String? = null,
        type: String? = "music",
        uri: String? = "content://x/$id",
        disc: Int? = 1,
        track: Int? = 1,
        title: String? = id,
    ): Download = Download(id).apply {
        this.albumId = albumId
        this.artistId = artistId
        this.genre = genre
        this.type = type
        this.downloadUri = uri
        this.discNumber = disc
        this.track = track
        this.title = title
    }

    @Test
    fun isMusicExcludesRadioPodcastAudiobookAndInstantRadio() {
        assertTrue(OfflineQueue.isMusic("music", "a"))
        assertFalse(OfflineQueue.isMusic("radio", "a"))
        assertFalse(OfflineQueue.isMusic("podcast", "a"))
        assertFalse(OfflineQueue.isMusic("audiobook", "a"))
        assertFalse(OfflineQueue.isMusic("music", "ir-1"))
    }

    @Test
    fun isPlayableByTrackerUriOrFolder() {
        assertTrue(OfflineQueue.isPlayable(tracked = true, downloadUri = null, folder = false))
        assertTrue(OfflineQueue.isPlayable(tracked = false, downloadUri = "content://x", folder = false))
        assertTrue(OfflineQueue.isPlayable(tracked = false, downloadUri = null, folder = true))
        assertFalse(OfflineQueue.isPlayable(tracked = false, downloadUri = null, folder = false))
        assertFalse(OfflineQueue.isPlayable(tracked = false, downloadUri = "", folder = false))
    }

    @Test
    fun buildsAlbumThenArtistThenGenreThenRestAndCaps() {
        val current = dl("cur", albumId = "alb", artistId = "art", genre = "g")
        val a1 = dl("a1", albumId = "alb", artistId = "art2", genre = "g2")
        val a2 = dl("a2", albumId = "alb", artistId = "art2", genre = "g2", track = 2)
        val sameArtist = dl("ar", albumId = "alb2", artistId = "art", genre = "g2")
        val sameGenre = dl("gn", albumId = "alb3", artistId = "art3", genre = "g")
        val other = dl("ot", albumId = "alb4", artistId = "art4", genre = "g4")

        val out = OfflineQueue.build(
            downloads = listOf(a1, a2, sameArtist, sameGenre, other, dl("hub:dz:1", albumId = "alb")),
            currentId = "cur",
            currentAlbumId = "alb",
            currentArtistId = "art",
            currentGenre = "g",
            queuedIds = emptySet(),
            ownFolder = false,
            trackedIds = setOf("a1", "a2", "ar", "gn", "ot"),
            folderIds = emptySet(),
            cap = 10,
        )

        assertEquals(listOf("a1", "a2", "ar", "gn", "ot"), out.map { it.id })
    }

    @Test
    fun excludesCurrentQueuedHubNonMusicAndUnplayable() {
        val current = dl("cur")
        val queued = dl("q", uri = "content://x/q")
        val hub = dl("hub:dz:9", uri = "content://x/h")
        val radio = dl("r", type = "radio", uri = "content://x/r")
        val noUri = dl("n", uri = null)
        val ok = dl("ok", uri = "content://x/ok")

        val out = OfflineQueue.build(
            downloads = listOf(current, queued, hub, radio, noUri, ok),
            currentId = "cur",
            currentAlbumId = null,
            currentArtistId = null,
            currentGenre = null,
            queuedIds = setOf("q"),
            ownFolder = false,
            trackedIds = emptySet(),
            folderIds = emptySet(),
            cap = 10,
        )

        assertEquals(listOf("ok"), out.map { it.id })
    }

    @Test
    fun ownFolderCanRescueRowWithoutUri() {
        val d = dl("f", uri = null)
        val out = OfflineQueue.build(
            downloads = listOf(d),
            currentId = "cur",
            currentAlbumId = null,
            currentArtistId = null,
            currentGenre = null,
            queuedIds = emptySet(),
            ownFolder = true,
            trackedIds = emptySet(),
            folderIds = setOf("f"),
            cap = 10,
        )
        assertEquals(listOf("f"), out.map { it.id })
    }

    @Test
    fun emptyInputYieldsEmpty() {
        val out = OfflineQueue.build(
            downloads = emptyList(),
            currentId = "cur",
            currentAlbumId = null,
            currentArtistId = null,
            currentGenre = null,
            queuedIds = emptySet(),
            ownFolder = false,
            trackedIds = emptySet(),
            folderIds = emptySet(),
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun excludesDislikedTracks() {
        val ok = dl("ok", uri = "content://x/ok")
        val disliked = dl("bad", uri = "content://x/bad")
        val out = OfflineQueue.build(
            downloads = listOf(ok, disliked),
            currentId = "cur",
            currentAlbumId = null,
            currentArtistId = null,
            currentGenre = null,
            queuedIds = emptySet(),
            ownFolder = false,
            trackedIds = emptySet(),
            folderIds = emptySet(),
            dislikedIds = setOf("bad"),
        )
        assertEquals(listOf("ok"), out.map { it.id })
    }

    @Test
    fun skipDislikedOnAutoAdvance() {
        assertTrue(OfflineQueue.shouldSkip("bad", setOf("bad")))
        assertFalse(OfflineQueue.shouldSkip("ok", setOf("bad")))
    }

    @Test
    fun playOnManualTap() {
        assertTrue(OfflineQueue.shouldPlayOnManualTap(true))
    }

    @Test
    fun stopAutoAdvanceWhenAllDisliked() {
        assertTrue(OfflineQueue.shouldStopAutoAdvance(3, 3))
        assertFalse(OfflineQueue.shouldStopAutoAdvance(1, 3))
    }
}