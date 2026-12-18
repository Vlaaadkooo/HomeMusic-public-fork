package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.ui.fragment.PlayerBottomSheetFragment
import org.junit.Assert.assertEquals
import org.junit.Test

class YandexMiniPlayerStyleTest {
    private fun intConstant(name: String): Int {
        val field = PlayerBottomSheetFragment::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.getInt(null)
    }

    @Test
    fun miniPlayerPaletteFollowsDayAndNightMode() {
        assertEquals(0xFFEDEDED.toInt(), yandexMiniBackgroundColor(false))
        assertEquals(0xFF2B2B2B.toInt(), yandexMiniBackgroundColor(true))
        assertEquals(0xFF111111.toInt(), yandexMiniTitleColor(false))
        assertEquals(0xFFFFFFFF.toInt(), yandexMiniTitleColor(true))
        assertEquals(0xFF6E6E6E.toInt(), yandexMiniArtistColor(false))
        assertEquals(0xFFB0B0B0.toInt(), yandexMiniArtistColor(true))
    }

    @Test
    fun miniPlayerHeartOutlineContrastsWithPillBackground() {
        assertEquals(HEART_OUTLINE_DARK, heartOutlineColor(yandexMiniBackgroundColor(false)))
        assertEquals(HEART_OUTLINE_LIGHT, heartOutlineColor(yandexMiniBackgroundColor(true)))
    }

    @Test
    fun miniPlayerCardDimensionsMatchSpec() {
        assertEquals(64, intConstant("YANDEX_MINI_HEIGHT_DP"))
        assertEquals(16, intConstant("YANDEX_MINI_SIDE_MARGIN_DP"))
        assertEquals(12, intConstant("YANDEX_MINI_BOTTOM_MARGIN_DP"))
        assertEquals(24, intConstant("YANDEX_MINI_RADIUS_DP"))
        assertEquals(44, intConstant("YANDEX_MINI_COVER_SIZE_DP"))
        assertEquals(10, intConstant("YANDEX_MINI_COVER_RADIUS_DP"))
        assertEquals(14, intConstant("YANDEX_MINI_TITLE_SIZE_SP"))
        assertEquals(12, intConstant("YANDEX_MINI_ARTIST_SIZE_SP"))
        assertEquals(12, intConstant("YANDEX_MINI_TEXT_MARGIN_DP"))
        assertEquals(22, intConstant("YANDEX_MINI_BUTTON_SIZE_DP"))
        assertEquals(26, intConstant("YANDEX_MINI_PLAY_BUTTON_SIZE_DP"))
        assertEquals(8, intConstant("YANDEX_MINI_BUTTON_SPACING_DP"))
        assertEquals(12, intConstant("YANDEX_MINI_HEART_MARGIN_DP"))
    }

    @Test
    fun miniPlayerHeartOutlineMatchesDayAndNightSpec() {
        assertEquals(HEART_OUTLINE_DARK, yandexMiniHeartOutlineColor(false))
        assertEquals(HEART_OUTLINE_LIGHT, yandexMiniHeartOutlineColor(true))
    }

    @Test
    fun miniPlayerBackdropFollowsLightDarkAndAmoledSurface() {
        assertEquals(0xFFFFFBFE.toInt(), yandexMiniBackdropColor(0xFFFFFBFE.toInt(), 0xFFFFFBFE.toInt(), false))
        assertEquals(0xFF1C1B1F.toInt(), yandexMiniBackdropColor(0xFF1C1B1F.toInt(), 0xFF1C1B1F.toInt(), true))
        assertEquals(0xFF000000.toInt(), yandexMiniBackdropColor(0xFF000000.toInt(), 0xFF000000.toInt(), true))
    }

    @Test
    fun miniPlayerBackdropPrefersOpaqueSurfaceThenBackgroundThenModeFallback() {
        // A transparent surface falls through to the background color.
        assertEquals(0xFF1C1B1F.toInt(), yandexMiniBackdropColor(0x00000000, 0xFF1C1B1F.toInt(), false))
        // Both transparent: light falls back to white, night to black.
        assertEquals(0xFFFFFFFF.toInt(), yandexMiniBackdropColor(0x00000000, 0x00000000, false))
        assertEquals(0xFF000000.toInt(), yandexMiniBackdropColor(0x00000000, 0x00000000, true))
        // The result is always fully opaque.
        assertEquals(0xFF123456.toInt(), yandexMiniBackdropColor(0x80123456.toInt(), 0x00000000, false))
    }
}
