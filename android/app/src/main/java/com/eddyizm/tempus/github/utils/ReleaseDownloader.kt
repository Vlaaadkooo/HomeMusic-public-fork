package com.eddyizm.tempus.github.utils

import android.content.Context
import com.eddyizm.tempus.github.models.Assets
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

object ReleaseDownloader {
    private const val UPDATE_DIR = "updates"
    private const val MAX_AGE_MS = 24 * 60 * 60 * 1000L
    private const val PROGRESS_STEP = 256 * 1024
    private val client: OkHttpClient by lazy { OkHttpClient() }

    fun interface ProgressListener {
        fun onProgress(downloaded: Long, total: Long)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun download(context: Context, asset: Assets, listener: ProgressListener): File {
        val url = asset.browserDownloadUrl?.trim().orEmpty()
        if (url.isEmpty()) throw IOException("Missing download URL")
        val dir = File(context.applicationContext.cacheDir, UPDATE_DIR)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Cannot create updates directory")
        cleanupOldFiles(dir)
        val name = asset.name?.let { File(it).name }
            ?.takeIf { it.endsWith(".apk", ignoreCase = true) && it.isNotBlank() }
            ?: "update.apk"
        val output = File(dir, name)
        val temp = File.createTempFile("download-", ".tmp", dir)
        try {
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                val body = response.body ?: throw IOException("Empty response")
                val total = body.contentLength().takeIf { it > 0 }
                    ?: asset.size?.toLong()?.takeIf { it > 0 }
                    ?: -1L
                var done = 0L
                var lastReported = 0L
                body.byteStream().use { input ->
                    temp.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            out.write(buffer, 0, count)
                            done += count
                            if (done - lastReported >= PROGRESS_STEP) {
                                lastReported = done
                                listener.onProgress(done, total)
                            }
                        }
                    }
                }
                listener.onProgress(done, total)
            }
            if (output.exists() && !output.delete()) throw IOException("Cannot replace ${output.name}")
            if (!temp.renameTo(output)) throw IOException("Cannot save ${output.name}")
            return output
        } catch (e: Exception) {
            temp.delete()
            throw if (e is IOException) e else IOException(e)
        }
    }

    @JvmStatic
    @JvmOverloads
    fun cleanupOldFiles(dir: File, now: Long = System.currentTimeMillis()) {
        val cutoff = now - MAX_AGE_MS
        dir.listFiles()?.forEach { file ->
            if (file.lastModified() < cutoff) file.delete()
        }
    }
}
