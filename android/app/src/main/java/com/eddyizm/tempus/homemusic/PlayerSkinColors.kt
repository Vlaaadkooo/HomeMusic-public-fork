@file:JvmName("PlayerSkinColors")

package com.eddyizm.tempus.homemusic

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

const val FALLBACK_BACKGROUND = 0xFF1D2120.toInt()
const val HEART_ACTIVE_COLOR = 0xFFFF3B30.toInt()
const val HEART_OUTLINE_DARK = 0xFF111111.toInt()
const val HEART_OUTLINE_LIGHT = 0xFFFFFFFF.toInt()

private const val MIN_VALUE = 0.12f
private const val MAX_VALUE = 0.45f
private const val MIN_SATURATION = 0.45f
private const val MAX_SATURATION = 0.85f
private const val NEAR_BLACK_VALUE = 0.10f
private const val MAX_SAMPLE_SIDE = 64

/**
 * Derives the flat player background from cover artwork: the dominant opaque, non-near-black color,
 * clamped in HSV so the result stays dark enough and keeps a visible tint.
 */
fun coverColorToBackground(bitmap: Bitmap): Int {
    val width = bitmap.width
    val height = bitmap.height
    if (width <= 0 || height <= 0) return FALLBACK_BACKGROUND

    val stepX = max(1, (width + MAX_SAMPLE_SIDE - 1) / MAX_SAMPLE_SIDE)
    val stepY = max(1, (height + MAX_SAMPLE_SIDE - 1) / MAX_SAMPLE_SIDE)
    val columns = (width + stepX - 1) / stepX
    val rows = (height + stepY - 1) / stepY
    val pixels = IntArray(columns * rows)
    var index = 0
    for (row in 0 until rows) {
        val y = min(height - 1, row * stepY)
        for (column in 0 until columns) {
            val x = min(width - 1, column * stepX)
            pixels[index++] = bitmap.getPixel(x, y)
        }
    }
    return coverColorToBackground(pixels)
}

fun coverColorToBackground(pixels: IntArray): Int {
    if (pixels.isEmpty()) return FALLBACK_BACKGROUND

    val bins = 16 * 16 * 16
    val counts = IntArray(bins)
    val redSums = IntArray(bins)
    val greenSums = IntArray(bins)
    val blueSums = IntArray(bins)
    var usable = 0

    for (pixel in pixels) {
        if ((pixel ushr 24) and 0xFF < 128) continue
        val r = (pixel ushr 16) and 0xFF
        val g = (pixel ushr 8) and 0xFF
        val b = pixel and 0xFF
        if (max(r, max(g, b)) / 255f < NEAR_BLACK_VALUE) continue
        usable++
        val bin = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
        counts[bin]++
        redSums[bin] += r
        greenSums[bin] += g
        blueSums[bin] += b
    }
    if (usable == 0) return FALLBACK_BACKGROUND

    var bestBin = 0
    for (bin in 1 until bins) {
        if (counts[bin] > counts[bestBin]) bestBin = bin
    }
    val count = counts[bestBin]
    val r = redSums[bestBin] / count
    val g = greenSums[bestBin] / count
    val b = blueSums[bestBin] / count
    return clampedBackground(r, g, b)
}

private fun clampedBackground(r: Int, g: Int, b: Int): Int {
    val rf = r / 255f
    val gf = g / 255f
    val bf = b / 255f
    val maxChannel = max(rf, max(gf, bf))
    val minChannel = min(rf, min(gf, bf))
    val delta = maxChannel - minChannel

    val hue = when {
        delta == 0f -> 0f
        maxChannel == rf -> 60f * (((gf - bf) / delta) % 6f)
        maxChannel == gf -> 60f * (((bf - rf) / delta) + 2f)
        else -> 60f * (((rf - gf) / delta) + 4f)
    }.let { if (it < 0f) it + 360f else it }
    val saturation = (if (maxChannel == 0f) 0f else delta / maxChannel)
        .coerceIn(MIN_SATURATION, MAX_SATURATION)
    val value = maxChannel.coerceIn(MIN_VALUE, MAX_VALUE)

    val chroma = value * saturation
    val hueSection = (hue / 60f) % 6f
    val second = chroma * (1f - abs(hueSection % 2f - 1f))
    val match = value - chroma
    val (r1, g1, b1) = when (hueSection.toInt()) {
        0 -> Triple(chroma, second, 0f)
        1 -> Triple(second, chroma, 0f)
        2 -> Triple(0f, chroma, second)
        3 -> Triple(0f, second, chroma)
        4 -> Triple(second, 0f, chroma)
        else -> Triple(chroma, 0f, second)
    }
    val red = ((r1 + match) * 255f + 0.5f).toInt().coerceIn(0, 255)
    val green = ((g1 + match) * 255f + 0.5f).toInt().coerceIn(0, 255)
    val blue = ((b1 + match) * 255f + 0.5f).toInt().coerceIn(0, 255)
    return (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
}

/**
 * The Yandex inactive heart outline: white on dark player/sheet surfaces, near-black on light ones.
 * Uses the given surface's RGB channels; the outline itself is fully opaque.
 */
fun heartOutlineColor(backgroundArgb: Int): Int {
    val r = ((backgroundArgb ushr 16) and 0xFF) / 255f
    val g = ((backgroundArgb ushr 8) and 0xFF) / 255f
    val b = (backgroundArgb and 0xFF) / 255f
    val luminance = 0.2126f * r + 0.7152f * g + 0.0722f * b
    return if (luminance < 0.5f) HEART_OUTLINE_LIGHT else HEART_OUTLINE_DARK
}
