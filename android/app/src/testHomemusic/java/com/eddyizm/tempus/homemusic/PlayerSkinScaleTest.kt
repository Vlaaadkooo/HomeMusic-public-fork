package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.ui.fragment.PlayerControllerFragment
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
}
