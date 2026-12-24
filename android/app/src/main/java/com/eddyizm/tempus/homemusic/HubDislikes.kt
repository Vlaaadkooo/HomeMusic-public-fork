package com.eddyizm.tempus.homemusic

import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.ImageButton
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerControlView
import com.eddyizm.tempus.App
import com.eddyizm.tempus.R
import com.eddyizm.tempus.subsonic.models.Child
import com.eddyizm.tempus.subsonic.utils.CacheUtil
import com.eddyizm.tempus.ui.activity.MainActivity
import com.eddyizm.tempus.util.Constants
import com.eddyizm.tempus.util.FavoriteRegistry
import com.eddyizm.tempus.util.Preferences
import com.google.android.material.color.MaterialColors
import com.google.gson.Gson
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.MoreExecutors
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Supplier

/** The marks an outbox carries: the newest event of a track wins. */
internal fun dislikedMarksOf(events: List<PlayEvent>): Map<String, Long> {
    val disliked = HashMap<String, Long>()
    for (event in events) {
        if (event.rejected != null) continue
        val target = event.ref?.let { HubTracks.ID_PREFIX + it } ?: event.ndSongId ?: continue
        val at = parseHubTime(event.ts)
        val known = disliked[target]
        if (known != null && at < known) continue
        when (event.kind) {
            PlayEvent.DISLIKE -> disliked[target] = at
            PlayEvent.UNDISLIKE -> disliked.remove(target)
        }
    }
    return disliked
}

internal fun dislikedIdsOf(events: List<PlayEvent>): Set<String> = dislikedMarksOf(events).keys

/** Converts the Hub's rows into local marks: both ids of a track stay together, newest created_at wins on merge. */
internal fun dislikeMarksOf(dislikes: List<DislikeOut>): List<DislikeMark> = dislikes.mapNotNull { dislike ->
    val targets = LinkedHashSet<String>()
    dislike.ref?.trim()?.takeIf { it.isNotEmpty() }?.let { targets.add(HubTracks.ID_PREFIX + it) }
    dislike.ndSongId?.trim()?.takeIf { it.isNotEmpty() }?.let(targets::add)
    if (targets.isEmpty()) null else DislikeMark(targets, parseHubTime(dislike.createdAt))
}

