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
import java.util.LinkedHashMap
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

    @JvmStatic
    @Synchronized
    fun index(context: Context, treeUri: String) {
        val appContext = context.applicationContext
        val directory = runCatching {
            DocumentFile.fromTreeUri(appContext, Uri.parse(treeUri))
        }.getOrNull() ?: return
        if (!directory.canRead()) return

        val dao = AppDatabase.getInstance().downloadDao()
        val pendingMatches = mutableListOf<Pair<Download, IndexedAudioMetadata>>()
        val indexedUris = HashSet<String>()
        var matchesAdded = 0

        for (file in runCatching { directory.listFiles().toList() }.getOrDefault(emptyList())) {
            if (file == null || file.isDirectory || !file.exists()) continue
            val name = file.name ?: continue
            if (!isAudioFile(file, name)) continue
            val uri = file.uri.toString()
            if (!indexedUris.add(uri)) continue

            val metadata = readMetadata(appContext, file.uri, name)
            val recordsForUri = runCatching { dao.getAllByDownloadUri(uri) }.getOrDefault(emptyList())
            // A URI is one physical file. Repair legacy duplicate rows for it, preferring the
            // library ID so a local: row and its matched server row cannot both be displayed.
            val existing = recordsForUri.firstOrNull { !it.id.startsWith(LOCAL_ID_PREFIX) }
                ?: recordsForUri.firstOrNull()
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
                localDownload(uri, file, name, metadata).also(dao::insert)
            }
            if (existing != null) dao.deleteByDownloadUriExceptId(uri, record.id)

            if (record.id.startsWith(LOCAL_ID_PREFIX)) {
                pendingMatches += record to metadata
            }
        }

        // Local rows are committed before any network call, so «Скачанное» works offline.
        ExternalAudioReader.refreshCacheAsync()
        val downloadedById = LinkedHashMap<String, Download>()
        val roomCandidates = LinkedHashMap<String, AudioMatchCandidate>()
        runCatching { dao.getAllSync() }.getOrDefault(emptyList())
            .filterNot { it.id.startsWith(LOCAL_ID_PREFIX) }
            .forEach { row ->
                downloadedById[row.id] = row
                matchCandidate(row)?.let { roomCandidates[it.id] = it }
            }
        for ((localRecord, metadata) in pendingMatches) {
            val title = metadata.tags.title?.takeIf(String::isNotBlank) ?: continue
            val serverSongs = if (NetworkUtil.isOffline()) emptyList() else searchLibrary(title).orEmpty()
            val candidatesById = LinkedHashMap<String, AudioMatchCandidate>()
            serverSongs.mapNotNull(::matchCandidate).forEach { candidatesById[it.id] = it }
            roomCandidates.values.forEach { candidatesById.putIfAbsent(it.id, it) }
            val match = ExternalAudioMatch.findUniqueMatch(
                metadata.tags,
                candidatesById.values.toList(),
            ) ?: continue

            val matchedChild = serverSongs.firstOrNull { it.id == match.id }
                ?: downloadedById[match.id]
                ?: continue
            val existingMatch = runCatching { dao.getOne(match.id) }.getOrNull()
            val keepUri = existingMatch?.downloadUri
                ?.takeIf { hasAvailableLocalUri(appContext, it) }
                ?: localRecord.downloadUri
            val merged = ExternalAudioMatch.mergeMatchedDownload(
                matchedChild,
                existingMatch,
                keepUri,
                metadata.embeddedCoverArtId,
            ).also(dao::insert)
            downloadedById[merged.id] = merged
            matchCandidate(merged)?.let { roomCandidates[it.id] = it }
            // Do not show the same track twice when the library already had a Room row.
            dao.deleteByIdAndUri(localRecord.id, localRecord.downloadUri.orEmpty())
            matchesAdded++
        }
        if (matchesAdded > 0) ExternalAudioReader.refreshCacheAsync()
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

    private fun readMetadata(context: Context, uri: Uri, name: String): IndexedAudioMetadata {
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
                embeddedCoverArtId = runCatching {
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
            else -> true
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

    private data class IndexedAudioMetadata(
        val tags: AudioMatchMetadata,
        val embeddedCoverArtId: String?,
    )
}
