package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.ui.adapter.PlayerSongQueueAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YandexQueueStyleTest {
    private fun intConstant(name: String): Int {
        val field = PlayerSongQueueAdapter::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.getInt(null)
    }

    @Test
    fun rowDimensionsMatchYandexSpec() {
        assertEquals(72, intConstant("YANDEX_ROW_HEIGHT_DP"))
        assertEquals(54, intConstant("YANDEX_COVER_SIZE_DP"))
        assertEquals(10, intConstant("YANDEX_COVER_RADIUS_DP"))
        assertEquals(32, intConstant("YANDEX_PLAY_CIRCLE_SIZE_DP"))
        assertEquals(24, intConstant("YANDEX_ICON_SIZE_DP"))
    }

    @Test
    fun rowColorsMatchYandexSpec() {
        assertEquals(0xFF4CD964.toInt(), intConstant("YANDEX_DOWNLOAD_COLOR"))
        assertEquals(0xD9FFFFFF.toInt(), intConstant("YANDEX_DRAG_HANDLE_COLOR"))
        assertEquals(0xA6FFFFFF.toInt(), intConstant("YANDEX_SUBTITLE_COLOR"))
        val highlight = intConstant("YANDEX_CURRENT_ROW_BACKGROUND")
        assertEquals(0xFFFFFF, highlight and 0xFFFFFF)
        assertTrue("alpha should be ~12%", (highlight ushr 24) in 30..32)
    }
}
