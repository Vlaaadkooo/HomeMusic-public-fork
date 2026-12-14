package com.eddyizm.tempus.util

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.eddyizm.tempus.App
import com.eddyizm.tempus.database.AppDatabase
import com.eddyizm.tempus.model.Download
import com.eddyizm.tempus.subsonic.base.ApiResponse
import com.eddyizm.tempus.subsonic.models.Child
import retrofit2.Response
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Imports the index of audio already present in the selected SAF folder into Room.
 * It reads files only; it never creates, renames, overwrites, or deletes folder contents.
 */
object ExternalAudioIndexer {
    private val audioExtensions = setOf(
        "aac", "aiff", "alac", "ape", "flac", "m4a", "m4b", "mp3", "oga", "ogg",
        "opus", "wav", "wma",
    )

    /** Returns how many files got a new library row; files that were already indexed do not count. */
    @JvmStatic
    @Synchronized
    fun index(context: Context, treeUri: String): Int {
        val appContext = context.applicationContext
        val directory = runCatching {
            DocumentFile.fromTreeUri(appContext, Uri.parse(treeUri))
        }.getOrNull() ?: return 0
        if (!directory.canRead()) return 0

        val database = AppDatabase.getInstance()
        val dao = database.downloadDao()
        val pendingMatches = mutableListOf<Pair<Download, IndexedAudioMetadata>>()
        val files = ArrayList<IndexedFile>()
        val indexedUris = HashSet<String>()
        var newRows = 0

        for (file in ExternalAudioFiles.files(directory)) {
            if (!file.exists()) continue
            val name = file.name ?: continue
            if (!isAudioFile(file, name)) continue
            val uri = file.uri.toString()
            if (!indexedUris.add(uri)) continue
            files += IndexedFile(file, name, uri)
        }

        // Rows are written in batches: each committed write re-runs the Downloads screen's live query
        // over the whole table, so one transaction per batch instead of one per file keeps that bounded.
        for (batch in files.chunked(FILE_BATCH)) {
            val scanned = batch.map { indexed ->
                val recordsForUri = runCatching { dao.getAllByDownloadUri(indexed.uri) }.getOrDefault(emptyList())
                // A URI is one physical file. Repair legacy duplicate rows for it, preferring the
                // library ID so a local: row and its matched server row cannot both be displayed.
                val existing = recordsForUri.firstOrNull { !it.id.startsWith(LOCAL_ID_PREFIX) }
                    ?: recordsForUri.firstOrNull()
                // An existing library row keeps its artwork, so its embedded picture is not decoded again;
                // so does a local row whose cover is still in the artwork cache.
                val needsCover = existing == null ||
                    existing.coverArtId.isNullOrBlank() ||
                    (existing.id.startsWith(LOCAL_ID_PREFIX) &&
                        ExternalAudioArtwork.getFile(appContext, existing.coverArtId.orEmpty()) == null)
                ScannedFile(
                    indexed,
                    existing,
                    readMetadata(appContext, indexed.file.uri, indexed.name, needsCover),
                )
            }

            database.runInTransaction(Runnable {
                for ((indexed, existing, metadata) in scanned) {
                    val file = indexed.file
                    val name = indexed.name
                    val uri = indexed.uri
                    val record = if (existing != null) {
                        if (existing.id.startsWith(LOCAL_ID_PREFIX)) {
                            localDownload(uri, file, name, metadata).also {
                                it.playlistId = existing.playlistId
                                it.playlistName = existing.playlistName
                                if (it.coverArtId.isNullOrBlank()) it.coverArtId = existing.coverArtId
                                if (it.title.isNullOrBlank()) it.title = existing.title
                                if (it.artist.isNullOrBlank()) it.artist = existing.artist
                                if (it.album.isNullOrBlank()) it.album = existing.album
                                dao.insert(it)
                            }
                        } else {
                            existing.coverArtId = ExternalAudioMatch.preferredCoverArtId(
                                existing.coverArtId,
                                existing.coverArtId,
                                metadata.embeddedCoverArtId,
                            )
                            if (existing.downloadState != 1) existing.downloadState = 1
                            if (existing.downloadUri.isNullOrBlank()) existing.downloadUri = uri
                            dao.insert(existing)
                            existing
                        }
                    } else {
                        newRows++
                        localDownload(uri, file, name, metadata).also(dao::insert)
                    }
                    if (existing != null) dao.deleteByDownloadUriExceptId(uri, record.id)

                    if (record.id.startsWith(LOCAL_ID_PREFIX)) {
                        pendingMatches += record to metadata
                    }
                }
            })
        }

        // Local rows are committed before any network call, so «Скачанное» works offline.
        ExternalAudioReader.refreshCacheAsync()
        var matchesAdded = 0
        val roomIndex = AudioMatchCandidateIndex()
        runCatching { dao.getAllSync() }.getOrDefault(emptyList())
            .filterNot { it.id.startsWith(LOCAL_ID_PREFIX) }
            .forEach { row -> matchCandidate(row)?.let(roomIndex::put) }
        for ((localRecord, metadata) in pendingMatches) {
            val title = metadata.tags.title?.takeIf(String::isNotBlank) ?: continue
            val serverSongs = if (NetworkUtil.isOffline()) emptyList() else searchLibrary(title).orEmpty()
            val match = ExternalAudioMatch.findUniqueMatch(
                metadata.tags,
                serverSongs.mapNotNull(::matchCandidate) + roomIndex.candidatesFor(title),
            ) ?: continue

            val existingMatch = runCatching { dao.getOne(match.id) }.getOrNull()
            val matchedChild = serverSongs.firstOrNull { it.id == match.id }
                ?: existingMatch
                ?: continue
            val keepUri = existingMatch?.downloadUri
                ?.takeIf { hasAvailableLocalUri(appContext, it) }
                ?: localRecord.downloadUri
            val merged = ExternalAudioMatch.mergeMatchedDownload(
                matchedChild,
                existingMatch,
                keepUri,
                metadata.embeddedCoverArtId,
            ).also(dao::insert)
            matchCandidate(merged)?.let(roomIndex::put)
            // Do not show the same track twice when the library already had a Room row.
            dao.deleteByIdAndUri(localRecord.id, localRecord.downloadUri.orEmpty())
            matchesAdded++
        }
        if (matchesAdded > 0) ExternalAudioReader.refreshCacheAsync()
        return newRows
    }

