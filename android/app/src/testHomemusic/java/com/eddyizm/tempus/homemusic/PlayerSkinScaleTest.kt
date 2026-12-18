package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.ui.fragment.PlayerControllerFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSkinScaleTest {
    private fun floatConstant(name: String): Float {
        val field = PlayerControllerFragment::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.getFloat(null)
    }

    @Test
    fun playingCoverIsLargerThanPausedCover() {
        val paused = floatConstant("COVER_PAUSED_SCALE")
        val playing = floatConstant("COVER_PLAYING_SCALE")
        assertTrue("playing=$playing paused=$paused", playing > paused)
    }

    @Test
    fun coverScaleValuesMatchYandexSpec() {
        assertEquals(0.96f, floatConstant("COVER_PAUSED_SCALE"), 0.0001f)
        assertEquals(1.0f, floatConstant("COVER_PLAYING_SCALE"), 0.0001f)
        val durationField = PlayerControllerFragment::class.java.getDeclaredField("COVER_SCALE_DURATION_MS")
        durationField.isAccessible = true
        assertEquals(200L, durationField.getLong(null))
    }
}
