package com.eddyizm.tempus.homemusic

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download as MediaDownload
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.eddyizm.tempus.App
import com.eddyizm.tempus.database.AppDatabase
import com.eddyizm.tempus.model.Download
import com.eddyizm.tempus.repository.DownloadRepository
import com.eddyizm.tempus.repository.PlaylistRepository
import com.eddyizm.tempus.service.DownloaderManager
import com.eddyizm.tempus.subsonic.models.Child
import com.eddyizm.tempus.subsonic.models.Playlist
import com.eddyizm.tempus.util.DownloadRepair
import com.eddyizm.tempus.util.DownloadUtil
import com.eddyizm.tempus.util.ExternalAudioFiles
import com.eddyizm.tempus.util.ExternalAudioReader
import com.eddyizm.tempus.util.MappingUtil
import com.eddyizm.tempus.util.FavoriteRegistry
import com.eddyizm.tempus.util.Preferences
import java.util.concurrent.TimeUnit

/**
 * What the phone holds of the mix of the day: the songs of today's mix, downloaded in «Скачанное» while the phone is
 * on an unmetered network and charging, so the mix plays without mobile traffic. When the mix changes, the songs
 * this download brought and nobody touched are removed (see [plan]).
 */
object MixOffline {
    const val PREF_ENABLED = "homemusic_mix_offline"
    private const val PREF_STATE = "homemusic_mix_offline_state"
    private const val WORK_PERIODIC = "homemusic_mix_offline"
    private const val WORK_NOW = "homemusic_mix_offline_now"

    /** The phone keeps at least this much free: no more songs are downloaded below it. */
    const val MIN_FREE_BYTES = 2L * 1024 * 1024 * 1024

    @JvmStatic
    fun enabled(): Boolean = App.getInstance().preferences.getBoolean(PREF_ENABLED, true)

    /**
     * The state between runs: [mixId] — the mix it is about; [owned] — songs this download brought to the phone (only
     * those are ever removed); [tried] — songs of this mix it has already asked for (a song the user removed is not
     * downloaded again); [playlistId], [title] and [songIds] — the mix as the server listed it, in its order, so the
     * phone can show it without the server. Lines written before the last three were not kept: they decode empty.
     */
    data class State(
        val mixId: Long = 0,
        val owned: Set<String> = emptySet(),
        val tried: Set<String> = emptySet(),
        val playlistId: String = "",
        val title: String = "",
        val songIds: List<String> = emptyList(),
    ) {
        fun encode(): String = listOf(
            mixId.toString(),
            owned.joinToString(","),
            tried.joinToString(","),
            playlistId,
            title.replace('\n', ' '),
            songIds.joinToString(","),
        ).joinToString("\n")

        companion object {
            fun decode(text: String?): State {
                val lines = text?.split("\n") ?: return State()
                val id = lines.getOrNull(0)?.toLongOrNull() ?: return State()
                fun line(i: Int) = lines.getOrNull(i).orEmpty()
                fun list(i: Int) = line(i).split(",").filter { it.isNotBlank() }
                return State(id, list(1).toSet(), list(2).toSet(), line(3), line(4), list(5))
            }
        }
    }

    /** The mix as the phone holds it: [songs] are the downloaded ones in the mix's order, [total] how many the mix has. */
    class LocalMix(val mixId: Long, val playlist: Playlist, val songs: List<Child>, val total: Int)

    /** [download] — songs to bring now (in the mix's order); [remove] — songs of the earlier mix to take away; [next] — the state after the removal. */
    class Plan(val download: List<String>, val remove: List<String>, val next: State)