/**
 * «Не нравится» (MIXES.md 3.2) in the track menu and the player, for a library song and a catalog track: the Hub
 * keeps it out of mixes and «Моя волна» (`POST /api/dislikes`), the track playing now is skipped, and the snackbar
 * takes it back (`DELETE`). Offline the mark goes with the listening events ([HubPlays]: `dislike`/`undislike`).
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
object HubDislikes {
    private const val TAG = "HubDislikes"

    // a file of the phone (ExternalAudioMatch.localId): the Hub has no track for it
    private const val LOCAL_ID_PREFIX = "local:"

    // a mark and its undo reach the Hub in the order they were made
    private val serial = Executors.newSingleThreadExecutor()

    private val changeListeners = CopyOnWriteArraySet<Runnable>()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    // titles/artists of songs disliked in this process, until the next server sync brings fresh rows
    private val knownSongs = ConcurrentHashMap<String, Child>()

    // the last rows of GET /api/dislikes, for the titles/artists they carry
    @Volatile
    private var serverRows: List<DislikeOut> = emptyList()
    @Volatile
    private var serverRowsLoadRequestedAccount: String? = null

    private val rowsStore by lazy { DislikeRowsStore(File(App.getContext().filesDir, "homemusic_dislike_rows.json")) }

    private fun persistedRows(account: String?): List<DislikeOut> {
        if (account == null) return emptyList()
        return try { rowsStore.load(account) } catch (e: Exception) { emptyList() }
    }

    private fun ensureRowsLoadedAsync(account: String?) {
        if (account == null) return
        if (serverRows.isNotEmpty() || serverRowsLoadRequestedAccount == account) return
        serverRowsLoadRequestedAccount = account
        HomeMusic.io.execute {
            val rows = persistedRows(account)
            if (rows.isEmpty()) return@execute
            HomeMusic.main.post {
                if (boundAccount() == account && serverRows.isEmpty()) {
                    serverRows = rows
                    notifyChanged()
                }
            }
        }
    }

    // a mark taken back locally; a sync that started before its DELETE must not bring it back
    private val removedAt = ConcurrentHashMap<String, Long>()
    private const val REMOVED_TTL_MS = 120_000L

    @JvmStatic
    fun addChangeListener(listener: Runnable) {
        changeListeners.add(listener)
    }

    @JvmStatic
    fun removeChangeListener(listener: Runnable) {
        changeListeners.remove(listener)
    }

    private fun notifyChanged() {
        mainHandler.post {
            changeListeners.forEach { listener ->
                runCatching { listener.run() }.onFailure { e -> Log.w(TAG, "listener: ${e.message}") }
            }
        }
    }

    internal fun songOf(item: MediaItem?): Child? {
        if (item == null) return null
        val id = item.mediaId
        if (id.isBlank()) return null
        val extras = item.mediaMetadata.extras
        val type = extras?.getString("type")
        if (type == Constants.MEDIA_TYPE_RADIO || type == Constants.MEDIA_TYPE_PODCAST) return null
        val title = item.mediaMetadata.title?.toString() ?: extras?.getString("title")
        val artist = item.mediaMetadata.artist?.toString() ?: extras?.getString("artist")
        return Child(id = id, title = title, artist = artist, type = type)
    }

    @JvmStatic
    fun applies(song: Child?): Boolean = HubConfig.isEnabled() && song != null && song.id.isNotEmpty() &&
        // a file of the phone (ExternalAudioMatch.localId) has no Hub track: a dislike of it would be lost
        !song.id.startsWith(LOCAL_ID_PREFIX) &&
        song.type != Constants.MEDIA_TYPE_PODCAST && song.type != Constants.MEDIA_TYPE_RADIO

    /** The «Не нравится» row of the track menu. */
    @JvmStatic
    fun bindSheetRow(row: View?, song: Child, dismiss: Runnable) {
        row ?: return
        if (!applies(song)) {
            row.visibility = View.GONE
            return
        }
        row.visibility = View.VISIBLE
        row.setOnClickListener {
            val activity = activityOf(it.context)
            dismiss.run()
            if (activity != null) dislike(activity, song)
        }
    }

    /**
     * The 👎 next to ♥ in the expanded player. The button is static in every player layout, so a cold start
     * without a live media item cannot lose it; here it is only bound to the song shown.
     */
    @JvmStatic
    @JvmOverloads
    fun bindPlayer(root: View, song: Child?, player: Supplier<Player?>? = null) {
        val enabled = HubConfig.isEnabled()
        Log.d(
            TAG,
            "bindPlayer enabled=$enabled, root=${root.javaClass.simpleName}, song=${song?.id}, type=${song?.type}",
        )
        if (!enabled) return
        val button = root.findViewById<ImageButton>(R.id.homemusic_player_dislike)
        if (button == null) {
            // the static button is missing from this player layout: report where the old fallback would have failed
            val favorite = root.findViewById<View>(R.id.button_favorite)
            if (favorite == null) {
                Log.d(TAG, "addPlayerButton: favorite == null")
            } else if (favorite.parent !is androidx.constraintlayout.widget.ConstraintLayout) {
                Log.d(TAG, "addPlayerButton: parent as? ConstraintLayout == null")
            }
            Log.d(TAG, "bindPlayer: homemusic_player_dislike == null")
            return
        }
        val visible = applies(song)
        button.visibility = if (visible) View.VISIBLE else View.GONE
        val mediaId = song?.id
        val disliked = visible && mediaId != null && isDisliked(mediaId)
        val resolvedIds = mediaId?.let { id ->
            try { dislikeMarkTargets(marksStore, id) } catch (e: Exception) { emptySet() }
        }.orEmpty()
        val liked = song != null && FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, song.id, song.starred != null)
        showDisliked(button, disliked)
        Log.d(
            TAG,
            "bindPlayer rebind mediaId=$mediaId resolvedIds=$resolvedIds liked=$liked disliked=$disliked " +
                "visibility=${button.visibility}",
        )
        val playerSupplier = player ?: (root as? PlayerControlView
            ?: root.findViewById<PlayerControlView>(R.id.now_playing_media_controller_view))
            ?.let { view -> Supplier { view.player } }
        button.setOnClickListener {
            val activity = activityOf(it.context)
            if (activity == null) Log.d(TAG, "player click: activityOf == null")
            val item = playerSupplier?.get()?.currentMediaItem
            val currentSong = songOf(item)
            val clickMediaId = item?.mediaId ?: currentSong?.id
            val clickResolvedIds = clickMediaId?.let { id ->
                try { dislikeMarkTargets(marksStore, id) } catch (e: Exception) { emptySet() }
            }.orEmpty()
            val clickLiked = currentSong != null &&
                FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, currentSong.id, currentSong.starred != null)
            val clickDisliked = currentSong != null && isDisliked(currentSong.id)
            Log.d(
                TAG,
                "player click mediaId=$clickMediaId resolvedIds=$clickResolvedIds " +
                    "liked=$clickLiked disliked=$clickDisliked",
            )
            if (currentSong != null) {
                toggleFromPlayer(HubPlays.contextOf(currentSong.id), currentSong) {
                    if (activity != null) skipIfPlaying(activity, currentSong.id)
                }
            }
        }
    }

    /** The mark of an offline dislike survives a restart: the player reads it back from the marks file. */
    private fun showDisliked(button: ImageButton, disliked: Boolean) {
        button.isActivated = disliked
        if (Preferences.PLAYER_SKIN_YANDEX == Preferences.getPlayerSkin()) {
            button.imageTintList = ColorStateList.valueOf(if (disliked) 0xFFFFE200.toInt() else 0xB3FFFFFF.toInt())
            return
        }
        val attr = if (disliked) com.google.android.material.R.attr.colorPrimary
        else com.google.android.material.R.attr.colorOnSurface
        button.imageTintList = ColorStateList.valueOf(MaterialColors.getColor(button, attr))
    }

    // --- the marks themselves -----------------------------------------------------------------

    private const val SYNC_PREFS = "homemusic_dislikes"
    private const val PREF_ACCOUNT = "bound_account"

    // App.getInstance() may be a bare App without a base context; getContext() is the application
    private val marksStore by lazy {
        DislikeMarkStore(File(App.getContext().filesDir, "homemusic_dislike_marks.json"))
    }

    private fun syncPrefs() = App.getContext().getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)

    /** The server/account the local marks belong to; a change clears the old account's marks. */
    internal fun boundAccount(): String? = boundAccount(
        HubConfig.selectedMusicServer() ?: Preferences.getServer(),
        Preferences.getUser(),
        HubConfig.remoteUrl(),
    )

    /** Pure form, so the account key is testable without Android state. */
    internal fun boundAccount(server: String?, user: String?, hub: String?): String? {
        val stableServer = server?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val accountUser = user?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return "$stableServer\n$accountUser\n${hub?.trim().orEmpty()}"
    }

    /** The durable marks, newest first. */
    @JvmStatic
    fun marks(): List<DislikeMark> {
        ensureMarks()
        return try {
            marksStore.entries().sortedByDescending { it.createdAt }
        } catch (e: Exception) {
            Log.w(TAG, "read dislike entries: ${e.message}")
            emptyList()
        }
    }

    /** Rows of the «Не нравятся» screen: every durable mark with the title/artist known for it. */
    @JvmStatic
    fun dislikedTracks(): List<Child> {
        val entries = marks()
        val known = HashMap<String, Child>()
        known.putAll(knownSongs)
        for (mark in entries) {
            for (target in mark.targets) {
                if (known.containsKey(target)) continue
                if (HubTracks.isHub(target)) {
                    val song = HubTracks.song(target)
                    if (!song.title.isNullOrBlank() || !song.artist.isNullOrBlank()) known[target] = song
                }
                if (!known.containsKey(target)) {
                    val cached = localTrackMetadata(target)
                    if (cached != null) known[target] = cached
                }
            }
        }
        val rows = serverRows
        if (rows.isEmpty()) {
            ensureRowsLoadedAsync(boundAccount())
        }
        val resolvedRows = if (serverRows.isNotEmpty()) serverRows else persistedRows(boundAccount())
        if (serverRows.isEmpty() && resolvedRows.isNotEmpty()) serverRows = resolvedRows
        // Enrich server rows without title/artist from the Hub catalog or the local cache.
        val missingMetadata = resolvedRows.filter { it.title.isNullOrBlank() && it.artist.isNullOrBlank() }
        if (missingMetadata.isNotEmpty()) {
            Log.d(TAG, "dislikedTracks: rows without metadata=${missingMetadata.size} ids=${missingMetadata.map { it.ndSongId ?: it.ref }}")
        }
        for (row in resolvedRows) {
            val targets = listOfNotNull(
                row.ref?.trim()?.takeIf { it.isNotEmpty() }?.let { HubTracks.ID_PREFIX + it },
                row.ndSongId?.trim()?.takeIf { it.isNotEmpty() },
            )
            for (target in targets) {
                if (known.containsKey(target)) continue
                if (HubTracks.isHub(target)) {
                    val song = HubTracks.song(target)
                    if (!song.title.isNullOrBlank() || !song.artist.isNullOrBlank()) known[target] = song
                }
                if (!known.containsKey(target)) {
                    val cached = localTrackMetadata(target)
                    if (cached != null) known[target] = cached
                }
            }
        }
        val blocked = activeRemovals() + pendingUndislikes()
        val result = dislikedSongsOf(entries, resolvedRows, known, blocked)
        Log.d(TAG, "dislikedTracks: account=${boundAccount()} marks=${entries.size} rows=${resolvedRows.size} blocked=${blocked.size} result=${result.size}")
        return result
    }

    /** Fallback metadata for a track from the local download cache (Room). */
    internal fun localTrackMetadata(id: String): Child? {
        return try {
            val download = com.eddyizm.tempus.database.AppDatabase.getInstance().downloadDao().getOne(id)
            if (download != null && (!download.title.isNullOrBlank() || !download.artist.isNullOrBlank())) download else null
        } catch (e: Exception) {
            Log.w(TAG, "local track metadata: ${e.message}")
            null
        }
    }

    /** Fetches the account's marks from the Hub now (the list screen is opened); errors are ignored. */
    @JvmStatic
    fun refresh() {
        if (!HubConfig.isEnabled()) return
        val account = boundAccount() ?: return
        if (HomeServerStatus.isForcedOffline()) return
        syncAccount(account)
    }

    /** Takes a mark back from the list: forgets it locally and sends the undo now or with the outbox. */
    @JvmStatic
    fun undislike(song: Child) {
        if (song.id.isBlank()) return
        setDisliked(HubPlays.contextOf(song.id), song, false)
    }

    // bumped by clearMarks(): an in-flight fetch of the previous account must not write its marks back
    @Volatile
    private var marksGeneration = 0

    // The outbox [HubPlays] keeps its events only until the Hub has them: it delivers a mark, it does not hold it.
    private val outboxFile: File get() = File(App.getContext().filesDir, "homemusic_play_events.json")

    @Volatile
    private var marksLoaded = false

    @JvmStatic
    fun isDisliked(id: String): Boolean = marks().any { id in it.targets }

    /** All media ids currently marked as disliked (flattened mark targets). */
    @JvmStatic
    fun dislikedIds(): Set<String> = marks().flatMap { it.targets }.toSet()

    @Synchronized
    private fun ensureMarks() {
        if (marksLoaded) return
        marksLoaded = true
        try {
            // an unsent dislike of an older build: it becomes a mark before the outbox delivers and drops the event
            val pending = dislikedMarksOf(PlayEventStore(outboxFile).head(Int.MAX_VALUE))
            for ((id, at) in pending) {
                marksStore.set(id, true, at)
            }
        } catch (e: Exception) {
            Log.w(TAG, "read pending dislikes: ${e.message}")
        }
        val count = try { marksStore.all().size } catch (e: Exception) {
            Log.w(TAG, "read dislike marks: ${e.message}")
            0
        }
        Log.d(TAG, "marks loaded: $count disliked")
    }

    @Synchronized
    private fun remember(id: String, disliked: Boolean) {
        ensureMarks()
        if (disliked) {
            val existing = try {
                dislikeMarkTargets(marksStore, id)
            } catch (e: Exception) {
                Log.w(TAG, "read dislike mark: ${e.message}")
                emptySet()
            }
            val targets = (existing + id).filter { it.isNotBlank() }.toSet()
            val aliases = targets.toMutableSet()
            for (row in serverRows) {
                val rowTargets = listOfNotNull(
                    row.ref?.trim()?.takeIf { it.isNotEmpty() }?.let { HubTracks.ID_PREFIX + it },
                    row.ndSongId?.trim()?.takeIf { it.isNotEmpty() },
                )
                if (rowTargets.any { it in targets }) aliases.addAll(rowTargets)
            }
            aliases.forEach { removedAt.remove(it) }
            // before the tap returns: a flush of the outbox or a restart right after it cannot lose the mark
            try {
                marksStore.set(id, true, System.currentTimeMillis())
            } catch (e: Exception) {
                Log.w(TAG, "write dislike mark: ${e.message}")
            }
        } else {
            // a mark can name both a catalog ref and a Navidrome id: the whole mark goes
            val targets = try {
                removeDislikeMark(marksStore, id)
            } catch (e: Exception) {
                Log.w(TAG, "write dislike mark: ${e.message}")
                setOf(id)
            }
            val now = System.currentTimeMillis()
            targets.forEach { removedAt[it] = now }
        }
        notifyChanged()
    }

    // --- syncing with the Hub on login / account change ---------------------------------------

    /** Sign-in / binding changed: clear another account's marks and fetch this one's in the background. */
    @JvmStatic
    fun onAuthenticated() {
        if (!HubConfig.isEnabled()) return
        val account = boundAccount() ?: return
        val previous = try { syncPrefs().getString(PREF_ACCOUNT, null) } catch (e: Exception) { null }
        if (previous != null && previous != account && !sameAccount(previous, account)) clearMarks()
        try { syncPrefs().edit().putString(PREF_ACCOUNT, account).apply() } catch (e: Exception) {
            Log.w(TAG, "write dislike account: ${e.message}")
        }
        syncAccount(account)
    }

    /** A settings change of the Hub address or the bound account is noticed on the next start. */
    @JvmStatic
    fun onStart() {
        if (!HubConfig.isEnabled()) return
        val account = boundAccount() ?: return
        val previous = try { syncPrefs().getString(PREF_ACCOUNT, null) } catch (e: Exception) { null }
        if (previous != null && previous != account && !sameAccount(previous, account)) {
            clearMarks()
        }
        if (previous != account) {
            try { syncPrefs().edit().putString(PREF_ACCOUNT, account).apply() } catch (e: Exception) {
                Log.w(TAG, "write dislike account: ${e.message}")
            }
        }
        syncAccount(account)
    }

    private fun syncAccount(account: String) {
        val generation = marksGeneration
        Log.d(TAG, "sync dislikes: account=$account generation=$generation marks=${marks().size} rows=${serverRows.size}")
        HomeMusic.io.execute {
            if (generation != marksGeneration || boundAccount() != account) {
                val current = boundAccount()
                if (current != null && current != account) syncAccount(current)
                return@execute
            }
            if (HomeServerStatus.isForcedOffline()) {
                Log.d(TAG, "sync dislikes: forced offline, skipping account=$account")
                return@execute
            }
            val server = try {
                HubClient.getDislikes()
            } catch (e: Exception) {
                Log.d(TAG, "sync dislikes: request failed for account=$account: ${e.message}")
                Log.w(TAG, "sync dislikes: ${e.message}")
                return@execute
            }
            if (generation != marksGeneration || boundAccount() != account) {
                val current = boundAccount()
                if (current != null && current != account) syncAccount(current)
                return@execute
            }
            serverRows = server
            try { rowsStore.save(account, server) } catch (e: Exception) { Log.w(TAG, "save dislike rows: ${e.message}") }
            val changed = mergeServerMarks(dislikeMarksOf(server), generation, account)
            Log.d(TAG, "sync dislikes: account=$account rows=${server.size} merge=$changed marks=${marks().size}")
            // even when the marks did not change, the rows may now give titles/artists to an open list
            notifyChanged()
        }
    }

    private fun activeRemovals(): Set<String> {
        val now = System.currentTimeMillis()
        for (entry in removedAt.entries.toList()) {
            if (now - entry.value >= REMOVED_TTL_MS) removedAt.remove(entry.key, entry.value)
        }
        return removedAt.keys.toSet()
    }

    private fun pendingUndislikes(): Set<String> = try {
        PlayEventStore(outboxFile).head(Int.MAX_VALUE)
            .filter { it.rejected == null && it.kind == PlayEvent.UNDISLIKE }
            .mapNotNull { event -> event.ref?.let { HubTracks.ID_PREFIX + it } ?: event.ndSongId }
            .toSet()
    } catch (e: Exception) {
        Log.w(TAG, "read pending undislikes: ${e.message}")
        emptySet()
    }

    @Synchronized
    private fun mergeServerMarks(incoming: List<DislikeMark>, generation: Int, account: String): Boolean {
        if (generation != marksGeneration || boundAccount() != account) return false
        ensureMarks()
        val blocked = activeRemovals() + pendingUndislikes()
        val allowed = if (blocked.isEmpty()) incoming else incoming.filter { mark ->
            mark.targets.none { it in blocked }
        }
        val changed = try {
            marksStore.merge(allowed)
        } catch (e: Exception) {
            Log.w(TAG, "merge dislike marks: ${e.message}")
            false
        }
        return changed
    }

    /** Logout or another server/account: the marks of the old one do not belong to the next. */
    @JvmStatic
    @Synchronized
    fun clearMarks() {
        marksGeneration++
        knownSongs.clear()
        serverRows = emptyList()
        serverRowsLoadRequestedAccount = null
        try { rowsStore.clear() } catch (e: Exception) { Log.w(TAG, "clear dislike rows: ${e.message}") }
        removedAt.clear()
        marksLoaded = true
        try {
            marksStore.clear()
        } catch (e: Exception) {
            Log.w(TAG, "clear dislike marks: ${e.message}")
        }
        try {
            syncPrefs().edit().remove(PREF_ACCOUNT).apply()
        } catch (e: Exception) {
            Log.w(TAG, "clear dislike account: ${e.message}")
        }
        notifyChanged()
    }

    private fun hasPendingDislike(id: String): Boolean = try {
        PlayEventStore(outboxFile).head(Int.MAX_VALUE).any { event ->
            event.rejected == null && event.kind == PlayEvent.DISLIKE &&
                (event.ref?.let { HubTracks.ID_PREFIX + it } ?: event.ndSongId) == id
        }
    } catch (e: Exception) {
        Log.w(TAG, "read pending dislikes: ${e.message}")
        false
    }

    private fun markTargetsOf(id: String): Set<String> = try {
        dislikeMarkTargets(marksStore, id).ifEmpty { setOf(id) }
    } catch (e: Exception) {
        Log.w(TAG, "read dislike mark targets: ${e.message}")
        setOf(id)
    }

    /** The core without an activity: remember the mark and send it online or into the outbox. */
    private fun setDisliked(context: String?, song: Child, disliked: Boolean) {
        val id = song.id
        if (!song.title.isNullOrBlank() || !song.artist.isNullOrBlank()) knownSongs[id] = song
        val targets = if (disliked) setOf(id) else markTargetsOf(id)
        remember(id, disliked)
        serial.execute {
            if (!disliked) {
                // a sync that started before the undo must not put the mark back while the DELETE waits here
                if (isDisliked(id)) remember(id, false)
                // a mark that is still waiting with the events is taken back there too, after it
                undislikeAction(
                    id = id,
                    targets = targets,
                    offline = offline(),
                    hasPendingDislike = ::hasPendingDislike,
                    sendOnline = { HubClient.undislike(it, HubPlays.client) },
                    queueUndislike = ::undislikeLater,
                )
                return@execute
            }
            // the snackbar action runs on another thread: the offline branch of the mark is decided on [serial]
            val queued = AtomicBoolean(false)
            // no phone network or forced offline: the mark waits with the events, without a request that would time out
            if (offline()) queued.set(true)
            else try {
                HubClient.dislike(id, song.artist, song.title, context, HubPlays.client)
                HubWave.onDisliked(id)
            } catch (e: Exception) {
                Log.w(TAG, "dislike $id: ${e.message}")
                queued.set(true)
            }
            if (queued.get()) HubPlays.record(PlayEvent.of(PlayEvent.DISLIKE, id, HubPlays.client, System.currentTimeMillis(), context = context))
        }
    }

    /** The notification's toggle: a disliked track is cleared without skipping, otherwise it is marked and skipped. */
    internal fun toggleFromPlayer(context: String?, song: Child, skip: () -> Unit) {
        if (!applies(song)) return
        if (isDisliked(song.id)) {
            setDisliked(context, song, false)
        } else {
            setDisliked(context, song, true)
            skip()
        }
    }

    /** Marks [song]; skips it when it is the one playing. */
    @JvmStatic
    fun dislike(activity: MainActivity, song: Child) {
        val id = song.id
        val context = HubPlays.contextOf(id)
        skipIfPlaying(activity, id)
        setDisliked(context, song, true)
        val view = activity.findViewById<View>(android.R.id.content) ?: return
        Snackbar.make(view, R.string.homemusic_disliked, Snackbar.LENGTH_LONG)
            .setAnchorView(activity.snackbarAnchor)
            .setAction(R.string.homemusic_dislike_undo) {
                setDisliked(context, song, false)
            }
            .show()
    }

    internal fun activityOf(context: Context?): MainActivity? {
        var c = context
        while (c is ContextWrapper) {
            if (c is MainActivity) return c
            c = c.baseContext
        }
        return null
    }

    private fun undislikeLater(id: String) =
        HubPlays.record(PlayEvent.of(PlayEvent.UNDISLIKE, id, HubPlays.client, System.currentTimeMillis()))

    // Not NetworkUtil.isOffline(): that asks the music server, and the Hub may be reachable without it.
    private fun offline(): Boolean {
        val offline = HomeServerStatus.isForcedOffline() || !CacheUtil.isConnected()
        Log.d("HubDislikes", "offline=$offline")
        return offline
    }

    /** Persists the Hub's dislike rows so their titles survive a restart/offline. */
    internal class DislikeRowsStore(private val file: File) {
        private val gson = Gson()
        fun save(account: String, rows: List<DislikeOut>) {
            writeAtomically(file, gson.toJson(StoredDislikeRows(account, rows)), "Could not save dislike rows")
        }
        fun load(account: String): List<DislikeOut> {
            if (!file.exists()) return emptyList()
            val stored = gson.fromJson(file.readText(), StoredDislikeRows::class.java) ?: return emptyList()
            if (stored.account != account) return emptyList()
            return stored.rows ?: emptyList()
        }
        fun clear() {
            if (file.exists()) file.delete()
        }
    }

    private data class StoredDislikeRows(val account: String? = null, val rows: List<DislikeOut>? = null)

    private fun skipIfPlaying(activity: MainActivity, id: String) {
        val future = activity.mediaBrowserListenableFuture ?: return
        future.addListener({
            val browser = runCatching { future.get() }.getOrNull() ?: return@addListener
            if (browser.currentMediaItem?.mediaId != id) return@addListener
            if (browser.hasNextMediaItem()) browser.seekToNextMediaItem() else browser.pause()
        }, MoreExecutors.directExecutor())
    }
}

/** Pure account comparison: only the user changes the account; LAN/Tailscale addresses and Hub URLs do not. */
internal fun sameAccount(previous: String?, current: String?): Boolean {
    val prev = previous?.split("\n")
    val curr = current?.split("\n")
    if (prev == null || curr == null || prev.size != 3 || curr.size != 3) {
        return previous == current && !previous.isNullOrBlank()
    }
    val prevUser = prev[1].trim()
    val currUser = curr[1].trim()
    return prevUser.isNotBlank() && prevUser == currUser
}
