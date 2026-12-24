package com.eddyizm.tempus.util

import android.os.Bundle
import com.eddyizm.tempus.subsonic.models.Child

object TrackVersion {

    @JvmStatic
    fun of(child: Child?): String? {
        if (child == null) return null
        return of(
            child.size,
            child.duration,
            child.bitrate,
            child.suffix,
            child.contentType,
            child.path
        )
    }

    @JvmStatic
    fun of(
        size: Long?,
        duration: Int?,
        bitrate: Int?,
        suffix: String?,
        contentType: String?,
        path: String?
    ): String? {
        val knownSize = size != null && size > 0L
        val knownDuration = duration != null && duration > 0
        val knownBitrate = bitrate != null && bitrate > 0
        val knownSuffix = !suffix.isNullOrBlank()
        val knownContentType = !contentType.isNullOrBlank()
        val knownPath = !path.isNullOrBlank()
        if (!knownSize && !knownDuration && !knownBitrate && !knownSuffix && !knownContentType && !knownPath) {
            return null
        }
        return buildString {
            append("s=").append(if (knownSize) size else "")
            append("|d=").append(if (knownDuration) duration else "")
            append("|b=").append(if (knownBitrate) bitrate else "")
            append("|x=").append(suffix.orEmpty())
            append("|c=").append(contentType.orEmpty())
            append("|p=").append(path.orEmpty())
        }
    }

    @JvmStatic
    fun fromBundle(bundle: Bundle?): String? {
        if (bundle == null) return null
        val size = if (bundle.containsKey("size")) bundle.getLong("size") else null
        val duration = if (bundle.containsKey("duration")) bundle.getInt("duration") else null
        val bitrate = if (bundle.containsKey("bitrate")) bundle.getInt("bitrate") else null
        val suffix = if (bundle.containsKey("suffix")) bundle.getString("suffix") else null
        val contentType = if (bundle.containsKey("contentType")) bundle.getString("contentType") else null
        val path = if (bundle.containsKey("path")) bundle.getString("path") else null
        return of(size, duration, bitrate, suffix, contentType, path)
    }
}