    /**
     * Today's mix [songs] against the [state]: what to download and what to remove. Removed are only the songs this
     * download brought ([State.owned]) that the new mix does not contain and the user has not liked ([liked]);
     * what the user downloaded themselves ([onPhone] before this download) is never owned. Downloaded are the songs
     * of the mix that are not on the phone yet and not asked for before.
     */
    fun plan(state: State, mixId: Long, songs: List<String>, onPhone: Set<String>, liked: Set<String>): Plan {
        val wanted = songs.toSet()
        val remove = state.owned.filter { it !in wanted && it !in liked }
        val kept = state.owned.filter { it in wanted }
        val tried = if (state.mixId == mixId) state.tried else emptySet()
        val download = songs.filter { it !in onPhone && it !in tried }.distinct()
        return Plan(download, remove, State(mixId, kept.toSet(), tried))
    }

    enum class Gate { RUN, DONE, RETRY }

    /**
     * Whether a run goes on now. Off, signed out, the mix in the user's own folder or the forced offline mode end the
     * run for good (the next start brings it back); a metered network asks for a retry later.
     */
    fun runGate(hubEnabled: Boolean, enabled: Boolean, authenticated: Boolean, forcedOffline: Boolean,
                ownFolder: Boolean, metered: Boolean): Gate = when {
        !hubEnabled || !enabled || !authenticated || forcedOffline || ownFolder -> Gate.DONE
        metered -> Gate.RETRY
        else -> Gate.RUN
    }

    /** What leaves the phone with the mix: the songs it brought that nobody liked, and the state after that. */
    class Release(val remove: List<String>, val next: State)

    /**
     * Takes the mix's songs off the phone. A liked song stays and becomes the user's ([State.owned] is emptied). With
     * [rememberRemoved] the removed songs go to [State.tried], so the same mix does not bring them back; without it
     * (the mix is switched off) nothing is remembered and a later mix starts fresh.
     */
    fun release(state: State, liked: Set<String>, rememberRemoved: Boolean): Release {
        val remove = state.owned.filter { it !in liked }
        val tried = if (rememberRemoved) state.tried + remove else emptySet()
        return Release(remove, state.copy(owned = emptySet(), tried = tried))
    }

    /** How the wait for a song's download ended: it arrived, it FAILED on the phone, or the run was interrupted. */
    enum class Outcome { COMPLETED, FAILED, INTERRUPTED }

    /**
     * [state] once the download of [id] ended with [outcome]. A song that did not arrive is not a tried one: it leaves
     * [State.tried] (and [State.owned]), so the next round or run asks for it again.
     */
    fun settle(state: State, id: String, outcome: Outcome): State =
        if (outcome == Outcome.COMPLETED) state else state.copy(owned = state.owned - id, tried = state.tried - id)

    /** [state] without the songs in [failed]: an earlier run may have asked for them and stopped before it saw the failure. */
    fun withoutFailed(state: State, failed: Set<String>): State =
        if (failed.isEmpty()) state else state.copy(owned = state.owned - failed, tried = state.tried - failed)

    /**
     * [state] with the mix's playlist and its order as the server lists it now. Null when [playlistId] is not the
     * playlist of the kept mix, or the list is empty: a manual download of another playlist changes nothing here.
     */
    fun adopt(state: State, playlistId: String, title: String?, songIds: List<String>): State? {
        if (songIds.isEmpty() || state.playlistId != playlistId) return null
        return state.copy(title = title ?: state.title, songIds = songIds)
    }

    /**
     * [state] with the mix of the day the Hub named: its playlist, so a manual download of that playlist is known as
     * the mix. Null while the phone keeps another mix: its songs and tried set belong to that one, the run switches them.
     */
    fun remember(state: State, mixId: Long, playlistId: String, title: String?): State? {
        if (playlistId.isBlank()) return null
        if (state.mixId != 0L && state.mixId != mixId) return null
        return state.copy(mixId = mixId, playlistId = playlistId, title = title ?: state.title)
    }

    /** Stores the playlist and order of the kept mix after a manual download of it (see [adopt]). */
    @JvmStatic
    fun adoptPlaylist(playlistId: String, title: String?, songIds: List<String>) {
        adopt(load(), playlistId, title, songIds)?.let { save(it) }
    }

