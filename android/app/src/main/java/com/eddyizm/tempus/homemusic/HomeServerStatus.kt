package com.eddyizm.tempus.homemusic

import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import android.view.View
import androidx.fragment.app.DialogFragment
import androidx.media3.common.util.UnstableApi
import com.eddyizm.tempus.App
import com.eddyizm.tempus.R
import com.eddyizm.tempus.subsonic.utils.CacheUtil
import com.eddyizm.tempus.ui.activity.MainActivity
import com.eddyizm.tempus.ui.dialog.ServerUnreachableDialog
import com.eddyizm.tempus.util.DownloadRepair
import com.eddyizm.tempus.util.DownloadUtil
import com.eddyizm.tempus.util.Preferences
import java.lang.ref.WeakReference
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Whether the music server answers, kept apart from whether the phone has a network. A check is numbered by a
 * generation: an answer to an older one is dropped, and a check is not started while one is running.
 */
class ServerCheckState {
    enum class State { UNKNOWN, CHECKING, ONLINE, UNREACHABLE }

    @Volatile var state = State.UNKNOWN
        private set
    private var generation = 0L
    private var startedAt = 0L
    private var onlineAt = 0L

    /** The generation of the new check, or -1 when one is running or the last answer is fresh. A forced check always starts. */
    fun begin(now: Long, force: Boolean, timeoutMs: Long): Long {
        if (!force) {
            if (state == State.CHECKING && now - startedAt < timeoutMs) return -1
            if (state == State.ONLINE && now - onlineAt < ONLINE_FRESH_MS) return -1
        }
        generation++
        state = State.CHECKING
        startedAt = now
        return generation
    }

    fun isCurrent(check: Long): Boolean = check == generation

    fun answered(check: Long, now: Long): Boolean {
        if (!isCurrent(check)) return false
        markOnline(now)
        return true
    }

    fun unanswered(check: Long): Boolean {
        if (!isCurrent(check)) return false
        state = State.UNREACHABLE
        return true
    }

    fun abort(check: Long) {
        if (isCurrent(check) && state == State.CHECKING) state = State.UNKNOWN
    }

    /** A probe of the home address answered, so the server is reachable without a ping. */
    fun markOnline(now: Long) {
        state = State.ONLINE
        onlineAt = now
    }

    /** Any running check is dropped: a network change, a forced offline mode or a manual retry. */
    fun supersede() {
        generation++
        if (state == State.CHECKING) state = State.UNKNOWN
    }

    private companion object {
        const val ONLINE_FRESH_MS = 3_000L
    }
}

/** Fires once each time the app turns offline; the first look only records the state. */
internal class OfflineTransition {
    @Volatile private var last: Boolean? = null

    /** Records the state of the first look only: a later seed must not swallow a pending change. */
    @Synchronized
    fun seed(offline: Boolean) {
        if (last == null) last = offline
    }

    /** True when this update is the moment the app turned offline, not a repeat of an offline look. */
    @Synchronized
    fun update(offline: Boolean): Boolean {
        val was = last
        last = offline
        return offline && was == false
    }
}

/** The forced offline mode of the unreachable dialog: a duration in hours or minutes, bounded. */
object ForcedOffline {
    const val MAX_HOURS = 72
    const val MAX_MINUTES = MAX_HOURS * 60

    /** The duration in milliseconds, or 0 when [text] is not a whole number inside the bounds. */
    @JvmStatic
    fun parse(text: String, hours: Boolean): Long {
        val value = text.trim().toLongOrNull() ?: return 0L
        val max = if (hours) MAX_HOURS else MAX_MINUTES
        if (value !in 1..max.toLong()) return 0L
        return value * (if (hours) 3_600_000L else 60_000L)
    }

    /** Whole minutes from [nowMs] to [untilMs], rounded up; 0 once that moment has passed. */
    @JvmStatic
    fun minutesLeft(untilMs: Long, nowMs: Long): Long =
        if (untilMs <= nowMs) 0L else (untilMs - nowMs + 59_999L) / 60_000L
}

