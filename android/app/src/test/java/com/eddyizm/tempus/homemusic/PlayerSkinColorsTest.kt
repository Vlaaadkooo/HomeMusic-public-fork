package com.eddyizm.tempus.homemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class PlayerSkinColorsTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun hsv(color: Int): FloatArray {
        val r = ((color ushr 16) and 0xFF) / 255f
        val g = ((color ushr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        val max = max(r, max(g, b))
        val min = min(r, min(g, b))
        val delta = max - min
        val s = if (max == 0f) 0f else delta / max
        val h = when {
            delta == 0f -> 0f
            max == r -> 60f * (((g - b) / delta) % 6f)
            max == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        return floatArrayOf(h, s, max)
    }

    @Test
    fun sampleCoverColorsAreClampedToTheDarkSaturatedRange() {
        val brown = coverColorToBackground(intArrayOf(rgb(0x2A, 0x21, 0x1C)))
        val indigo = coverColorToBackground(intArrayOf(rgb(0x3F, 0x44, 0xDD)))
        val skyBlue = coverColorToBackground(intArrayOf(rgb(0x4F, 0x9F, 0xD9)))

        assertEquals(0xFF2A1E17.toInt(), brown)
        assertEquals(0xFF212373.toInt(), indigo)
        assertEquals(0xFF2A5473.toInt(), skyBlue)

        for (color in listOf(brown, indigo, skyBlue)) {
            assertEquals(0xFF, color ushr 24)
            val (_, s, v) = hsv(color).let { Triple(it[0], it[1], it[2]) }
            assertTrue("V=$v", v >= 0.12f - 0.001f && v <= 0.45f + 0.001f)
            assertTrue("S=$s", s >= 0.45f - 0.001f && s <= 0.85f + 0.001f)
        }
    }

    @Test
    fun nearBlackCoverFallsBackToTheDefaultBackground() {
        assertEquals(
            FALLBACK_BACKGROUND,
            coverColorToBackground(intArrayOf(rgb(0x03, 0x03, 0x03), rgb(0x10, 0x10, 0x10)))
        )
        assertEquals(FALLBACK_BACKGROUND, coverColorToBackground(intArrayOf(0x00000000)))
        assertEquals(FALLBACK_BACKGROUND, coverColorToBackground(intArrayOf()))
    }

    @Test
    fun dominantColorWinsOverSmallerDetailsAndTransparentPixels() {
        val pixels = IntArray(100) { rgb(0x4F, 0x9F, 0xD9) }
        for (i in 0 until 20) pixels[i] = rgb(0x2A, 0x21, 0x1C)
        for (i in 20 until 30) pixels[i] = 0x00FFFFFF // fully transparent

        assertEquals(0xFF2A5473.toInt(), coverColorToBackground(pixels))
    }

    @Test
    fun hueSurvivesTheClamp() {
        val cover = rgb(0x10, 0x80, 0x20)
        val background = coverColorToBackground(intArrayOf(cover))
        val (coverHue, _, _) = hsv(cover).let { Triple(it[0], it[1], it[2]) }
        val (backgroundHue, _, _) = hsv(background).let { Triple(it[0], it[1], it[2]) }
        assertTrue(abs(coverHue - backgroundHue) < 1f)
    }
}
