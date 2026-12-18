package com.eddyizm.tempus.ui.fragment

import androidx.annotation.DrawableRes

/** How a [SettingItem.ListChoiceItem] stores its selected value in SharedPreferences. */
enum class SettingValueType {
    String,
    Int,
}

/** One option of a [SettingItem.ListChoiceItem]. */
data class SettingChoice(
    val value: String,
    val title: String,
)

/**
 * One entry of the Telegram-style settings list.
 *
 * Preference-backed items keep the same [key] the rest of the app reads from SharedPreferences;
 * renaming a key here would silently orphan the stored value.
 */
sealed class SettingItem {
    open val key: String? = null
    open val title: String = ""
    open val subtitle: String? = null
    @get:DrawableRes
    open val iconRes: Int = 0
    open val section: SettingSection? = null
    open val enabled: Boolean = true

    /** Group heading without a preference behind it. */
    data class SectionHeader(
        override val title: String,
        override val section: SettingSection? = null,
        @param:DrawableRes override val iconRes: Int = 0,
    ) : SettingItem()

    /** Boolean preference persisted under [key], falling back to [default]. */
    data class SwitchItem(
        override val key: String,
        val default: Boolean = false,
        override val title: String = "",
        override val subtitle: String? = null,
        @param:DrawableRes override val iconRes: Int = 0,
        override val section: SettingSection? = null,
        override val enabled: Boolean = true,
    ) : SettingItem()

    /** Single-choice preference: [key] stores the selected [SettingChoice.value]. */
    data class ListChoiceItem(
        override val key: String,
        val entries: List<SettingChoice>,
        val default: String? = null,
        override val title: String = "",
        override val subtitle: String? = null,
        @param:DrawableRes override val iconRes: Int = 0,
        override val section: SettingSection? = null,
        val valueType: SettingValueType = SettingValueType.String,
        override val enabled: Boolean = true,
    ) : SettingItem()

    /** Clickable row that performs an action instead of navigating to a submenu. */
    data class ActionItem(
        override val key: String,
        val onClick: () -> Unit = {},
        override val title: String = "",
        override val subtitle: String? = null,
        @param:DrawableRes override val iconRes: Int = 0,
        override val section: SettingSection? = null,
        override val enabled: Boolean = true,
    ) : SettingItem()

    /** Opens an external link; there is no preference behind it. */
    data class LinkItem(
        val url: String,
        override val title: String = url,
        override val subtitle: String? = null,
        @param:DrawableRes override val iconRes: Int = 0,
        override val section: SettingSection? = null,
    ) : SettingItem() {
        override val key: String get() = url
    }

    /** Read-only row: shows a title/subtitle without a switch, chevron or click action. */
    data class InfoItem(
        override val key: String? = null,
        override val title: String = "",
        override val subtitle: String? = null,
        @param:DrawableRes override val iconRes: Int = 0,
        override val section: SettingSection? = null,
    ) : SettingItem()

    /** Opens a nested settings screen or hosts a preference that needs its own editor. */
    data class Submenu(
        override val key: String,
        val onClick: (() -> Unit)? = null,
        override val title: String = "",
        override val subtitle: String? = null,
        @param:DrawableRes override val iconRes: Int = 0,
        override val section: SettingSection? = null,
        override val enabled: Boolean = true,
    ) : SettingItem()
}
