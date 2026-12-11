package com.eddyizm.tempus.util

import com.eddyizm.tempus.model.Download
import com.eddyizm.tempus.subsonic.models.Child
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** Metadata read from a file and the matching fields returned by the library search. */
data class AudioMatchMetadata(
    val title: String?,
    val artist: String? = null,
    val album: String? = null,
    val durationSeconds: Int? = null,
)

data class AudioMatchCandidate(
    val id: String,
    val title: String?,
    val artist: String? = null,
    val album: String? = null,
    val durationSeconds: Int? = null,
)

/**
 * Conservative matching for files that do not carry the Navidrome song ID.
 * A title must match after formatting normalization. Duration and artist disambiguate
 * incomplete metadata; ambiguous candidates are deliberately left as local-only files.
 */
object ExternalAudioMatch {
    private val LEADING_TRACK_NUMBER = Regex("^\\s*\\d{1,3}\\s*[-._)]\\s*")
    private val ALBUM_IN_PARENTHESES = Regex("^(.*?)\\s*\\(([^()]*)\\)$")
    private val ARTIST_SEPARATOR = Regex("\\s+-\\s+")
    private val FEATURING = Regex("(?i)\\b(feat(?:uring)?|ft)\\b")

    fun findUniqueMatch(
        file: AudioMatchMetadata,
        candidates: List<AudioMatchCandidate>,
    ): AudioMatchCandidate? {
        val title = normalize(file.title)
        if (title.isEmpty()) return null

        val eligible = candidates.distinctBy { it.id }.mapNotNull { candidate ->
            if (candidate.id.isBlank() || normalize(candidate.title) != title) return@mapNotNull null

            val fileArtist = normalize(file.artist)
            val candidateArtist = normalize(candidate.artist)
            val artistMatches = fileArtist.isNotEmpty() && candidateArtist.isNotEmpty() &&
                fileArtist == candidateArtist
            if (fileArtist.isNotEmpty() && candidateArtist.isNotEmpty() && !artistMatches) {
                return@mapNotNull null
            }

            val fileDuration = file.durationSeconds?.takeIf { it > 0 }
            val candidateDuration = candidate.durationSeconds?.takeIf { it > 0 }
            val durationDifference = if (fileDuration != null && candidateDuration != null) {
                kotlin.math.abs(fileDuration - candidateDuration)
            } else {
                null
            }

            // A duration mismatch can indicate a different edit/remaster, not merely a tag difference.
            if (durationDifference != null && durationDifference > durationTolerance(fileDuration!!)) {
                return@mapNotNull null
            }

            // If either artist is absent, duration is required to avoid linking a common title
            // (e.g. "Intro") to the wrong library song.
            if (!artistMatches && durationDifference == null) return@mapNotNull null

            val albumMatches = normalize(file.album).isNotEmpty() &&
                normalize(file.album) == normalize(candidate.album)
            CandidateScore(
                candidate = candidate,
                artistMatches = artistMatches,
                albumMatches = albumMatches,
                durationDifference = durationDifference ?: Int.MAX_VALUE,
            )
        }.sortedWith(
            compareByDescending<CandidateScore> { it.artistMatches }
                .thenByDescending { it.albumMatches }
                .thenBy { it.durationDifference }
        )

        val best = eligible.firstOrNull() ?: return null
        val tied = eligible.drop(1).firstOrNull {
            it.artistMatches == best.artistMatches &&
                it.albumMatches == best.albumMatches &&
                it.durationDifference == best.durationDifference
        }
        return if (tied == null) best.candidate else null
    }

    /** Fallback for files without useful embedded title/artist tags. */
    @JvmStatic
    fun fromFileName(fileName: String): AudioMatchMetadata {
        val withoutExtension = fileName.substringBeforeLast('.', fileName)
            .replace(LEADING_TRACK_NUMBER, "")
            .trim()

        val albumMatch = ALBUM_IN_PARENTHESES.matchEntire(withoutExtension)
        val withoutAlbum = albumMatch?.groupValues?.get(1)?.trim() ?: withoutExtension
        val album = albumMatch?.groupValues?.get(2)?.trim()?.takeIf(String::isNotEmpty)
        val separator = ARTIST_SEPARATOR.find(withoutAlbum)
        if (separator == null) return AudioMatchMetadata(title = withoutAlbum, album = album)

        return AudioMatchMetadata(
            title = withoutAlbum.substring(separator.range.last + 1).trim(),
            artist = withoutAlbum.substring(0, separator.range.first).trim().takeIf(String::isNotEmpty),
            album = album,
        )
    }

