package com.eddyizm.tempus.ui.fragment

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.res.Configuration
import android.media.audiofx.AudioEffect
import android.os.Bundle
import android.os.IBinder
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ArrayRes
import androidx.annotation.DrawableRes
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.navigation.NavOptions
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.eddyizm.tempus.BuildConfig
import com.eddyizm.tempus.R
import com.eddyizm.tempus.databinding.FragmentSettings2Binding
import com.eddyizm.tempus.homemusic.HomeMusic
import com.eddyizm.tempus.homemusic.HubSettings
import com.eddyizm.tempus.interfaces.DialogClickCallback
import com.eddyizm.tempus.interfaces.ScanCallback
import com.eddyizm.tempus.lan.LanPlaybackActivity
import com.eddyizm.tempus.service.BaseMediaService
import com.eddyizm.tempus.service.DownloaderService
import com.eddyizm.tempus.service.MediaService
import com.eddyizm.tempus.subsonic.models.MusicFolder
import com.eddyizm.tempus.ui.activity.MainActivity
import com.eddyizm.tempus.ui.dialog.DeleteDownloadStorageDialog
import com.eddyizm.tempus.ui.dialog.DownloadStorageDialog
import com.eddyizm.tempus.ui.dialog.StarredAlbumSyncDialog
import com.eddyizm.tempus.ui.dialog.StarredArtistSyncDialog
import com.eddyizm.tempus.ui.dialog.StarredSyncDialog
import com.eddyizm.tempus.ui.dialog.StreamingCacheStorageDialog
import com.eddyizm.tempus.ui.login.LoginActivity
import com.eddyizm.tempus.util.DownloadUtil
import com.eddyizm.tempus.util.ExternalAudioReader
import com.eddyizm.tempus.util.Preferences
import com.eddyizm.tempus.util.ReplayGainUtil
import com.eddyizm.tempus.util.UIUtil
import com.eddyizm.tempus.viewmodel.MainViewModel
import com.eddyizm.tempus.viewmodel.SettingViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * HomeMusic Telegram-style settings screen.
 *
 * All flavors use this RecyclerView-based screen; preference rows keep the keys used by the rest
 * of the app, while flavor-specific rows are filtered at bind time.
 */
@OptIn(markerClass = [UnstableApi::class])
class SettingsFragment2 : Fragment() {

    private var _binding: FragmentSettings2Binding? = null
    private val binding get() = _binding!!

    private var activityRef: MainActivity? = null
    private var isLandscape = false
    private var adapter: SettingsAdapter? = null
    private var allItems: List<SettingItem> = emptyList()
    private var searchQuery: String = ""

    private var settingsPreferences: SharedPreferences? = null
    private var settingViewModel: SettingViewModel? = null
    private var mainViewModel: MainViewModel? = null
    private var musicFolders: List<MusicFolder> = emptyList()
    private var foldersObserved = false
    private var currentSection: SettingSection? = null
    private var activeSubmenu: String? = null

    private var mediaServiceBinder: BaseMediaService.LocalBinder? = null
    private var isServiceBound = false

    private val dynamicSubtitles = HashMap<String, String?>()
    private val dynamicEnabled = HashMap<String, Boolean>()
    private val dynamicVisible = HashMap<String, Boolean>()
    private val clickHandlers = HashMap<String, () -> Unit>()
    private val switchHandlers = HashMap<String, (Boolean) -> Unit>()
    private val choiceHandlers = HashMap<String, (String) -> Unit>()

    private val equalizerResultLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {}