    private fun matchCandidate(child: Child): AudioMatchCandidate? {
        val id = child.id.takeIf(String::isNotBlank) ?: return null
        return AudioMatchCandidate(
            id = id,
            title = child.title,
            artist = child.artist,
            album = child.album,
            durationSeconds = child.duration?.takeIf { it > 0 },
        )
    }

    private fun localDownload(
        uri: String,
        file: DocumentFile,
        name: String,
        indexedMetadata: IndexedAudioMetadata,
    ): Download {
        val metadata = indexedMetadata.tags
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val duration = metadata.durationSeconds
        return Download(ExternalAudioMatch.localId(uri)).apply {
            title = metadata.title?.takeIf(String::isNotBlank) ?: ExternalAudioMatch.fromFileName(name).title
            artist = metadata.artist?.takeIf(String::isNotBlank)
                ?: ExternalAudioMatch.fromFileName(name).artist
            album = metadata.album?.takeIf(String::isNotBlank)
                ?: ExternalAudioMatch.fromFileName(name).album
            this.duration = duration
            size = file.length().takeIf { it > 0 }
            suffix = extension.takeIf(String::isNotBlank)
            contentType = file.type ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            path = name
            coverArtId = indexedMetadata.embeddedCoverArtId
            downloadState = 1
            downloadUri = uri
        }
    }

    private fun readMetadata(context: Context, uri: Uri, name: String, withCover: Boolean): IndexedAudioMetadata {
        val fallback = ExternalAudioMatch.fromFileName(name)
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            fun value(key: Int): String? = retriever.extractMetadata(key)?.trim()?.takeIf(String::isNotEmpty)
            val durationSeconds = value(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.div(1000L)?.takeIf { it > 0 }?.toInt()
            IndexedAudioMetadata(
                tags = AudioMatchMetadata(
                    title = value(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: fallback.title,
                    artist = value(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: fallback.artist,
                    album = value(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: fallback.album,
                    durationSeconds = durationSeconds,
                ),
                embeddedCoverArtId = if (!withCover) null else runCatching {
                    ExternalAudioArtwork.store(context, retriever.embeddedPicture)
                }.getOrNull(),
            )
        } catch (_: Exception) {
            IndexedAudioMetadata(fallback, null)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun isAudioFile(file: DocumentFile, name: String): Boolean {
        val mimeType = file.type
        if (mimeType?.startsWith("audio/", ignoreCase = true) == true) return true
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return extension in audioExtensions
    }

    private fun hasAvailableLocalUri(context: Context, value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return false
        return when (uri.scheme?.lowercase(Locale.ROOT)) {
            "content" -> runCatching {
                DocumentFile.fromSingleUri(context, uri)?.exists() == true
            }.getOrDefault(false)
            "file" -> uri.path?.let { File(it).exists() } == true
            else -> false
        }
    }

    private fun searchLibrary(title: String): List<Child>? = try {
        val response: Response<ApiResponse> = App.getSubsonicClientInstance(false)
            .getSearchingClient()
            .search3(title, 100, 0, 0, 0, 0, 0)
            .execute()
        if (response.isSuccessful) {
            response.body()?.subsonicResponse?.searchResult3?.songs
        } else {
            null
        }
    } catch (_: IOException) {
        null
    } catch (_: Exception) {
        null
    }

    private const val LOCAL_ID_PREFIX = "local:"

    private const val FILE_BATCH = 25

    private data class IndexedFile(
        val file: DocumentFile,
        val name: String,
        val uri: String,
    )

    private data class ScannedFile(
        val indexed: IndexedFile,
        val existing: Download?,
        val metadata: IndexedAudioMetadata,
    )

    private data class IndexedAudioMetadata(
        val tags: AudioMatchMetadata,
        val embeddedCoverArtId: String?,
    )
}
