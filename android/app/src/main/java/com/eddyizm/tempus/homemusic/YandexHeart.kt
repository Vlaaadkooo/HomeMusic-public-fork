@file:JvmName("YandexHeart")

package com.eddyizm.tempus.homemusic

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.StateSet
import android.util.TypedValue
import android.view.View
import android.widget.CompoundButton
import android.widget.ImageView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import com.eddyizm.tempus.R

private fun vector(context: Context, resId: Int): Drawable =
    AppCompatResources.getDrawable(context, resId)!!.mutate()

fun yandexHeartDrawable(context: Context, checked: Boolean, backgroundArgb: Int): Drawable {
    val drawable = vector(
        context,
        if (checked) R.drawable.ic_yandex_heart_active else R.drawable.ic_yandex_heart_inactive
    )
    if (!checked) DrawableCompat.setTint(drawable, heartOutlineColor(backgroundArgb))
    return drawable
}

fun yandexHeartSelector(context: Context, backgroundArgb: Int): StateListDrawable {
    val active = vector(context, R.drawable.ic_yandex_heart_active)
    DrawableCompat.setTint(active, HEART_ACTIVE_COLOR)
    val inactive = vector(context, R.drawable.ic_yandex_heart_inactive)
    DrawableCompat.setTint(inactive, heartOutlineColor(backgroundArgb))
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_checked), active)
        addState(StateSet.WILD_CARD, inactive)
    }
}

fun applyYandexHeartToggle(button: CompoundButton, backgroundArgb: Int) {
    button.background = yandexHeartSelector(button.context, backgroundArgb)
    button.refreshDrawableState()
}

fun applyYandexHeartImage(image: ImageView, checked: Boolean, backgroundArgb: Int) {
    image.setImageDrawable(yandexHeartDrawable(image.context, checked, backgroundArgb))
}

/** The actual solid color of a view's shape/color background, so a heart matches what is behind it. */
fun resolveBackgroundColor(view: View, fallback: Int): Int {
    val background = view.background ?: return fallback
    return when (background) {
        is ColorDrawable -> background.color
        is GradientDrawable -> background.color?.defaultColor ?: fallback
        else -> fallback
    }
}

fun isNightMode(context: Context): Boolean =
    (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

fun yandexSheetBackgroundColor(context: Context): Int =
    yandexSheetBackgroundColor(isNightMode(context))

fun yandexSheetBackgroundColor(night: Boolean): Int =
    if (night) 0xFF181818.toInt() else 0xFFF7F7F7.toInt()

fun yandexQuickCircleColor(context: Context): Int =
    yandexQuickCircleColor(isNightMode(context))

fun yandexQuickCircleColor(night: Boolean): Int =
    if (night) 0xFF2A2A2A.toInt() else 0xFFECECEC.toInt()

fun yandexSheetTextPrimaryColor(context: Context): Int =
    yandexSheetTextPrimaryColor(isNightMode(context))

fun yandexSheetTextPrimaryColor(night: Boolean): Int =
    if (night) 0xFFFFFFFF.toInt() else 0xFF111111.toInt()

fun yandexSheetTextSecondaryColor(context: Context): Int =
    yandexSheetTextSecondaryColor(isNightMode(context))

fun yandexSheetTextSecondaryColor(night: Boolean): Int =
    if (night) 0xFF9A9A9A.toInt() else 0xFF6E6E6E.toInt()

fun yandexSheetTextMutedColor(context: Context): Int =
    yandexSheetTextMutedColor(isNightMode(context))

fun yandexSheetTextMutedColor(night: Boolean): Int = 0xFF8A8A8A.toInt()

fun yandexSheetDragHandleColor(context: Context): Int =
    yandexSheetDragHandleColor(isNightMode(context))

fun yandexSheetDragHandleColor(night: Boolean): Int =
    if (night) 0xFF3A3A3A.toInt() else 0xFFC8C8C8.toInt()

fun yandexSheetCoverPlaceholderColor(context: Context): Int =
    yandexSheetCoverPlaceholderColor(isNightMode(context))

fun yandexSheetCoverPlaceholderColor(night: Boolean): Int =
    if (night) 0xFF2A2A2A.toInt() else 0xFFECECEC.toInt()

const val YANDEX_MINI_BACKGROUND_LIGHT = 0xFFEDEDED.toInt()
const val YANDEX_MINI_BACKGROUND_DARK = 0xFF2B2B2B.toInt()
const val YANDEX_MINI_TITLE_LIGHT = 0xFF111111.toInt()
const val YANDEX_MINI_TITLE_DARK = 0xFFFFFFFF.toInt()
const val YANDEX_MINI_ARTIST_LIGHT = 0xFF6E6E6E.toInt()
const val YANDEX_MINI_ARTIST_DARK = 0xFFB0B0B0.toInt()

fun yandexMiniBackgroundColor(context: Context): Int =
    yandexMiniBackgroundColor(isNightMode(context))

fun yandexMiniBackgroundColor(night: Boolean): Int =
    if (night) YANDEX_MINI_BACKGROUND_DARK else YANDEX_MINI_BACKGROUND_LIGHT

fun yandexMiniTitleColor(context: Context): Int =
    yandexMiniTitleColor(isNightMode(context))

fun yandexMiniTitleColor(night: Boolean): Int =
    if (night) YANDEX_MINI_TITLE_DARK else YANDEX_MINI_TITLE_LIGHT

fun yandexMiniArtistColor(context: Context): Int =
    yandexMiniArtistColor(isNightMode(context))

fun yandexMiniArtistColor(night: Boolean): Int =
    if (night) YANDEX_MINI_ARTIST_DARK else YANDEX_MINI_ARTIST_LIGHT

fun yandexMiniHeartOutlineColor(context: Context): Int =
    yandexMiniHeartOutlineColor(isNightMode(context))

fun yandexMiniHeartOutlineColor(night: Boolean): Int =
    if (night) HEART_OUTLINE_LIGHT else HEART_OUTLINE_DARK

/**
 * Solid app backdrop behind the Yandex mini-player pill. It follows the active theme:
 * AMOLED overrides the surface/background attrs to #000000, normal dark/light use their surface.
 * Never uses the player's cover-derived accent, so the pill margins show the app background.
 */
fun yandexMiniBackdropColor(context: Context): Int {
    val value = TypedValue()
    fun resolve(attr: Int): Int {
        if (!context.theme.resolveAttribute(attr, value, true)) return 0
        val color = if (value.resourceId != 0) {
            ContextCompat.getColor(context, value.resourceId)
        } else {
            value.data
        }
        return if (Color.alpha(color) != 0) color else 0
    }
    val surface = resolve(com.google.android.material.R.attr.colorSurface)
    val background = resolve(android.R.attr.colorBackground)
    return yandexMiniBackdropColor(surface, background, isNightMode(context))
}

/** Pure resolution shared with JVM tests: an opaque surface/background wins, else black/white by mode. */
fun yandexMiniBackdropColor(surface: Int, background: Int, night: Boolean): Int {
    if (((surface ushr 24) and 0xFF) != 0) return surface or 0xFF000000.toInt()
    if (((background ushr 24) and 0xFF) != 0) return background or 0xFF000000.toInt()
    return if (night) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
}
