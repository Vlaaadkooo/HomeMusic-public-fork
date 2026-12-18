package com.eddyizm.tempus.ui.fragment

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.eddyizm.tempus.R

/**
 * Top-level groups of the HomeMusic Telegram-style settings screen.
 *
 * The entries are ordered the way the sections appear in the list.
 */
enum class SettingSection(@param:StringRes val titleRes: Int, @param:DrawableRes val iconRes: Int) {
    Account(R.string.settings2_section_account, R.drawable.ic_home),
    Library(R.string.settings2_section_library, R.drawable.ic_albums),
    Appearance(R.string.settings2_section_appearance, R.drawable.ic_tap),
    Sound(R.string.settings2_section_sound, R.drawable.ic_eq),
    Player(R.string.settings2_section_player, R.drawable.ic_play),
    DataCache(R.string.settings2_section_data_cache, R.drawable.ic_download),
    Transcoding(R.string.settings2_section_transcoding, R.drawable.ic_transcode),
    Integrations(R.string.settings2_section_integrations, R.drawable.ic_hub),
    About(R.string.settings2_section_about, R.drawable.ic_info_stream),
    Advanced(R.string.settings2_section_advanced, R.drawable.ic_settings),
}
