package com.eddyizm.tempus.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import android.util.Log
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.bumptech.glide.Glide
import com.eddyizm.tempus.homemusic.HomeServerStatus
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// Custom BitmapLoader that returns immediateFuture on cache hits. Works around
// Media3 MediaSessionLegacyStub pushing an initial setMetadata(bitmap=null) to
// the legacy AVRCP bridge whenever loadBitmapFromMetadata returns a non-done
// future — Tesla's Bluetooth stack latches on that null-bitmap push and then
// ignores the later bitmap arrival when the new bitmap is pixel-identical to
// the previous track's (same-album tracks on issue #470).
@UnstableApi
class SyncBitmapLoader(
    private val context: Context
) : BitmapLoader {

    private val cache = LruCache<Uri, Bitmap>(CACHE_SIZE)
    private val executor: ExecutorService = Executors.newFixedThreadPool(2)
    // Kept apart from the network pool: a dead server can leave network artwork
    // requests waiting on their timeout, and offline cache-only reads must not queue behind them.
    private val offlineLoadExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val offlinePrewarmExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    override fun supportsMimeType(mimeType: String): Boolean {
        return mimeType.startsWith("image/")
    }

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        return try {
            val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size)
                ?: return Futures.immediateFailedFuture(
                    IOException("BitmapFactory returned null for ${data.size}B")
                )
            Futures.immediateFuture(bitmap)
        } catch (e: Exception) {
            Log.w(TAG, "decodeBitmap failed", e)
            Futures.immediateFailedFuture(e)
        }
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        cache.get(uri)?.let {
            return Futures.immediateFuture(it)
        }
        val future = SettableFuture.create<Bitmap>()
        val offline = HomeServerStatus.isEffectiveOffline()
        executorFor(offline, prewarm = false).execute {
            val cacheOnly = offline || HomeServerStatus.isEffectiveOffline()
            try {
                val bitmap = loadSync(uri, cacheOnly)
                cache.put(uri, bitmap)
                future.set(bitmap)
            } catch (e: Exception) {
                future.setException(e)
            }
        }
        return future
    }

    fun prewarm(uri: Uri) {
        if (cache.get(uri) != null) return
        val offline = HomeServerStatus.isEffectiveOffline()
        executorFor(offline, prewarm = true).execute {
            if (cache.get(uri) != null) return@execute
            val cacheOnly = offline || HomeServerStatus.isEffectiveOffline()
            try {
                val bitmap = loadSync(uri, cacheOnly)
                cache.put(uri, bitmap)
            } catch (_: Exception) {
            }
        }
    }

    private fun executorFor(offline: Boolean, prewarm: Boolean): ExecutorService = when {
        !offline -> executor
        prewarm -> offlinePrewarmExecutor
        else -> offlineLoadExecutor
    }

    /**
     * Offline the artwork may only come from Glide's cache; a miss fails instead of touching the
     * network, and a request that joins an older network fetch is abandoned quickly.
     */
    private fun loadSync(uri: Uri, offline: Boolean): Bitmap {
        val builder = Glide.with(context).asBitmap().load(uri)
        if (offline) {
            builder.onlyRetrieveFromCache(true)
        }
        val future = builder.submit(MAX_ART_SIZE, MAX_ART_SIZE)
        return try {
            if (offline) future.get(OFFLINE_LOAD_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            else future.get()
        } catch (e: Exception) {
            if (offline) future.cancel(true)
            throw e
        }
    }

    fun shutdown() {
        executor.shutdown()
        offlineLoadExecutor.shutdown()
        offlinePrewarmExecutor.shutdown()
    }

    companion object {
        private const val TAG = "SyncBitmapLoader"
        private const val CACHE_SIZE = 20
        private const val OFFLINE_LOAD_TIMEOUT_MS = 1_000L
        // Cap decode dimensions: album art over AVRCP only needs a modest cover
        // image, and bounding this keeps the LRU cache's worst-case heap small.
        private const val MAX_ART_SIZE = 512
    }
}
