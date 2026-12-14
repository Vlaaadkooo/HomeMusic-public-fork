package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.service.arrangeNotificationActions
import com.eddyizm.tempus.util.Constants
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeMusicNotificationOrderTest {
    private val like = Constants.CUSTOM_COMMAND_TOGGLE_HEART_OFF
    private val dislike = Constants.CUSTOM_COMMAND_TOGGLE_DISLIKE
    private val repeat = Constants.CUSTOM_COMMAND_TOGGLE_REPEAT_MODE_OFF
    private val shuffle = Constants.CUSTOM_COMMAND_TOGGLE_SHUFFLE_MODE_ON
    private val instantMix = Constants.CUSTOM_COMMAND_INSTANT_MIX_ON

    @Test
    fun dislike_comesFirst_transportNext_heartLast_andRepeatIsDropped() {
        val actions = listOf(null, null, null, like, repeat, shuffle, instantMix, dislike)

        val result = arrangeNotificationActions(actions)!!

        assertEquals(listOf(7, 0, 1, 2, 3), result.order)
        assertArrayEquals(intArrayOf(1, 2, 3), result.compact)
    }

    @Test
    fun alreadyFirstDislike_isNotDuplicated() {
        val actions = listOf(dislike, null, null, null, like, repeat, shuffle, instantMix)

        val result = arrangeNotificationActions(actions)!!

        assertEquals(listOf(0, 1, 2, 3, 4), result.order)
        assertArrayEquals(intArrayOf(1, 2, 3), result.compact)
    }

    @Test
    fun heartOnlyStillGoesAfterTransport() {
        val actions = listOf(null, null, null, like, repeat, shuffle, instantMix)

        val result = arrangeNotificationActions(actions)!!

        assertEquals(listOf(0, 1, 2, 3, 4), result.order)
        assertArrayEquals(intArrayOf(0, 1, 2), result.compact)
    }

    @Test
    fun dislikeOnly_stillGoesFirst() {
        val actions = listOf(null, null, null, repeat, dislike)

        val result = arrangeNotificationActions(actions)!!

        assertEquals(listOf(4, 0, 1, 2, 3), result.order)
        assertArrayEquals(intArrayOf(1, 2, 3), result.compact)
    }

    @Test
    fun withoutDislikeOrHeart_defaultProviderRunsUnchanged() {
        val actions = listOf(null, null, null, repeat, shuffle, instantMix)

        assertNull(arrangeNotificationActions(actions))
    }
}
