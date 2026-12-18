package com.eddyizm.tempus.homemusic

import org.junit.Assert.assertEquals
import org.junit.Test

class YandexHeartColorTest {
    @Test
    fun darkBackgroundsUseWhiteOutline() {
        assertEquals(HEART_OUTLINE_LIGHT, heartOutlineColor(0xFF000000.toInt()))
        assertEquals(HEART_OUTLINE_LIGHT, heartOutlineColor(FALLBACK_BACKGROUND))
        assertEquals(HEART_OUTLINE_LIGHT, heartOutlineColor(0xFF2A1E17.toInt()))
        assertEquals(HEART_OUTLINE_LIGHT, heartOutlineColor(0xFF7F7F7F.toInt()))
    }

    @Test
    fun lightBackgroundsUseDarkOutline() {
        assertEquals(HEART_OUTLINE_DARK, heartOutlineColor(0xFFFFFFFF.toInt()))
        assertEquals(HEART_OUTLINE_DARK, heartOutlineColor(0xFFF7F7F7.toInt()))
        assertEquals(HEART_OUTLINE_DARK, heartOutlineColor(0xFFECECEC.toInt()))
        assertEquals(HEART_OUTLINE_DARK, heartOutlineColor(0xFF808080.toInt()))
    }

    @Test
    fun luminanceUsesWeightedChannels() {
        // Pure green is brighter than pure red/blue at full intensity.
        assertEquals(HEART_OUTLINE_DARK, heartOutlineColor(0xFF00FF00.toInt()))
        assertEquals(HEART_OUTLINE_LIGHT, heartOutlineColor(0xFFFF0000.toInt()))
        assertEquals(HEART_OUTLINE_LIGHT, heartOutlineColor(0xFF0000FF.toInt()))
    }

    @Test
    fun activeColorAndOutlineConstantsMatchYandexSpec() {
        assertEquals(0xFFFF3B30.toInt(), HEART_ACTIVE_COLOR)
        assertEquals(0xFFFFFFFF.toInt(), HEART_OUTLINE_LIGHT)
        assertEquals(0xFF111111.toInt(), HEART_OUTLINE_DARK)
    }

    @Test
    fun sheetHeaderAndRowPaletteMatchesThemeSpec() {
        assertEquals(0xFFFFFFFF.toInt(), yandexSheetTextPrimaryColor(true))
        assertEquals(0xFF111111.toInt(), yandexSheetTextPrimaryColor(false))
        assertEquals(0xFF9A9A9A.toInt(), yandexSheetTextSecondaryColor(true))
        assertEquals(0xFF6E6E6E.toInt(), yandexSheetTextSecondaryColor(false))
        assertEquals(0xFF8A8A8A.toInt(), yandexSheetTextMutedColor(true))
        assertEquals(0xFF8A8A8A.toInt(), yandexSheetTextMutedColor(false))
        assertEquals(0xFF3A3A3A.toInt(), yandexSheetDragHandleColor(true))
        assertEquals(0xFFC8C8C8.toInt(), yandexSheetDragHandleColor(false))
        assertEquals(0xFF2A2A2A.toInt(), yandexSheetCoverPlaceholderColor(true))
        assertEquals(0xFFECECEC.toInt(), yandexSheetCoverPlaceholderColor(false))
    }

    @Test
    fun sheetThemeFollowsDayAndNightPalette() {
        assertEquals(0xFFF7F7F7.toInt(), yandexSheetBackgroundColor(false))
        assertEquals(0xFF181818.toInt(), yandexSheetBackgroundColor(true))
        assertEquals(0xFFECECEC.toInt(), yandexQuickCircleColor(false))
        assertEquals(0xFF2A2A2A.toInt(), yandexQuickCircleColor(true))
        assertEquals(HEART_OUTLINE_DARK, heartOutlineColor(yandexSheetBackgroundColor(false)))
        assertEquals(HEART_OUTLINE_LIGHT, heartOutlineColor(yandexSheetBackgroundColor(true)))
        assertEquals(HEART_OUTLINE_DARK, heartOutlineColor(yandexQuickCircleColor(false)))
        assertEquals(HEART_OUTLINE_LIGHT, heartOutlineColor(yandexQuickCircleColor(true)))
    }
}
