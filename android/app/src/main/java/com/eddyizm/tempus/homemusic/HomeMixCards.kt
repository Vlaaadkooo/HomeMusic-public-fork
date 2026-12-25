package com.eddyizm.tempus.homemusic

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.media3.common.util.UnstableApi
import com.eddyizm.tempus.App
import com.eddyizm.tempus.R
import com.eddyizm.tempus.subsonic.models.Playlist
import com.eddyizm.tempus.subsonic.utils.CacheUtil
import com.eddyizm.tempus.ui.activity.MainActivity
import com.eddyizm.tempus.util.Constants

/**
 * Главная: «Моя волна» (starts the user's own wave in the app's player, [HubWave]) and «Микс дня» (the user's
 * Navidrome playlist «Микс дня», its id from `GET /api/mixes/today`; ▶ plays the mix with its catalog tracks too).
 * Offline the card shows the mix the phone keeps ([MixOffline.localMix]) and opens it without the network.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
object HomeMixCards {
    private const val TAG = "HomeMixCards"

    /** The row, or null outside HomeMusic; the fragment puts it above its sections. */
    @JvmStatic
    fun create(fragment: Fragment, parent: ViewGroup): View? {
        if (!HubConfig.isEnabled()) return null
        val root = LayoutInflater.from(parent.context).inflate(R.layout.homemusic_home_mixes, parent, false)
        root.findViewById<View>(R.id.homemusic_wave_card).setOnClickListener {
            (fragment.activity as? MainActivity)?.let { HubWave.start(it, null, null, WaveOrigin.HOME_CARD) }
        }
        root.findViewById<View>(R.id.homemusic_mix_card).setOnClickListener { openMix(fragment, root) }
        root.findViewById<View>(R.id.homemusic_mix_play).setOnClickListener { playMix(fragment, root) }
        show(root, null, null)
        return root
    }

    /**
     * Shows the cached snapshot first (today, then yesterday), never waits for the server on the UI path. Only when the
     * server is confirmed online does it ask the Hub for today's mix, and only saves/updates when the snapshot changed.
     */
    @JvmStatic
    fun refresh(fragment: Fragment, root: View?) {
        root ?: return
        val context = root.context.applicationContext
        // 1. show the cache instantly
        val cached = MixSnapshotStore.best()
        HomeMusic.main.post {
            if (fragment.view == null) return@post
            if (cached != null) {
                root.tag = cached
                showSnapshot(root, cached)
            } else {
                root.tag = null
                showUnavailable(root)
            }
        }
        // 2. ask the Hub only when the server is confirmed online
        val confirmedOnline = CacheUtil.isConnected() && !HomeServerStatus.isForcedOffline() &&
            HomeServerStatus.isOnline()
        if (!confirmedOnline) return
        HomeMusic.io.execute {
            val today = runCatching { HubClient.mixToday() }.onFailure { Log.w(TAG, "mix: ${it.message}") }.getOrNull()
            val mix = today?.mix ?: return@execute
            runCatching { MixOffline.rememberToday(mix) }
            val snapshot = MixSnapshot.fromMix(mix)
            val current = MixSnapshotStore.today()
            if (MixSnapshot.normalized(current, snapshot)) return@execute
            MixSnapshotStore.save(snapshot)
            HomeMusic.main.post {
                if (fragment.view == null) return@post
                root.tag = snapshot
                showSnapshot(root, snapshot)
            }
        }
    }

    private fun showSnapshot(root: View, snapshot: MixSnapshot) {
        val res = root.resources
        root.findViewById<TextView>(R.id.homemusic_mix_title).text =
            snapshot.title.takeIf { it.isNotBlank() } ?: res.getString(R.string.homemusic_mix_title)
        val total = snapshot.tracks.size
        root.findViewById<TextView>(R.id.homemusic_mix_subtitle).text =
            res.getQuantityString(R.plurals.homemusic_mix_songs, total, total)
        root.findViewById<View>(R.id.homemusic_mix_play).visibility =
            if (snapshot.tracks.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun showUnavailable(root: View) {
        val res = root.resources
        root.findViewById<TextView>(R.id.homemusic_mix_title).text = res.getString(R.string.homemusic_mix_unavailable)
        root.findViewById<TextView>(R.id.homemusic_mix_subtitle).text = res.getString(R.string.homemusic_mix_unavailable_hint)
        root.findViewById<View>(R.id.homemusic_mix_play).visibility = View.GONE
    }

    /**
     * Offline (no network, or the music server not answering or chosen offline) the mix opens from the phone: the
     * request to the server would only wait for its timeout, and the Hub's pages cannot be shown either.
     */
    @JvmStatic
    internal fun shouldOpenLocally(connected: Boolean, serverOffline: Boolean): Boolean = !connected || serverOffline

    private fun show(root: View, today: HubMixToday?, local: MixOffline.LocalMix?) {
        val res = root.resources
        if (today == null && local != null) {
            root.findViewById<TextView>(R.id.homemusic_mix_title).text = local.playlist.name ?: res.getString(R.string.homemusic_mix_title)
            root.findViewById<TextView>(R.id.homemusic_mix_subtitle).text = res.getString(R.string.homemusic_mix_on_phone, local.songs.size, local.total)
            root.findViewById<View>(R.id.homemusic_mix_play).visibility = if (local.songs.isEmpty()) View.GONE else View.VISIBLE
            return
        }
        val mix = today?.mix
        root.findViewById<TextView>(R.id.homemusic_mix_title).text = mix?.title?.takeIf { it.isNotBlank() } ?: res.getString(R.string.homemusic_mix_title)
        root.findViewById<TextView>(R.id.homemusic_mix_subtitle).text = subtitle(root, today)
        root.findViewById<View>(R.id.homemusic_mix_play).visibility = if (mix?.tracks.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun subtitle(root: View, today: HubMixToday?): String {
        val res = root.resources
        val mix = today?.mix
        return when {
            today == null -> res.getString(R.string.homemusic_mix_title)
            mix != null -> listOfNotNull(
                res.getString(R.string.homemusic_mix_title).takeIf { mix.title != null },
                res.getQuantityString(R.plurals.homemusic_mix_songs, mix.total, mix.total),
            ).joinToString(" · ")
            today.building -> res.getString(R.string.homemusic_mix_building)
            today.onboarding -> res.getString(R.string.homemusic_mix_onboarding)
            else -> res.getString(R.string.homemusic_mix_none)
        }
    }

    /** Offline: the mix the phone keeps, on its own page. Online: the Navidrome playlist «Микс дня», or the Hub's pages. */
    private fun openMix(fragment: Fragment, root: View) {
        val activity = fragment.activity as? MainActivity ?: return
        val snapshot = (root.tag as? MixSnapshot) ?: MixSnapshotStore.best()
        val confirmedOnline = CacheUtil.isConnected() && !HomeServerStatus.isForcedOffline() && HomeServerStatus.isOnline()
        if (snapshot != null && !confirmedOnline) {
            // open the cached snapshot without any network
            val playlist = Playlist(snapshot.playlistId, snapshot.title.ifBlank { null }, snapshot.tracks.sumOf { (it.duration ?: 0).toLong() }, snapshot.tracks.firstOrNull()?.coverArtId)
            playlist.songCount = snapshot.tracks.size
            val bundle = Bundle().apply { putParcelable(Constants.PLAYLIST_OBJECT, playlist) }
            runCatching { activity.navController.navigate(R.id.action_homeFragment_to_playlistPageFragment, bundle) }
                .onFailure { Log.w(TAG, "open the mix", it) }
            return
        }
        if (shouldOpenLocally(CacheUtil.isConnected(), HomeServerStatus.isEffectiveOffline())) {
            openLocalMix(fragment, activity)
            return
        }
        val today = root.tag as? HubMixToday
        val mix = today?.mix
        val playlistId = mix?.ndPlaylistId
        if (mix == null || playlistId.isNullOrBlank()) {
            if (snapshot == null) {
                Toast.makeText(activity, R.string.homemusic_mix_unavailable, Toast.LENGTH_SHORT).show()
                return
            }
            val playlist = Playlist(snapshot.playlistId, snapshot.title.ifBlank { null }, snapshot.tracks.sumOf { (it.duration ?: 0).toLong() }, snapshot.tracks.firstOrNull()?.coverArtId)
            playlist.songCount = snapshot.tracks.size
            val bundle = Bundle().apply { putParcelable(Constants.PLAYLIST_OBJECT, playlist) }
            runCatching { activity.navController.navigate(R.id.action_homeFragment_to_playlistPageFragment, bundle) }
                .onFailure { Log.w(TAG, "open the mix", it) }
            return
        }
        HomeMusic.io.execute {
            val found = runCatching {
                App.getSubsonicClientInstance(false).playlistClient.getPlaylist(playlistId).execute().body()?.subsonicResponse?.playlist
            }.getOrNull()
            HomeMusic.main.post {
                if (fragment.view == null) return@post
                if (found == null) {
                    // not in Navidrome yet (the first build is downloading): the mix page of the Hub
                    HubNavigator.open(activity, "/mix/${mix.id}")
                    return@post
                }
                // a plain Playlist: the page keeps it in its arguments
                val playlist = Playlist(found.id, found.name ?: mix.title, found.duration, found.coverArtId).apply { songCount = found.songCount }
                val bundle = Bundle().apply { putParcelable(Constants.PLAYLIST_OBJECT, playlist) }
                runCatching { activity.navController.navigate(R.id.action_homeFragment_to_playlistPageFragment, bundle) }
                    .onFailure { Log.w(TAG, "open the mix", it) }
            }
        }
    }

    /** The kept mix on the playlist page; its songs are the ones on the phone, the page reads them from the cache. */
    private fun openLocalMix(fragment: Fragment, activity: MainActivity) {
        val context = activity.applicationContext
        HomeMusic.io.execute {
            val local = runCatching { MixOffline.localMix(context) }.onFailure { Log.w(TAG, "local mix: ${it.message}") }.getOrNull()
            HomeMusic.main.post {
                if (fragment.view == null) return@post
                if (local == null || local.songs.isEmpty()) {
                    Toast.makeText(activity, R.string.homemusic_mix_not_on_phone, Toast.LENGTH_SHORT).show()
                    return@post
                }
                if (local.songs.size < local.total) {
                    Toast.makeText(activity, activity.getString(R.string.homemusic_mix_partial_toast, local.songs.size, local.total), Toast.LENGTH_SHORT).show()
                }
                val bundle = Bundle().apply { putParcelable(Constants.PLAYLIST_OBJECT, local.playlist) }
                runCatching { activity.navController.navigate(R.id.action_homeFragment_to_playlistPageFragment, bundle) }
                    .onFailure { Log.w(TAG, "open the local mix", it) }
            }
        }
    }

    /** ▶: the whole mix in the app's player, catalog tracks not downloaded yet included (`context mix:<id>`); offline, the songs on the phone. */
    private fun playMix(fragment: Fragment, root: View) {
        val activity = fragment.activity as? MainActivity ?: return
        val local = root.tag as? MixOffline.LocalMix
        val snapshot = (root.tag as? MixSnapshot) ?: MixSnapshotStore.best()
        val confirmedOnline = CacheUtil.isConnected() && !HomeServerStatus.isForcedOffline() && HomeServerStatus.isOnline()
        if (!confirmedOnline) {
            val context = activity.applicationContext
            val localMix = runCatching { MixOffline.localMix(context) }.getOrNull()
            val songs = localMix?.songs.orEmpty()
            if (localMix == null || songs.isEmpty()) {
                Toast.makeText(activity, R.string.homemusic_play_failed, Toast.LENGTH_SHORT).show()
                return
            }
            HubPlayer.playQueue(activity, songs.map { HubTracks.Item().apply { songId = it.id; this.context = mixContext(localMix.mixId) } }, 0, "mix_card")
            return
        }
        if (shouldOpenLocally(CacheUtil.isConnected(), HomeServerStatus.isEffectiveOffline())) {
            val songs = local?.songs.orEmpty()
            if (local == null || songs.isEmpty()) {
                Toast.makeText(activity, R.string.homemusic_play_failed, Toast.LENGTH_SHORT).show()
                return
            }
            HubPlayer.playQueue(activity, songs.map { HubTracks.Item().apply { songId = it.id; context = mixContext(local.mixId) } }, 0, "mix_card")
            return
        }
        val mix = (root.tag as? HubMixToday)?.mix
        val tracks = mix?.tracks.orEmpty()
        if (tracks.isEmpty()) {
            Toast.makeText(activity, R.string.homemusic_play_failed, Toast.LENGTH_SHORT).show()
            return
        }
        HubPlayer.playQueue(activity, tracks.map { it.item("mix:${mix!!.id}") }, 0, "mix_card")
    }

    private fun mixContext(id: Long) = "mix:$id"
}