/**
 * The one source of truth for the music server's state in HomeMusic: the red strip, the unreachable dialog, the
 * forced offline mode and the offline library all read it. Pings are started by [MainActivity].
 */
object HomeServerStatus {
    private const val NETWORK_SETTLE_MS = 800L
    private const val HUB_KICK_MIN_GAP_MS = 30_000L
    private const val STABLE_AFTER_MS = 4_000L
    const val DIALOG_TAG = "ServerUnreachableDialog"

    private val main = HomeMusic.main
    private val check = ServerCheckState()
    private var activityRef: WeakReference<MainActivity>? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var networkSeen = false
    private var lastNetwork: Network? = null
    private var lastHubKick = 0L

    private val expire = Runnable { expireForcedOffline() }
    private val networkSettled = Runnable { settleNetwork() }
    private val stable = Runnable { kickOutboxes() }
    private val offline = OfflineTransition()
    private val offlineListeners = CopyOnWriteArrayList<() -> Unit>()
    private val stateListeners = CopyOnWriteArrayList<Runnable>()
    @Volatile private var lastOfflineState: Boolean? = null

    /** Told on the main thread when the app turns offline, so a queue built online can be re-mapped from the downloads. */
    @JvmStatic
    fun addOfflineListener(listener: () -> Unit) {
        offline.seed(HomeOffline.offlineNow())
        offlineListeners.add(listener)
    }

    @JvmStatic
    fun removeOfflineListener(listener: () -> Unit) {
        offlineListeners.remove(listener)
    }

    /** Notified on the main thread whenever the server/network/forced-offline state changes. */
    @JvmStatic
    fun addStateListener(listener: Runnable) {
        offline.seed(HomeOffline.offlineNow())
        stateListeners.add(listener)
    }

    @JvmStatic
    fun removeStateListener(listener: Runnable) {
        stateListeners.remove(listener)
    }

    private fun notifyStateListeners() {
        stateListeners.forEach { main.post(it) }
    }

    /** Called wherever the state or the network can change: here from [syncBanner], and from the player's network callback. */
    @JvmStatic
    fun syncOffline() {
        val now = HomeOffline.offlineNow()
        if (lastOfflineState == null) lastOfflineState = now
        val turnedOnline = lastOfflineState == true && !now
        lastOfflineState = now
        if (turnedOnline) HubDislikes.refresh()
        if (offline.update(now)) offlineListeners.forEach { it() }
        notifyStateListeners()
    }

    /** Forced offline: no pings and no background Hub work until the chosen time. */
    @JvmStatic
    fun isForcedOffline(): Boolean = Preferences.isForcedOfflineActive()

    /** The library and the offline cache use the phone's copies: forced offline, or the server not answering. */
    @JvmStatic
    fun isEffectiveOffline(): Boolean =
        HubConfig.isEnabled() && (isForcedOffline() || check.state == ServerCheckState.State.UNREACHABLE)

    /** The server state as a plain value, for observers and tests. */
    @JvmStatic
    val state: ServerCheckState.State
        get() = check.state

    @JvmStatic
    fun isChecking(): Boolean = check.state == ServerCheckState.State.CHECKING

    @JvmStatic
    fun isOnline(): Boolean = check.state == ServerCheckState.State.ONLINE

    @JvmStatic
    fun isUnreachable(): Boolean = check.state == ServerCheckState.State.UNREACHABLE

    /** Overall budget of one server check, capped at 5 s; a larger user timeout never extends it. */
    @JvmStatic
    fun checkBudgetMs(): Long = checkTimeoutMs()

    /** The generation of a new check, or -1 when it is skipped (single-flight or a fresh answer). */
    @JvmStatic
    fun beginCheck(force: Boolean): Long =
        check.begin(SystemClock.elapsedRealtime(), force, checkTimeoutMs())

    @JvmStatic
    fun isCurrent(generation: Long): Boolean = check.isCurrent(generation)

    @JvmStatic
    fun abort(generation: Long) = check.abort(generation)

    @JvmStatic
    fun onAnswered(activity: MainActivity, generation: Long) {
        if (!check.answered(generation, SystemClock.elapsedRealtime())) return
        armStable()
        syncBanner(activity)
        dismissDialog(activity)
    }

