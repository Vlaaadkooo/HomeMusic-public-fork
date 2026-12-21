package com.eddyizm.tempus.homemusic

import com.eddyizm.tempus.subsonic.models.Child
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import java.io.File
import java.util.Date
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** The same authoritative list as the browser, including likes without a library file. */
class HubLikedSongs {
    var songs: List<HubLikedSong>? = null

    fun children(baseUrl: String): List<Child> = songs.orEmpty().mapIndexedNotNull { index, track ->
        track.child(baseUrl, (songs.orEmpty().size - index).toLong())
    }.distinctBy { it.id }
}

class HubLikedSong {
    var ref: String? = null
    @SerializedName("nd_song_id") var songId: String? = null
    @SerializedName("nd_album_id") var albumId: String? = null
    @SerializedName("nd_artist_id") var artistId: String? = null
    var title: String? = null
    var artist: String? = null
    @SerializedName("album_title") var album: String? = null
    @SerializedName("cover_url") var coverUrl: String? = null
    @SerializedName("duration_s") var duration: Double? = null
    @SerializedName("track_no") var track: Int? = null
    @SerializedName("disc_no") var disc: Int? = null

    fun child(baseUrl: String, rank: Long): Child? {
        val id = songId?.takeIf { it.isNotBlank() }
        val cover = coverUrl?.let { if (it.startsWith("/")) baseUrl.trimEnd('/') + it else it }
        val song = if (id != null) Child(id) else HubTracks.child(HubTracks.Item().also {
            it.ref = ref
            it.title = title
            it.artist = artist
            it.album = album
            it.coverUrl = cover
            it.durationS = duration
        }) ?: return null
        return song.apply {
            this.title = this@HubLikedSong.title
            this.artist = this@HubLikedSong.artist
            this.album = this@HubLikedSong.album
            this.albumId = this@HubLikedSong.albumId
            this.artistId = this@HubLikedSong.artistId
            // Navidrome covers must use its authenticated image loader, not a Hub
            // URL that Glide would request without the WebView session cookie.
            coverArtId = if (id != null && coverUrl?.startsWith("/api/nd/cover/") == true)
                URLDecoder.decode(coverUrl!!.substringAfter("/api/nd/cover/").substringBefore('?'), StandardCharsets.UTF_8.name())
            else cover
            duration = this@HubLikedSong.duration?.toInt()
            this.track = this@HubLikedSong.track
            discNumber = disc
            // The endpoint is already ordered by the true like date. Preserve that order
            // in Tempus' date sorter without inventing a new user decision.
            starred = Date(rank)
        }
    }
}

/** Discard a response once the account has changed, including during fallback. */
internal fun <T> loadLikedSongs(generation: Long, current: () -> Long, hub: () -> T,
                              fallback: () -> T, deliver: (T) -> Unit) {
    val result = try { hub() } catch (_: Exception) {
        if (current() != generation) return
        fallback()
    }
    if (current() == generation) deliver(result)
}

private val likedCacheGson = Gson()

private data class StoredLikedSongs(
    val account: String? = null,
    val baseUrl: String? = null,
    val body: HubLikedSongs? = null,
)

/** Last successful full `/api/nd/liked` response, bound to the account and server that requested it. */
internal class LikedSongsCache(private val file: File) {
    fun save(account: String, baseUrl: String, songs: HubLikedSongs): Boolean =
        try {
            writeAtomically(file, likedCacheGson.toJson(StoredLikedSongs(account, baseUrl, songs)),
                "Could not save liked songs")
            true
        } catch (_: Exception) {
            false
        }

    /** Null when missing, unreadable or saved for another account; an empty list is a saved response too. */
    fun load(account: String): List<Child>? {
        if (!file.exists()) return null
        return try {
            val stored = likedCacheGson.fromJson(file.readText(), StoredLikedSongs::class.java) ?: return null
            if (stored.account != account) return null
            val body = stored.body ?: return null
            body.children(stored.baseUrl.orEmpty())
        } catch (_: Exception) {
            null
        }
    }
}

/** Stable identity of the account and server that owns the liked-songs cache. */
internal fun likedSongsAccountKey(user: String?, server: String?, hub: String?): String? =
    user?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
        listOf(name, server?.trim().orEmpty(), hub?.trim().orEmpty()).joinToString("\n")
    }

/**
 * Online Hub success replaces the saved full list (an empty response included); offline or a failed Hub reads the
 * whole saved list for the account without filtering by downloads; only a missing cache uses [fallback].
 */
internal fun loadLikedSongsWithCache(
    generation: Long,
    current: () -> Long,
    cacheAccount: () -> String?,
    offline: () -> Boolean,
    hub: () -> Pair<HubLikedSongs, String>,
    cache: LikedSongsCache,
    fallback: () -> List<Child>,
    deliver: (List<Child>) -> Unit,
) {
    val account = cacheAccount()
    if (!offline() && account != null) {
        val result = try { hub() } catch (_: Exception) { null }
        if (result != null) {
            if (current() != generation || cacheAccount() != account) return
            val (body, baseUrl) = result
            cache.save(account, baseUrl, body)
            deliver(body.children(baseUrl))
            return
        }
    }
    if (current() != generation || cacheAccount() != account) return
    val saved = account?.let(cache::load)
    if (current() != generation || cacheAccount() != account) return
    if (saved != null) {
        deliver(saved)
        return
    }
    val result = fallback()
    if (current() == generation && cacheAccount() == account) deliver(result)
}
