package com.eddyizm.tempus.homemusic

import android.text.InputType
import android.util.Log
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.navigation.fragment.NavHostFragment
import com.eddyizm.tempus.BuildConfig
import com.eddyizm.tempus.R
import com.eddyizm.tempus.database.AppDatabase
import com.eddyizm.tempus.github.utils.UpdateUtil
import com.eddyizm.tempus.model.Server
import com.eddyizm.tempus.repository.SystemRepository
import com.eddyizm.tempus.ui.activity.MainActivity
import com.eddyizm.tempus.ui.dialog.GithubTempoUpdateDialog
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
 */
object HubSettings {
    private const val TAG = "HubSettings"

    // Items shown only when the Hub says so. The settings screen makes every item visible again each time a
    // category opens or closes, then calls applyVisibility; until the Hub has answered they stay hidden.
    private var googleShown = false
    private var adminShown = false

    @JvmStatic
    fun bind(fragment: PreferenceFragmentCompat) {
        googleShown = false
        adminShown = false
        val screen = fragment.preferenceScreen ?: return
        val category = fragment.findPreference<Preference>(HubConfig.PREF_CATEGORY) ?: return
        if (!HubConfig.isEnabled()) {
            screen.removePreference(category)
            fragment.findPreference<Preference>(HubConfig.PREF_LEAVE)?.let { screen.removePreference(it) }
            return
        }

        fragment.findPreference<EditTextPreference>(HubConfig.PREF_HUB_URL)?.let { pref ->
            setUp(fragment, pref, BuildConfig.HUB_URL, home = false)
        }
        fragment.findPreference<EditTextPreference>(HubConfig.PREF_HUB_LOCAL_URL)?.let { pref ->
            setUp(fragment, pref, BuildConfig.HUB_LOCAL_URL, home = true)
        }
        fragment.findPreference<EditTextPreference>(Preferences.LAN_ADDRESS)?.let { pref ->
            bindLan(fragment, pref)
        }
        fragment.findPreference<EditTextPreference>(Preferences.TAILSCALE_ADDRESS)?.let { pref ->
            bindTailscale(fragment, pref)
        }
        fragment.findPreference<Preference>(HubConfig.PREF_OFFLINE)?.let { bindOffline(fragment, it) }
        fragment.findPreference<Preference>(HubConfig.PREF_GOOGLE)?.let { bindGoogle(fragment, it) }
        fragment.findPreference<Preference>(HubConfig.PREF_ADMIN)?.let { bindAdmin(fragment, it) }
        fragment.findPreference<Preference>(HubConfig.PREF_CHECK_UPDATE)?.let { pref ->
            pref.summary = fragment.getString(R.string.homemusic_settings_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
            pref.setOnPreferenceClickListener {
                if (BuildConfig.HOMEMUSIC) {
                    checkGithubUpdate(fragment)
                } else {
                    HubUpdater.check(fragment.requireActivity(), manual = true)
                }
                true
            }
        }
        fragment.findPreference<Preference>(HubConfig.PREF_DISLIKES)?.setOnPreferenceClickListener {
            NavHostFragment.findNavController(fragment).navigate(R.id.action_settingsFragment_to_dislikedSongsFragment)
            true
        }
        fragment.findPreference<Preference>(HubConfig.PREF_SYNC_CENTER)?.setOnPreferenceClickListener {
            NavHostFragment.findNavController(fragment).navigate(R.id.action_settingsFragment_to_syncCenterFragment)
            true
        }
        fragment.findPreference<Preference>(HubConfig.PREF_LEAVE)?.let { bindLeave(fragment, it) }
        fragment.findPreference<Preference>(HubConfig.PREF_TEMPUS_LOGOUT)?.isVisible = false
        bindTraffic(fragment)
        bindOfflinePackages(fragment)
    }

    /** Manual update check from settings: reads the GitHub release and offers its APK for install. */
    private fun checkGithubUpdate(fragment: PreferenceFragmentCompat) {
        val activity = fragment.requireActivity()
        Toast.makeText(activity, R.string.homemusic_update_checking, Toast.LENGTH_SHORT).show()
        SystemRepository().checkTempusUpdate().observe(fragment.viewLifecycleOwner) { release ->
            if (!fragment.isAdded) return@observe
            val activity = fragment.requireActivity()
            if (release == null) {
                Toast.makeText(activity, activity.getString(R.string.homemusic_update_failed, ""), Toast.LENGTH_LONG).show()
            } else if (!UpdateUtil.showUpdateDialog(release)) {
                Toast.makeText(activity, activity.getString(R.string.homemusic_update_latest, BuildConfig.VERSION_NAME), Toast.LENGTH_SHORT).show()
            } else {
                GithubTempoUpdateDialog(release).show(fragment.parentFragmentManager, null)
            }
        }
    }

    /** The rows that change while the screen is open: re-read on every return, and when a mix run starts or ends. */
    @JvmStatic
    fun refresh(fragment: PreferenceFragmentCompat) {
        if (!HubConfig.isEnabled()) return
        renderOffline(fragment)
        renderMix(fragment)
        renderOfflinePackages(fragment)
        refreshAddresses(fragment)
    }

    /** Keeps the mix rows current while a run is queued, starts or ends. Called once the screen's view exists. */
    @JvmStatic
    fun observe(fragment: PreferenceFragmentCompat) {
        if (!HubConfig.isEnabled()) return
        MixOffline.observeRuns(fragment.requireContext().applicationContext, fragment.viewLifecycleOwner) { renderMix(fragment) }
    }

    /** «Оффлайн-режим»: its state and the time left; a tap ends it, or starts it for 1, 2 or 3 hours. */
    private fun bindOffline(fragment: PreferenceFragmentCompat, pref: Preference) {
        pref.setOnPreferenceClickListener {
            val activity = fragment.activity as? MainActivity ?: return@setOnPreferenceClickListener true
            val builder = MaterialAlertDialogBuilder(fragment.requireContext()).setNegativeButton(android.R.string.cancel, null)
            if (HomeServerStatus.isForcedOffline()) {
                builder.setTitle(R.string.homemusic_settings_offline)
                    .setMessage(pref.summary)
                    .setPositiveButton(R.string.homemusic_settings_offline_turn_off) { _, _ ->
                        HomeServerStatus.retryNow(activity)
                        renderOffline(fragment)
                    }
            } else {
                val hours = longArrayOf(1, 2, 3)
                val labels: Array<CharSequence> = arrayOf(
                    fragment.getString(R.string.homemusic_offline_1h),
                    fragment.getString(R.string.homemusic_offline_2h),
                    fragment.getString(R.string.homemusic_offline_3h),
                )
                builder.setTitle(R.string.homemusic_settings_offline_choose)
                    .setItems(labels) { _, which ->
                        HomeServerStatus.enableForcedOffline(activity, TimeUnit.HOURS.toMillis(hours[which]))
                        renderOffline(fragment)
                    }
            }
            builder.show()
            true
        }
    }

    private fun renderOffline(fragment: PreferenceFragmentCompat) {
        val pref = fragment.findPreference<Preference>(HubConfig.PREF_OFFLINE) ?: return
        if (!fragment.isAdded) return
        pref.summary = if (HomeServerStatus.isForcedOffline()) {
            val until = Preferences.getForcedOfflineUntil()
            val left = ForcedOffline.minutesLeft(until, System.currentTimeMillis())
            fragment.getString(R.string.homemusic_settings_offline_on,
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(until)), left)
        } else {
            fragment.getString(R.string.homemusic_settings_offline_off)
        }
    }