    private val directoryPickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val uri = result.data?.data ?: return@registerForActivityResult
            requireContext().contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            Preferences.setDownloadDirectoryUri(uri.toString())
            ExternalAudioReader.refreshCache()
            Toast.makeText(requireContext(), R.string.settings_download_folder_set, Toast.LENGTH_SHORT).show()
            refreshDataState()
        }

    private val submenuBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (!handleBack()) activityRef?.navController?.navigateUp()
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            mediaServiceBinder = service as? BaseMediaService.LocalBinder
            isServiceBound = true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            mediaServiceBinder = null
            isServiceBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activityRef = activity as? MainActivity
        isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        searchQuery = UIUtil.normalizeForSearch(savedInstanceState?.getString(STATE_SEARCH) ?: "").trim()
        currentSection = savedInstanceState?.getString(STATE_SECTION)?.let { name ->
            SettingSection.entries.firstOrNull { it.name == name }
        }
        activeSubmenu = savedInstanceState?.getString(STATE_SUBMENU)
        if (currentSection == null) activeSubmenu = null
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentSettings2Binding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        initToolbar()
        initRecycler()
        settingViewModel = ViewModelProvider(requireActivity()).get(SettingViewModel::class.java)
        mainViewModel = ViewModelProvider(requireActivity()).get(MainViewModel::class.java)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, submenuBackCallback)
        submenuBackCallback.isEnabled = activeSubmenu != null || currentSection != null
        setupActionHandlers()
        refreshThemeSummary()
        refreshEqualizerVisibility(refresh = false)
        refreshDataState(refresh = false)
        observeMusicFolders()
        syncActiveMusicFolderPreference()
        refreshPingTimeoutSummary()
        allItems = buildSettingItems()
        applyFilter(searchQuery)
        HubSettings.bind(this)
        HubSettings.applyVisibility(this)
        HubSettings.observe(this)
    }

    override fun onResume() {
        super.onResume()
        syncActiveMusicFolderPreference()
        refreshPingTimeoutSummary()
        if (refreshThemeSummary()) refreshSettingRows()
        refreshEqualizerVisibility()
        refreshDataState()
        HubSettings.refresh(this)
        bindMediaService()
    }

    override fun onPause() {
        unbindMediaService()
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        activityRef?.let { activity ->
            activity.setBottomNavigationBarVisibility(false)
            activity.setBottomSheetVisibility(false)
            activity.setNavigationDrawerLock(true)
            activity.setSystemBarsVisibility(!isLandscape)
        }
    }

    override fun onStop() {
        super.onStop()
        activityRef?.let { activity ->
            activity.setBottomSheetVisibility(true)
            if (isLandscape) {
                activity.setNavigationDrawerLock(false)
            } else if (Preferences.getEnableDrawerOnPortrait()) {
                activity.setNavigationDrawerLock(false)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SEARCH, searchQuery)
        outState.putString(STATE_SECTION, currentSection?.name)
        outState.putString(STATE_SUBMENU, activeSubmenu)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        binding.settings2Recycler.adapter = null
        adapter = null
        _binding = null
        foldersObserved = false
        musicFolders = emptyList()
        dynamicSubtitles.clear()
        dynamicEnabled.clear()
        dynamicVisible.clear()
        clickHandlers.clear()
        switchHandlers.clear()
        choiceHandlers.clear()
    }

    private fun initToolbar() {
        binding.settings2Toolbar.inflateMenu(R.menu.settings_menu)
        val searchItem = binding.settings2Toolbar.menu.findItem(R.id.action_search)
        if (searchItem != null) {
            val searchView = searchItem.actionView as? SearchView
            if (searchView != null) {
                searchView.maxWidth = Int.MAX_VALUE
                searchView.setIconifiedByDefault(false)
                searchView.queryHint = getString(R.string.settings_search_hint)
                val searchMagIcon = searchView.findViewById<ImageView>(androidx.appcompat.R.id.search_mag_icon)
                if (searchMagIcon != null) {
                    searchMagIcon.setImageDrawable(null)
                    searchMagIcon.visibility = View.GONE
                }
                searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                    override fun onQueryTextSubmit(query: String?): Boolean {
                        applyFilter(query.orEmpty())
                        return true
                    }

                    override fun onQueryTextChange(newText: String?): Boolean {
                        applyFilter(newText.orEmpty())
                        return true
                    }
                })
                if (searchQuery.isNotEmpty()) {
                    searchView.setQuery(searchQuery, false)
                }
            }
        }
        binding.settings2Toolbar.setNavigationOnClickListener {
            if (!handleBack()) activityRef?.navController?.navigateUp()
        }
        updateToolbarTitle()
    }

    private fun initRecycler() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        settingsPreferences = preferences
        val listAdapter = SettingsAdapter(
            injectedPreferences = preferences,
            onSwitchChange = { item, checked -> switchHandlers[item.key]?.invoke(checked) },
            onChoiceChange = { item, choice -> choiceHandlers[item.key]?.invoke(choice.value) },
        )
        adapter = listAdapter
        binding.settings2Recycler.layoutManager = LinearLayoutManager(requireContext())
        binding.settings2Recycler.adapter = listAdapter
        binding.settings2Recycler.setHasFixedSize(false)
    }

    internal fun readSettingString(key: String): String? =
        settingsPreferences?.getString(key, null)
            ?: PreferenceManager.getDefaultSharedPreferences(requireContext()).getString(key, null)

    internal fun writeSettingString(key: String, value: String) {
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .edit().putString(key, value).apply()
    }

    internal fun setSettingSubtitle(key: String, subtitle: String?) {
        if (dynamicSubtitles.containsKey(key) && dynamicSubtitles[key] == subtitle) return
        dynamicSubtitles[key] = subtitle
        refreshSettingRows()
    }

    internal fun setSettingEnabled(key: String, enabled: Boolean) {
        if ((dynamicEnabled[key] ?: true) == enabled) return
        dynamicEnabled[key] = enabled
        refreshSettingRows()
    }

    internal fun setSettingVisible(key: String, visible: Boolean) {
        if ((dynamicVisible[key] ?: true) == visible) return
        dynamicVisible[key] = visible
        refreshSettingRows()
    }

    internal fun setSettingClick(key: String, action: () -> Unit) {
        clickHandlers[key] = action
    }

    internal fun setSettingSwitchChange(key: String, action: (Boolean) -> Unit) {
        switchHandlers[key] = action
    }

    internal fun setSettingChoiceChange(key: String, action: (String) -> Unit) {
        choiceHandlers[key] = action
    }

    internal fun refreshSettingRows() {
        if (_binding == null) return
        allItems = buildSettingItems()
        applyFilter(searchQuery)
    }

    private fun setupActionHandlers() {
        clickHandlers["permissions"] = {
            val intent = Intent(requireActivity(), LoginActivity::class.java)
            intent.putExtra("HIDE_TAB_LAYOUT", true)
            intent.putExtra("HIDE_TOPAPPBAR_LAYOUT", false)
            intent.putExtra("SELECT_FRAGMENT", 1)
            startActivity(intent)
        }
        clickHandlers["scan_library"] = { launchScan() }
        clickHandlers["logout"] = { activityRef?.quit() }
        clickHandlers["network_ping_timeout_base"] = { showPingTimeoutDialog() }
        clickHandlers["theme"] = { openThemeSettings() }
        clickHandlers["lan_playback"] = {
            startActivity(Intent(requireContext(), LanPlaybackActivity::class.java))
        }
        clickHandlers["settings_androidauto_category_key"] = { openSubmenu(SUBMENU_ANDROID_AUTO) }
        clickHandlers["system_equalizer"] = { openSystemEqualizer() }
        clickHandlers["builtin_equalizer"] = { openBuiltinEqualizer() }
        clickHandlers["streaming_cache_storage"] = { showStreamingCacheStorageDialog() }
        clickHandlers["download_storage"] = { showDownloadStorageDialog() }
        clickHandlers["set_download_directory"] = { onDownloadDirectoryClick() }
        clickHandlers["delete_download_storage"] = {
            DeleteDownloadStorageDialog().show(parentFragmentManager, null)
        }
        choiceHandlers["active_music_folder_id"] = { value ->
            mainViewModel?.setActiveMusicFolderId(
                if (value == Preferences.MUSIC_FOLDER_ALL) null else value
            )
        }
        choiceHandlers["language"] = { value -> applyLanguage(value) }
        choiceHandlers["selected_equalizer"] = { value ->
            Preferences.setSelectedEqualizer(value)
            refreshEqualizerVisibility()
            reloadEqualizerService()
        }
        choiceHandlers["loudness_preamp"] = { value ->
            value.toIntOrNull()?.let { dB ->
                Preferences.setLoudnessPreamp(dB.toFloat())
                mediaServiceBinder?.let { ReplayGainUtil.reapplyCurrentTrackGain(it.getPlayer()) }
            }
        }
        switchHandlers["crossfade_enabled"] = {
            ReplayGainUtil.configureCrossfadeFromPreferences()
        }
        choiceHandlers["crossfade_duration"] = {
            ReplayGainUtil.configureCrossfadeFromPreferences()
        }
        switchHandlers["crossfade_overlap_enabled"] = {
            ReplayGainUtil.configureCrossfadeFromPreferences()
        }
        choiceHandlers["streaming_cache_size"] = { refreshDataState() }
        switchHandlers["always_on_display"] = { enabled -> applyAlwaysOnDisplay(enabled) }
        switchHandlers["download_wifi_only"] = { enabled ->
            Preferences.setDownloadWifiOnly(enabled)
            val requirements = if (enabled) {
                Requirements(Requirements.NETWORK_UNMETERED)
            } else {
                Requirements(0)
            }
            DownloadService.sendSetRequirements(
                requireContext(),
                DownloaderService::class.java,
                requirements,
                false,
            )
        }
        switchHandlers["sync_starred_tracks_for_offline_use"] = { enabled ->
            if (enabled) {
                StarredSyncDialog {
                    setSettingBoolean("sync_starred_tracks_for_offline_use", false)
                    refreshSettingRows()
                }.show(parentFragmentManager, null)
            }
        }
        switchHandlers["sync_starred_albums_for_offline_use"] = { enabled ->
            if (enabled) {
                StarredAlbumSyncDialog {
                    setSettingBoolean("sync_starred_albums_for_offline_use", false)
                    refreshSettingRows()
                }.show(parentFragmentManager, null)
            }
        }
        switchHandlers["sync_starred_artists_for_offline_use"] = { enabled ->
            if (enabled) {
                StarredArtistSyncDialog {
                    setSettingBoolean("sync_starred_artists_for_offline_use", false)
                    refreshSettingRows()
                }.show(parentFragmentManager, null)
            }
        }
        setSettingVisible("homemusic_google", false)
        setSettingVisible("homemusic_admin", false)
    }

    private fun setSettingBoolean(key: String, value: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .edit().putBoolean(key, value).apply()
    }

    private fun showStreamingCacheStorageDialog() {
        StreamingCacheStorageDialog(object : DialogClickCallback {
            override fun onPositiveClick() = refreshDataState()
            override fun onNegativeClick() = refreshDataState()
        }).show(parentFragmentManager, null)
    }

    private fun showDownloadStorageDialog() {
        DownloadStorageDialog(object : DialogClickCallback {
            override fun onPositiveClick() = refreshDataState()
            override fun onNegativeClick() = refreshDataState()
            override fun onNeutralClick() = refreshDataState()
        }).show(parentFragmentManager, null)
    }

    private fun onDownloadDirectoryClick() {
        if (Preferences.getDownloadDirectoryUri() != null) {
            Preferences.setDownloadDirectoryUri(null)
            Preferences.setDownloadStoragePreference(0)
            ExternalAudioReader.refreshCache()
            Toast.makeText(requireContext(), R.string.settings_download_folder_cleared, Toast.LENGTH_SHORT).show()
            refreshDataState()
        } else {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            intent.addFlags(
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            directoryPickerLauncher.launch(intent)
        }
    }

    private fun refreshDataState(refresh: Boolean = true) {
        var changed = false
        changed = updateDynamicSubtitle("streaming_cache_size", streamingCacheSummary()) || changed

        val hasExternalStorage = hasExternalStorage()
        changed = updateDynamicVisible("streaming_cache_storage", hasExternalStorage) || changed
        changed = updateDynamicSubtitle(
            "streaming_cache_storage",
            streamingCacheStorageSummary(),
        ) || changed

        val directoryUri = Preferences.getDownloadDirectoryUri()
        val downloadStorageVisible: Boolean
        val downloadDirectoryVisible: Boolean
        if (directoryUri != null) {
            downloadStorageVisible = false
            downloadDirectoryVisible = true
            changed = updateDynamicSubtitle("set_download_directory", directoryUri) || changed
        } else {
            downloadStorageVisible = true
            downloadDirectoryVisible = Preferences.getDownloadStoragePreference() == 2
            changed = updateDynamicSubtitle(
                "set_download_directory",
                getString(R.string.settings_choose_download_folder),
            ) || changed
        }
        changed = updateDynamicVisible("download_storage", downloadStorageVisible) || changed
        changed = updateDynamicSubtitle("download_storage", downloadStorageSummary()) || changed
        changed = updateDynamicVisible("set_download_directory", downloadDirectoryVisible) || changed

        if (changed && refresh) refreshSettingRows()
    }

    private fun hasExternalStorage(): Boolean = runCatching {
        val dirs = requireContext().getExternalFilesDirs(null)
        dirs != null && dirs.size > 1 && dirs[1] != null
    }.getOrDefault(false)

    private fun streamingCacheSummary(): String {
        val values = resources.getStringArray(R.array.streaming_cache_size_values)
        val titles = resources.getStringArray(R.array.streaming_cache_size_titles)
        val selected = PreferenceManager.getDefaultSharedPreferences(requireContext())
            .getString("streaming_cache_size", "256") ?: "256"
        val index = values.indexOf(selected)
        val label = titles.getOrElse(index) { selected }
        val currentMb = runCatching {
            DownloadUtil.getStreamingCacheSize(requireContext()) / (1024L * 1024L)
        }.getOrDefault(0L)
        return getString(
            R.string.settings_summary_streaming_cache_size,
            label,
            currentMb.toString(),
        )
    }

    private fun streamingCacheStorageSummary(): String =
        if (Preferences.getStreamingCacheStoragePreference() == 0) {
            getString(R.string.streaming_cache_storage_internal_dialog_negative_button)
        } else {
            getString(R.string.streaming_cache_storage_external_dialog_positive_button)
        }

    private fun downloadStorageSummary(): String = when (Preferences.getDownloadStoragePreference()) {
        0 -> getString(R.string.download_storage_internal_dialog_negative_button)
        1 -> getString(R.string.download_storage_external_dialog_positive_button)
        else -> getString(R.string.download_storage_directory_dialog_neutral_button)
    }

    private fun updateDynamicSubtitle(key: String, subtitle: String?): Boolean {
        if (dynamicSubtitles.containsKey(key) && dynamicSubtitles[key] == subtitle) return false
        dynamicSubtitles[key] = subtitle
        return true
    }

    private fun updateDynamicVisible(key: String, visible: Boolean): Boolean {
        if ((dynamicVisible[key] ?: true) == visible) return false
        dynamicVisible[key] = visible
        return true
    }

    private fun openThemeSettings() {
        val intent = Intent(requireActivity(), LoginActivity::class.java)
        intent.putExtra("HIDE_TAB_LAYOUT", true)
        intent.putExtra("HIDE_TOPAPPBAR_LAYOUT", false)
        intent.putExtra("SELECT_FRAGMENT", 2)
        startActivity(intent)
    }

    private fun applyLanguage(value: String) {
        val locales = if (value == "default") {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(value)
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }

    private fun applyAlwaysOnDisplay(enabled: Boolean) {
        activityRef?.window?.let { window ->
            if (enabled) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    private fun refreshThemeSummary(): Boolean {
        val values = resources.getStringArray(R.array.theme_list_values)
        val titles = resources.getStringArray(R.array.theme_list_titles)
        val theme = Preferences.getTheme()
        val index = values.indexOf(theme)
        val label = if (index >= 0) titles[index] else theme
        if (dynamicSubtitles["theme"] == label) return false
        dynamicSubtitles["theme"] = label
        return true
    }

    private fun hasSystemEqualizer(): Boolean {
        val intent = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
        return activity?.packageManager?.let { intent.resolveActivity(it) != null } ?: false
    }

    private fun refreshEqualizerVisibility(refresh: Boolean = true) {
        val selected = Preferences.getSelectedEqualizer()
        updateSettingVisible("builtin_equalizer", selected == 1, refresh)
        updateSettingVisible("system_equalizer", selected == 2 && hasSystemEqualizer(), refresh)
    }

    private fun updateSettingVisible(key: String, visible: Boolean, refresh: Boolean) {
        if ((dynamicVisible[key] ?: true) == visible) return
        dynamicVisible[key] = visible
        if (refresh) refreshSettingRows()
    }

    private fun openSystemEqualizer() {
        val intent = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
        if (activity?.packageManager?.let { intent.resolveActivity(it) != null } == true) {
            equalizerResultLauncher.launch(intent)
        }
    }

    private fun openBuiltinEqualizer() {
        val activity = activityRef ?: return
        val navOptions = NavOptions.Builder()
            .setLaunchSingleTop(true)
            .setPopUpTo(R.id.equalizerFragment, true)
            .build()
        activity.setBottomNavigationBarVisibility(true)
        activity.setBottomSheetVisibility(true)
        activity.navController?.navigate(R.id.equalizerFragment, null, navOptions)
    }

    private fun reloadEqualizerService() {
        val appContext = requireContext().applicationContext
        val intent = Intent(appContext, MediaService::class.java)
        intent.action = BaseMediaService.ACTION_RELOAD_EQUALIZER
        ContextCompat.startForegroundService(appContext, intent)
    }

    private fun bindMediaService() {
        if (isServiceBound) return
        val intent = Intent(requireActivity(), MediaService::class.java)
        intent.action = BaseMediaService.ACTION_BIND_EQUALIZER
        isServiceBound = requireActivity().bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun unbindMediaService() {
        if (isServiceBound) {
            runCatching { requireActivity().unbindService(serviceConnection) }
            isServiceBound = false
        }
        mediaServiceBinder = null
    }

    private fun openSection(section: SettingSection) {
        currentSection = section
        activeSubmenu = null
        updateBackCallback()
        updateToolbarTitle()
        clearSearch()
        refreshSettingRows()
        _binding?.settings2Recycler?.scrollToPosition(0)
    }

    private fun closeSection(): Boolean {
        if (currentSection == null) return false
        currentSection = null
        activeSubmenu = null
        updateBackCallback()
        updateToolbarTitle()
        clearSearch()
        refreshSettingRows()
        _binding?.settings2Recycler?.scrollToPosition(0)
        return true
    }

    private fun openSubmenu(key: String) {
        activeSubmenu = key
        updateBackCallback()
        updateToolbarTitle()
        clearSearch()
        refreshSettingRows()
        _binding?.settings2Recycler?.scrollToPosition(0)
    }

    private fun closeSubmenu(): Boolean {
        if (activeSubmenu == null) return false
        activeSubmenu = null
        updateBackCallback()
        updateToolbarTitle()
        clearSearch()
        refreshSettingRows()
        _binding?.settings2Recycler?.scrollToPosition(0)
        return true
    }

    private fun handleBack(): Boolean = closeSubmenu() || closeSection()

    private fun updateBackCallback() {
        submenuBackCallback.isEnabled = activeSubmenu != null || currentSection != null
    }

    private fun updateToolbarTitle() {
        val toolbar = _binding?.settings2Toolbar ?: return
        val section = currentSection
        toolbar.title = when {
            activeSubmenu == SUBMENU_ANDROID_AUTO -> getString(R.string.settings_androidauto)
            section != null -> getString(section.titleRes)
            else -> getString(R.string.menu_settings_button)
        }
    }

    private fun clearSearch() {
        searchQuery = ""
        val searchView = _binding?.settings2Toolbar?.menu
            ?.findItem(R.id.action_search)?.actionView as? SearchView ?: return
        if (!searchView.query.isNullOrEmpty()) {
            searchView.setQuery("", false)
        }
    }

    private fun observeMusicFolders() {
        if (foldersObserved) return
        foldersObserved = true
        val owner = viewLifecycleOwner
        settingViewModel?.getMusicFolders(owner)?.observe(owner) { folders ->
            if (_binding == null) return@observe
            val list = folders.orEmpty()
            val ids = list.mapNotNull { it.id }
            val stored = Preferences.getActiveMusicFolderId()
            if (stored != null && ids.isNotEmpty() && !ids.contains(stored)) {
                mainViewModel?.setActiveMusicFolderId(null)
            }
            musicFolders = list
            syncActiveMusicFolderPreference()
            refreshSettingRows()
        }
    }

    private fun syncActiveMusicFolderPreference() {
        val prefs = settingsPreferences ?: return
        val active = Preferences.getActiveMusicFolderId() ?: Preferences.MUSIC_FOLDER_ALL
        if (prefs.getString("active_music_folder_id", null) != active) {
            prefs.edit().putString("active_music_folder_id", active).apply()
        }
    }

    private fun musicFolderChoices(): List<SettingChoice> {
        val entries = ArrayList<SettingChoice>()
        entries.add(
            SettingChoice(
                Preferences.MUSIC_FOLDER_ALL,
                getString(R.string.settings_music_library_all),
            )
        )
        musicFolders.forEach { folder ->
            val id = folder.id ?: return@forEach
            entries.add(SettingChoice(id, folder.name ?: id))
        }
        return entries
    }

    private fun launchScan() {
        settingViewModel?.launchScan(object : ScanCallback {
            override fun onError(exception: Exception?) {
                val message = exception?.message ?: getString(R.string.settings_scan_title)
                postUi { setSettingSubtitle("scan_library", message) }
            }

            override fun onSuccess(isScanning: Boolean, count: Long) {
                val message = getString(R.string.settings_scan_result, count)
                postUi { setSettingSubtitle("scan_library", message) }
                if (isScanning) {
                    postUi { getScanStatus() }
                }
            }
        })
    }

    private fun getScanStatus() {
        settingViewModel?.getScanStatus(object : ScanCallback {
            override fun onError(exception: Exception?) {
                val message = exception?.message ?: getString(R.string.settings_scan_title)
                postUi { setSettingSubtitle("scan_library", message) }
            }

            override fun onSuccess(isScanning: Boolean, count: Long) {
                val message = getString(R.string.settings_scan_result, count)
                postUi { setSettingSubtitle("scan_library", message) }
                if (isScanning) postUi { getScanStatus() }
            }
        })
    }

    private fun postUi(action: () -> Unit) {
        HomeMusic.main.post {
            if (_binding != null && isAdded) action()
        }
    }

    private fun refreshPingTimeoutSummary() {
        val value = settingsPreferences?.getString("network_ping_timeout_base", "2")
            ?.takeIf { it.isNotBlank() } ?: "2"
        if (dynamicSubtitles["network_ping_timeout_base"] != value) {
            dynamicSubtitles["network_ping_timeout_base"] = value
            refreshSettingRows()
        }
    }

    private fun showPingTimeoutDialog() {
        val context = requireContext()
        val current = Preferences.getNetworkPingTimeout().toString()
        val editText = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
            setText(current)
            setSelection(text.length)
        }
        val padding = (20 * resources.displayMetrics.density).toInt()
        val container = FrameLayout(context).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(
                editText,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.settings_ping_timeout_title)
            .setMessage(R.string.settings_ping_timeout_dialog)
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
                val value = editText.text?.toString()?.trim().orEmpty()
                if (value.isEmpty() || value.any { !it.isDigit() }) return@setOnClickListener
                Preferences.setNetworkPingTimeout(value)
                dialog.dismiss()
                setSettingSubtitle("network_ping_timeout_base", value)
            }
        }
        dialog.show()
    }

    private fun applyFilter(query: String) {
        searchQuery = UIUtil.normalizeForSearch(query).trim()
        val entries = ArrayList<SettingItem>()
        val section = currentSection
        if (section == null) {
            val childMatches = if (searchQuery.isEmpty()) {
                emptyMap()
            } else {
                SettingSection.entries.associateWith { key ->
                    sectionChildItems(key).any { child ->
                        isVisibleForFlavor(child) && matchesQuery(child, searchQuery)
                    }
                }
            }
            for (item in allItems) {
                val itemSection = item.section
                if (searchQuery.isEmpty() ||
                    matchesQuery(item, searchQuery) ||
                    (itemSection != null && childMatches[itemSection] == true)
                ) {
                    entries.add(item)
                }
            }
        } else {
            for (item in allItems) {
                if (!isVisibleForFlavor(item)) continue
                if (searchQuery.isEmpty() || matchesQuery(item, searchQuery)) entries.add(item)
            }
        }
        adapter?.submitList(entries)
    }

    private fun sectionChildItems(section: SettingSection): List<SettingItem> {
        val items = buildSectionItems(section)
        if (section != SettingSection.Integrations) return items
        val androidAuto = items.firstOrNull { it.key == SUBMENU_ANDROID_AUTO } ?: return items
        if (!isVisibleForFlavor(androidAuto)) return items
        return items + buildAndroidAutoItems()
    }

    private fun matchesQuery(item: SettingItem, query: String): Boolean {
        if (query.isBlank()) return true
        val title = UIUtil.normalizeForSearch(item.title)
        val subtitle = item.subtitle?.let { UIUtil.normalizeForSearch(it) }.orEmpty()
        if (title.contains(query) || subtitle.contains(query)) return true
        if (item is SettingItem.ListChoiceItem) {
            return item.entries.any { choice ->
                UIUtil.normalizeForSearch(choice.title).contains(query) ||
                    UIUtil.normalizeForSearch(choice.value).contains(query)
            }
        }
        return false
    }

    private fun isVisibleForFlavor(item: SettingItem): Boolean {
        val key = item.key ?: return true
        val isTempus = BuildConfig.FLAVOR == "tempus"
        val isHomemusic = BuildConfig.FLAVOR == "homemusic"
        // Android Auto needs Google services, which only the tempus flavor ships.
        if (!isTempus && (key == "settings_androidauto_category_key" || key.startsWith("androidauto_"))) {
            return false
        }
        // The HomeMusic Hub block is only present in the homemusic flavor.
        if (!isHomemusic && key.startsWith("homemusic_")) return false
        // The ping timeout is a Tempus preference.
        if (key == "network_ping_timeout_base" && !isTempus) return false
        // The legacy GitHub auto-update switch belonged to the Tempus flavor only.
        if (key == "github_update_check" && !isTempus) return false
        // HomeMusic hides Tempus's logout (the Hub block has its own «Выйти») and the preload buffer
        // (the player buffers the playing track whole).
        if (isHomemusic && key in HOMEMUSIC_HIDDEN_KEYS) return false
        if (dynamicVisible[key] == false) return false
        return true
    }

    private fun choices(@ArrayRes titlesRes: Int, @ArrayRes valuesRes: Int): List<SettingChoice> {
        val titles = resources.getStringArray(titlesRes)
        val values = resources.getStringArray(valuesRes)
        return values.mapIndexed { index, value ->
            SettingChoice(value, titles.getOrElse(index) { value })
        }
    }

    private fun integerChoices(range: IntRange): List<SettingChoice> =
        range.map { SettingChoice(it.toString(), it.toString()) }

    private fun resolvedSubtitle(key: String, subtitleRes: Int?): String? =
        if (dynamicSubtitles.containsKey(key)) {
            dynamicSubtitles[key]
        } else {
            subtitleRes?.let { getString(it) }
        }

    private fun isSettingEnabled(key: String): Boolean = dynamicEnabled[key] ?: true

    private fun switchItem(
        section: SettingSection,
        key: String,
        @StringRes titleRes: Int,
        subtitleRes: Int? = null,
        default: Boolean = false,
        @DrawableRes iconRes: Int = 0,
    ): SettingItem = SettingItem.SwitchItem(
        key = key,
        default = default,
        title = getString(titleRes),
        subtitle = resolvedSubtitle(key, subtitleRes),
        iconRes = iconRes,
        section = section,
        enabled = isSettingEnabled(key),
    )

    private fun choiceItem(
        section: SettingSection,
        key: String,
        @StringRes titleRes: Int,
        entries: List<SettingChoice>,
        default: String? = null,
        subtitleRes: Int? = null,
        @DrawableRes iconRes: Int = 0,
        valueType: SettingValueType = SettingValueType.String,
    ): SettingItem = SettingItem.ListChoiceItem(
        key = key,
        entries = entries,
        default = default,
        title = getString(titleRes),
        subtitle = resolvedSubtitle(key, subtitleRes),
        iconRes = iconRes,
        section = section,
        valueType = valueType,
        enabled = isSettingEnabled(key),
    )

    private fun actionItem(
        section: SettingSection,
        key: String,
        @StringRes titleRes: Int,
        subtitleRes: Int? = null,
        @DrawableRes iconRes: Int = 0,
        onClick: (() -> Unit)? = null,
    ): SettingItem = SettingItem.ActionItem(
        key = key,
        onClick = onClick ?: { clickHandlers[key]?.invoke() ?: Unit },
        title = getString(titleRes),
        subtitle = resolvedSubtitle(key, subtitleRes),
        iconRes = iconRes,
        section = section,
        enabled = isSettingEnabled(key),
    )

    private fun submenuItem(
        section: SettingSection,
        key: String,
        @StringRes titleRes: Int,
        subtitleRes: Int? = null,
        @DrawableRes iconRes: Int = 0,
        onClick: (() -> Unit)? = null,
    ): SettingItem = SettingItem.Submenu(
        key = key,
        onClick = onClick ?: { clickHandlers[key]?.invoke() ?: Unit },
        title = getString(titleRes),
        subtitle = resolvedSubtitle(key, subtitleRes),
        iconRes = iconRes,
        section = section,
        enabled = isSettingEnabled(key),
    )

    private fun linkItem(
        @StringRes urlRes: Int,
        @StringRes titleRes: Int,
        @StringRes subtitleRes: Int,
        @DrawableRes iconRes: Int,
    ): SettingItem = SettingItem.LinkItem(
        url = getString(urlRes),
        title = getString(titleRes),
        subtitle = getString(subtitleRes),
        iconRes = iconRes,
        section = SettingSection.About,
    )

    private fun buildAccountItems(): List<SettingItem> {
        val items = ArrayList<SettingItem>()
        if (BuildConfig.HOMEMUSIC) {
            items.add(submenuItem(SettingSection.Account, "homemusic_hub_url",
                R.string.homemusic_settings_hub_url, iconRes = R.drawable.ic_link))
            items.add(submenuItem(SettingSection.Account, "homemusic_hub_local_url",
                R.string.homemusic_settings_hub_local_url))
            items.add(submenuItem(SettingSection.Account, "homemusic_music_lan",
                R.string.homemusic_settings_lan, iconRes = R.drawable.ic_lan_remote))
            items.add(submenuItem(SettingSection.Account, "homemusic_music_tailscale",
                R.string.homemusic_settings_tailscale))
            items.add(submenuItem(SettingSection.Account, "homemusic_offline_mode",
                R.string.homemusic_settings_offline))
            items.add(switchItem(SettingSection.Account, "homemusic_traffic_economy",
                R.string.homemusic_settings_economy,
                subtitleRes = R.string.homemusic_settings_economy_summary,
                default = true,
                iconRes = R.drawable.ic_download))
            items.add(actionItem(SettingSection.Account, "homemusic_traffic_stats",
                R.string.homemusic_settings_traffic,
                iconRes = R.drawable.ic_info_stream))
            items.add(switchItem(SettingSection.Account, "homemusic_mix_offline",
                R.string.homemusic_settings_mix_offline,
                subtitleRes = R.string.homemusic_settings_mix_offline_summary,
                default = true,
                iconRes = R.drawable.ic_queue))
            items.add(actionItem(SettingSection.Account, "homemusic_mix_refresh",
                R.string.homemusic_settings_mix_refresh))
            items.add(actionItem(SettingSection.Account, "homemusic_mix_clear",
                R.string.homemusic_settings_mix_clear))
            items.add(actionItem(SettingSection.Account, "homemusic_sync_center",
                R.string.homemusic_sync_center,
                subtitleRes = R.string.homemusic_sync_center_summary,
                iconRes = R.drawable.ic_bookmark_sync))
            items.add(submenuItem(SettingSection.Account, "homemusic_google",
                R.string.homemusic_settings_google, iconRes = R.drawable.ic_link))
            items.add(submenuItem(SettingSection.Account, "homemusic_admin",
                R.string.homemusic_settings_admin,
                subtitleRes = R.string.homemusic_settings_admin_summary,
                iconRes = R.drawable.ic_settings))
            items.add(actionItem(SettingSection.Account, "permissions",
                R.string.settings_permissions, iconRes = R.drawable.ic_settings))
            items.add(actionItem(SettingSection.Account, "homemusic_leave",
                R.string.homemusic_settings_leave, iconRes = R.drawable.ic_close))
        } else {
            items.add(actionItem(SettingSection.Account, "logout",
                R.string.settings_logout_title, iconRes = R.drawable.ic_close))
            items.add(actionItem(SettingSection.Account, "permissions",
                R.string.settings_permissions, iconRes = R.drawable.ic_settings))
        }
        return items
    }

    private fun buildLibraryItems(): List<SettingItem> = listOf(
        actionItem(SettingSection.Library, "scan_library",
            R.string.settings_scan_title, iconRes = R.drawable.ic_refresh),
        choiceItem(SettingSection.Library, "active_music_folder_id",
            R.string.settings_music_library,
            musicFolderChoices(),
            default = Preferences.MUSIC_FOLDER_ALL,
            iconRes = R.drawable.ic_albums),
        submenuItem(SettingSection.Library, "network_ping_timeout_base",
            R.string.settings_ping_timeout_title, iconRes = R.drawable.ic_timer),
    )

    private fun languageChoices(): List<SettingChoice> =
        UIUtil.getLangPreferenceDropdownEntries(requireContext()).map { (label, value) ->
            SettingChoice(value, label)
        }

    private fun loudnessChoices(): List<SettingChoice> =
        (-15..15).map { value ->
            SettingChoice(value.toString(), getString(R.string.settings_loudness_preamp_db, value))
        }

    private fun buildAppearanceItems(): List<SettingItem> = listOf(
        choiceItem(SettingSection.Appearance, "language", R.string.settings_language,
            languageChoices(),
            default = "default",
            iconRes = R.drawable.ic_tap),
        actionItem(SettingSection.Appearance, "theme", R.string.settings_theme,
            iconRes = R.drawable.ic_home),
        choiceItem(SettingSection.Appearance, "player_skin",
            R.string.settings_player_design,
            choices(R.array.player_skin_titles, R.array.player_skin_values),
            default = "classic",
            iconRes = R.drawable.ic_home),
        switchItem(SettingSection.Appearance, "rounded_corner",
            R.string.settings_rounded_corner,
            subtitleRes = R.string.settings_rounded_corner_summary,
            default = true),
        choiceItem(SettingSection.Appearance, "rounded_corner_size",
            R.string.settings_rounded_corner_size,
            choices(R.array.rounded_corner_size_titles, R.array.rounded_corner_size_values),
            default = "6",
            subtitleRes = R.string.settings_rounded_corner_size_summary),
        switchItem(SettingSection.Appearance, "auto_download_lyrics",
            R.string.settings_auto_download_lyrics,
            subtitleRes = R.string.settings_auto_download_lyrics_summary),
    )

    private fun buildSoundItems(): List<SettingItem> = listOf(
        choiceItem(SettingSection.Sound, "selected_equalizer",
            R.string.settings_equalizer_select,
            choices(R.array.selected_equalizer_entries, R.array.selected_equalizer_values),
            default = "0",
            iconRes = R.drawable.ic_eq),
        actionItem(SettingSection.Sound, "system_equalizer",
            R.string.settings_system_equalizer_title,
            subtitleRes = R.string.settings_system_equalizer_summary,
            iconRes = R.drawable.ic_graphic_eq),
        actionItem(SettingSection.Sound, "builtin_equalizer",
            R.string.settings_app_equalizer,
            subtitleRes = R.string.settings_app_equalizer_summary,
            iconRes = R.drawable.ic_eq),
        choiceItem(SettingSection.Sound, "replay_gain_mode",
            R.string.settings_replay_gain,
            choices(R.array.replay_gain_titles, R.array.replay_gain_values),
            default = "disabled"),
        switchItem(SettingSection.Sound, "replay_gain_prevent_clipping",
            R.string.settings_replay_gain_prevent_clipping_title,
            subtitleRes = R.string.settings_replay_gain_prevent_clipping_summary,
            default = true),
        switchItem(SettingSection.Sound, "crossfade_enabled",
            R.string.settings_crossfade_enabled,
            subtitleRes = R.string.settings_crossfade_enabled_summary,
            default = false),
        choiceItem(SettingSection.Sound, "crossfade_duration",
            R.string.settings_crossfade_duration,
            choices(R.array.crossfade_duration_titles, R.array.crossfade_duration_values),
            default = "4"),
        switchItem(SettingSection.Sound, "crossfade_overlap_enabled",
            R.string.settings_crossfade_overlap_enabled,
            subtitleRes = R.string.settings_crossfade_overlap_enabled_summary,
            default = false),
    )

    private fun buildAndroidAutoItems(): List<SettingItem> = listOf(
        choiceItem(SettingSection.Integrations, "androidauto_first_tab",
            R.string.settings_androidauto_first_tab,
            choices(R.array.aa_tab_titles, R.array.aa_tab_values),
            default = "0"),
        choiceItem(SettingSection.Integrations, "androidauto_second_tab",
            R.string.settings_androidauto_second_tab,
            choices(R.array.aa_tab_titles, R.array.aa_tab_values),
            default = "1"),
        choiceItem(SettingSection.Integrations, "androidauto_third_tab",
            R.string.settings_androidauto_third_tab,
            choices(R.array.aa_tab_titles, R.array.aa_tab_values),
            default = "2"),
        choiceItem(SettingSection.Integrations, "androidauto_fourth_tab",
            R.string.settings_androidauto_fourth_tab,
            choices(R.array.aa_tab_titles, R.array.aa_tab_values),
            default = "3"),
        switchItem(SettingSection.Integrations, "androidauto_home_view",
            R.string.settings_androidauto_home_view),
        switchItem(SettingSection.Integrations, "androidauto_album_view",
            R.string.settings_androidauto_album_view,
            default = true),
        switchItem(SettingSection.Integrations, "androidauto_playlist_view",
            R.string.settings_androidauto_playlist_view),
        switchItem(SettingSection.Integrations, "androidauto_radio_view",
            R.string.settings_androidauto_radio_view),
        switchItem(SettingSection.Integrations, "androidauto_podcast_view",
            R.string.settings_androidauto_podcast_view),
        switchItem(SettingSection.Integrations, "androidauto_shuffle_genre_songs",
            R.string.settings_androidauto_shuffle_genre_songs),
        switchItem(SettingSection.Integrations, "androidauto_shuffle_starred_tracks",
            R.string.settings_androidauto_shuffle_starred_tracks),
        switchItem(SettingSection.Integrations, "androidauto_shuffle_playlists",
            R.string.settings_androidauto_shuffle_playlists),
        switchItem(SettingSection.Integrations, "androidauto_shuffle_downloaded_tracks",
            R.string.settings_androidauto_shuffle_downloaded_tracks),
        choiceItem(SettingSection.Integrations, "androidauto_starred_for_made_for_you",
            R.string.settings_androidauto_starred_for_made_for_you,
            choices(R.array.aa_starred_for_made_for_you_titles,
                R.array.aa_starred_for_made_for_you_values),
            default = "0"),
    )

    private fun buildAdvancedItems(): List<SettingItem> = listOf(
        choiceItem(SettingSection.Advanced, "tile_size", R.string.settings_tile_size,
            choices(R.array.tile_size_titles, R.array.tile_size_divisor),
            default = "2"),

        switchItem(SettingSection.Advanced, "always_on_display",
            R.string.settings_always_on_display,
            default = false,
            iconRes = R.drawable.ic_timer),
        switchItem(SettingSection.Advanced, "enable_drawer_on_portrait",
            R.string.settings_enable_drawer_on_landscape,
            subtitleRes = R.string.settings_enable_drawer_on_landscape_summary),
        switchItem(SettingSection.Advanced, "hide_bottom_navbar_on_portrait",
            R.string.settings_hide_bottom_navbar_on_portrait,
            subtitleRes = R.string.settings_hide_bottom_navbar_on_portrait_summary),
        switchItem(SettingSection.Advanced, "audio_quality_per_item",
            R.string.settings_audio_quality,
            subtitleRes = R.string.settings_audio_quality_summary),
        switchItem(SettingSection.Advanced, "song_rating_per_item",
            R.string.settings_song_rating,
            subtitleRes = R.string.settings_song_rating_summary),
        switchItem(SettingSection.Advanced, "track_number_visible",
            R.string.settings_track_number,
            subtitleRes = R.string.settings_track_number_summary),
        switchItem(SettingSection.Advanced, "album_year_visible",
            R.string.settings_album_year,
            subtitleRes = R.string.settings_album_year_summary),
        switchItem(SettingSection.Advanced, "rating_per_item",
            R.string.settings_item_rating,
            subtitleRes = R.string.settings_item_rating_summary),
        switchItem(SettingSection.Advanced, "podcast_section_visibility",
            R.string.settings_podcast,
            subtitleRes = R.string.settings_podcast_summary,
            default = true),
        switchItem(SettingSection.Advanced, "radio_section_visibility",
            R.string.settings_radio,
            subtitleRes = R.string.settings_radio_summary,
            default = true),
        switchItem(SettingSection.Advanced, "music_directory_section_visibility",
            R.string.settings_music_directory,
            subtitleRes = R.string.settings_music_directory_summary,
            default = true),
        switchItem(SettingSection.Advanced, "album_detail",
            R.string.settings_album_detail,
            subtitleRes = R.string.settings_album_detail_summary),
        switchItem(SettingSection.Advanced, "artist_sort_by_album_count",
            R.string.settings_artist_sort_by_album_count,
            subtitleRes = R.string.settings_artist_sort_by_album_count_summary),
        switchItem(SettingSection.Advanced, "sort_search_chronologically",
            R.string.search_sort_title,
            subtitleRes = R.string.search_sort_summary),
        choiceItem(SettingSection.Advanced, "number_tracks_keep_in_queue",
            R.string.settings_number_tracks_keep_in_queue,
            integerChoices(20..100),
            default = "30",
            subtitleRes = R.string.settings_number_tracks_keep_in_queue_summary,
            iconRes = R.drawable.ic_queue,
            valueType = SettingValueType.Int),
        switchItem(SettingSection.Advanced, "fallback_to_random_tracks",
            R.string.settings_fallback_to_random_tracks_title,
            subtitleRes = R.string.settings_fallback_to_random_tracks_summary),

        choiceItem(SettingSection.Advanced, "min_star_rating",
            R.string.settings_title_skip_min_star_rating,
            choices(R.array.skip_min_star_rating_titles, R.array.skip_min_star_rating_values),
            default = "0",
            subtitleRes = R.string.settings_summary_skip_min_star_rating,
            valueType = SettingValueType.Int),
        switchItem(SettingSection.Advanced, "queue_syncing",
            R.string.settings_queue_syncing_title,
            subtitleRes = R.string.settings_queue_syncing_summary,
            iconRes = R.drawable.ic_bookmark_sync),
        choiceItem(SettingSection.Advanced, "queue_syncing_countdown",
            R.string.settings_queue_syncing_countdown,
            choices(R.array.queue_syncing_countdown_titles, R.array.queue_syncing_countdown_values),
            default = "5"),
        switchItem(SettingSection.Advanced, "scrobbling",
            R.string.settings_scrobble_title,
            default = true,
            iconRes = R.drawable.ic_history),
        switchItem(SettingSection.Advanced, "share",
            R.string.settings_share_title,
            iconRes = R.drawable.ic_share),
        choiceItem(SettingSection.Advanced, "precache_tracks_count",
            R.string.settings_precache_tracks,
            choices(R.array.precache_tracks_titles, R.array.precache_tracks_values),
            default = "0",
            subtitleRes = R.string.settings_precache_tracks_summary),
        switchItem(SettingSection.Advanced, "precache_wifi_only",
            R.string.settings_precache_wifi_only,
            subtitleRes = R.string.settings_precache_wifi_only_summary,
            default = true),
        choiceItem(SettingSection.Advanced, "loudness_preamp",
            R.string.settings_loudness_preamp_title,
            loudnessChoices(),
            default = "0",
            subtitleRes = R.string.settings_loudness_preamp_summary,
            valueType = SettingValueType.Int),
        choiceItem(SettingSection.Advanced, "image_size",
            R.string.settings_image_size,
            choices(R.array.pref_image_size_titles, R.array.pref_image_size_values),
            default = "-1"),
        actionItem(SettingSection.Advanced, "set_download_directory",
            titleRes = if (Preferences.getDownloadDirectoryUri() != null) {
                R.string.settings_clear_download_folder
            } else {
                R.string.settings_set_download_folder
            },
            iconRes = if (Preferences.getDownloadDirectoryUri() != null) {
                R.drawable.ic_close
            } else {
                R.drawable.ic_folder
            }),
        switchItem(SettingSection.Advanced, "github_update_check",
            R.string.settings_github_update_title,
            subtitleRes = R.string.settings_github_update_summary,
            default = true),
    )

    private fun buildRootItems(): List<SettingItem> =
        SettingSection.entries.map { section ->
            SettingItem.Submenu(
                key = rootSectionKey(section),
                onClick = { openSection(section) },
                title = getString(section.titleRes),
                subtitle = if (section == SettingSection.Advanced) {
                    getString(R.string.settings2_advanced_summary)
                } else {
                    null
                },
                iconRes = section.iconRes,
                section = section,
            )
        }

    private fun rootSectionKey(section: SettingSection): String =
        "settings2_section_${section.name}"

    private fun buildSectionItems(section: SettingSection): List<SettingItem> = when (section) {
        SettingSection.Account -> buildAccountItems()
        SettingSection.Library -> buildLibraryItems()
        SettingSection.Appearance -> buildAppearanceItems()
        SettingSection.Sound -> buildSoundItems()
        SettingSection.Player -> buildPlayerItems()
        SettingSection.DataCache -> buildDataCacheItems()
        SettingSection.Transcoding -> buildTranscodingItems()
        SettingSection.Integrations -> buildIntegrationsItems()
        SettingSection.About -> buildAboutItems()
        SettingSection.Advanced -> buildAdvancedItems()
    }

    private fun buildSettingItems(): List<SettingItem> {
        activeSubmenu?.let { submenu ->
            return when (submenu) {
                SUBMENU_ANDROID_AUTO -> buildAndroidAutoItems()
                else -> emptyList()
            }
        }
        return currentSection?.let(::buildSectionItems) ?: buildRootItems()
    }

    private fun buildPlayerItems(): List<SettingItem> = listOf(
        switchItem(SettingSection.Player, "continuous_play",
            R.string.settings_continuous_play_title,
            subtitleRes = R.string.settings_continuous_play_summary,
            default = true,
            iconRes = R.drawable.ic_play),

        switchItem(SettingSection.Player, "homemusic_smart_shuffle_in_modes",
            R.string.homemusic_settings_smart_shuffle,
            subtitleRes = R.string.homemusic_settings_smart_shuffle_summary,
            default = true),
        switchItem(SettingSection.Player, "allow_playlist_duplicates",
            R.string.settings_allow_playlist_duplicates,
            subtitleRes = R.string.settings_allow_playlist_duplicates_summary),
        choiceItem(SettingSection.Player, "home_sort_playlists",
            R.string.settings_playlist_sort,
            choices(R.array.playlist_sort_option_titles, R.array.playlist_sort_option_values),
            default = "ORDER_BY_NAME"),
        choiceItem(SettingSection.Player, "custom_command_first_button",
            R.string.settings_custom_command_first_button,
            choices(R.array.custom_commands_titles, R.array.custom_commands_values),
            default = "[heartID]"),
        choiceItem(SettingSection.Player, "custom_command_second_button",
            R.string.settings_custom_command_second_button,
            choices(R.array.custom_commands_titles, R.array.custom_commands_values),
            default = "[repeatID]"),
    )

    private fun buildDataCacheItems(): List<SettingItem> = listOf(
        choiceItem(SettingSection.DataCache, "streaming_cache_size",
            R.string.settings_streaming_cache_size,
            choices(R.array.streaming_cache_size_titles, R.array.streaming_cache_size_values),
            default = "256",
            iconRes = R.drawable.ic_download),
        choiceItem(SettingSection.DataCache, "image_cache_size",
            R.string.settings_covers_cache,
            choices(R.array.pref_cache_size_titles, R.array.pref_cache_size_values),
            default = "500",
            iconRes = R.drawable.ic_albums),
        switchItem(SettingSection.DataCache, "wifi_only",
            R.string.settings_wifi_only_title,
            subtitleRes = R.string.settings_wifi_only_summary),
        switchItem(SettingSection.DataCache, "download_wifi_only",
            R.string.settings_download_wifi_only_title,
            subtitleRes = R.string.settings_download_wifi_only_summary),
        switchItem(SettingSection.DataCache, "data_saving_mode",
            R.string.settings_data_saving_mode_title,
            subtitleRes = R.string.settings_data_saving_mode_summary),
        switchItem(SettingSection.DataCache, "sync_starred_tracks_for_offline_use",
            R.string.settings_sync_starred_tracks_for_offline_use_title,
            subtitleRes = R.string.settings_sync_starred_tracks_for_offline_use_summary),
        switchItem(SettingSection.DataCache, "sync_starred_albums_for_offline_use",
            R.string.settings_sync_starred_albums_for_offline_use_title,
            subtitleRes = R.string.settings_sync_starred_albums_for_offline_use_summary),
        switchItem(SettingSection.DataCache, "sync_starred_artists_for_offline_use",
            R.string.settings_sync_starred_artists_for_offline_use_title,
            subtitleRes = R.string.settings_sync_starred_artists_for_offline_use_summary),
        choiceItem(SettingSection.DataCache, "song_preload_buffer",
            R.string.settings_song_preload_buffer,
            choices(R.array.song_preload_buffer_titles, R.array.song_preload_buffer_values),
            default = "60",
            subtitleRes = R.string.settings_song_preload_buffer_summary,
            iconRes = R.drawable.ic_timer),
        submenuItem(SettingSection.DataCache, "streaming_cache_storage",
            R.string.settings_streaming_cache_storage_title),
        submenuItem(SettingSection.DataCache, "download_storage",
            R.string.settings_download_storage_title,
            iconRes = R.drawable.ic_folder),
        actionItem(SettingSection.DataCache, "delete_download_storage",
            R.string.settings_delete_download_storage_title,
            subtitleRes = R.string.settings_delete_download_storage_summary),
        choiceItem(SettingSection.DataCache, "homemusic_offline_storage_limit",
            R.string.homemusic_settings_offline_storage,
            choices(R.array.homemusic_offline_storage_titles, R.array.homemusic_offline_storage_values),
            default = "512",
            iconRes = R.drawable.ic_file_download),
        actionItem(SettingSection.DataCache, "homemusic_offline_clear",
            R.string.homemusic_settings_offline_clear),
    )

    private fun buildTranscodingItems(): List<SettingItem> = listOf(
        switchItem(SettingSection.Transcoding, "audio_transcode_priority",
            R.string.settings_audio_transcode_priority_title,
            subtitleRes = R.string.settings_audio_transcode_priority_summary,
            iconRes = R.drawable.ic_transcode),
        choiceItem(SettingSection.Transcoding, "audio_transcode_format_wifi",
            R.string.settings_audio_transcode_format_wifi,
            choices(R.array.audio_transcode_format_wifi_list_titles,
                R.array.audio_transcode_format_wifi_list_values),
            default = "raw",
            iconRes = R.drawable.ic_server_transcode_priority),
        choiceItem(SettingSection.Transcoding, "max_bitrate_wifi",
            R.string.settings_max_bitrate_wifi,
            choices(R.array.max_bitrate_wifi_list_titles, R.array.max_bitrate_wifi_list_values),
            default = "0"),
        choiceItem(SettingSection.Transcoding, "audio_transcode_format_mobile",
            R.string.settings_audio_transcode_format_mobile,
            choices(R.array.audio_transcode_format_mobile_list_titles,
                R.array.audio_transcode_format_mobile_list_values),
            default = "raw"),
        choiceItem(SettingSection.Transcoding, "max_bitrate_mobile",
            R.string.settings_max_bitrate_mobile,
            choices(R.array.max_bitrate_mobile_list_titles, R.array.max_bitrate_mobile_list_values),
            default = "0"),
        switchItem(SettingSection.Transcoding, "audio_transcode_download",
            R.string.settings_audio_transcode_download_title,
            subtitleRes = R.string.settings_audio_transcode_download_summary),
        switchItem(SettingSection.Transcoding, "audio_transcode_download_priority",
            R.string.settings_audio_transcode_download_priority_title,
            subtitleRes = R.string.settings_audio_transcode_download_priority_summary),
        choiceItem(SettingSection.Transcoding, "audio_transcode_format_download",
            R.string.settings_audio_transcode_format_download,
            choices(R.array.audio_transcode_format_download_list_titles,
                R.array.audio_transcode_format_download_list_values),
            default = "raw"),
        choiceItem(SettingSection.Transcoding, "max_bitrate_download",
            R.string.settings_max_bitrate_download,
            choices(R.array.max_bitrate_download_list_titles, R.array.max_bitrate_download_list_values),
            default = "0"),
    )

    private fun buildIntegrationsItems(): List<SettingItem> = listOf(
        actionItem(SettingSection.Integrations, "lan_playback",
            R.string.lan_title,
            iconRes = R.drawable.ic_lan_remote),
        submenuItem(SettingSection.Integrations, "settings_androidauto_category_key",
            R.string.settings_androidauto,
            iconRes = R.drawable.ic_home_land),
    )

    private fun buildAboutItems(): List<SettingItem> = listOf(
        SettingItem.InfoItem(
            key = "version",
            title = getString(R.string.settings_version_title),
            subtitle = getString(
                R.string.settings2_version_summary,
                BuildConfig.VERSION_NAME,
                BuildConfig.VERSION_CODE,
            ),
            iconRes = R.drawable.ic_info_stream,
            section = SettingSection.About,
        ),
        actionItem(SettingSection.About, "homemusic_check_update",
            R.string.homemusic_settings_check_update,
            iconRes = R.drawable.ic_refresh),
        linkItem(R.string.settings2_source_tempus_url,
            R.string.settings2_source_tempus_title,
            R.string.settings2_source_tempus_summary,
            R.drawable.ic_link),
        linkItem(R.string.settings2_source_homemusic_url,
            R.string.settings2_source_homemusic_title,
            R.string.settings2_source_homemusic_summary,
            R.drawable.ic_link),
        linkItem(R.string.settings2_source_homemusic_alt_url,
            R.string.settings2_source_homemusic_alt_title,
            R.string.settings2_source_homemusic_alt_summary,
            R.drawable.ic_link),
        linkItem(R.string.settings2_support_url,
            R.string.settings_support_title,
            R.string.settings2_support_summary,
            R.drawable.ic_link),
        linkItem(R.string.undraw_url,
            R.string.undraw_page,
            R.string.undraw_thanks,
            R.drawable.ic_link),
        SettingItem.InfoItem(
            key = "about_gratitude",
            title = getString(R.string.settings2_about_gratitude),
            iconRes = R.drawable.ic_favorite,
            section = SettingSection.About,
        ),
    )

    private companion object {
        const val STATE_SEARCH = "settings2_search"
        const val STATE_SECTION = "settings2_section"
        const val STATE_SUBMENU = "settings2_submenu"
        const val SUBMENU_ANDROID_AUTO = "settings_androidauto_category_key"

        // Keys hidden in the homemusic flavor only; the Hub block has its own logout and the player
        // buffers the playing track whole.
        val HOMEMUSIC_HIDDEN_KEYS = setOf("logout", "song_preload_buffer")
    }
}
