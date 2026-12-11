package com.eddyizm.tempus.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalAudioArtworkTest {
    @Test
    fun acceptsOnlyLowercaseSha256Hex() {
        assertTrue(ExternalAudioArtwork.isValidHash("0123456789abcdef".repeat(4)))
        assertFalse(ExternalAudioArtwork.isValidHash("0123456789ABCDEF".repeat(4)))
        assertFalse(ExternalAudioArtwork.isValidHash("0123456789abcdef".repeat(3)))
        assertFalse(ExternalAudioArtwork.isValidHash("0123456789abcdef".repeat(4) + "0"))
        assertFalse(ExternalAudioArtwork.isValidHash("../" + "a".repeat(61)))
        assertFalse(ExternalAudioArtwork.isValidHash(""))
    }
}
