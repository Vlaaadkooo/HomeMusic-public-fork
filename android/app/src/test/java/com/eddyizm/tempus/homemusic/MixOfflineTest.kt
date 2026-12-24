package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.homemusic.MixOffline.State
import com.eddyizm.tempus.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixOfflineTest {
    private fun plan(state: State, mix: Long, songs: List<String>, onPhone: Set<String> = emptySet(), liked: Set<String> = emptySet()) =
        MixOffline.plan(state, mix, songs, onPhone, liked)

    @Test
    fun aFirstMixIsDownloadedWhole() {
        val p = plan(State(), 1, listOf("a", "b", "c"))
        assertEquals(listOf("a", "b", "c"), p.download)
        assertTrue(p.remove.isEmpty())
    }

    @Test
    fun whatIsOnThePhoneIsNotDownloadedAndNotOwned() {
        // "b" the user downloaded himself: it stays his, a new mix will not remove it
        val p = plan(State(), 1, listOf("a", "b"), onPhone = setOf("b"))
        assertEquals(listOf("a"), p.download)
        assertFalse("b" in p.next.owned)
    }

    @Test
    fun aNewMixTakesAwayOnlyWhatTheLastOneBroughtAndNobodyTouched() {
        val state = State(1, owned = setOf("a", "b", "c", "d"), tried = setOf("a", "b", "c", "d"))
        // "b" stays in the new mix, "c" the user liked, "e" is new
        val p = plan(state, 2, listOf("b", "e"), onPhone = setOf("a", "b", "c", "d"), liked = setOf("c"))
        assertEquals(listOf("a", "d"), p.remove) // not "b" (still in the mix) and not "c" (liked)
        assertEquals(listOf("e"), p.download)
        assertEquals(setOf("b"), p.next.owned) // "c" is the user's from now on
    }

    @Test
    fun aSongTheUserRemovedIsNotBroughtBackInTheSameMix() {
        val state = State(5, owned = setOf("a"), tried = setOf("a", "b"))
        // "a" and "b" were asked for earlier today and are gone from the phone: left alone until tomorrow's mix
        val same = plan(state, 5, listOf("a", "b", "c"), onPhone = emptySet())
        assertEquals(listOf("c"), same.download)
        val next = plan(state, 6, listOf("a", "b", "c"), onPhone = emptySet())
        assertEquals(listOf("a", "b", "c"), next.download)
    }

    @Test
    fun anInterruptedRunGoesOnWithWhatIsLeft() {
        // the run asked for "a" and "b" and was stopped: only they are tried
        val state = State(7, owned = setOf("a", "b"), tried = setOf("a", "b"))
        val p = plan(state, 7, listOf("a", "b", "c", "d"), onPhone = setOf("a", "b"))
        assertEquals(listOf("c", "d"), p.download)
        assertEquals(setOf("a", "b"), p.next.owned)
    }

    @Test
    fun theStateSurvivesTheStore() {
        val state = State(42, setOf("x1", "x2"), setOf("x1", "x2", "x3"))
        assertEquals(state, State.decode(state.encode()))
        assertEquals(State(), State.decode(null))
        assertEquals(State(), State.decode("garbage"))
        assertEquals(State(9), State.decode(State(9).encode()))
    }

    @Test
    fun theLastTwoGigabytesAreLeftFree() {
        val gb = 1024L * 1024 * 1024
        assertTrue(MixOffline.fits(3 * gb, 8 * 1024 * 1024))
        assertFalse(MixOffline.fits(2 * gb + 1024 * 1024, 8 * 1024 * 1024))
        assertFalse(MixOffline.fits(gb, 0))
    }

    @Test
    fun theMixKeepsItsPlaylistTitleAndOrderAcrossTheStore() {
        val state = State(
            mixId = 3, owned = setOf("b"), tried = setOf("a", "b"),
            playlistId = "pl-7", title = "Микс дня, 10 декабря", songIds = listOf("c", "a", "b"),
        )
        assertEquals(state, State.decode(state.encode()))
    }

    @Test
    fun aTitleWithALineBreakDoesNotShiftTheSongs() {
        val state = State(3, playlistId = "pl", title = "первая\nвторая", songIds = listOf("x", "y"))
        val back = State.decode(state.encode())
        assertEquals("первая вторая", back.title)
        assertEquals(listOf("x", "y"), back.songIds)
    }

    @Test
    fun aStateWrittenBeforeTheMixWasKeptStillDecodes() {
        // the three lines of the earlier versions: the playlist fields come back empty
        val old = State.decode("42\nx1,x2\nx1,x2,x3")
        assertEquals(State(42, setOf("x1", "x2"), setOf("x1", "x2", "x3")), old)
        assertEquals("", old.playlistId)
        assertTrue(old.songIds.isEmpty())
        assertEquals(State(42), State.decode("42\n\n"))
    }

    @Test
    fun theMixIsAssembledFromTheSongsOnThePhoneInItsOrder() {
        val state = State(5, playlistId = "pl", title = "Микс", songIds = listOf("c", "x", "a", "b"))
        val onPhone = mapOf("a" to Child("a"), "c" to Child("c"), "b" to Child("b"))
        val mix = MixOffline.assemble(state) { onPhone[it] }!!
        assertEquals(listOf("c", "a", "b"), mix.songs.map { it.id })
        assertEquals(4, mix.total)
        assertEquals(5L, mix.mixId)
        assertEquals("pl", mix.playlist.id)
        assertEquals("Микс", mix.playlist.name)
        assertEquals(3, mix.playlist.songCount)
    }

    @Test
    fun noMixIsAssembledWithoutAPlaylistOrSongs() {
        assertNull(MixOffline.assemble(State()) { Child(it) })
        assertNull(MixOffline.assemble(State(1, playlistId = "pl")) { Child(it) })
        assertNull(MixOffline.assemble(State(1, songIds = listOf("a"))) { Child(it) })
    }

    @Test
    fun aMixWithNothingOnThePhoneHasNoSongs() {
        val mix = MixOffline.assemble(State(1, playlistId = "pl", songIds = listOf("a", "b"))) { null }!!
        assertTrue(mix.songs.isEmpty())
        assertEquals(2, mix.total)
    }

    private fun gate(
        hub: Boolean = true, enabled: Boolean = true, authenticated: Boolean = true,
        forcedOffline: Boolean = false, ownFolder: Boolean = false, metered: Boolean = false,
    ) = MixOffline.runGate(hub, enabled, authenticated, forcedOffline, ownFolder, metered)

    @Test
    fun aRunGoesOnOnlyWhenTheMixIsWantedAndTheNetworkIsUnmetered() {
        assertEquals(MixOffline.Gate.RUN, gate())
        assertEquals(MixOffline.Gate.DONE, gate(enabled = false))
        assertEquals(MixOffline.Gate.DONE, gate(hub = false))
        assertEquals(MixOffline.Gate.DONE, gate(authenticated = false))
        assertEquals(MixOffline.Gate.DONE, gate(ownFolder = true))
        assertEquals(MixOffline.Gate.RETRY, gate(metered = true))
    }

    @Test
    fun theForcedOfflineModeEndsARunWithoutARetry() {
        // no request and no queued retry during the forced offline mode: the next start brings the run back
        assertEquals(MixOffline.Gate.DONE, gate(forcedOffline = true))
        assertEquals(MixOffline.Gate.DONE, gate(forcedOffline = true, metered = true))
    }

    @Test
    fun switchingTheMixOffTakesOnlyWhatItBroughtAndNobodyLiked() {
        val state = State(4, owned = setOf("a", "b", "c"), tried = setOf("x"), playlistId = "pl", songIds = listOf("a", "b", "c"))
        val release = MixOffline.release(state, liked = setOf("b"), rememberRemoved = false)
        assertEquals(listOf("a", "c"), release.remove)
        // "b" is the user's from now on; nothing is remembered, so a mix switched on again starts fresh
        assertTrue(release.next.owned.isEmpty())
        assertTrue(release.next.tried.isEmpty())
        assertEquals(4L, release.next.mixId)
        assertEquals("pl", release.next.playlistId)
    }

    @Test
    fun clearingTheMixKeepsWhatIsRemovedOutOfTheNextDownload() {
        val state = State(4, owned = setOf("a", "b"), tried = setOf("x"))
        val release = MixOffline.release(state, liked = emptySet(), rememberRemoved = true)
        assertEquals(listOf("a", "b"), release.remove.sorted())
        assertEquals(setOf("x", "a", "b"), release.next.tried)
        assertTrue(release.next.owned.isEmpty())
        // the same mix does not bring them back, and the mix asks for nothing it had before
        val again = plan(release.next, 4, listOf("a", "b", "c"))
        assertEquals(listOf("c"), again.download)
    }

    @Test
    fun aFailedSongIsNotTriedUntilItArrives() {
        val asked = State(8, owned = setOf("a", "b"), tried = setOf("a", "b"))
        val failed = MixOffline.settle(asked, "a", MixOffline.Outcome.FAILED)
        assertFalse("a" in failed.tried)
        assertFalse("a" in failed.owned)
        assertTrue("b" in failed.tried)
        // the next run asks for it again, and a song that arrived stays tried
        val next = plan(failed, 8, listOf("a", "b"), onPhone = setOf("b"))
        assertEquals(listOf("a"), next.download)
        val arrived = MixOffline.settle(asked, "a", MixOffline.Outcome.COMPLETED)
        assertEquals(asked, arrived)
    }

    @Test
    fun anInterruptedSongIsNotTriedEither() {
        val asked = State(8, owned = setOf("a"), tried = setOf("a"))
        assertEquals(State(8), MixOffline.settle(asked, "a", MixOffline.Outcome.INTERRUPTED))
    }

    @Test
    fun aRunThatDiedBeforeSeeingTheFailureStillRetriesIt() {
        // an earlier run asked for "a", was killed, and the download ended FAILED
        val stored = State(8, owned = setOf("a", "b"), tried = setOf("a", "b"))
        val cleaned = MixOffline.withoutFailed(stored, setOf("a"))
        assertEquals(listOf("a"), plan(cleaned, 8, listOf("a", "b"), onPhone = setOf("b")).download)
        assertEquals(stored, MixOffline.withoutFailed(stored, emptySet()))
    }

    @Test
    fun adoptingAManualDownloadOfTheMixTakesItsOrderAndKeepsTheRest() {
        val state = State(3, owned = setOf("x"), tried = setOf("x"), playlistId = "pl-mix", title = "Микс", songIds = listOf("x"))
        val adopted = MixOffline.adopt(state, "pl-mix", "Микс дня", listOf("b", "a"))!!
        assertEquals(listOf("b", "a"), adopted.songIds)
        assertEquals("Микс дня", adopted.title)
        assertEquals(setOf("x"), adopted.owned)
        assertEquals(3L, adopted.mixId)
    }

    @Test
    fun aPlaylistThatIsNotTheMixOrAnEmptyListChangesNothing() {
        val state = State(3, playlistId = "pl-mix", songIds = listOf("x"))
        assertNull(MixOffline.adopt(state, "pl-other", "Другой", listOf("a")))
        assertNull(MixOffline.adopt(state, "pl-mix", "Микс", emptyList()))
        assertNull(MixOffline.adopt(State(), "pl-mix", "Микс", listOf("a")))
    }

    @Test
    fun theMixOfTheDayIsRememberedButAnotherMixsStateIsLeftAlone() {
        val fresh = MixOffline.remember(State(), 5, "pl-5", "Микс 5")!!
        assertEquals(5L, fresh.mixId)
        assertEquals("pl-5", fresh.playlistId)
        assertNull(MixOffline.remember(State(), 5, " ", "Микс"))
        // the phone keeps mix 4: the Hub's mix 5 is the run's to switch to
        assertNull(MixOffline.remember(State(4, playlistId = "pl-4"), 5, "pl-5", "Микс 5"))
        assertEquals("pl-4", MixOffline.remember(State(4, playlistId = "pl-4"), 4, "pl-4", "Микс 4")!!.playlistId)
    }

    @Test
    fun theMixJoinsTheCachedPlaylistAndTheSongsDownloadedByHand() {
        // the run's index lists a, b; the cached playlist also has c; "d" was downloaded from the playlist by hand
        val state = State(6, playlistId = "pl", songIds = listOf("b", "a"))
        val onPhone = listOf("a", "b", "c", "d").associateWith { Child(it) }
        val mix = MixOffline.assembleMix(state, listOf("a", "c"), listOf(Child("d"), Child("a")), onPhone::get)!!
        assertEquals(listOf("b", "a", "c", "d"), mix.songs.map { it.id })
        assertEquals(4, mix.total)
        assertEquals(4, mix.playlist.songCount)
    }

    /**
     * The phone of these tests as [MixOffline.isOnPhone] reads it: [tracker] — songs its download store has;
     * [rows] — songs whose download row names a file; [folder] — songs with a file in the user's own folder.
     */
    private fun phone(
        tracker: Set<String> = emptySet(),
        rows: Set<String> = emptySet(),
        folder: Set<String> = emptySet(),
    ): (String) -> Child? = { id ->
        Child(id).takeIf {
            MixOffline.isOnPhone(
                tracker = id in tracker,
                downloadUri = "content://example/downloads/$id".takeIf { id in rows },
                folder = id in folder,
            )
        }
    }

    @Test
    fun theMixDownloadedByHandTodayShowsFromYesterdaysState() {
        // the kept state still lists the mix of yesterday; today's mix was downloaded by hand from the playlist page
        val state = State(mixId = 4, playlistId = "pl", title = "Микс дня", songIds = listOf("old-a", "old-b"))
        val today = listOf("t1", "t2", "t3")
        val mix = MixOffline.assembleMix(state, today, today.map { Child(it) }, phone(rows = today.toSet()))!!
        assertEquals(today, mix.songs.map { it.id })
    }

    @Test
    fun aFileInTheUsersFolderIsOnThePhoneWithoutADownloadRow() {
        // the writer put the file in the user's own folder; the download store never hears of it, and no row names it
        val state = State(4, playlistId = "pl", songIds = listOf("a", "b"))
        val mix = MixOffline.assembleMix(state, emptyList(), emptyList(), phone(folder = setOf("b")))!!
        assertEquals(listOf("b"), mix.songs.map { it.id })
        assertEquals(2, mix.total)
    }

    @Test
    fun aDownloadRowNamingAFileIsOnThePhoneWithoutTheDownloadStore() {
        val state = State(4, playlistId = "pl", songIds = listOf("a", "b"))
        val mix = MixOffline.assembleMix(state, emptyList(), emptyList(), phone(rows = setOf("a")))!!
        assertEquals(listOf("a"), mix.songs.map { it.id })
        // any one signal is enough, and none of them leaves the song on the phone
        assertTrue(MixOffline.isOnPhone(tracker = true, downloadUri = null, folder = false))
        assertTrue(MixOffline.isOnPhone(tracker = false, downloadUri = "content://example/a", folder = false))
        assertTrue(MixOffline.isOnPhone(tracker = false, downloadUri = null, folder = true))
        assertFalse(MixOffline.isOnPhone(tracker = false, downloadUri = null, folder = false))
        assertFalse(MixOffline.isOnPhone(tracker = false, downloadUri = "", folder = false))
        assertFalse(MixOffline.isOnPhone(tracker = false, downloadUri = " ", folder = false))
    }

    @Test
    fun noMixIsShownWithoutItsPlaylistEvenWithTheSongsOnThePhone() {
        val state = State(4, title = "Микс", songIds = listOf("a"))
        assertNull(MixOffline.assembleMix(state, listOf("a"), listOf(Child("a")), phone(tracker = setOf("a"))))
        assertNull(MixOffline.assemble(state, phone(rows = setOf("a"))))
    }

    @Test
    fun aLocalMixDropsStaleDownloadsOfTheSamePlaylist() {
        val ids = (1..50).map { "m$it" }
        val state = State(7, playlistId = "pl", songIds = ids)
        val cached = ids
        val byHand = (1..369).map { Child("x$it") }
        val onPhone: (String) -> Child? = { id -> if (id != "m50") Child(id) else null }
        val mix = MixOffline.localMix(state, cached, byHand, onPhone)!!
        assertEquals(49, mix.songs.size)
        assertEquals(50, mix.total)
    }

    @Test
    fun aMixKnownOnlyFromTheCacheOrByHandIsStillShown() {
        val state = State(6, playlistId = "pl", title = "Микс")
        val fromCache = MixOffline.assembleMix(state, listOf("c", "a"), emptyList()) { Child(it) }!!
        assertEquals(listOf("c", "a"), fromCache.songs.map { it.id })
        assertEquals(2, fromCache.total)
        val byHand = MixOffline.assembleMix(state, emptyList(), listOf(Child("z"))) { Child(it) }!!
        assertEquals(listOf("z"), byHand.songs.map { it.id })
        assertNull(MixOffline.assembleMix(state, emptyList(), emptyList()) { Child(it) })
    }
}
