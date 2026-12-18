package com.eddyizm.tempus.util

import android.content.Context
import com.eddyizm.tempus.model.Download
import com.eddyizm.tempus.model.LyricsCache
import com.eddyizm.tempus.model.OfflinePackage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File

class OfflinePackageStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun download(id: String, title: String = "Song") = Download(
        id = id,
        playlistId = "pl-1",
        playlistName = "Mix",
        downloadState = 1,
        downloadUri = "https://example.com/rest/stream?id=$id&t=secret",
        offlineCoverId = "oc_cover",
    ).apply {
        this.title = title
        artist = "Artist"
        album = "Album"
        coverArtId = "cover"
        suffix = "flac"
    }

    private fun lyrics(id: String) = LyricsCache(
        songId = id,
        artist = "Artist",
        title = "Song",
        lyrics = "line one\nline two",
        structuredLyrics = "[{\"line\":\"line one\"}]",
        updatedAt = 1234L,
    )

    @Test
    fun writesMetadataLyricsAndCoverUnderTheSongDirectory() {
        val root = temp.newFolder("files")
        val packages = OfflinePackageStore.packagesRoot(root)
        val coverSource = File(root, "source-cover").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }

        val size = OfflinePackageStore.writePackage(packages, download("song/1"), lyrics("song/1"), coverSource)

        val dir = OfflinePackageStore.packageDir(packages, "song/1")
        assertNotNull(dir)
        assertEquals(packages, dir!!.parentFile)
        assertFalse(dir.name.contains("/"))
        assertTrue(size > 0)
        assertEquals(size, OfflinePackageStore.packageSize(packages, "song/1"))

        val cover = OfflinePackageStore.coverFile(packages, "song/1")!!
        assertTrue(cover.isFile)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), cover.readBytes())

        val metadata = OfflinePackageStore.readMetadata(packages, "song/1")
        assertNotNull(metadata)
        assertEquals("song/1", metadata!!.id)
        assertEquals("Song", metadata.title)
        assertEquals("Artist", metadata.artist)
        assertEquals("Album", metadata.album)
        assertNull("stream url must not be persisted", metadata.downloadUri)
        assertFalse(OfflinePackageStore.metadataFile(packages, "song/1")!!.readText().contains("secret"))

        val storedLyrics = OfflinePackageStore.readLyrics(packages, "song/1")
        assertNotNull(storedLyrics)
        assertEquals("line one\nline two", storedLyrics!!.lyrics)
        assertEquals("[{\"line\":\"line one\"}]", storedLyrics.structuredLyrics)
        assertEquals(1234L, storedLyrics.updatedAt)
    }

    @Test
    fun rewriteUpdatesMetadataAndRemovesMissingLyricsButKeepsCover() {
        val root = temp.newFolder("files")
        val packages = OfflinePackageStore.packagesRoot(root)
        val coverSource = File(root, "source-cover").apply { writeBytes(byteArrayOf(9, 8, 7)) }
        OfflinePackageStore.writePackage(packages, download("s1"), lyrics("s1"), coverSource)

        val size = OfflinePackageStore.writePackage(packages, download("s1", "Renamed"), null, null)

        assertNotNull(OfflinePackageStore.readMetadata(packages, "s1"))
        assertEquals("Renamed", OfflinePackageStore.readMetadata(packages, "s1")!!.title)
        assertNull(OfflinePackageStore.readLyrics(packages, "s1"))
        assertNull(OfflinePackageStore.lyricsFile(packages, "s1")!!.takeIf { it.exists() })
        assertArrayEquals(byteArrayOf(9, 8, 7), OfflinePackageStore.coverFile(packages, "s1")!!.readBytes())
        assertTrue(size > 0)
        assertEquals(size, OfflinePackageStore.packageSize(packages, "s1"))
    }

    @Test
    fun packageCoverIsReadableAsALocalCoverFallback() {
        val root = temp.newFolder("files")
        val packages = OfflinePackageStore.packagesRoot(root)
        val coverSource = File(root, "source-cover").apply { writeBytes(byteArrayOf(5, 6)) }
        OfflinePackageStore.writePackage(packages, download("s1"), null, coverSource)

        val context = mock<Context>()
        whenever(context.applicationContext).thenReturn(context)
        whenever(context.filesDir).thenReturn(root)

        val localId = OfflinePackageStore.localCoverId(context, "s1")
        assertNotNull(localId)
        assertTrue(localId!!.startsWith(OfflinePackageStore.LOCAL_COVER_PREFIX))
        assertTrue(OfflinePackageStore.hasLocalCover(context, localId))
        assertTrue(OfflinePackageStore.bestLocalCoverId(context, download("s1")) == localId)
    }

    @Test
    fun contextOverloadReadsPackageLyricsForOfflinePlayback() {
        val root = temp.newFolder("files")
        val packages = OfflinePackageStore.packagesRoot(root)
        OfflinePackageStore.writePackage(packages, download("s1"), lyrics("s1"), null)

        val context = mock<Context>()
        whenever(context.applicationContext).thenReturn(context)
        whenever(context.filesDir).thenReturn(root)

        val published = OfflinePackageStore.readLyrics(context, "s1")
        assertNotNull(published)
        assertEquals("line one\nline two", published!!.lyrics)
        assertEquals("[{\"line\":\"line one\"}]", published.structuredLyrics)
        assertNull(OfflinePackageStore.readLyrics(context, "missing"))
        assertNull(OfflinePackageStore.readLyrics(context, " "))
    }

    @Test
    fun deletePackageRemovesDirectoryAndItsSize() {
        val root = temp.newFolder("files")
        val packages = OfflinePackageStore.packagesRoot(root)
        assertTrue(OfflinePackageStore.writePackage(packages, download("s1"), lyrics("s1"), null) > 0)
        val dir = OfflinePackageStore.packageDir(packages, "s1")!!
        assertTrue(dir.isDirectory)

        assertTrue(OfflinePackageStore.deletePackageDir(packages, "s1"))

        assertFalse(dir.exists())
        assertEquals(0L, OfflinePackageStore.packageSize(packages, "s1"))
    }

    @Test
    fun eraseAllRemovesEveryPackage() {
        val root = temp.newFolder("files")
        val packages = OfflinePackageStore.packagesRoot(root)
        OfflinePackageStore.writePackage(packages, download("s1"), null, null)
        OfflinePackageStore.writePackage(packages, download("s2"), lyrics("s2"), null)

        OfflinePackageStore.eraseAll(packages)

        assertFalse(packages.exists())
        assertEquals(0L, OfflinePackageStore.packageSize(packages, "s1"))
        assertEquals(0L, OfflinePackageStore.packageSize(packages, "s2"))
    }

    @Test
    fun evictionKeepsMostRecentlyPlayedPackagesUnderTheLimit() {
        val packages = listOf(
            OfflinePackage("played-old", 400, updatedAt = 10, lastPlayedAt = 500),
            OfflinePackage("never-played-a", 300, updatedAt = 20, lastPlayedAt = 0),
            OfflinePackage("never-played-b", 300, updatedAt = 30, lastPlayedAt = 0),
            OfflinePackage("played-new", 400, updatedAt = 5, lastPlayedAt = 900),
        )

        // Total 1400, limit 700: evict oldest-played/never-played until it fits.
        val victims = OfflinePackageStore.selectForEviction(packages, 700)
        assertEquals(listOf("never-played-a", "never-played-b", "played-old"), victims.map { it.songId })
        val remaining = packages.filter { pkg -> victims.none { it.songId == pkg.songId } }
        assertEquals(400L, remaining.sumOf { it.packageSize })
        assertEquals("played-new", remaining.single().songId)
    }

    @Test
    fun evictionDoesNothingWhenWithinLimitOrUnlimited() {
        val packages = listOf(
            OfflinePackage("s1", 500, updatedAt = 1, lastPlayedAt = 10),
            OfflinePackage("s2", 500, updatedAt = 2, lastPlayedAt = 20),
        )
        assertTrue(OfflinePackageStore.selectForEviction(packages, 1000).isEmpty())
        assertTrue(OfflinePackageStore.selectForEviction(packages, 0).isEmpty())
        assertTrue(OfflinePackageStore.selectForEviction(emptyList(), 1).isEmpty())
    }

    @Test
    fun evictionTieBreaksByUpdatedAtThenSongId() {
        val packages = listOf(
            OfflinePackage("b", 100, updatedAt = 5, lastPlayedAt = 0),
            OfflinePackage("a", 100, updatedAt = 5, lastPlayedAt = 0),
            OfflinePackage("c", 100, updatedAt = 1, lastPlayedAt = 0),
        )
        val victims = OfflinePackageStore.selectForEviction(packages, 100)
        assertEquals(listOf("c", "a"), victims.map { it.songId })
    }

    @Test
    fun unsafeIdStaysInsidePackagesRoot() {
        val root = temp.newFolder("files")
        val packages = OfflinePackageStore.packagesRoot(root)
        val dir = OfflinePackageStore.packageDir(packages, "../../etc/passwd")!!
        assertEquals(packages, dir.parentFile)
        assertTrue(dir.name.startsWith("h_"))
        assertNull(OfflinePackageStore.packageDir(packages, " "))
    }
}
