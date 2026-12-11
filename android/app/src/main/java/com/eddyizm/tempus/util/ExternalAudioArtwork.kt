package com.eddyizm.tempus.util

import android.content.Context
import java.io.File
import java.security.MessageDigest

/** App-private cache for embedded artwork in externally indexed audio files. */
object ExternalAudioArtwork {
    private const val PREFIX = "ea_"
    private const val DIRECTORY = "external_audio_artwork"

    @JvmStatic
    fun store(context: Context, bytes: ByteArray?): String? {
        val artworkBytes = bytes?.takeIf { it.isNotEmpty() } ?: return null
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(artworkBytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val directory = File(context.applicationContext.cacheDir, DIRECTORY)
        if (!directory.exists() && !directory.mkdirs()) return null
        val artwork = File(directory, hash)
        if (!artwork.isFile) {
            val temporary = File(directory, "$hash.tmp")
            return runCatching {
                temporary.writeBytes(artworkBytes)
                if (!temporary.renameTo(artwork) && !artwork.isFile) return null
                temporary.delete()
                PREFIX + hash
            }.getOrNull()
        }
        return PREFIX + hash
    }

    @JvmStatic
    fun getFile(context: Context, artworkId: String): File? {
        if (!artworkId.startsWith(PREFIX)) return null
        val hash = artworkId.removePrefix(PREFIX)
        if (!isValidHash(hash)) return null
        return File(File(context.applicationContext.cacheDir, DIRECTORY), hash)
            .takeIf(File::isFile)
    }

    internal fun isValidHash(hash: String): Boolean =
        hash.length == 64 && hash.all { it in '0'..'9' || it in 'a'..'f' }
}
