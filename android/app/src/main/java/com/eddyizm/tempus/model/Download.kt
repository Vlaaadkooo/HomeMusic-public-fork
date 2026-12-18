package com.eddyizm.tempus.model

import androidx.annotation.Keep
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.eddyizm.tempus.subsonic.models.Child
import kotlinx.parcelize.Parcelize

@Keep
@Parcelize
@Entity(tableName = "download")
class Download(
    @PrimaryKey override val id: String,
    @ColumnInfo(name = "playlist_id")
    var playlistId: String? = null,
    @ColumnInfo(name = "playlist_name")
    var playlistName: String? = null,
    @ColumnInfo(name = "download_state", defaultValue = "1")
    var downloadState: Int = 0,
    @ColumnInfo(name = "download_uri", defaultValue = "")
    var downloadUri: String? = null,
    @ColumnInfo(name = "offline_cover_id", defaultValue = "")
    var offlineCoverId: String? = null,
) : Child(id) {
    constructor(child: Child) : this(child.id) {
        parentId = child.parentId
        isDir = child.isDir
        title = child.title
        album = child.album
        artist = child.artist
        track = child.track
        year = child.year
        genre = child.genre
        coverArtId = child.coverArtId
        size = child.size
        contentType = child.contentType
        suffix = child.suffix
        transcodedContentType = child.transcodedContentType
        transcodedSuffix = child.transcodedSuffix
        duration = child.duration
        bitrate = child.bitrate
        samplingRate = child.samplingRate
        bitDepth = child.bitDepth
        path = child.path
        isVideo = child.isVideo
        userRating = child.userRating
        averageRating = child.averageRating
        playCount = child.playCount
        discNumber = child.discNumber
        created = child.created
        starred = child.starred
        albumId = child.albumId
        artistId = child.artistId
        type = child.type
        bookmarkPosition = child.bookmarkPosition
        originalWidth = child.originalWidth
        originalHeight = child.originalHeight
        replayGain = child.replayGain
        albumArtist = child.albumArtist
    }
}

@Keep
data class DownloadStack(
    var id: String,
    var view: String?,
)

/**
 * One snapshot of the downloads screen: everything it needs to paint, and the level of the
 * grouping stack that is on screen. Songs, stack and the grouping menu all publish into the same
 * value, so a filter change repaints from one trigger instead of relying on a second observer.
 */
@Keep
data class DownloadScreenContent(
    val songs: List<Child>?,
    val level: DownloadStack?,
) {
    companion object {
        /**
         * Snapshot for the screen: the current downloaded list plus the level on top of the
         * grouping stack. A menu selection changes [level] while the same list is carried along,
         * so the list is regrouped from the current data instead of a stale snapshot.
         */
        @JvmStatic
        fun of(songs: List<Child>?, stack: List<DownloadStack>?): DownloadScreenContent {
            return DownloadScreenContent(songs, stack?.lastOrNull())
        }
    }
}