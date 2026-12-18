package com.eddyizm.tempus.homemusic

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient

/**
 * The last line of defense of the forced offline mode ([HomeServerStatus.enableForcedOffline]). While the mode is on,
 * the HTTP clients of the music server and the Hub, and the media source of the player and of the download manager,
 * fail with an [IOException] instead of going to the network. The pings and the Hub's background work stop earlier,
 * each in its own place; this closes what they miss.
 */
object NetGate {
    /** The message of the [IOException] the gate fails a call with. */
    const val MESSAGE = "forced offline"

    private val pools = CopyOnWriteArraySet<ConnectionPool>()

    /** Whether the network is closed: it is under the forced offline mode. */
    @JvmStatic
    fun shouldBlock(forcedOffline: Boolean): Boolean = forcedOffline

    /** The gate of the app's clients, reading the flag at every call. */
    @JvmStatic
    val interceptor: Interceptor = gate { HomeServerStatus.isForcedOffline() }

    /**
     * The gate reading [forcedOffline] at every call: a call made while the mode is on fails with an [IOException].
     *
     * A client with a response cache (Retrofit's, which the offline library is read from) adds it with
     * `addNetworkInterceptor`, so that the cache stays in front of it. A client without one adds it with
     * `addInterceptor`: a network interceptor runs only once OkHttp has connected, and would stop the request, not
     * the connection.
     */
    @JvmStatic
    fun gate(forcedOffline: () -> Boolean): Interceptor = Interceptor { chain ->
        if (shouldBlock(forcedOffline())) throw IOException(MESSAGE)
        chain.proceed(chain.request())
    }

    /** Remembers the connection pool of [client] for [evictIdleConnections]; a client built from it shares the pool. */
    @JvmStatic
    fun remember(client: OkHttpClient) {
        pools += client.connectionPool
    }

    /**
     * Closes the idle connections of the remembered clients on [HomeMusic.io]. Closing a TLS socket writes a close
     * notice, which StrictMode forbids on the main thread. A stream that is open goes on reading.
     */
    @JvmStatic
    fun evictIdleConnections() {
        val snapshot = pools.toList()
        HomeMusic.io.execute { snapshot.forEach { it.evictAll() } }
    }

    /**
     * The factory [DownloadUtil.getHttpDataSourceFactory] hands to the player and to the download manager. The flag is
     * read when a source is opened, never when the factory is built (that is once, at the app's start): a source opened
     * under the forced offline mode fails in [DataSource.open] before it connects, and one that is already open plays on.
     */
    @UnstableApi
    class DataSourceFactory @JvmOverloads constructor(
        private val upstream: DataSource.Factory,
        private val forcedOffline: () -> Boolean = { HomeServerStatus.isForcedOffline() },
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = GatedDataSource(upstream.createDataSource(), forcedOffline)
    }

    @UnstableApi
    private class GatedDataSource(private val upstream: DataSource, private val forcedOffline: () -> Boolean) : DataSource {
        override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

        @Throws(IOException::class)
        override fun open(dataSpec: DataSpec): Long {
            if (shouldBlock(forcedOffline())) throw IOException(MESSAGE)
            return upstream.open(dataSpec)
        }

        @Throws(IOException::class)
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = upstream.read(buffer, offset, length)

        override fun getUri(): Uri? = upstream.uri

        override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

        @Throws(IOException::class)
        override fun close() = upstream.close()
    }
}
