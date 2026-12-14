package com.eddyizm.tempus.homemusic

import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.util.Log
import android.view.View
import android.widget.ImageButton
import androidx.media3.common.util.UnstableApi
import com.eddyizm.tempus.App
import com.eddyizm.tempus.R
import com.eddyizm.tempus.subsonic.models.Child
import com.eddyizm.tempus.subsonic.utils.CacheUtil
import com.eddyizm.tempus.ui.activity.MainActivity
import com.eddyizm.tempus.util.Constants
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.MoreExecutors
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * «Не нравится» (MIXES.md 3.2) in the track menu and the player, for a library song and a catalog track: the Hub
 * keeps it out of mixes and «Моя волна» (`POST /api/dislikes`), the track playing now is skipped, and the snackbar
 * takes it back (`DELETE`). Offline the mark goes with the listening events ([HubPlays]: `dislike`/`undislike`).
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
object HubDislikes {
    private const val TAG = "HubDislikes"

    // a mark and its undo reach the Hub in the order they were made
    private val serial = Executors.newSingleThreadExecutor()

    @JvmStatic
    fun applies(song: Child?): Boolean = HubConfig.isEnabled() && song != null && song.id.isNotEmpty() &&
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
    fun bindPlayer(root: View, song: Child?) {
        val enabled = HubConfig.isEnabled()
        Log.d(
            "HubDislikes",
            "bindPlayer enabled=$enabled, root=${root.javaClass.simpleName}, song=${song?.id}, type=${song?.type}",
        )
        if (!enabled) return
        val button = root.findViewById<ImageButton>(R.id.homemusic_player_dislike)
        if (button == null) {
            // the static button is missing from this player layout: report where the old fallback would have failed
            val favorite = root.findViewById<View>(R.id.button_favorite)
            if (favorite == null) {
                Log.d("HubDislikes", "addPlayerButton: favorite == null")
            } else if (favorite.parent !is androidx.constraintlayout.widget.ConstraintLayout) {
                Log.d("HubDislikes", "addPlayerButton: parent as? ConstraintLayout == null")
            }
            Log.d("HubDislikes", "bindPlayer: homemusic_player_dislike == null")
            return
        }
        val visible = applies(song)
        button.visibility = if (visible) View.VISIBLE else View.GONE
        val disliked = visible && song != null && isDisliked(song.id)
        showDisliked(button, disliked)
        Log.d("HubDislikes", "bindPlayer button visibility=${button.visibility}, disliked=$disliked")
        button.setOnClickListener {
            val activity = activityOf(it.context)
            if (activity == null) {
                Log.d("HubDislikes", "player click: activityOf == null")
                return@setOnClickListener
            }
            if (song != null) dislike(activity, song)
        }
    }

    /** The stale mark of an offline dislike survives a restart: the player reads it back from the outbox. */
    private fun showDisliked(button: ImageButton, disliked: Boolean) {
        button.isActivated = disliked
        val attr = if (disliked) com.google.android.material.R.attr.colorPrimary
        else com.google.android.material.R.attr.colorOnSurface
        button.imageTintList = ColorStateList.valueOf(MaterialColors.getColor(button, attr))
    }

    // --- the marks still waiting in the outbox -------------------------------------------------

    // The outbox [HubPlays] persists; a fresh PlayEventStore is read, so this sees the mark written by record().
    private val outboxFile: File get() = File(App.getContext().filesDir, "homemusic_play_events.json")

    private val dislikedIds = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var marksLoaded = false

    private fun isDisliked(id: String): Boolean {
        ensureMarks()
        return id in dislikedIds
    }

    @Synchronized
    private fun ensureMarks() {
        if (marksLoaded) return
        marksLoaded = true
        try {
            // events are oldest first: the newest mark of a track wins
            for (event in PlayEventStore(outboxFile).head(Int.MAX_VALUE)) {
                if (event.rejected != null) continue
                val target = event.ref?.let { HubTracks.ID_PREFIX + it } ?: event.ndSongId ?: continue
                when (event.kind) {
                    PlayEvent.DISLIKE -> dislikedIds.add(target)
                    PlayEvent.UNDISLIKE -> dislikedIds.remove(target)
                }
            }
            Log.d(TAG, "marks loaded: ${dislikedIds.size} disliked")
        } catch (e: Exception) {
            Log.w(TAG, "read pending dislikes: ${e.message}")
        }
    }

    private fun remember(id: String, disliked: Boolean) {
        ensureMarks()
        if (disliked) dislikedIds.add(id) else dislikedIds.remove(id)
    }

    /** Marks [song]; skips it when it is the one playing. */
    @JvmStatic
    fun dislike(activity: MainActivity, song: Child) {
        val id = song.id
        val context = HubPlays.contextOf(id)
        skipIfPlaying(activity, id)
        remember(id, disliked = true)
        activity.findViewById<ImageButton>(R.id.homemusic_player_dislike)?.let { showDisliked(it, true) }
        // the snackbar action runs on another thread: the offline branch of the mark is decided on [serial]
        val queued = AtomicBoolean(false)
        serial.execute {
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
        val view = activity.findViewById<View>(android.R.id.content) ?: return
        Snackbar.make(view, R.string.homemusic_disliked, Snackbar.LENGTH_LONG)
            .setAnchorView(activity.snackbarAnchor)
            .setAction(R.string.homemusic_dislike_undo) {
                remember(id, disliked = false)
                activity.findViewById<ImageButton>(R.id.homemusic_player_dislike)?.let { showDisliked(it, false) }
                serial.execute {
                    // a mark that is still waiting with the events is taken back there too, after it
                    if (queued.get() || offline()) undislikeLater(id)
                    else try {
                        HubClient.undislike(id, HubPlays.client)
                    } catch (e: Exception) {
                        Log.w(TAG, "undislike $id: ${e.message}")
                        undislikeLater(id)
                    }
                }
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

    private fun skipIfPlaying(activity: MainActivity, id: String) {
        val future = activity.mediaBrowserListenableFuture ?: return
        future.addListener({
            val browser = runCatching { future.get() }.getOrNull() ?: return@addListener
            if (browser.currentMediaItem?.mediaId != id) return@addListener
            if (browser.hasNextMediaItem()) browser.seekToNextMediaItem() else browser.pause()
        }, MoreExecutors.directExecutor())
    }
}