    fun localId(uri: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(uri.toByteArray(Charsets.UTF_8))
        return "local:" + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** Prefer artwork in order of authoritative library metadata, saved cache, then file tags. */
    @JvmStatic
    fun preferredCoverArtId(matched: String?, cached: String?, embedded: String?): String? =
        matched?.takeIf(String::isNotBlank)
            ?: cached?.takeIf(String::isNotBlank)
            ?: embedded?.takeIf(String::isNotBlank)

    /**
     * Keep an existing library row (and its user/download metadata) while filling gaps from the
     * freshly matched server result. The indexed file URI is used only when there is no usable
     * local URI already attached to the library row.
     */
    @JvmStatic
    fun mergeMatchedDownload(
        matched: Child,
        existing: Download?,
        downloadUri: String?,
        embeddedCoverArtId: String?,
    ): Download {
        val merged = existing ?: Download(matched)
        if (existing != null) {
            if (merged.title.isNullOrBlank()) merged.title = matched.title
            if (merged.artist.isNullOrBlank()) merged.artist = matched.artist
            if (merged.album.isNullOrBlank()) merged.album = matched.album
            if (merged.albumId.isNullOrBlank()) merged.albumId = matched.albumId
            if (merged.artistId.isNullOrBlank()) merged.artistId = matched.artistId
            if (merged.albumArtist.isNullOrBlank()) merged.albumArtist = matched.albumArtist
            if (merged.duration == null || merged.duration == 0) merged.duration = matched.duration
            if (merged.track == null) merged.track = matched.track
            if (merged.discNumber == null) merged.discNumber = matched.discNumber
            if (merged.year == null) merged.year = matched.year
            if (merged.genre.isNullOrBlank()) merged.genre = matched.genre
            if (merged.coverArtId.isNullOrBlank()) merged.coverArtId = matched.coverArtId
        }
        merged.coverArtId = preferredCoverArtId(
            matched.coverArtId,
            merged.coverArtId,
            embeddedCoverArtId,
        )
        merged.downloadState = 1
        merged.downloadUri = downloadUri
        return merged
    }

    /** Removes the last extension; a leading dot or a trailing dot is not an extension. */
    @JvmStatic
    fun stripLastExtension(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot >= 0 && dot < fileName.length - 1) fileName.substring(0, dot) else fileName
    }

    @JvmStatic
    fun normalize(value: String?): String {
        if (value.isNullOrBlank()) return ""
        val decomposed = Normalizer.normalize(value, Normalizer.Form.NFKD)
        val withoutMarks = keepCodePoints(decomposed) { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        val withoutFeaturingPunctuation = withoutMarks.replace(FEATURING, " ")
        return keepCodePoints(withoutFeaturingPunctuation.lowercase(Locale.ROOT), ::isLetterOrNumber)
    }

    private inline fun keepCodePoints(text: String, keep: (Int) -> Boolean): String {
        val builder = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            if (keep(codePoint)) builder.appendCodePoint(codePoint)
            index += Character.charCount(codePoint)
        }
        return builder.toString()
    }

    private fun isLetterOrNumber(codePoint: Int): Boolean =
        Character.isLetter(codePoint) || when (Character.getType(codePoint)) {
            Character.DECIMAL_DIGIT_NUMBER.toInt(),
            Character.LETTER_NUMBER.toInt(),
            Character.OTHER_NUMBER.toInt() -> true
            else -> false
        }

    private fun durationTolerance(duration: Int): Int = maxOf(3, (duration * 0.02).toInt())

    private data class CandidateScore(
        val candidate: AudioMatchCandidate,
        val artistMatches: Boolean,
        val albumMatches: Boolean,
        val durationDifference: Int,
    )
}

/**
 * Library songs bucketed by their normalized title. A folder refresh checks every new file against
 * the whole downloaded library; bucketing keeps that to the songs that can match at all, instead of
 * copying the full library into a fresh list for each file. [candidatesFor] returns exactly the
 * candidates [ExternalAudioMatch.findUniqueMatch] would keep for that title.
 */
class AudioMatchCandidateIndex {
    private val keyById = HashMap<String, String>()
    private val byTitle = HashMap<String, LinkedHashMap<String, AudioMatchCandidate>>()

    fun put(candidate: AudioMatchCandidate) {
        if (candidate.id.isBlank()) return
        val key = ExternalAudioMatch.normalize(candidate.title)
        val previous = keyById.put(candidate.id, key)
        if (previous != null && previous != key) {
            val bucket = byTitle[previous]
            bucket?.remove(candidate.id)
            if (bucket != null && bucket.isEmpty()) byTitle.remove(previous)
        }
        byTitle.getOrPut(key) { LinkedHashMap() }[candidate.id] = candidate
    }

    fun candidatesFor(title: String?): List<AudioMatchCandidate> {
        val key = ExternalAudioMatch.normalize(title)
        if (key.isEmpty()) return emptyList()
        return byTitle[key]?.values?.toList().orEmpty()
    }
}