    @JvmStatic
    fun onUnanswered(activity: MainActivity, generation: Long) {
        if (!check.unanswered(generation)) return
        disarmStable()
        syncBanner(activity)
        showDialogIfNeeded(activity)
    }

    /** The probe of the home address answered: it is in use now. */
    @JvmStatic
    fun onProbeAnswered(activity: MainActivity) {
        check.markOnline(SystemClock.elapsedRealtime())
        armStable()
        syncBanner(activity)
        dismissDialog(activity)
    }

    /** A Hub request went through: the phone reaches the home network, so the music server is checked again. */
    @JvmStatic
    fun onHubAnswered() {
        if (check.state != ServerCheckState.State.UNREACHABLE || isForcedOffline()) return
        main.post {
            val now = SystemClock.elapsedRealtime()
            if (check.state != ServerCheckState.State.UNREACHABLE || isForcedOffline() || now - lastHubKick < HUB_KICK_MIN_GAP_MS) return@post
            lastHubKick = now
            activityRef?.get()?.retryServerCheck()
        }
    }

    /** The red strip: forced offline, the server not answering, or no network on the phone. */
    @JvmStatic
    fun syncBanner(activity: MainActivity) {
        // Every state or network change passes through here: tell the player when the app turns offline.
        syncOffline()
        notifyStateListeners()
        if (!HubConfig.isEnabled()) return
        val strip = activity.bind?.offlineModeTextView ?: return
        val text = when {
            isForcedOffline() -> activity.getString(
                R.string.homemusic_forced_offline_banner,
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(Preferences.getForcedOfflineUntil())),
            )
            check.state == ServerCheckState.State.UNREACHABLE -> activity.getString(R.string.homemusic_server_offline)
            !CacheUtil.isConnected() -> activity.getString(R.string.activity_info_offline_mode)
            else -> null
        }
        if (text == null) {
            strip.visibility = View.GONE
            return
        }
        strip.text = text
        strip.visibility = View.VISIBLE
    }

    @JvmStatic
    fun showDialogIfNeeded(activity: MainActivity) {
        val manager = activity.supportFragmentManager
        if (manager.isStateSaved || manager.findFragmentByTag(DIALOG_TAG) != null) return
        if (!Preferences.showServerUnreachableDialog()) return
        // Stamped when shown, so the dialog comes back at most once an hour.
        Preferences.setServerUnreachableDatetime()
        ServerUnreachableDialog().show(manager, DIALOG_TAG)
    }

    @JvmStatic
    fun dismissDialog(activity: MainActivity) {
        (activity.supportFragmentManager.findFragmentByTag(DIALOG_TAG) as? DialogFragment)?.dismissAllowingStateLoss()
    }

    /**
     * Stops pings, Hub events and background Hub work, pauses the downloads, closes the network ([NetGate]) and shows
     * the strip until [durationMs] has passed.
     */
    @JvmStatic
    fun enableForcedOffline(activity: MainActivity, durationMs: Long) {
        // The downloads stop before the network closes: a task of theirs that would open a connection after it is
        // queued, not failed.
        pauseDownloads()
        Preferences.setForcedOfflineUntil(System.currentTimeMillis() + durationMs)
        check.supersede()
        disarmStable()
        HubEvents.stop()
        NetGate.evictIdleConnections()
        scheduleExpiry(durationMs)
        syncBanner(activity)
        dismissDialog(activity)
    }

    /** Ends the forced offline mode at once and checks the server now. */
    @JvmStatic
    fun retryNow(activity: MainActivity) {
        main.removeCallbacks(expire)
        endForcedOffline()
        HubClient.invalidate()
        restartHubEvents(activity)
        dismissDialog(activity)
        activity.retryServerCheck()
    }

    /** Called from MainActivity.onStart: the timer is re-armed (or ended) for the app's new life. */
    @JvmStatic
    fun attach(activity: MainActivity) {
        activityRef = WeakReference(activity)
        if (!HubConfig.isEnabled()) return
        if (isForcedOffline()) {
            // A new process starts its download manager unpaused: left alone, it would fail the waiting downloads
            // against the closed network.
            pauseDownloads()
            scheduleExpiry(Preferences.getForcedOfflineUntil() - System.currentTimeMillis())
        } else if (Preferences.getForcedOfflineUntil() != 0L) {
            endForcedOffline()
        }
        activity.bind?.offlineModeTextView?.setOnClickListener { retryNow(activity) }
        registerNetwork()
    }

    /** Called from MainActivity.onStop: no network callbacks and no activity while the app is in the background. */
    @JvmStatic
    fun detach() {
        main.removeCallbacks(networkSettled)
        disarmStable()
        val manager = App.getContext().getSystemService(ConnectivityManager::class.java)
        callback?.let { manager?.unregisterNetworkCallback(it) }
        callback = null
        networkSeen = false
        lastNetwork = null
        activityRef = null
    }

    /** Overall budget of one check: ~4 s by default, never more than 5 s even with a larger user timeout. */
    private fun checkTimeoutMs(): Long =
        (Preferences.getNetworkPingTimeout() * 1000L + 2000L).coerceAtMost(5000L).coerceAtLeast(3000L)

    private fun scheduleExpiry(delayMs: Long) {
        main.removeCallbacks(expire)
        main.postDelayed(expire, delayMs.coerceAtLeast(0L))
    }

    private fun expireForcedOffline() {
        if (isForcedOffline()) {
            scheduleExpiry(Preferences.getForcedOfflineUntil() - System.currentTimeMillis())
            return
        }
        endForcedOffline()
        val activity = activityRef?.get() ?: return
        restartHubEvents(activity)
        HubDislikes.refresh()
        activity.retryServerCheck()
    }

    /** The forced offline mode ended (or was ended): the downloads paused for it go on again. */
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    private fun endForcedOffline() {
        Preferences.clearForcedOffline()
        DownloadUtil.getDownloadManager(App.getContext()).resumeDownloads()
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    private fun pauseDownloads() = DownloadUtil.getDownloadManager(App.getContext()).pauseDownloads()

    /** The forced offline mode ended (or was ended): the Hub's background work and today's mix run again. */
    private fun restartHubEvents(activity: MainActivity) {
        if (!HubConfig.isEnabled() || !DownloadRepair.isUserAuthenticated()) return
        HubEvents.start(activity)
        MixOffline.schedule(activity.applicationContext)
    }

    private fun registerNetwork() {
        if (callback != null) return
        val manager = App.getContext().getSystemService(ConnectivityManager::class.java) ?: return
        val listener = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.post { networkMoved(network) }
            }

            override fun onLost(network: Network) {
                main.post { if (network == lastNetwork) lastNetwork = null }
            }
        }
        networkSeen = false
        lastNetwork = null
        callback = listener
        manager.registerDefaultNetworkCallback(listener)
    }

    // The first network reported on registration is the current one, so it triggers nothing. A later default
    // network (Wi-Fi to mobile, or a VPN such as Tailscale coming up) is checked once it has settled.
    private fun networkMoved(network: Network) {
        if (!networkSeen) {
            networkSeen = true
            lastNetwork = network
            return
        }
        if (network == lastNetwork) return
        lastNetwork = network
        disarmStable()
        main.removeCallbacks(networkSettled)
        main.postDelayed(networkSettled, NETWORK_SETTLE_MS)
    }

    private fun settleNetwork() {
        val activity = activityRef?.get() ?: return
        if (isForcedOffline()) return
        HubClient.invalidate()
        activity.retryServerCheck()
    }

    // The server answered: once it has stayed reachable for a few seconds, the waiting ♥ and listening events go out.
    // A network change or an unanswered check in between cancels that, so a flapping link sends nothing.
    private fun armStable() {
        main.removeCallbacks(stable)
        if (!isForcedOffline()) main.postDelayed(stable, STABLE_AFTER_MS)
    }

    private fun disarmStable() = main.removeCallbacks(stable)

    private fun kickOutboxes() {
        if (isForcedOffline() || check.state != ServerCheckState.State.ONLINE) return
        HubPlays.onStable()
        CatalogFavorites.start()
        FavoriteOutbox.flush()
    }
}
