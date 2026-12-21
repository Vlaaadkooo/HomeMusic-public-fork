package com.eddyizm.tempus.util

import com.eddyizm.tempus.homemusic.HubFavoriteSnapshot
import com.google.gson.Gson
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FavoritePersistenceTest {
    @get:Rule val tmp = TemporaryFolder()

    @Before fun init() {
        FavoriteRegistry.onChange = null
        FavoriteRegistry.onSongDecision = null
        FavoriteRegistry.onDecision = null
        FavoriteRegistry.setSnapshotFile(null)
        FavoriteRegistry.clear()
    }

    @After fun clear() {
        FavoriteRegistry.onChange = null
        FavoriteRegistry.onDecision = null
        FavoriteRegistry.setSnapshotFile(null)
        FavoriteRegistry.clear()
    }

    @Test fun persistsAndReloadsSnapshotAcrossRestart() {
        val file = tmp.root.resolve("fav.json")
        val gen = FavoriteRegistry.generation()
        val snapshot = Gson().fromJson("""{
          "subjects":[{"target_type":"track","liked":true,"ref":"dz:1","provenance":"own"}]
        }""", HubFavoriteSnapshot::class.java)
        FavoriteRegistry.snapshot(snapshot.states(), gen)
        FavoriteRegistry.save(file)

        // simulate restart
        FavoriteRegistry.setSnapshotFile(null)
        FavoriteRegistry.load(file)
        assertTrue(FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, "hub:dz:1", false))
    }

    @Test fun downloadStarredDoesNotLightHeartWhenSnapshotSaysUnliked() {
        val file = tmp.root.resolve("fav2.json")
        val gen = FavoriteRegistry.generation()
        val snapshot = Gson().fromJson("""{
          "subjects":[{"target_type":"track","liked":false,"ref":"dz:2","provenance":"own"}]
        }""", HubFavoriteSnapshot::class.java)
        FavoriteRegistry.snapshot(snapshot.states(), gen)
        FavoriteRegistry.save(file)
        FavoriteRegistry.setSnapshotFile(null)
        FavoriteRegistry.load(file)
        // serverSaysStarred=true (old Download/Child starred), but snapshot says false
        assertFalse(FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, "hub:dz:2", true))
    }

    @Test fun likedInSnapshotLightsHeartOffline() {
        val file = tmp.root.resolve("fav3.json")
        val gen = FavoriteRegistry.generation()
        val snapshot = Gson().fromJson("""{
          "subjects":[{"target_type":"track","liked":true,"ref":"dz:3","provenance":"own"}]
        }""", HubFavoriteSnapshot::class.java)
        FavoriteRegistry.snapshot(snapshot.states(), gen)
        FavoriteRegistry.save(file)
        FavoriteRegistry.setSnapshotFile(null)
        FavoriteRegistry.load(file)
        assertTrue(FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, "hub:dz:3", false))
    }

    @Test fun missingEntryInSnapshotIsUnliked() {
        val file = tmp.root.resolve("fav4.json")
        val gen = FavoriteRegistry.generation()
        val snapshot = Gson().fromJson("""{"subjects":[]}""", HubFavoriteSnapshot::class.java)
        FavoriteRegistry.snapshot(snapshot.states(), gen)
        FavoriteRegistry.save(file)
        FavoriteRegistry.setSnapshotFile(null)
        FavoriteRegistry.load(file)
        assertFalse(FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, "hub:dz:9", true))
    }

    @Test fun accountSwitchDoesNotLeakLikes() {
        val fileA = tmp.root.resolve("a.json")
        val fileB = tmp.root.resolve("b.json")
        val genA = FavoriteRegistry.generation()
        val snapA = Gson().fromJson("""{"subjects":[{"target_type":"track","liked":true,"ref":"dz:1","provenance":"own"}]}""", HubFavoriteSnapshot::class.java)
        FavoriteRegistry.snapshot(snapA.states(), genA)
        FavoriteRegistry.save(fileA)

        // switch to account B with empty snapshot
        FavoriteRegistry.setSnapshotFile(fileB)
        val genB = FavoriteRegistry.generation()
        val snapB = Gson().fromJson("""{"subjects":[]}""", HubFavoriteSnapshot::class.java)
        FavoriteRegistry.snapshot(snapB.states(), genB)
        FavoriteRegistry.save(fileB)

        assertFalse(FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, "hub:dz:1", true))

        // switch back to A
        FavoriteRegistry.setSnapshotFile(fileA)
        assertTrue(FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, "hub:dz:1", false))
    }
}
