package com.eddyizm.tempus.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class AudioMatchCandidateIndexTest {
    private val library = listOf(
        AudioMatchCandidate("a", "Déjà Vu", "Beyonce", "B'Day", 210),
        AudioMatchCandidate("b", "Deja Vu", "Other", "Remix", 180),
        AudioMatchCandidate("c", "Intro", "Artist", "First", 91),
        AudioMatchCandidate("d", "Intro", "Artist", "Second", 91),
        AudioMatchCandidate("e", "Other Song", "Beyonce", "B'Day", 240),
    )

    @Test
    fun candidatesForTitleMatchTheFullListResult() {
        val index = AudioMatchCandidateIndex()
        library.forEach(index::put)

        val files = listOf(
            AudioMatchMetadata("Deja Vu", "Beyoncé feat. Jay Z", "B Day", 211),
            AudioMatchMetadata("Intro", durationSeconds = 92),
            AudioMatchMetadata("Other Song", "Beyonce", "B'Day", 239),
            AudioMatchMetadata("Nothing Like This"),
        )

        for (file in files) {
            assertEquals(
                ExternalAudioMatch.findUniqueMatch(file, library)?.id,
                ExternalAudioMatch.findUniqueMatch(file, index.candidatesFor(file.title))?.id,
            )
        }
    }

    @Test
    fun candidatesForReturnsOnlySameNormalizedTitle() {
        val index = AudioMatchCandidateIndex()
        library.forEach(index::put)

        assertEquals(listOf("a", "b"), index.candidatesFor("DEJA VU").map { it.id })
        assertEquals(listOf("c", "d"), index.candidatesFor("intro").map { it.id })
        assertEquals(emptyList<String>(), index.candidatesFor("Missing").map { it.id })
        assertEquals(emptyList<String>(), index.candidatesFor("  ").map { it.id })
        assertEquals(emptyList<String>(), index.candidatesFor(null).map { it.id })
    }

    @Test
    fun putReplacesAnExistingIdUnderItsNewTitle() {
        val index = AudioMatchCandidateIndex()
        index.put(AudioMatchCandidate("x", "Old Title", "Artist", durationSeconds = 100))

        val renamed = AudioMatchCandidate("x", "New Title", "Artist", durationSeconds = 100)
        index.put(renamed)

        assertEquals(emptyList<String>(), index.candidatesFor("Old Title").map { it.id })
        assertSame(renamed, index.candidatesFor("New Title").single())
    }

    @Test
    fun putWithSameTitleKeepsASingleEntryPerId() {
        val index = AudioMatchCandidateIndex()
        index.put(AudioMatchCandidate("x", "Intro", "Artist", durationSeconds = 100))
        val updated = AudioMatchCandidate("x", "Intro", "Artist", "Album", 100)
        index.put(updated)

        assertEquals(1, index.candidatesFor("Intro").size)
        assertSame(updated, index.candidatesFor("Intro").single())
    }

    @Test
    fun blankIdsAreNotIndexed() {
        val index = AudioMatchCandidateIndex()
        index.put(AudioMatchCandidate(" ", "Intro", "Artist", durationSeconds = 91))

        assertNull(ExternalAudioMatch.findUniqueMatch(AudioMatchMetadata("Intro", "Artist"), index.candidatesFor("Intro")))
        assertEquals(emptyList<String>(), index.candidatesFor("Intro").map { it.id })
    }
}
