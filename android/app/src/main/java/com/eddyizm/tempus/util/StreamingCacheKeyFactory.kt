package com.eddyizm.tempus.util

import android.net.Uri
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheKeyFactory
import com.eddyizm.tempus.homemusic.HubTracks

private const val TAG = "StreamingCacheKeyFactory"

@UnstableApi
class StreamingCacheKeyFactory : CacheKeyFactory {
    override fun buildCacheKey(dataSpec: DataSpec): String {
        val serverId = try {
            Preferences.getServerId()
        } catch (e: Exception) {
            null
        }
        return buildCacheKey(dataSpec, serverId)
    }

    fun buildCacheKey(dataSpec: DataSpec, serverId: String?): String {
        dataSpec.key?.takeIf { it != dataSpec.uri.toString() }?.let { return it }
        return buildCacheKey(dataSpec.uri, serverId)
    }

    fun buildCacheKey(uri: Uri, serverId: String?): String {
        val scheme = uri.scheme
        if (scheme != "http" && scheme != "https") return HubTracks.variantKey(uri, uri.toString())

        val id = try {
            uri.getQueryParameter("id")
        } catch (exception: UnsupportedOperationException) {
            Log.d(TAG, "Opaque URI, falling back to URL-based cache key", exception)
            null
        } ?: return uri.toString()

        val bitrate = uri.getQueryParameter("maxBitRate").orEmpty()
        val format = uri.getQueryParameter("format").orEmpty()
        val timeOffset = uri.getQueryParameter("timeOffset").orEmpty()
        val version = uri.getQueryParameter("hmver").orEmpty()
        val server = serverId.orEmpty()

        val base = "$server|$id|$bitrate|$format|$timeOffset"
        val key = if (version.isNotEmpty()) "$base|$version" else base

        return HubTracks.variantKey(uri, key)
    }

    // Aliases for callers/tests that name the pure helper differently.
    fun buildKey(dataSpec: DataSpec): String = buildCacheKey(dataSpec)
    fun buildKey(dataSpec: DataSpec, serverId: String?): String = buildCacheKey(dataSpec, serverId)
    fun buildKey(uri: Uri): String = buildCacheKey(uri, null)
    fun buildKey(uri: Uri, serverId: String?): String = buildCacheKey(uri, serverId)

}
