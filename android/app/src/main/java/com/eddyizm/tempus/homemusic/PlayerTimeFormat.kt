@file:JvmName("PlayerTimeFormat")

package com.eddyizm.tempus.homemusic

import java.util.Locale

/**
 * Formats a Media3 clock label for the Yandex player: minutes without a leading zero
 * (`0:08`, `3:03`) and `h:mm:ss` once the duration reaches an hour.
 */
fun formatYandexTime(raw: CharSequence?): CharSequence {
    if (raw == null) return ""
    val value = raw.toString()
    val negative = value.startsWith("-")
    val body = if (negative) value.substring(1) else value
    val parts = body.split(':')
    val formatted = when (parts.size) {
        2 -> {
            val minutes = parts[0].toIntOrNull() ?: return raw
            if (parts[1].length != 2 || parts[1].toIntOrNull() == null) return raw
            "$minutes:${parts[1]}"
        }
        3 -> {
            val hours = parts[0].toIntOrNull() ?: return raw
            val minutes = parts[1].toIntOrNull() ?: return raw
            val seconds = parts[2].toIntOrNull() ?: return raw
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        }
        else -> return raw
    }
    return if (negative) "-$formatted" else formatted
}
