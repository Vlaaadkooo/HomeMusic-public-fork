package com.eddyizm.tempus.homemusic

import android.content.Context
import android.content.DialogInterface
import android.text.InputType
import android.util.Log
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.eddyizm.tempus.BuildConfig
import com.eddyizm.tempus.R
import com.eddyizm.tempus.database.AppDatabase
import com.eddyizm.tempus.github.models.LatestRelease
import com.eddyizm.tempus.github.utils.UpdateUtil
import com.eddyizm.tempus.model.Server
import com.eddyizm.tempus.repository.SystemRepository
import com.eddyizm.tempus.ui.activity.MainActivity
import com.eddyizm.tempus.ui.dialog.GithubTempoUpdateDialog
import com.eddyizm.tempus.ui.fragment.SettingsFragment2
import com.eddyizm.tempus.util.Flavors
import com.eddyizm.tempus.util.OfflinePackageStore
import com.eddyizm.tempus.util.Preferences
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * The «HomeMusic» block of the settings screen: Hub addresses, Google, the admin page, the update check and
 * «Выйти».
 *
 * The same binding logic drives both the legacy preference screen and the HomeMusic RecyclerView model
 * ([SettingsFragment2]): [Ui] isolates how rows are found and updated.
 */
object HubSettings {
    private const val TAG = "HubSettings"

    // Items shown only when the Hub says so. The settings screen makes every item visible again each time a
    // category opens or closes, then calls applyVisibility; until the Hub has answered they stay hidden.
    private var googleShown = false
    private var adminShown = false

    private enum class TextKind {
        URI,
        NUMBER,
    }

    private interface Ui {
        val context: Context
        val activity: MainActivity?
        val lifecycleOwner: LifecycleOwner
        val isAdded: Boolean
        val fragmentManager: FragmentManager?

        fun readText(key: String): String?
        fun writeText(key: String, value: String)
        fun bindText(
            key: String,
            default: String?,
            kind: TextKind,
            titleRes: Int,
            messageRes: Int,
            invalidRes: Int?,
            summary: (String?) -> String,
            validate: (String?) -> Boolean,
            normalize: (String?) -> String?,
            afterSave: () -> Unit,
        )

        fun refreshSummary(key: String)
        fun setSummary(key: String, text: String?)
        fun setEnabled(key: String, enabled: Boolean)
        fun setVisible(key: String, visible: Boolean)
        fun showConditional(key: String, visible: Boolean)
        fun onClick(key: String, action: () -> Unit)
        fun onSwitchChange(key: String, action: (Boolean) -> Unit)
        fun onListChange(key: String, action: (String) -> Unit)
        fun retryServerCheck()
        fun navigateToSyncCenter()
        fun redraw()
        fun toast(text: CharSequence, length: Int)
        fun showDialog(builder: MaterialAlertDialogBuilder)
        fun showUpdateDialog(release: LatestRelease)
    }

    @JvmStatic
    fun bind(fragment: PreferenceFragmentCompat) {
        googleShown = false
        adminShown = false
        val screen = fragment.preferenceScreen ?: return
        if (!HubConfig.isEnabled()) {
            screen.removePreference(
                fragment.findPreference<Preference>(HubConfig.PREF_CATEGORY) ?: return
            )
            fragment.findPreference<Preference>(HubConfig.PREF_LEAVE)?.let { screen.removePreference(it) }
            return
        }
        bindHub(LegacyUi(fragment))
    }

    fun bind(fragment: SettingsFragment2) {
        googleShown = false
        adminShown = false
        if (!HubConfig.isEnabled()) return
        bindHub(NewUi(fragment))
    }

