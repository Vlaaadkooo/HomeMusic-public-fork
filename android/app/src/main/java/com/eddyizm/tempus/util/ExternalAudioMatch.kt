package com.eddyizm.tempus.util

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
    fun findUniqueMatch(
        file: AudioMatchMetadata,
        candidates: List<AudioMatchCandidate>,
    ): AudioMatchCandidate? {
        val title = normalize(file.title)
        if (title.isEmpty()) return null

        val eligible = candidates.mapNotNull { candidate ->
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
            .replace(Regex("^\\s*\\d{1,3}\\s*[-._)]\\s*"), "")
            .trim()

        val albumMatch = Regex("^(.*?)\\s*\\(([^()]*)\\)$").matchEntire(withoutExtension)
        val withoutAlbum = albumMatch?.groupValues?.get(1)?.trim() ?: withoutExtension
        val album = albumMatch?.groupValues?.get(2)?.trim()?.takeIf(String::isNotEmpty)
        val separator = Regex("\\s+-\\s+").find(withoutAlbum)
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

    @JvmStatic
    fun normalize(value: String?): String {
        if (value.isNullOrBlank()) return ""
        val decomposed = Normalizer.normalize(value, Normalizer.Form.NFKD)
        val withoutMarks = decomposed.replace(Regex("\\p{Mn}+"), "")
        val withoutFeaturingPunctuation = withoutMarks
            .replace(Regex("(?i)\\b(feat(?:uring)?|ft)\\b"), " ")
        return withoutFeaturingPunctuation
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), "")
    }

    private fun durationTolerance(duration: Int): Int = maxOf(3, (duration * 0.02).toInt())

    private data class CandidateScore(
        val candidate: AudioMatchCandidate,
        val artistMatches: Boolean,
        val albumMatches: Boolean,
        val durationDifference: Int,
    )
}
