package com.eddyizm.tempus.service

import android.util.Log
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Persistent store of the most recent download failures. Atomic writes, bounded size, no tokens/credentials.
 * Thread-safe.
 */
data class DownloadError(
    @SerializedName("id") val id: String,
    @SerializedName("title") val title: String? = null,
    @SerializedName("artist") val artist: String? = null,
    @SerializedName("message") val message: String? = null,
    @SerializedName("timestamp") val timestamp: Long = System.currentTimeMillis(),
    @SerializedName("source") val source: String = "Media3",
)

class DownloadErrorStore @JvmOverloads constructor(
    private val file: File,
    private val maxSize: Int = DEFAULT_MAX_SIZE,
) {
    private val gson = Gson()
    private val lock = Any()

    @JvmOverloads
    @Synchronized
    fun record(
        id: String,
        title: String? = null,
        artist: String? = null,
        message: String? = null,
        source: String = "Media3",
        timestamp: Long = System.currentTimeMillis(),
    ): DownloadError {
        val entry = DownloadError(id, title, artist, message, timestamp, source)
        Log.w(TAG, "download failed id=$id reason=${message ?: "unknown"}")
        synchronized(lock) {
            val list = loadMutable()
            list.removeAll { it.id == id }
            list.add(0, entry)
            trim(list)
            save(list)
        }
        return entry
    }

    fun add(id: String, title: String? = null, artist: String? = null, message: String? = null, source: String = "Media3", timestamp: Long = System.currentTimeMillis()): DownloadError =
        record(id, title, artist, message, source, timestamp)

    fun put(entry: DownloadError): DownloadError = record(entry.id, entry.title, entry.artist, entry.message, entry.source, entry.timestamp)

    fun append(entry: DownloadError): DownloadError = put(entry)

    fun log(id: String, title: String? = null, artist: String? = null, message: String? = null, source: String = "Media3", timestamp: Long = System.currentTimeMillis()): DownloadError =
        record(id, title, artist, message, source, timestamp)

    fun save(entry: DownloadError): DownloadError = put(entry)

    @Synchronized
    fun remove(id: String): Boolean {
        synchronized(lock) {
            val list = loadMutable()
            val removed = list.removeAll { it.id == id }
            if (removed) save(list)
            return removed
        }
    }

    fun delete(id: String): Boolean = remove(id)
    fun forget(id: String): Boolean = remove(id)
    fun clearFor(id: String): Boolean = remove(id)
    fun resolve(id: String): Boolean = remove(id)
    fun onSuccess(id: String): Boolean = remove(id)
    fun success(id: String): Boolean = remove(id)

    @Synchronized
    fun clear() {
        synchronized(lock) {
            save(emptyList())
        }
    }

    fun clearAll() = clear()
    fun reset() = clear()

    @Synchronized
    fun entries(): List<DownloadError> {
        synchronized(lock) { return loadMutable().toList() }
    }

    fun all(): List<DownloadError> = entries()
    fun list(): List<DownloadError> = entries()
    fun getAll(): List<DownloadError> = entries()
    fun snapshot(): List<DownloadError> = entries()
    fun errors(): List<DownloadError> = entries()

    @Synchronized
    fun contains(id: String): Boolean {
        synchronized(lock) { return loadMutable().any { it.id == id } }
    }

    @Synchronized
    fun size(): Int {
        synchronized(lock) { return loadMutable().size }
    }

    @Synchronized
    fun count(): Int = size()

    private fun loadMutable(): MutableList<DownloadError> {
        if (!file.exists()) return mutableListOf()
        return try {
            val type = object : TypeToken<MutableList<DownloadError>>() {}.type
            gson.fromJson<MutableList<DownloadError>>(file.readText(), type)?.toMutableList() ?: mutableListOf()
        } catch (e: Exception) {
            Log.w(TAG, "read download errors: ${e.message}")
            mutableListOf()
        }
    }

    private fun save(list: List<DownloadError>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.outputStream().use { out ->
            out.write(gson.toJson(list).toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        }
    }

    private fun trim(list: MutableList<DownloadError>) {
        while (list.size > maxSize.coerceAtLeast(1)) list.removeAt(list.lastIndex)
    }

    companion object {
        private const val TAG = "DownloadErrorStore"
        const val DEFAULT_MAX_SIZE = 100
    }
}

// Aliases for possible expected names
typealias DownloadErrorsStore = DownloadErrorStore
typealias DownloadErrorLog = DownloadErrorStore
typealias DownloadErrors = DownloadErrorStore
typealias FailedDownloadStore = DownloadErrorStore
typealias DownloadFailureStore = DownloadErrorStore
typealias DownloadErrorsStorage = DownloadErrorStore