    private fun bindHub(ui: Ui) {
        ui.bindText(
            key = HubConfig.PREF_HUB_URL,
            default = BuildConfig.HUB_URL,
            kind = TextKind.URI,
            titleRes = R.string.homemusic_settings_hub_url,
            messageRes = R.string.homemusic_settings_hub_url_dialog,
            invalidRes = null,
            summary = { text -> addressSummary(ui.context, text, BuildConfig.HUB_URL, home = false) },
            validate = { true },
            normalize = { it },
            afterSave = {
                HubClient.invalidate()
                HubWebHolder.loadedBase = null
                HomeMusic.main.post { refreshAddresses(ui) }
            },
        )
        ui.bindText(
            key = HubConfig.PREF_HUB_LOCAL_URL,
            default = BuildConfig.HUB_LOCAL_URL,
            kind = TextKind.URI,
            titleRes = R.string.homemusic_settings_hub_local_url,
            messageRes = R.string.homemusic_settings_hub_local_url_dialog,
            invalidRes = null,
            summary = { text -> addressSummary(ui.context, text, BuildConfig.HUB_LOCAL_URL, home = true) },
            validate = { true },
            normalize = { it },
            afterSave = {
                HubClient.invalidate()
                HubWebHolder.loadedBase = null
                HomeMusic.main.post { refreshAddresses(ui) }
            },
        )
        bindLan(ui)
        bindTailscale(ui)
        bindOffline(ui)
        bindGoogle(ui)
        bindAdmin(ui)
        ui.setSummary(
            HubConfig.PREF_CHECK_UPDATE,
            ui.context.getString(
                R.string.homemusic_settings_version,
                BuildConfig.VERSION_NAME,
                BuildConfig.VERSION_CODE,
            ),
        )
        ui.onClick(HubConfig.PREF_CHECK_UPDATE) {
            if (BuildConfig.HOMEMUSIC) {
                checkGithubUpdate(ui)
            } else {
                ui.activity?.let { HubUpdater.check(it, manual = true) }
            }
        }
        ui.onClick(HubConfig.PREF_SYNC_CENTER) { ui.navigateToSyncCenter() }
        bindLeave(ui)
        ui.setVisible(HubConfig.PREF_TEMPUS_LOGOUT, false)
        bindTraffic(ui)
        bindOfflinePackages(ui)
    }

    /** Manual update check from settings: reads the GitHub release and offers its APK for install. */
    private fun checkGithubUpdate(ui: Ui) {
        val activity = ui.activity ?: return
        Toast.makeText(activity, R.string.homemusic_update_checking, Toast.LENGTH_SHORT).show()
        SystemRepository().checkTempusUpdate().observe(ui.lifecycleOwner) { release ->
            if (!ui.isAdded) return@observe
            val activity = ui.activity ?: return@observe
            if (release == null) {
                Toast.makeText(activity, activity.getString(R.string.homemusic_update_failed, ""), Toast.LENGTH_LONG).show()
            } else if (!UpdateUtil.showUpdateDialog(release)) {
                Toast.makeText(activity, activity.getString(R.string.homemusic_update_latest, BuildConfig.VERSION_NAME), Toast.LENGTH_SHORT).show()
            } else {
                ui.showUpdateDialog(release)
            }
        }
    }

    /** The rows that change while the screen is open: re-read on every return, and when a mix run starts or ends. */
    @JvmStatic
    fun refresh(fragment: PreferenceFragmentCompat) {
        if (!HubConfig.isEnabled()) return
        refreshHub(LegacyUi(fragment))
    }

    fun refresh(fragment: SettingsFragment2) {
        if (!HubConfig.isEnabled()) return
        refreshHub(NewUi(fragment))
    }

    private fun refreshHub(ui: Ui) {
        renderOffline(ui)
        renderMix(ui)
        renderOfflinePackages(ui)
        refreshAddresses(ui)
    }

    /** Keeps the mix rows current while a run is queued, starts or ends. Called once the screen's view exists. */
    @JvmStatic
    fun observe(fragment: PreferenceFragmentCompat) {
        if (!HubConfig.isEnabled()) return
        MixOffline.observeRuns(fragment.requireContext().applicationContext, fragment.viewLifecycleOwner) {
            renderMix(LegacyUi(fragment))
        }
    }

    fun observe(fragment: SettingsFragment2) {
        if (!HubConfig.isEnabled()) return
        val ui = NewUi(fragment)
        MixOffline.observeRuns(fragment.requireContext().applicationContext, fragment.viewLifecycleOwner) {
            renderMix(ui)
        }
    }

    /** «Оффлайн-режим»: its state and the time left; a tap ends it, or starts it for 1, 2 or 3 hours. */
    private fun bindOffline(ui: Ui) {
        ui.onClick(HubConfig.PREF_OFFLINE) {
            val activity = ui.activity ?: return@onClick
            val builder = MaterialAlertDialogBuilder(ui.context)
                .setNegativeButton(android.R.string.cancel, null)
            if (HomeServerStatus.isForcedOffline()) {
                builder.setTitle(R.string.homemusic_settings_offline)
                    .setMessage(offlineSummary(ui.context))
                    .setPositiveButton(R.string.homemusic_settings_offline_turn_off) { _, _ ->
                        HomeServerStatus.retryNow(activity)
                        renderOffline(ui)
                    }
            } else {
                val hours = longArrayOf(1, 2, 3)
                val labels: Array<CharSequence> = arrayOf(
                    ui.context.getString(R.string.homemusic_offline_1h),
                    ui.context.getString(R.string.homemusic_offline_2h),
                    ui.context.getString(R.string.homemusic_offline_3h),
                )
                builder.setTitle(R.string.homemusic_settings_offline_choose)
                    .setItems(labels) { _, which ->
                        HomeServerStatus.enableForcedOffline(activity, TimeUnit.HOURS.toMillis(hours[which]))
                        renderOffline(ui)
                    }
            }
            ui.showDialog(builder)
        }
    }