    /** Stores the mix of the day as the Hub gives it (see [remember]). */
    @JvmStatic
    fun rememberToday(mix: HubMix) {
        remember(load(), mix.id, mix.ndPlaylistId.orEmpty(), mix.title)?.let { save(it) }
    }

    /** Whether [playlistId] is the playlist of the kept mix: its own run brings it, opening it starts no download. */
    @JvmStatic
    fun isMixPlaylist(playlistId: String?): Boolean = !playlistId.isNullOrBlank() && playlistId == load().playlistId

    /** Takes the mix off the phone now (see [release]). Blocking: the database and the download store. */
    fun clearOnPhone(context: Context, rememberRemoved: Boolean) {
        synchronized(MixOfflineWorker.LOCK) {
            val state = load()
            FavoriteRegistry.setSnapshotFile(HubPlays.favoritesSnapshotFile())
            // The starred list is only a local fallback: it lacks catalog favorites and must not
            // replace the shared snapshot on disk as the authoritative one.
            val starred = if (!FavoriteRegistry.isSnapshotLoaded()) {
                runCatching {
                    val response = App.getSubsonicClientInstance(false).getAlbumSongListClient().getStarred2().execute()
                    if (response.isSuccessful) {
                        response.body()?.subsonicResponse?.starred2?.songs.orEmpty().map { it.id }.toSet()
                    } else {
                        emptySet()
                    }
                }.getOrDefault(emptySet())
            } else {
                emptySet()
            }
            val downloads = MappingUtil.getCachedDownloads()
            val liked = state.owned.filter { id ->
                // Without a snapshot file (offline) the download's own starred flag keeps a liked
                // song from being removed from the mix.
                FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, id, id in starred || downloads[id]?.starred != null)
            }.toSet()
            val release = release(state, liked, rememberRemoved)
            removeSongs(DownloadUtil.getDownloadTracker(context), release.remove)
            save(release.next)
        }
    }

    /** Removes the downloads [ids] from the phone. Blocking: the database. */
    fun removeSongs(tracker: DownloaderManager, ids: List<String>) {
        val repository = DownloadRepository()
        for (id in ids) {
            val download = repository.getDownload(id) ?: continue
            tracker.remove(MappingUtil.mapDownload(download), download)
        }
    }

    /** One more song fits: [freeBytes] left on the phone stay above [MIN_FREE_BYTES] after [songBytes]. */
    fun fits(freeBytes: Long, songBytes: Long): Boolean = freeBytes - songBytes >= MIN_FREE_BYTES

    fun load(): State = State.decode(App.getInstance().preferences.getString(PREF_STATE, null))

    fun save(state: State) {
        App.getInstance().preferences.edit().putString(PREF_STATE, state.encode()).apply()
    }

    /**
     * Whether a song of the mix is on the phone, from the signals that say so: [tracker] — the app's download store
     * has it; [downloadUri] — the song's download row names the file it was written to; [folder] — a file of the
     * user's own folder matches the song. Any one of the three is enough: with a folder of the user's own the store
     * never learns of a download, and a file the app did not write has no row at all.
     */
    fun isOnPhone(tracker: Boolean, downloadUri: String?, folder: Boolean): Boolean =
        tracker || !downloadUri.isNullOrBlank() || folder

    /**
     * The mix the phone keeps: its songs that are on the phone, in the mix's order; null when no mix is kept.
     * The order is the index of the run, extended by the cached playlist; songs downloaded from the playlist by hand
     * join it too. A song is on the phone by any of the signals of [isOnPhone]. Blocking: the database and the index
     * of the user's folder.
     */
    fun localMix(context: Context): LocalMix? {
        val state = load()
        if (state.playlistId.isBlank()) return null
        val tracker = DownloadUtil.getDownloadTracker(context)
        val repository = DownloadRepository()
        val downloads = repository.allDownloads
        val rows = downloads.associateBy { it.id }
        val cachedSongs = AppDatabase.getInstance().playlistSongDao().getSongsForPlaylistSync(state.playlistId)
            .map { cachedSong ->
                Child(cachedSong.id).apply {
                    title = cachedSong.title
                    artist = cachedSong.artist
                    album = cachedSong.album
                    track = cachedSong.track
                    coverArtId = cachedSong.coverArtId
                    duration = cachedSong.duration
                    albumId = cachedSong.albumId
                    artistId = cachedSong.artistId
                }
            }
        val cachedById = cachedSongs.associateBy { it.id }
        val cached = cachedSongs.map { it.id }
        val ownFolder = Preferences.getDownloadDirectoryUri() != null
        // one folder lookup per song, and none at all without a folder of the user's own
        val inFolder = HashMap<String, Boolean>()
        fun folderHolds(id: String): Boolean = inFolder.getOrPut(id) {
            if (!ownFolder) return@getOrPut false
            val known = rows[id] ?: cachedById[id] ?: return@getOrPut false
            ExternalAudioReader.getUri(known) != null
        }
        fun held(id: String): Boolean = isOnPhone(tracker.isDownloaded(id), rows[id]?.downloadUri, folderHolds(id))
        fun heldSong(id: String): Child? = if (held(id)) rows[id] ?: cachedById[id] ?: Child(id) else null

        val byHand = downloads.filter { it.playlistId == state.playlistId && held(it.id) }
        // Only songs that belong to today's mix count: stale downloads of the same playlist from previous days
        // (accumulated in the download table) must not inflate the mix the card and the player use.
        val result = localMix(state, cached, byHand) { id -> heldSong(id) }

        val trackerDownloaded = cached.count { tracker.isDownloaded(it) }
        val roomDownloads = cached.count { tracker.isDownloaded(it) && rows[it] != null }
        val states = downloads.groupingBy { it.downloadState }.eachCount().toSortedMap()
        // [DownloadRepository.allDownloads] lists only the finished rows, and a row still queued or failed is the
        // difference between a download whose file never arrived and one that was never written down at all: the
        // mix's songs without a finished row are read one by one (normally none, so this costs nothing).
        val withoutFinishedRow = cached.filter { rows[it] == null }
        val unfinished = withoutFinishedRow.mapNotNull { id -> repository.getDownload(id) }
        Log.d(
            "MixOffline",
            "localMix mixId=${state.mixId}, playlistId=${state.playlistId}, stateSongIds=${state.songIds.size}, " +
                "owned=${state.owned.size}, cached=${cached.size}, byHand=${byHand.size}, " +
                "songs=${result?.songs?.size}, total=${result?.total}, " +
                "allDownloads=${downloads.size}, downloadsWithUri=${downloads.count { !it.downloadUri.isNullOrBlank() }}, " +
                "downloadStates=$states, mixRows=${downloads.count { it.playlistId == state.playlistId }}, " +
                "mixRowsWithUri=${downloads.count { it.playlistId == state.playlistId && !it.downloadUri.isNullOrBlank() }}, " +
                "unfinishedRows=${unfinished.size}, unfinishedStates=${unfinished.groupingBy { it.downloadState }.eachCount().toSortedMap()}, " +
                "unfinishedWithUri=${unfinished.count { !it.downloadUri.isNullOrBlank() }}, " +
                "noRowAtAll=${withoutFinishedRow.size - unfinished.size}, " +
                "trackerDownloaded=$trackerDownloaded, roomDownloads=$roomDownloads, " +
                "roomUri=${cached.count { !rows[it]?.downloadUri.isNullOrBlank() }}, " +
                "folderFiles=${if (ownFolder) folderFileCount(context) else 0}, " +
                "folderFound=${cached.count { folderHolds(it) }}",
        )
        if (ownFolder) {
            val safWithoutRows = cachedSongs.filter { folderHolds(it.id) && rows[it.id] == null }.map { it.id }
            if (safWithoutRows.isNotEmpty()) {
                Log.d("MixOffline", "localMix SAF files without Room rows: ${safWithoutRows.joinToString()}")
            }
        }
        return result
    }

    /** How many files the user's folder holds now; 0 without one. Blocking: the folder (a diagnostic). */
    private fun folderFileCount(context: Context): Int {
        val uri = Preferences.getDownloadDirectoryUri() ?: return 0
        return runCatching {
            DocumentFile.fromTreeUri(context, Uri.parse(uri))?.let { ExternalAudioFiles.files(it).size } ?: 0
        }.getOrDefault(0)
    }

    /** [state] with the songs [onPhone] gives, in the order of [State.songIds]; a song it does not give is left out. */
    fun assemble(state: State, onPhone: (String) -> Child?): LocalMix? = assembleMix(state, emptyList(), emptyList(), onPhone)

    /**
     * The mix from [state]: its order ([State.songIds], then the [cachedIds] it lacks) with the songs [onPhone] gives;
     * the [byHand] songs on the phone that the order does not list come last. Null without a playlist or any song.
     */
    fun assembleMix(state: State, cachedIds: List<String>, byHand: List<Child>, onPhone: (String) -> Child?): LocalMix? {
        if (state.playlistId.isBlank()) return null
        val order = (state.songIds + cachedIds).distinct()
        val extra = byHand.filter { it.id !in order }.distinctBy { it.id }
        if (order.isEmpty() && extra.isEmpty()) return null
        val songs: List<Child> = order.mapNotNull(onPhone) + extra
        val playlist = Playlist(
            state.playlistId,
            state.title.ifBlank { null },
            songs.sumOf { it.duration?.toLong() ?: 0L },
            songs.firstOrNull()?.coverArtId,
        )
        playlist.songCount = songs.size
        return LocalMix(state.mixId, playlist, songs, maxOf(order.size, songs.size))
    }

    /**
     * The mix the phone keeps, restricted to the songs of the current mix: [byHand] downloads that are not part of
     * [state.songIds] or [cachedIds] (stale downloads of the same playlist from previous days) are dropped, so they
     * neither join the songs nor inflate the total. Pure: no database or network access.
     */
    @JvmStatic
    fun localMix(state: State, cachedIds: List<String>, byHand: List<Child>, onPhone: (String) -> Child?): LocalMix? {
        val known = (state.songIds + cachedIds).distinct().toSet()
        val filteredByHand = byHand.filter { it.id in known }
        return assembleMix(state, cachedIds, filteredByHand, onPhone)
    }

    /** Alias kept for callers/tests that name the filtered assembly differently. */
    @JvmStatic
    fun assembleLocalMix(state: State, cachedIds: List<String>, byHand: List<Child>, onPhone: (String) -> Child?): LocalMix? =
        localMix(state, cachedIds, byHand, onPhone)

    /** Songs of the mix on the phone and the space they take (for the settings screen). Blocking: the database. */
    fun held(): Pair<Int, Long> {
        val repository = DownloadRepository()
        val songs = load().owned.mapNotNull { repository.getDownload(it) }
        return songs.size to songs.sumOf { it.size ?: 0L }
    }

    /** The periodic job and, at once, one run for today's mix (it waits for the unmetered network and the charger). */
    @JvmStatic
    fun schedule(context: Context) {
        val work = WorkManager.getInstance(context)
        if (!enabled()) {
            work.cancelUniqueWork(WORK_PERIODIC)
            work.cancelUniqueWork(WORK_NOW)
            return
        }
        val periodic = PeriodicWorkRequestBuilder<MixOfflineWorker>(6, TimeUnit.HOURS).setConstraints(constraints()).build()
        work.enqueueUniquePeriodicWork(WORK_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, periodic)
        val now = OneTimeWorkRequestBuilder<MixOfflineWorker>().setConstraints(constraints()).build()
        work.enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.KEEP, now)
    }

    /** Stops the periodic job and a run that waits or goes on, at once (the mix is switched off). */
    @JvmStatic
    fun cancel(context: Context) {
        val work = WorkManager.getInstance(context)
        work.cancelUniqueWork(WORK_PERIODIC)
        work.cancelUniqueWork(WORK_NOW)
    }

    /** A run for today's mix now, in place of one that waits. The constraints still hold it for the charger and Wi-Fi. */
    @JvmStatic
    fun refreshNow(context: Context) {
        val now = OneTimeWorkRequestBuilder<MixOfflineWorker>().setConstraints(constraints()).build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.REPLACE, now)
    }

    /** A run is waiting for its constraints or going on now. Blocking: the work store. */
    fun running(context: Context): Boolean {
        val work = WorkManager.getInstance(context)
        return listOf(WORK_PERIODIC, WORK_NOW).any { name ->
            work.getWorkInfosForUniqueWork(name).get().any { it.state == WorkInfo.State.RUNNING }
        }
    }

    /** Calls [onChange] each time a run is queued, starts or ends, while [owner] is alive. */
    fun observeRuns(context: Context, owner: LifecycleOwner, onChange: () -> Unit) {
        val work = WorkManager.getInstance(context)
        listOf(WORK_PERIODIC, WORK_NOW).forEach { name ->
            work.getWorkInfosForUniqueWorkLiveData(name).observe(owner) { onChange() }
        }
    }

    /** Never on a metered network: the system holds the job until an unmetered one. */
    private fun constraints() = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.UNMETERED)
        .setRequiresCharging(true)
        .build()
}

