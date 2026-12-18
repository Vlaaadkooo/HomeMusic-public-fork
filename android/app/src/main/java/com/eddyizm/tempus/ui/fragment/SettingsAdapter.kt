package com.eddyizm.tempus.ui.fragment

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.eddyizm.tempus.R
import com.eddyizm.tempus.databinding.ItemSettingRowBinding
import com.eddyizm.tempus.databinding.ItemSettingSectionHeaderBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

/**
 * Adapter for the HomeMusic Telegram-style settings list.
 *
 * Preference rows are bound to the app's default [SharedPreferences] by [SettingItem.key]. Writes
 * go straight to SharedPreferences so the rest of the app sees them immediately, and preference
 * changes refresh the affected row (its switch state and choice summary).
 */
class SettingsAdapter(
    private val injectedPreferences: SharedPreferences? = null,
    private val onSubmenuClick: (String) -> Unit = {},
    private val onSwitchChange: (SettingItem.SwitchItem, Boolean) -> Unit = { _, _ -> },
    private val onChoiceChange: (SettingItem.ListChoiceItem, SettingChoice) -> Unit = { _, _ -> },
) : ListAdapter<SettingItem, RecyclerView.ViewHolder>(DIFF) {

    private var registeredPreferences: SharedPreferences? = null

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null) notifyPreferenceChanged(key)
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        val preferences = injectedPreferences
            ?: PreferenceManager.getDefaultSharedPreferences(recyclerView.context)
        if (registeredPreferences !== preferences) {
            registeredPreferences?.unregisterOnSharedPreferenceChangeListener(preferenceListener)
            preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
            registeredPreferences = preferences
        }
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        registeredPreferences?.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        registeredPreferences = null
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is SettingItem.SectionHeader -> TYPE_HEADER
        is SettingItem.SwitchItem -> TYPE_SWITCH
        is SettingItem.ListChoiceItem -> TYPE_CHOICE
        is SettingItem.ActionItem -> TYPE_ACTION
        is SettingItem.InfoItem -> TYPE_INFO
        is SettingItem.LinkItem -> TYPE_LINK
        is SettingItem.Submenu -> TYPE_SUBMENU
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderViewHolder(
                ItemSettingSectionHeaderBinding.inflate(inflater, parent, false)
            )
            TYPE_SWITCH -> SwitchViewHolder(
                ItemSettingRowBinding.inflate(inflater, parent, false)
            )
            TYPE_CHOICE -> ChoiceViewHolder(
                ItemSettingRowBinding.inflate(inflater, parent, false)
            )
            TYPE_ACTION -> ActionViewHolder(
                ItemSettingRowBinding.inflate(inflater, parent, false)
            )
            TYPE_INFO -> InfoViewHolder(
                ItemSettingRowBinding.inflate(inflater, parent, false)
            )
            TYPE_LINK -> LinkViewHolder(
                ItemSettingRowBinding.inflate(inflater, parent, false)
            )
            TYPE_SUBMENU -> SubmenuViewHolder(
                ItemSettingRowBinding.inflate(inflater, parent, false)
            )
            else -> throw IllegalArgumentException("Unknown settings view type: $viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is SettingItem.SectionHeader -> (holder as HeaderViewHolder).bind(item)
            is SettingItem.SwitchItem -> (holder as SwitchViewHolder).bind(item)
            is SettingItem.ListChoiceItem -> (holder as ChoiceViewHolder).bind(item)
            is SettingItem.ActionItem -> (holder as ActionViewHolder).bind(item)
            is SettingItem.InfoItem -> (holder as InfoViewHolder).bind(item)
            is SettingItem.LinkItem -> (holder as LinkViewHolder).bind(item)
            is SettingItem.Submenu -> (holder as SubmenuViewHolder).bind(item)
        }
    }

    private fun preferences(context: Context): SharedPreferences =
        injectedPreferences ?: PreferenceManager.getDefaultSharedPreferences(context)

    private fun notifyPreferenceChanged(key: String) {
        currentList.forEachIndexed { index, item ->
            if (item.key == key) notifyItemChanged(index)
        }
    }

    private fun bindRow(binding: ItemSettingRowBinding, item: SettingItem) {
        val context = binding.root.context
        binding.root.isEnabled = item.enabled
        binding.root.alpha = if (item.enabled) 1f else 0.38f
        if (item.iconRes != 0) {
            binding.settingsRowIcon.setImageResource(item.iconRes)
            binding.settingsRowIcon.visibility = View.VISIBLE
        } else {
            binding.settingsRowIcon.setImageDrawable(null)
            binding.settingsRowIcon.visibility = View.GONE
        }

        binding.settingsRowTitle.text = item.title
        val subtitle = resolveSubtitle(item, preferences(context))
        if (subtitle.isNullOrEmpty()) {
            binding.settingsRowSubtitle.text = null
            binding.settingsRowSubtitle.visibility = View.GONE
        } else {
            binding.settingsRowSubtitle.text = subtitle
            binding.settingsRowSubtitle.visibility = View.VISIBLE
        }

        binding.settingsRowSwitch.setOnCheckedChangeListener(null)
        binding.settingsRowSwitch.isEnabled = item.enabled
        binding.settingsRowSwitch.visibility = View.GONE
        binding.settingsRowValue.visibility = View.GONE
        binding.settingsRowChevron.visibility = View.GONE
        binding.root.setOnClickListener(null)
    }

    private fun resolveSubtitle(item: SettingItem, preferences: SharedPreferences): String? {
        val raw = item.subtitle ?: return null
        if (item is SettingItem.ListChoiceItem && CHOICE_FORMAT.containsMatchIn(raw)) {
            val selected = selectedLabel(item, preferences)
            return runCatching { String.format(Locale.getDefault(), raw, selected) }.getOrDefault(raw)
        }
        return raw
    }

    private fun selectedLabel(item: SettingItem.ListChoiceItem, preferences: SharedPreferences): String {
        val value = readChoiceValue(item, preferences) ?: item.entries.firstOrNull()?.value
        return item.entries.firstOrNull { it.value == value }?.title ?: value.orEmpty()
    }

    private fun readChoiceValue(
        item: SettingItem.ListChoiceItem,
        preferences: SharedPreferences,
    ): String? {
        return when (val stored = preferences.all[item.key]) {
            is String -> stored
            is Int -> stored.toString()
            is Long -> stored.toString()
            else -> item.default
        }
    }

    private fun writeChoice(
        item: SettingItem.ListChoiceItem,
        choice: SettingChoice,
        preferences: SharedPreferences,
    ) {
        val editor = preferences.edit()
        when (item.valueType) {
            SettingValueType.Int -> editor.putInt(
                item.key,
                choice.value.toIntOrNull() ?: item.default?.toIntOrNull() ?: 0
            )
            SettingValueType.String -> editor.putString(item.key, choice.value)
        }
        editor.apply()
    }

    inner class HeaderViewHolder(
        private val binding: ItemSettingSectionHeaderBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: SettingItem.SectionHeader) {
            val context = binding.root.context
            val title = item.title.ifBlank {
                item.section?.let { context.getString(it.titleRes) }.orEmpty()
            }
            binding.settingsSectionTitle.text = title
            val iconRes = item.iconRes.takeIf { it != 0 } ?: item.section?.iconRes ?: 0
            if (iconRes != 0) {
                binding.settingsSectionIcon.setImageResource(iconRes)
                binding.settingsSectionIcon.visibility = View.VISIBLE
            } else {
                binding.settingsSectionIcon.setImageDrawable(null)
                binding.settingsSectionIcon.visibility = View.GONE
            }
        }
    }

    inner class SwitchViewHolder(
        private val binding: ItemSettingRowBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: SettingItem.SwitchItem) {
            bindRow(binding, item)
            val preferences = preferences(binding.root.context)
            val switch = binding.settingsRowSwitch
            switch.visibility = View.VISIBLE
            switch.setOnCheckedChangeListener(null)
            switch.isChecked = preferences.getBoolean(item.key, item.default)
            switch.setOnCheckedChangeListener { _, checked ->
                preferences.edit().putBoolean(item.key, checked).apply()
                onSwitchChange(item, checked)
                notifyPreferenceChanged(item.key)
            }
            binding.root.setOnClickListener { if (item.enabled) switch.toggle() }
        }
    }

    inner class ChoiceViewHolder(
        private val binding: ItemSettingRowBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: SettingItem.ListChoiceItem) {
            bindRow(binding, item)
            val preferences = preferences(binding.root.context)
            binding.settingsRowValue.visibility = View.VISIBLE
            binding.settingsRowValue.text = selectedLabel(item, preferences)
            binding.root.setOnClickListener {
                if (!item.enabled || item.entries.isEmpty()) return@setOnClickListener
                val current = readChoiceValue(item, preferences)
                val checked = item.entries.indexOfFirst { it.value == current }
                val labels = item.entries.map { it.title }.toTypedArray()
                MaterialAlertDialogBuilder(binding.root.context)
                    .setTitle(item.title)
                    .setSingleChoiceItems(labels, checked) { dialog, which ->
                        val choice = item.entries[which]
                        writeChoice(item, choice, preferences)
                        dialog.dismiss()
                        onChoiceChange(item, choice)
                        notifyPreferenceChanged(item.key)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    inner class ActionViewHolder(
        private val binding: ItemSettingRowBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: SettingItem.ActionItem) {
            bindRow(binding, item)
            binding.settingsRowChevron.visibility = View.VISIBLE
            binding.settingsRowChevron.setImageResource(R.drawable.ic_navigate_next)
            binding.root.setOnClickListener { if (item.enabled) item.onClick() }
        }
    }

    inner class InfoViewHolder(
        private val binding: ItemSettingRowBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: SettingItem.InfoItem) {
            bindRow(binding, item)
        }
    }

    inner class LinkViewHolder(
        private val binding: ItemSettingRowBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: SettingItem.LinkItem) {
            bindRow(binding, item)
            binding.settingsRowChevron.visibility = View.VISIBLE
            binding.settingsRowChevron.setImageResource(R.drawable.ic_navigate_next)
            binding.root.setOnClickListener {
                if (!item.enabled) return@setOnClickListener
                val context = binding.root.context
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.url)))
                } catch (_: ActivityNotFoundException) {
                    // No browser installed; nothing useful to do from a settings row.
                }
            }
        }
    }

    inner class SubmenuViewHolder(
        private val binding: ItemSettingRowBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: SettingItem.Submenu) {
            bindRow(binding, item)
            binding.settingsRowChevron.visibility = View.VISIBLE
            binding.settingsRowChevron.setImageResource(R.drawable.ic_navigate_next)
            binding.root.setOnClickListener {
                if (!item.enabled) return@setOnClickListener
                val callback = item.onClick
                if (callback != null) callback() else onSubmenuClick(item.key)
            }
        }
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_SWITCH = 1
        const val TYPE_CHOICE = 2
        const val TYPE_ACTION = 3
        const val TYPE_LINK = 4
        const val TYPE_SUBMENU = 5
        const val TYPE_INFO = 6

        val CHOICE_FORMAT = Regex("%(?:\\d+\\$)?s")

        val DIFF = object : DiffUtil.ItemCallback<SettingItem>() {
            override fun areItemsTheSame(oldItem: SettingItem, newItem: SettingItem): Boolean {
                if (oldItem is SettingItem.SectionHeader && newItem is SettingItem.SectionHeader) {
                    return if (oldItem.section != null || newItem.section != null) {
                        oldItem.section == newItem.section
                    } else {
                        oldItem.title == newItem.title
                    }
                }
                return oldItem::class == newItem::class &&
                    oldItem.key != null &&
                    oldItem.key == newItem.key &&
                    oldItem.section == newItem.section
            }

            override fun areContentsTheSame(oldItem: SettingItem, newItem: SettingItem): Boolean {
                return oldItem == newItem
            }
        }
    }
}