    /** «Микс дня на телефон» (what it holds, and whether a run goes on), its refresh and its removal. */
    private fun bindMix(fragment: PreferenceFragmentCompat) {
        fragment.findPreference<Preference>(MixOffline.PREF_ENABLED)?.setOnPreferenceChangeListener { _, value ->
            val context = fragment.requireContext().applicationContext
            if (value == false) {
                // the job goes at once, so no run starts while the songs are taken off
                MixOffline.cancel(context)
                HomeMusic.io.execute {
                    runCatching { MixOffline.clearOnPhone(context, rememberRemoved = false) }
                        .onFailure { Log.w(TAG, "Cannot take the mix off the phone", it) }
                    HomeMusic.main.post { renderMix(fragment) }
                }
            } else {
                // the preference is written after this returns: schedule once it is
                HomeMusic.main.post {
                    MixOffline.schedule(context)
                    renderMix(fragment)
                }
            }
            true
        }
        fragment.findPreference<Preference>(HubConfig.PREF_MIX_REFRESH)?.setOnPreferenceClickListener {
            val context = fragment.requireContext().applicationContext
            if (MixOffline.enabled()) {
                MixOffline.refreshNow(context)
                Toast.makeText(context, R.string.homemusic_settings_mix_refresh_queued, Toast.LENGTH_LONG).show()
            }
            renderMix(fragment)
            true
        }
        fragment.findPreference<Preference>(HubConfig.PREF_MIX_CLEAR)?.setOnPreferenceClickListener {
            val context = fragment.requireContext().applicationContext
            MaterialAlertDialogBuilder(fragment.requireContext())
                .setTitle(R.string.homemusic_settings_mix_clear)
                .setMessage(R.string.homemusic_settings_mix_clear_message)
                .setPositiveButton(R.string.homemusic_settings_mix_clear_ok) { _, _ ->
                    HomeMusic.io.execute {
                        runCatching { MixOffline.clearOnPhone(context, rememberRemoved = true) }
                            .onFailure { Log.w(TAG, "Cannot take the mix off the phone", it) }
                        HomeMusic.main.post { renderMix(fragment) }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }
    }

    private fun renderMix(fragment: PreferenceFragmentCompat) {
        val mix = fragment.findPreference<Preference>(MixOffline.PREF_ENABLED) ?: return
        if (!fragment.isAdded) return
        val context = fragment.requireContext().applicationContext
        HomeMusic.io.execute {
            val (count, bytes) = runCatching { MixOffline.held() }.getOrDefault(0 to 0L)
            val running = runCatching { MixOffline.running(context) }.getOrDefault(false)
            HomeMusic.main.post {
                if (!fragment.isAdded) return@post
                mix.summary = buildString {
                    append(fragment.getString(R.string.homemusic_settings_mix_offline_summary))
                    if (count > 0) append("\n").append(fragment.getString(R.string.homemusic_settings_mix_offline_held, count, HomeTrafficFormat.size(context, bytes)))
                    if (running) append("\n").append(fragment.getString(R.string.homemusic_settings_mix_running))
                }
                fragment.findPreference<Preference>(HubConfig.PREF_MIX_CLEAR)?.isEnabled = count > 0 && !running
                fragment.findPreference<Preference>(HubConfig.PREF_MIX_REFRESH)?.isEnabled = MixOffline.enabled() && !running
            }
        }
    }

    /** «Лимит офлайн-данных» and «Очистить офлайн-данные»: package budget, usage and manual cleanup. */
    private fun bindOfflinePackages(fragment: PreferenceFragmentCompat) {
        fragment.findPreference<ListPreference>(Preferences.OFFLINE_STORAGE_LIMIT)?.let { pref ->
            pref.setOnPreferenceChangeListener { _, value ->
                val context = fragment.requireContext().applicationContext
                val mb = (value as? String)?.toIntOrNull()
                    ?: Preferences.DEFAULT_OFFLINE_STORAGE_LIMIT_MB
                HomeMusic.io.execute {
                    runCatching { OfflinePackageStore.evictToLimit(context, mb.coerceAtLeast(0) * 1024L * 1024L) }
                        .onFailure { Log.w(TAG, "Cannot apply offline package limit", it) }
                    HomeMusic.main.post { renderOfflinePackages(fragment) }
                }
                true
            }
        }
        fragment.findPreference<Preference>(HubConfig.PREF_OFFLINE_CLEAR)?.setOnPreferenceClickListener {
            val context = fragment.requireContext().applicationContext
            MaterialAlertDialogBuilder(fragment.requireContext())
                .setTitle(R.string.homemusic_settings_offline_clear_title)
                .setMessage(R.string.homemusic_settings_offline_clear_message)
                .setPositiveButton(R.string.homemusic_settings_offline_clear_ok) { _, _ ->
                    HomeMusic.io.execute {
                        runCatching { OfflinePackageStore.eraseAll(context) }
                            .onFailure { Log.w(TAG, "Cannot clear offline packages", it) }
                        HomeMusic.main.post { renderOfflinePackages(fragment) }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }
    }

    private fun renderOfflinePackages(fragment: PreferenceFragmentCompat) {
        if (!fragment.isAdded) return
        val limitPref = fragment.findPreference<ListPreference>(Preferences.OFFLINE_STORAGE_LIMIT) ?: return
        val clearPref = fragment.findPreference<Preference>(HubConfig.PREF_OFFLINE_CLEAR)
        val context = fragment.requireContext().applicationContext
        HomeMusic.io.execute {
            val count = runCatching { OfflinePackageStore.count(context) }.getOrDefault(0)
            val bytes = runCatching { OfflinePackageStore.totalSize(context) }.getOrDefault(0L)
            HomeMusic.main.post {
                if (!fragment.isAdded) return@post
                val limitMb = Preferences.getOfflineStorageLimitMb()
                val used = HomeTrafficFormat.size(context, bytes)
                limitPref.summary = if (limitMb > 0) {
                    fragment.getString(R.string.homemusic_settings_offline_storage_summary,
                        used, HomeTrafficFormat.size(context, limitMb * 1024L * 1024L))
                } else {
                    fragment.getString(R.string.homemusic_settings_offline_storage_unlimited, used)
                }
                clearPref?.isEnabled = count > 0
                clearPref?.summary = if (count > 0) {
                    fragment.getString(R.string.homemusic_settings_offline_clear_summary, count, used)
                } else {
                    fragment.getString(R.string.homemusic_settings_offline_clear_empty)
                }
            }
        }
    }

    /** The Hub's addresses as they are now: the summaries re-read, and the address in use resolved in the background. */
    private fun refreshAddresses(fragment: PreferenceFragmentCompat) {
        if (!fragment.isAdded) return
        notifyAddresses(fragment)
        HomeMusic.io.execute {
            runCatching { HubClient.baseUrl() }
            HomeMusic.main.post { if (fragment.isAdded) notifyAddresses(fragment) }
        }
    }

    /** The summaries are read again when the rows are bound: the list redraws them. */
    private fun notifyAddresses(fragment: PreferenceFragmentCompat) {
        fragment.listView?.adapter?.notifyDataSetChanged()
    }

    /** «Мобильный трафик плеера»: the counter of the player, and the day's and week's traffic. */
    private fun bindTraffic(fragment: PreferenceFragmentCompat) {
        bindMix(fragment)
        fragment.findPreference<Preference>(HubConfig.PREF_TRAFFIC_STATS)?.let { pref ->
            fun refresh() {
                pref.summary = fragment.getString(R.string.homemusic_settings_traffic_hint)
                HomeMusic.io.execute {
                    val text = HomeTrafficFormat.summary(fragment.requireContext())
                    HomeMusic.main.post { if (fragment.isAdded) pref.summary = text }
                }
            }
            pref.setOnPreferenceClickListener { refresh(); true }
            refresh()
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

    /**
     * «Выйти» (red, the last item of the screen): after a confirmation, leaves the server and forgets the account
     * on this phone.
     */
    private fun bindLeave(fragment: PreferenceFragmentCompat, pref: Preference) {
        val user = Preferences.getUser().orEmpty()
        val server = Preferences.getServer().orEmpty().let { it.toHttpUrlOrNull()?.host ?: it }
        pref.setOnPreferenceClickListener {
            MaterialAlertDialogBuilder(fragment.requireContext())
                .setTitle(R.string.homemusic_leave_title)
                .setMessage(fragment.getString(R.string.homemusic_leave_message, user, server))
                .setPositiveButton(R.string.homemusic_leave_ok) { _, _ ->
                    (fragment.activity as? MainActivity)?.let { leave(it) }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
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

    /** An answer from the Hub arrived: show [pref] now only if its category is open. */
    private fun show(fragment: PreferenceFragmentCompat, pref: Preference, visible: Boolean) {
        val open = fragment.findPreference<Preference>(HubConfig.PREF_CHECK_UPDATE)?.isVisible == true
        pref.isVisible = visible && open
    }

    /** «Пользователи и приглашения»: for the Hub's admin only, opens its admin page in the Hub tab. */
    private fun bindAdmin(fragment: PreferenceFragmentCompat, pref: Preference) {
        HomeMusic.io.execute {
            val admin = runCatching { HubClient.ensureSession().isAdmin }.getOrDefault(false)
            HomeMusic.main.post {
                if (!fragment.isAdded) return@post
                adminShown = admin
                show(fragment, pref, admin)
            }
        }
        pref.setOnPreferenceClickListener {
            (fragment.activity as? MainActivity)?.let { HubNavigator.open(it, "/admin") }
            true
        }
    }

    /** «Вход через Google»: shown once the Hub says it is set up; links or unlinks the Google account. */
    private fun bindGoogle(fragment: PreferenceFragmentCompat, pref: Preference) {
        if (!Flavors.hasGoogleSignIn()) return
        var clientId: String? = null
        var email: String? = null

        fun render() {
            googleShown = clientId != null
            show(fragment, pref, googleShown)
            pref.summary = email?.let { fragment.getString(R.string.homemusic_settings_google_on, it) }
                ?: fragment.getString(R.string.homemusic_settings_google_off)
        }

        fun toast(text: String) {
            if (fragment.isAdded) Toast.makeText(fragment.requireContext(), text, Toast.LENGTH_SHORT).show()
        }

        fun inBackground(work: () -> HubMe, done: String) {
            HomeMusic.io.execute {
                val result = runCatching(work)
                HomeMusic.main.post {
                    result.onSuccess { email = it.googleEmail; render(); toast(done) }
                    result.onFailure { toast(it.message ?: fragment.getString(R.string.homemusic_hub_unreachable)) }
                }
            }
        }

        HomeMusic.io.execute {
            val id = runCatching { HubClient.authOptions().googleClientId }.getOrNull()
            val me = if (id.isNullOrBlank()) null else runCatching { HubClient.ensureSession() }.getOrNull()
            HomeMusic.main.post {
                if (!fragment.isAdded || me == null) return@post
                clientId = id
                email = me.googleEmail
                render()
            }
        }

        pref.setOnPreferenceClickListener {
            val linked = email
            if (linked != null) {
                MaterialAlertDialogBuilder(fragment.requireContext())
                    .setMessage(fragment.getString(R.string.homemusic_settings_google_unlink, linked))
                    .setPositiveButton(R.string.homemusic_settings_google_unlink_ok) { _, _ ->
                        inBackground({ HubClient.unlinkGoogle() }, fragment.getString(R.string.homemusic_settings_google_unlinked))
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else {
                val id = clientId ?: return@setOnPreferenceClickListener true
                Flavors.googleSignIn(fragment.requireActivity(), id, object : GoogleIdCallback {
                    override fun onToken(idToken: String, email: String?) {
                        inBackground({ HubClient.linkGoogle(idToken) }, fragment.getString(R.string.homemusic_settings_google_linked))
                    }

                    override fun onError(message: String?) {
                        if (message != null) toast(message)
                    }
                })
            }
            true
        }
    }

    private fun setUp(fragment: PreferenceFragmentCompat, pref: EditTextPreference, default: String, home: Boolean) {
        pref.setOnBindEditTextListener { edit ->
            edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            edit.setSingleLine()
            if (pref.text == null) edit.setText(default)
            edit.setSelection(edit.text.length)
        }
        // The same value the dialog starts from: what is typed, else the build's default.
        pref.summaryProvider = Preference.SummaryProvider<EditTextPreference> { addressSummary(it, default, home) }
        pref.setOnPreferenceChangeListener { _, _ ->
            // The address is picked again (home or public) and the Hub tab reloads on next open.
            HubClient.invalidate()
            HubWebHolder.loadedBase = null
            // the value is written after this returns: the summaries are read again then
            HomeMusic.main.post { refreshAddresses(fragment) }
            true
        }
    }

    /**
     * «Адрес Navidrome в домашней сети»: a private address, a .local/.lan name or a plain host name, tried before
     * the Tailscale one and the public one. It is kept apart from the sign-in address, so it can be set or changed
     * in any network; the Hub stays bound to the account's public address.
     */
    private fun bindLan(fragment: PreferenceFragmentCompat, pref: EditTextPreference) {
        bindMusicAddress(fragment, pref, LocalServers::lan, R.string.homemusic_settings_lan_invalid) { p ->
            val typed = p.text?.takeIf { it.isNotBlank() }
            if (typed != null) {
                LocalServers.lan(typed) ?: p.context.getString(R.string.homemusic_settings_lan_invalid)
            } else {
                // Nothing is set here yet: the address remembered at sign-in is the one the player tries.
                val remembered = LocalServers.preferredLan(Preferences.getLanAddress(), Preferences.getLocalAddress())
                remembered?.let { p.context.getString(R.string.homemusic_settings_lan_from_login, it) }
                    ?: p.context.getString(R.string.homemusic_settings_lan_none)
            }
        }
    }

    /**
     * «Адрес Navidrome по Tailscale»: a 100.64/10 address, tried after the home one and before the public one. Only a
     * valid address is kept; the Hub is bound to the public address, so nothing here changes that binding.
     */
    private fun bindTailscale(fragment: PreferenceFragmentCompat, pref: EditTextPreference) {
        bindMusicAddress(fragment, pref, LocalServers::tailscale, R.string.homemusic_settings_tailscale_invalid) { p ->
            val typed = p.text?.takeIf { it.isNotBlank() }
            if (typed == null) p.context.getString(R.string.homemusic_settings_tailscale_none)
            else LocalServers.tailscale(typed) ?: p.context.getString(R.string.homemusic_settings_tailscale_invalid)
        }
    }

    /** A Navidrome address field: a single-line URL, its summary, and only a valid address is kept. */
    private fun bindMusicAddress(
        fragment: PreferenceFragmentCompat,
        pref: EditTextPreference,
        normalize: (String?) -> String?,
        invalid: Int,
        summary: (EditTextPreference) -> String,
    ) {
        pref.setOnBindEditTextListener { edit ->
            edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            edit.setSingleLine()
            edit.setSelection(edit.text.length)
        }
        pref.summaryProvider = Preference.SummaryProvider<EditTextPreference> { summary(it) }
        pref.setOnPreferenceChangeListener { _, value ->
            val typed = (value as? String).orEmpty()
            if (typed.isNotBlank() && normalize(typed) == null) {
                Toast.makeText(fragment.requireContext(), invalid, Toast.LENGTH_LONG).show()
                return@setOnPreferenceChangeListener false
            }
            // The value is written after this returns: keep it the way the player needs it (scheme, port, no slash),
            // then check the connection again.
            HomeMusic.main.post {
                normalize(pref.text)?.takeIf { it.isNotEmpty() && it != pref.text }?.let { pref.text = it }
                (fragment.activity as? MainActivity)?.retryServerCheck()
            }
            true
        }
    }

    private fun addressSummary(pref: EditTextPreference, default: String, home: Boolean): String {
        val context = pref.context
        return LocalServers.hubAddressSummary(
            configured = LocalServers.normalizeHub(pref.text ?: default),
            inUse = HubClient.lastBaseUrl(),
            notSet = context.getString(if (home) R.string.homemusic_settings_local_none else R.string.homemusic_settings_remote_none),
            usedLabel = context.getString(R.string.homemusic_settings_address_in_use),
            nowLabel = context.getString(R.string.homemusic_settings_address_now),
        )
    }
}