/** Brings today's mix to the phone one song at a time, so a switch to mobile data costs at most the song under way. */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class MixOfflineWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        when (MixOffline.runGate(
            hubEnabled = HubConfig.isEnabled(),
            enabled = MixOffline.enabled(),
            authenticated = DownloadRepair.isUserAuthenticated(),
            // no request goes out during the forced offline mode, and no retry is queued for it
            forcedOffline = HomeServerStatus.isForcedOffline(),
            ownFolder = Preferences.getDownloadDirectoryUri() != null, // downloads go to a folder of the user's own
            metered = HomeTraffic.isMetered(),
        )) {
            MixOffline.Gate.DONE -> return Result.success()
            MixOffline.Gate.RETRY -> return Result.retry()
            MixOffline.Gate.RUN -> Unit
        }
        return try {
            // the periodic job and the run at the app start may meet: one at a time, the second finds nothing left
            synchronized(LOCK) { run() }
        } catch (e: Exception) {
            Log.d(TAG, "mix download: ${e.message}")
            Result.retry()
        }
    }

    private fun run(): Result {
        val mix = HubClient.mixToday().mix ?: return Result.success()
        val playlistId = mix.ndPlaylistId?.takeIf { it.isNotBlank() } ?: return Result.success()
        val client = App.getSubsonicClientInstance(false)
        val playlist = client.playlistClient.getPlaylist(playlistId).execute().body()?.subsonicResponse?.playlist
            ?: return Result.success()
        val songs = playlist.entries.orEmpty().filter { !HubTracks.isHub(it.id) }
        if (songs.isEmpty()) return Result.success() // not built yet: the old mix stays until the new one is there
        // Without the likes nothing is removed: a liked song must stay.
        val liked = client.albumSongListClient.getStarred2().execute().body()?.subsonicResponse?.starred2?.songs
            ?.map { it.id }?.toSet() ?: return Result.retry()

        val tracker = DownloadUtil.getDownloadTracker(applicationContext)
        val stored = MixOffline.load()
        val failedBefore = stored.tried.filterTo(HashSet()) { tracker.getDownloadState(it) == MediaDownload.STATE_FAILED }
        val state = MixOffline.withoutFailed(stored, failedBefore)
        val ids = songs.map { it.id }
        val onPhone = (ids + state.owned).filter { tracker.isDownloaded(it) }.toSet()
        val plan = MixOffline.plan(state, mix.id, ids, onPhone, liked)
        Log.i(TAG, "mix ${mix.id}: download ${plan.download.size}, remove ${plan.remove.size}, kept ${plan.next.owned.size}")

        PlaylistRepository().cachePlaylistForOffline(playlist)
        MixOffline.removeSongs(tracker, plan.remove)
        var current = plan.next.copy(playlistId = playlistId, title = mix.title.orEmpty(), songIds = ids)
        MixOffline.save(current)

        val byId = songs.associateBy { it.id }
        val dir = applicationContext.getExternalFilesDir(null) ?: applicationContext.filesDir
        var pending: List<String> = plan.download
        for (round in 0..RETRY_ROUNDS) {
            val failed = mutableListOf<String>()
            for (id in pending) {
                val song = byId[id] ?: continue
                if (isStopped || HomeTraffic.isMetered()) return Result.retry()
                if (tracker.isRequested(id)) continue
                if (!MixOffline.fits(dir.usableSpace, song.size ?: 0L)) {
                    Log.i(TAG, "mix: no room left")
                    return Result.success()
                }
                current = current.copy(owned = current.owned + id, tried = current.tried + id)
                MixOffline.save(current)
                if (!tracker.download(MappingUtil.mapDownload(song), Download(song), true)) return Result.retry()
                val outcome = await(tracker, id)
                if (outcome == MixOffline.Outcome.INTERRUPTED) {
                    // switched to mobile data (or stopped) under way: take the half-loaded song back, the next run goes on
                    DownloadRepository().getDownload(id)?.let { tracker.remove(MappingUtil.mapDownload(it), it) }
                    MixOffline.save(MixOffline.settle(current, id, outcome))
                    return Result.retry()
                }
                // a FAILED song is not tried: it is asked for again in the next round, or by the next run
                current = MixOffline.settle(current, id, outcome)
                MixOffline.save(current)
                if (outcome == MixOffline.Outcome.FAILED) failed += id
            }
            if (failed.isEmpty() || round == RETRY_ROUNDS) break
            Log.i(TAG, "mix: ${failed.size} song(s) failed, next round in ${RETRY_WAIT_MS / 1000} s")
            if (!pause(RETRY_WAIT_MS)) return Result.retry()
            pending = failed
        }
        return Result.success()
    }

    /** Waits for the download of [id] to end: it arrived, it FAILED, or the wait was cut short (stopped, metered, timeout). */
    private fun await(tracker: DownloaderManager, id: String): MixOffline.Outcome {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            when (tracker.getDownloadState(id)) {
                MediaDownload.STATE_COMPLETED -> return MixOffline.Outcome.COMPLETED
                MediaDownload.STATE_FAILED -> return MixOffline.Outcome.FAILED
            }
            if (isStopped || HomeTraffic.isMetered()) return MixOffline.Outcome.INTERRUPTED
            Thread.sleep(1000)
        }
        return MixOffline.Outcome.INTERRUPTED
    }

    /** Waits [ms] before the next round; false when the work was stopped or the network became metered meanwhile. */
    private fun pause(ms: Long): Boolean {
        val deadline = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < deadline) {
            if (isStopped || HomeTraffic.isMetered()) return false
            Thread.sleep(1000)
        }
        return true
    }

    companion object {
        internal val LOCK = Any()
        private const val TAG = "MixOffline"
        const val TIMEOUT_MS = 5 * 60 * 1000L
        /** Songs that FAILED are asked for again this many times, with [RETRY_WAIT_MS] between the rounds. */
        const val RETRY_ROUNDS = 2
        const val RETRY_WAIT_MS = 30_000L
    }
}
