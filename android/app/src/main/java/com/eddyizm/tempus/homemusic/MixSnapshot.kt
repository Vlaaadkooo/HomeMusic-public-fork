package com.eddyizm.tempus.homemusic

import android.content.Context
import com.eddyizm.tempus.App
import com.eddyizm.tempus.subsonic.models.Playlist
import com.eddyizm.tempus.util.Preferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A local snapshot of the day's mix: the date it was fetched for, the mix's id/title/playlist and the full ordered
 * list of its tracks with the metadata the playlist page needs. Today's and yesterday's snapshots are kept, so the
 * mix can be opened without the server.
 */
data class MixSnapshotTrack(
    val id: String = "",
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val duration: Int? = null,
    val coverArtId: String? = null,
    val albumId: String? = null,
    val artistId: String? = null,
)

data class MixSnapshot(
    val date: String = "",
    val mixId: Long = 0,
    val title: String = "",
    val playlistId: String = "",
    val tracks: List<MixSnapshotTrack> = emptyList(),
) {
    fun encode(): String = buildString {
        append(date); append('\n')
        append(mixId); append('\n')
        append(title.replace('\n', ' ')); append('\n')
        append(playlistId); append('\n')
        append(tracks.size); append('\n')
        for (t in tracks) {
            append(t.id); append('\t')
            append(t.title.orEmpty().replace('\t', ' ').replace('\n', ' ')); append('\t')
            append(t.artist.orEmpty().replace('\t', ' ').replace('\n', ' ')); append('\t')
            append(t.album.orEmpty().replace('\t', ' ').replace('\n', ' ')); append('\t')
            append(t.duration ?: -1); append('\t')
            append(t.coverArtId.orEmpty()); append('\t')
            append(t.albumId.orEmpty()); append('\t')
            append(t.artistId.orEmpty()); append('\n')
        }
    }

    companion object {
        fun decode(text: String?): MixSnapshot {
            if (text.isNullOrBlank()) return MixSnapshot()
            val lines = text.split('\n')
            if (lines.size < 5) return MixSnapshot()
            val date = lines[0]
            val mixId = lines[1].toLongOrNull() ?: 0L
            val title = lines[2]
            val playlistId = lines[3]
            val count = lines[4].toIntOrNull() ?: 0
            val tracks = mutableListOf<MixSnapshotTrack>()
            var i = 5
            while (i < lines.size && tracks.size < count) {
                val parts = lines[i].split('\t')
                if (parts.isNotEmpty() && parts[0].isNotBlank()) {
                    tracks.add(MixSnapshotTrack(
                        id = parts.getOrElse(0) { "" },
                        title = parts.getOrElse(1) { "" }.ifBlank { null },
                        artist = parts.getOrElse(2) { "" }.ifBlank { null },
                        album = parts.getOrElse(3) { "" }.ifBlank { null },
                        duration = parts.getOrElse(4) { "-1" }.toIntOrNull()?.takeIf { it >= 0 },
                        coverArtId = parts.getOrElse(5) { "" }.ifBlank { null },
                        albumId = parts.getOrElse(6) { "" }.ifBlank { null },
                        artistId = parts.getOrElse(7) { "" }.ifBlank { null },
                    ))
                }
                i++
            }
            return MixSnapshot(date, mixId, title, playlistId, tracks)
        }

        fun todayDate(): String = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())

        fun fromMix(mix: HubMix): MixSnapshot {
            val tracks = mix.tracks.orEmpty().map { t ->
                MixSnapshotTrack(
                    id = t.ndSongId ?: t.ref.orEmpty(),
                    title = t.title,
                    artist = t.artist,
                    album = t.album,
                    duration = t.durationS?.toInt(),
                    coverArtId = null,
                    albumId = null,
                    artistId = null,
                )
            }
            return MixSnapshot(todayDate(), mix.id, mix.title.orEmpty(), mix.ndPlaylistId.orEmpty(), tracks)
        }

        fun normalized(a: MixSnapshot?, b: MixSnapshot?): Boolean {
            if (a == null || b == null) return a == b
            return a.date == b.date && a.mixId == b.mixId && a.title == b.title &&
                a.playlistId == b.playlistId && a.tracks == b.tracks
        }
    }
}

object MixSnapshotStore {
    private const val PREF_TODAY = "homemusic_mix_snapshot_today"
    private const val PREF_YESTERDAY = "homemusic_mix_snapshot_yesterday"

    @JvmStatic
    fun today(): MixSnapshot? {
        val t = App.getInstance().preferences.getString(PREF_TODAY, null) ?: return null
        val s = MixSnapshot.decode(t)
        return if (s.playlistId.isBlank() && s.tracks.isEmpty()) null else s
    }

    @JvmStatic
    fun yesterday(): MixSnapshot? {
        val t = App.getInstance().preferences.getString(PREF_YESTERDAY, null) ?: return null
        val s = MixSnapshot.decode(t)
        return if (s.playlistId.isBlank() && s.tracks.isEmpty()) null else s
    }

    @JvmStatic
    fun best(): MixSnapshot? = today() ?: yesterday()

    @JvmStatic
    fun save(snapshot: MixSnapshot) {
        val prefs = App.getInstance().preferences.edit()
        val currentToday = today()
        if (currentToday != null && currentToday.date != snapshot.date) {
            prefs.putString(PREF_YESTERDAY, currentToday.encode())
        }
        prefs.putString(PREF_TODAY, snapshot.encode())
        prefs.apply()
    }
}