    private fun offlineSummary(context: Context): String {
        return if (HomeServerStatus.isForcedOffline()) {
            val until = Preferences.getForcedOfflineUntil()
            val left = ForcedOffline.minutesLeft(until, System.currentTimeMillis())
            context.getString(
                R.string.homemusic_settings_offline_on,
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(until)),
                left,
            )
        } else {
            context.getString(R.string.homemusic_settings_offline_off)
        }
    }

    private fun renderOffline(ui: Ui) {
        if (!ui.isAdded) return
        ui.setSummary(HubConfig.PREF_OFFLINE, offlineSummary(ui.context))
    }

    /** «Микс дня на телефон» (what it holds, and whether a run goes on), its refresh and its removal. */
    private fun bindMix(ui: Ui) {
        ui.onSwitchChange(MixOffline.PREF_ENABLED) { enabled ->
            val context = ui.context.applicationContext
            if (!enabled) {
                // the job goes at once, so no run starts while the songs are taken off
                MixOffline.cancel(context)
                HomeMusic.io.execute {
                    runCatching { MixOffline.clearOnPhone(context, rememberRemoved = false) }
                        .onFailure { Log.w(TAG, "Cannot take the mix off the phone", it) }
                    HomeMusic.main.post { renderMix(ui) }
                }
            } else {
                // the preference is written after this returns: schedule once it is
                HomeMusic.main.post {
                    MixOffline.schedule(context)
                    renderMix(ui)
                }
            }
        }
        ui.onClick(HubConfig.PREF_MIX_REFRESH) {
            val context = ui.context.applicationContext
            if (MixOffline.enabled()) {
                MixOffline.refreshNow(context)
                Toast.makeText(context, R.string.homemusic_settings_mix_refresh_queued, Toast.LENGTH_LONG).show()
            }
            renderMix(ui)
        }
        ui.onClick(HubConfig.PREF_MIX_CLEAR) {
            val context = ui.context.applicationContext
            MaterialAlertDialogBuilder(ui.context)
                .setTitle(R.string.homemusic_settings_mix_clear)
                .setMessage(R.string.homemusic_settings_mix_clear_message)
                .setPositiveButton(R.string.homemusic_settings_mix_clear_ok) { _, _ ->
                    HomeMusic.io.execute {
                        runCatching { MixOffline.clearOnPhone(context, rememberRemoved = true) }
                            .onFailure { Log.w(TAG, "Cannot take the mix off the phone", it) }
                        HomeMusic.main.post { renderMix(ui) }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .also { ui.showDialog(it) }
        }
    }

    private fun renderMix(ui: Ui) {
        if (!ui.isAdded) return
        val context = ui.context.applicationContext
        HomeMusic.io.execute {
            val (count, bytes) = runCatching { MixOffline.held() }.getOrDefault(0 to 0L)
            val running = runCatching { MixOffline.running(context) }.getOrDefault(false)
            HomeMusic.main.post {
                if (!ui.isAdded) return@post
                ui.setSummary(MixOffline.PREF_ENABLED, buildString {
                    append(ui.context.getString(R.string.homemusic_settings_mix_offline_summary))
                    if (count > 0) {
                        append("\n").append(
                            ui.context.getString(
                                R.string.homemusic_settings_mix_offline_held,
                                count,
                                HomeTrafficFormat.size(ui.context, bytes),
                            )
                        )
                    }
                    if (running) append("\n").append(ui.context.getString(R.string.homemusic_settings_mix_running))
                })
                ui.setEnabled(HubConfig.PREF_MIX_CLEAR, count > 0 && !running)
                ui.setEnabled(HubConfig.PREF_MIX_REFRESH, MixOffline.enabled() && !running)
            }
        }
    }

    /** «Лимит офлайн-данных» and «Очистить офлайн-данные»: package budget, usage and manual cleanup. */
    private fun bindOfflinePackages(ui: Ui) {
        ui.onListChange(Preferences.OFFLINE_STORAGE_LIMIT) { value ->
            val context = ui.context.applicationContext
            val mb = value.toIntOrNull() ?: Preferences.DEFAULT_OFFLINE_STORAGE_LIMIT_MB
            HomeMusic.io.execute {
                runCatching { OfflinePackageStore.evictToLimit(context, mb.coerceAtLeast(0) * 1024L * 1024L) }
                    .onFailure { Log.w(TAG, "Cannot apply offline package limit", it) }
                HomeMusic.main.post { renderOfflinePackages(ui) }
            }
        }
        ui.onClick(HubConfig.PREF_OFFLINE_CLEAR) {
            val context = ui.context.applicationContext
            MaterialAlertDialogBuilder(ui.context)
                .setTitle(R.string.homemusic_settings_offline_clear_title)
                .setMessage(R.string.homemusic_settings_offline_clear_message)
                .setPositiveButton(R.string.homemusic_settings_offline_clear_ok) { _, _ ->
                    HomeMusic.io.execute {
                        runCatching { OfflinePackageStore.eraseAll(context) }
                            .onFailure { Log.w(TAG, "Cannot clear offline packages", it) }
                        HomeMusic.main.post { renderOfflinePackages(ui) }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .also { ui.showDialog(it) }
        }
    }

    private fun renderOfflinePackages(ui: Ui) {
        if (!ui.isAdded) return
        val context = ui.context.applicationContext
        HomeMusic.io.execute {
            val count = runCatching { OfflinePackageStore.count(context) }.getOrDefault(0)
            val bytes = runCatching { OfflinePackageStore.totalSize(context) }.getOrDefault(0L)
            HomeMusic.main.post {
                if (!ui.isAdded) return@post
                val limitMb = Preferences.getOfflineStorageLimitMb()
                val used = HomeTrafficFormat.size(ui.context, bytes)
                ui.setSummary(
                    Preferences.OFFLINE_STORAGE_LIMIT,
                    if (limitMb > 0) {
                        ui.context.getString(
                            R.string.homemusic_settings_offline_storage_summary,
                            used,
                            HomeTrafficFormat.size(ui.context, limitMb * 1024L * 1024L),
                        )
                    } else {
                        ui.context.getString(R.string.homemusic_settings_offline_storage_unlimited, used)
                    },
                )
                ui.setEnabled(HubConfig.PREF_OFFLINE_CLEAR, count > 0)
                ui.setSummary(
                    HubConfig.PREF_OFFLINE_CLEAR,
                    if (count > 0) {
                        ui.context.getString(R.string.homemusic_settings_offline_clear_summary, count, used)
                    } else {
                        ui.context.getString(R.string.homemusic_settings_offline_clear_empty)
                    },
                )
            }
        }
    }

    /** The Hub's addresses as they are now: the summaries re-read, and the address in use resolved in the background. */
    private fun refreshAddresses(ui: Ui) {
        if (!ui.isAdded) return
        notifyAddresses(ui)
        HomeMusic.io.execute {
            runCatching { HubClient.baseUrl() }
            HomeMusic.main.post { if (ui.isAdded) notifyAddresses(ui) }
        }
    }

    /** The summaries are read again when the rows are bound: the list redraws them. */
    private fun notifyAddresses(ui: Ui) {
        ui.refreshSummary(HubConfig.PREF_HUB_URL)
        ui.refreshSummary(HubConfig.PREF_HUB_LOCAL_URL)
        ui.refreshSummary(Preferences.LAN_ADDRESS)
        ui.refreshSummary(Preferences.TAILSCALE_ADDRESS)
        ui.redraw()
    }

    /** «Мобильный трафик плеера»: the counter of the player, and the day's and week's traffic. */
    private fun bindTraffic(ui: Ui) {
        bindMix(ui)
        ui.onClick(HubConfig.PREF_TRAFFIC_STATS) { refreshTraffic(ui) }
        refreshTraffic(ui)
    }

    private fun refreshTraffic(ui: Ui) {
        ui.setSummary(HubConfig.PREF_TRAFFIC_STATS, ui.context.getString(R.string.homemusic_settings_traffic_hint))
        val context = ui.context.applicationContext
        HomeMusic.io.execute {
            val text = runCatching { HomeTrafficFormat.summary(context) }.getOrNull()
            HomeMusic.main.post {
                if (ui.isAdded && text != null) ui.setSummary(HubConfig.PREF_TRAFFIC_STATS, text)
            }
        }
    }

    /** Hides the items the Hub has not offered (called by the settings screen after it resets visibility). */
    @JvmStatic
    fun applyVisibility(fragment: PreferenceFragmentCompat) {
        fragment.findPreference<Preference>(HubConfig.PREF_GOOGLE)?.isVisible = googleShown
        fragment.findPreference<Preference>(HubConfig.PREF_ADMIN)?.isVisible = adminShown
        if (HubConfig.isEnabled()) {
            fragment.findPreference<Preference>(HubConfig.PREF_TEMPUS_LOGOUT)?.isVisible = false
            // The server's folders are never part of the HomeMusic Library screen.
            fragment.findPreference<Preference>("music_directory_section_visibility")?.isVisible = false
        }
        fragment.findPreference<Preference>(HubConfig.PREF_TEMPUS_PRELOAD_BUFFER)?.isVisible = false
    }

    /** Applies the Hub-gated visibility to the RecyclerView settings model. */
    fun applyVisibility(fragment: SettingsFragment2) {
        fragment.setSettingVisible(HubConfig.PREF_GOOGLE, googleShown)
        fragment.setSettingVisible(HubConfig.PREF_ADMIN, adminShown)
        if (HubConfig.isEnabled()) {
            fragment.setSettingVisible(HubConfig.PREF_TEMPUS_LOGOUT, false)
            fragment.setSettingVisible("music_directory_section_visibility", false)
        }
        fragment.setSettingVisible(HubConfig.PREF_TEMPUS_PRELOAD_BUFFER, false)
    }

    /**
     * «Выйти» (red, the last item of the screen): after a confirmation, leaves the server and forgets the account
     * on this phone.
     */
    private fun bindLeave(ui: Ui) {
        ui.onClick(HubConfig.PREF_LEAVE) {
            val user = Preferences.getUser().orEmpty()
            val server = Preferences.getServer().orEmpty().let { it.toHttpUrlOrNull()?.host ?: it }
            MaterialAlertDialogBuilder(ui.context)
                .setTitle(R.string.homemusic_leave_title)
                .setMessage(ui.context.getString(R.string.homemusic_leave_message, user, server))
                .setPositiveButton(R.string.homemusic_leave_ok) { _, _ ->
                    ui.activity?.let { leave(it) }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .also { ui.showDialog(it) }
        }
    }

    /**
     * Signs out as Tempus's «Выйти» does, but first deletes the saved account, so the sign-in screen starts
     * over from the server step with nothing filled in from it.
     */
    private fun leave(activity: MainActivity) {
        val id = Preferences.getServerId()
        HomeMusic.io.execute {
            if (id != null) {
                runCatching {
                    // Room deletes by the primary key: the other fields do not matter
                    AppDatabase.getInstance().serverDao().delete(Server(id, "", "", "", "", null, 0L, false, null))
                }.onFailure { Log.w(TAG, "Cannot forget the account", it) }
            }
            HomeMusic.main.post {
                if (!activity.isFinishing && !activity.isDestroyed) activity.quit()
            }
        }
    }

    /** An answer from the Hub arrived: show [key] now only if its category is open. */
    private fun showConditional(fragment: PreferenceFragmentCompat, key: String, visible: Boolean) {
        val pref = fragment.findPreference<Preference>(key) ?: return
        val open = fragment.findPreference<Preference>(HubConfig.PREF_CHECK_UPDATE)?.isVisible == true
        pref.isVisible = visible && open
    }

    /** «Пользователи и приглашения»: for the Hub's admin only, opens its admin page in the Hub tab. */
    private fun bindAdmin(ui: Ui) {
        ui.onClick(HubConfig.PREF_ADMIN) {
            ui.activity?.let { HubNavigator.open(it, "/admin") }
        }
        HomeMusic.io.execute {
            val admin = runCatching { HubClient.ensureSession().isAdmin }.getOrDefault(false)
            HomeMusic.main.post {
                if (!ui.isAdded) return@post
                adminShown = admin
                ui.showConditional(HubConfig.PREF_ADMIN, admin)
            }
        }
    }

    /** «Вход через Google»: shown once the Hub says it is set up; links or unlinks the Google account. */
    private fun bindGoogle(ui: Ui) {
        if (!Flavors.hasGoogleSignIn()) return
        var clientId: String? = null
        var email: String? = null

        fun render() {
            googleShown = clientId != null
            ui.showConditional(HubConfig.PREF_GOOGLE, googleShown)
            ui.setSummary(
                HubConfig.PREF_GOOGLE,
                email?.let { ui.context.getString(R.string.homemusic_settings_google_on, it) }
                    ?: ui.context.getString(R.string.homemusic_settings_google_off),
            )
        }

        fun toast(text: String) {
            if (ui.isAdded) ui.toast(text, Toast.LENGTH_SHORT)
        }

        fun inBackground(work: () -> HubMe, done: String) {
            HomeMusic.io.execute {
                val result = runCatching(work)
                HomeMusic.main.post {
                    result.onSuccess {
                        email = it.googleEmail
                        render()
                        toast(done)
                    }
                    result.onFailure {
                        toast(it.message ?: ui.context.getString(R.string.homemusic_hub_unreachable))
                    }
                }
            }
        }

        HomeMusic.io.execute {
            val id = runCatching { HubClient.authOptions().googleClientId }.getOrNull()
            val me = if (id.isNullOrBlank()) null else runCatching { HubClient.ensureSession() }.getOrNull()
            HomeMusic.main.post {
                if (!ui.isAdded || me == null) return@post
                clientId = id
                email = me.googleEmail
                render()
            }
        }

        ui.onClick(HubConfig.PREF_GOOGLE) {
            val linked = email
            if (linked != null) {
                MaterialAlertDialogBuilder(ui.context)
                    .setMessage(ui.context.getString(R.string.homemusic_settings_google_unlink, linked))
                    .setPositiveButton(R.string.homemusic_settings_google_unlink_ok) { _, _ ->
                        inBackground({ HubClient.unlinkGoogle() }, ui.context.getString(R.string.homemusic_settings_google_unlinked))
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .also { ui.showDialog(it) }
            } else {
                val id = clientId ?: return@onClick
                val activity = ui.activity ?: return@onClick
                Flavors.googleSignIn(activity, id, object : GoogleIdCallback {
                    override fun onToken(idToken: String, email: String?) {
                        inBackground({ HubClient.linkGoogle(idToken) }, ui.context.getString(R.string.homemusic_settings_google_linked))
                    }

                    override fun onError(message: String?) {
                        if (message != null) toast(message)
                    }
                })
            }
        }
    }

    private fun bindLan(ui: Ui) {
        bindMusicAddress(
            ui = ui,
            key = Preferences.LAN_ADDRESS,
            default = null,
            titleRes = R.string.homemusic_settings_lan,
            messageRes = R.string.homemusic_settings_lan_dialog,
            invalidRes = R.string.homemusic_settings_lan_invalid,
            summary = { text ->
                val typed = text?.takeIf { it.isNotBlank() }
                if (typed != null) {
                    LocalServers.lan(typed) ?: ui.context.getString(R.string.homemusic_settings_lan_invalid)
                } else {
                    // Nothing is set here yet: the address remembered at sign-in is the one the player tries.
                    val remembered = LocalServers.preferredLan(
                        Preferences.getLanAddress(),
                        Preferences.getLocalAddress(),
                    )
                    remembered?.let { ui.context.getString(R.string.homemusic_settings_lan_from_login, it) }
                        ?: ui.context.getString(R.string.homemusic_settings_lan_none)
                }
            },
            validate = { text -> text.isNullOrBlank() || LocalServers.lan(text) != null },
            normalize = { text -> LocalServers.lan(text) },
            afterSave = { ui.retryServerCheck() },
        )
    }

    /**
     * «Адрес Navidrome по Tailscale»: a 100.64/10 address, tried after the home one and before the public one. Only a
     * valid address is kept; the Hub is bound to the public address, so nothing here changes that binding.
     */
    private fun bindTailscale(ui: Ui) {
        bindMusicAddress(
            ui = ui,
            key = Preferences.TAILSCALE_ADDRESS,
            default = null,
            titleRes = R.string.homemusic_settings_tailscale,
            messageRes = R.string.homemusic_settings_tailscale_dialog,
            invalidRes = R.string.homemusic_settings_tailscale_invalid,
            summary = { text ->
                val typed = text?.takeIf { it.isNotBlank() }
                if (typed == null) ui.context.getString(R.string.homemusic_settings_tailscale_none)
                else LocalServers.tailscale(typed) ?: ui.context.getString(R.string.homemusic_settings_tailscale_invalid)
            },
            validate = { text -> text.isNullOrBlank() || LocalServers.tailscale(text) != null },
            normalize = { text -> LocalServers.tailscale(text) },
            afterSave = { ui.retryServerCheck() },
        )
    }

    /** A Navidrome address field: a single-line URL, its summary, and only a valid address is kept. */
    private fun bindMusicAddress(
        ui: Ui,
        key: String,
        default: String?,
        titleRes: Int,
        messageRes: Int,
        invalidRes: Int,
        summary: (String?) -> String,
        validate: (String?) -> Boolean,
        normalize: (String?) -> String?,
        afterSave: () -> Unit,
    ) {
        ui.bindText(
            key = key,
            default = default,
            kind = TextKind.URI,
            titleRes = titleRes,
            messageRes = messageRes,
            invalidRes = invalidRes,
            summary = summary,
            validate = validate,
            normalize = normalize,
            afterSave = afterSave,
        )
    }

    private fun addressSummary(context: Context, text: String?, default: String, home: Boolean): String {
        return LocalServers.hubAddressSummary(
            configured = LocalServers.normalizeHub(text ?: default),
            inUse = HubClient.lastBaseUrl(),
            notSet = context.getString(if (home) R.string.homemusic_settings_local_none else R.string.homemusic_settings_remote_none),
            usedLabel = context.getString(R.string.homemusic_settings_address_in_use),
            nowLabel = context.getString(R.string.homemusic_settings_address_now),
        )
    }

    /** Binds the legacy PreferenceFragment rows. */
    private class LegacyUi(private val fragment: PreferenceFragmentCompat) : Ui {
        private val summaries = HashMap<String, (String?) -> String>()

        override val context: Context get() = fragment.requireContext()
        override val activity: MainActivity? get() = fragment.activity as? MainActivity
        override val lifecycleOwner: LifecycleOwner get() = fragment.viewLifecycleOwner
        override val isAdded: Boolean get() = fragment.isAdded
        override val fragmentManager: FragmentManager? get() = fragment.parentFragmentManager

        override fun readText(key: String): String? =
            fragment.findPreference<EditTextPreference>(key)?.text

        override fun writeText(key: String, value: String) {
            fragment.findPreference<EditTextPreference>(key)?.text = value
        }

        override fun bindText(
            key: String,
            default: String?,
            kind: TextKind,
            titleRes: Int,
            messageRes: Int,
            invalidRes: Int?,
            summary: (String?) -> String,
            validate: (String?) -> Boolean,
            normalize: (String?) -> String?,
            afterSave: () -> Unit,
        ) {
            val pref = fragment.findPreference<EditTextPreference>(key) ?: return
            summaries[key] = summary
            pref.setOnBindEditTextListener { edit ->
                edit.inputType = when (kind) {
                    TextKind.URI -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                    TextKind.NUMBER -> InputType.TYPE_CLASS_NUMBER
                }
                edit.setSingleLine()
                if (pref.text == null) default?.let { edit.setText(it) }
                edit.setSelection(edit.text.length)
            }
            pref.summaryProvider = Preference.SummaryProvider<EditTextPreference> { p -> summary(p.text) }
            pref.setOnPreferenceChangeListener { _, newValue ->
                val raw = newValue as? String
                if (kind == TextKind.NUMBER && (raw.isNullOrEmpty() || raw.any { !it.isDigit() })) {
                    return@setOnPreferenceChangeListener false
                }
                if (!validate(raw)) {
                    invalidRes?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                    return@setOnPreferenceChangeListener false
                }
                // The value is written after this returns: normalize it the way the player needs it, then run the
                // follow-up (refresh addresses / retry server check).
                HomeMusic.main.post {
                    val normalized = normalize(raw)
                    if (normalized != null && normalized.isNotEmpty() && normalized != pref.text) {
                        pref.text = normalized
                    }
                    afterSave()
                }
                true
            }
            refreshSummary(key)
        }

        override fun refreshSummary(key: String) {
            val pref = fragment.findPreference<EditTextPreference>(key) ?: return
            val summary = summaries[key] ?: return
            pref.summary = summary(pref.text)
        }

        override fun setSummary(key: String, text: String?) {
            fragment.findPreference<Preference>(key)?.summary = text
        }

        override fun setEnabled(key: String, enabled: Boolean) {
            fragment.findPreference<Preference>(key)?.isEnabled = enabled
        }

        override fun setVisible(key: String, visible: Boolean) {
            fragment.findPreference<Preference>(key)?.isVisible = visible
        }

        override fun showConditional(key: String, visible: Boolean) {
            showConditional(fragment, key, visible)
        }

        override fun onClick(key: String, action: () -> Unit) {
            fragment.findPreference<Preference>(key)?.setOnPreferenceClickListener {
                action()
                true
            }
        }

        override fun onSwitchChange(key: String, action: (Boolean) -> Unit) {
            fragment.findPreference<Preference>(key)?.setOnPreferenceChangeListener { _, newValue ->
                if (newValue is Boolean) action(newValue)
                true
            }
        }

        override fun onListChange(key: String, action: (String) -> Unit) {
            fragment.findPreference<ListPreference>(key)?.setOnPreferenceChangeListener { _, newValue ->
                (newValue as? String)?.let(action)
                true
            }
        }

        override fun retryServerCheck() {
            (fragment.activity as? MainActivity)?.retryServerCheck()
        }

        override fun navigateToSyncCenter() {
            NavHostFragment.findNavController(fragment).navigate(R.id.action_settingsFragment_to_syncCenterFragment)
        }

        override fun redraw() {
            fragment.listView?.adapter?.notifyDataSetChanged()
        }

        override fun toast(text: CharSequence, length: Int) {
            if (fragment.isAdded) Toast.makeText(context, text, length).show()
        }

        override fun showDialog(builder: MaterialAlertDialogBuilder) {
            builder.show()
        }

        override fun showUpdateDialog(release: LatestRelease) {
            GithubTempoUpdateDialog(release).show(fragment.parentFragmentManager, null)
        }
    }

    /** Binds the HomeMusic RecyclerView model. */
    private class NewUi(private val fragment: SettingsFragment2) : Ui {
        private val summaries = HashMap<String, (String?) -> String>()

        override val context: Context get() = fragment.requireContext()
        override val activity: MainActivity? get() = fragment.activity as? MainActivity
        override val lifecycleOwner: LifecycleOwner get() = fragment.viewLifecycleOwner
        override val isAdded: Boolean get() = fragment.isAdded
        override val fragmentManager: FragmentManager? get() = fragment.parentFragmentManager

        override fun readText(key: String): String? =
            fragment.readSettingString(key)

        override fun writeText(key: String, value: String) {
            fragment.writeSettingString(key, value)
        }

        override fun bindText(
            key: String,
            default: String?,
            kind: TextKind,
            titleRes: Int,
            messageRes: Int,
            invalidRes: Int?,
            summary: (String?) -> String,
            validate: (String?) -> Boolean,
            normalize: (String?) -> String?,
            afterSave: () -> Unit,
        ) {
            summaries[key] = summary
            refreshSummary(key)
            fragment.setSettingClick(key) {
                val initial = readText(key) ?: default ?: ""
                val edit = EditText(context).apply {
                    inputType = when (kind) {
                        TextKind.URI -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                        TextKind.NUMBER -> InputType.TYPE_CLASS_NUMBER
                    }
                    setSingleLine()
                    setText(initial)
                    setSelection(text.length)
                }
                val padding = (20 * context.resources.displayMetrics.density).toInt()
                val container = android.widget.FrameLayout(context).apply {
                    setPadding(padding, padding / 2, padding, 0)
                    addView(edit, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                val builder = MaterialAlertDialogBuilder(context)
                    .setTitle(titleRes)
                    .setMessage(messageRes)
                    .setView(container)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok, null)
                val dialog = builder.create()
                dialog.setOnShowListener {
                    dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
                        val raw = edit.text?.toString()
                        if (kind == TextKind.NUMBER && (raw.isNullOrEmpty() || raw.any { !it.isDigit() })) {
                            return@setOnClickListener
                        }
                        if (!validate(raw)) {
                            invalidRes?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                            return@setOnClickListener
                        }
                        val normalized = normalize(raw)
                        writeText(key, normalized ?: raw.orEmpty())
                        dialog.dismiss()
                        afterSave()
                    }
                }
                dialog.show()
            }
        }

        override fun refreshSummary(key: String) {
            val summary = summaries[key] ?: return
            fragment.setSettingSubtitle(key, summary(readText(key)))
        }

        override fun setSummary(key: String, text: String?) {
            fragment.setSettingSubtitle(key, text)
        }

        override fun setEnabled(key: String, enabled: Boolean) {
            fragment.setSettingEnabled(key, enabled)
        }

        override fun setVisible(key: String, visible: Boolean) {
            fragment.setSettingVisible(key, visible)
        }

        override fun showConditional(key: String, visible: Boolean) {
            fragment.setSettingVisible(key, visible)
        }

        override fun onClick(key: String, action: () -> Unit) {
            fragment.setSettingClick(key, action)
        }

        override fun onSwitchChange(key: String, action: (Boolean) -> Unit) {
            fragment.setSettingSwitchChange(key, action)
        }

        override fun onListChange(key: String, action: (String) -> Unit) {
            fragment.setSettingChoiceChange(key, action)
        }

        override fun retryServerCheck() {
            activity?.retryServerCheck()
        }

        override fun navigateToSyncCenter() {
            NavHostFragment.findNavController(fragment).navigate(R.id.action_settingsFragment_to_syncCenterFragment)
        }

        override fun redraw() {
            fragment.refreshSettingRows()
        }

        override fun toast(text: CharSequence, length: Int) {
            if (fragment.isAdded) Toast.makeText(context, text, length).show()
        }

        override fun showDialog(builder: MaterialAlertDialogBuilder) {
            builder.show()
        }

        override fun showUpdateDialog(release: LatestRelease) {
            GithubTempoUpdateDialog(release).show(fragment.parentFragmentManager, null)
        }
    }
}
