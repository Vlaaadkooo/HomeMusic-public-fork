package com.eddyizm.tempus.homemusic

import android.util.Log
import com.eddyizm.tempus.interfaces.StarCallback
import com.eddyizm.tempus.model.Favorite
import com.eddyizm.tempus.repository.FavoriteRepository
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The ♥ of the music server kept on the phone (Room `favorite`) until Navidrome has them. Only the newest decision
 * of each song, album or artist is sent, oldest first and one at a time. A row that is not answered stays for the
 * next pass, and the pass stops there. Runs on its own thread, so the screens never wait for it.
 */
object FavoriteOutbox {
    private const val TAG = "FavoriteOutbox"
    private const val PACE_MS = 1_500L
    private const val ANSWER_TIMEOUT_S = 60L

    private val worker = Executors.newSingleThreadExecutor()
    private val repository by lazy { FavoriteRepository() }

    /** A pass in the background: the screens, the server coming back. */
    @JvmStatic
    fun flush() {
        worker.execute { runCatching { drain() }.onFailure { Log.w(TAG, "favorites pass", it) } }
    }

    /** A pass that returns when it is over: the background worker. */
    @JvmStatic
    fun flushNow() {
        worker.submit { drain() }.get()
    }

    private fun drain() {
        val rows = pending()
        for ((index, row) in rows.withIndex()) {
            if (!send(row)) return
            if (index < rows.lastIndex) runCatching { Thread.sleep(PACE_MS) }
        }
    }

    private fun pending(): List<Favorite> {
        val (keep, superseded) = newestPerKey(repository.favorites)
        superseded.forEach { repository.delete(it) }
        return keep
    }

    /** Sends one row; true when the server answered (accepted or refused), false when it did not. */
    private fun send(row: Favorite): Boolean {
        if (!FavoriteRetryTokens.restore(row)) {
            repository.delete(row)
            return true
        }
        val answered = CountDownLatch(1)
        val settled = AtomicBoolean(false)
        fun answer(ok: Boolean) {
            if (ok) repository.delete(row)
            settled.set(ok)
            answered.countDown()
        }
        val callback = object : StarCallback {
            override fun onSuccess() = answer(true)
            override fun onRefused() = answer(true)
            override fun onError() = answer(false)
        }
        val song = row.songId
        val album = row.albumId
        val artist = row.artistId
        when {
            song != null -> if (row.toStar) repository.star(song, null, null, callback) else repository.unstar(song, null, null, callback)
            album != null -> if (row.toStar) repository.star(null, album, null, callback) else repository.unstar(null, album, null, callback)
            artist != null -> if (row.toStar) repository.star(null, null, artist, callback) else repository.unstar(null, null, artist, callback)
            else -> {
                repository.delete(row)
                return true
            }
        }
        return answered.await(ANSWER_TIMEOUT_S, TimeUnit.SECONDS) && settled.get()
    }

    /** The newest row of each song, album or artist (oldest first), and the older rows it replaces. */
    internal fun newestPerKey(rows: List<Favorite>): Pair<List<Favorite>, List<Favorite>> {
        val newest = LinkedHashMap<String, Favorite>()
        for (row in rows) {
            val current = newest[row.toString()]
            if (current == null || row.timestamp > current.timestamp) newest[row.toString()] = row
        }
        val keep = newest.values.sortedBy { it.timestamp }
        val kept = keep.toSet()
        return keep to rows.filterNot { it in kept }
    }
}
