package com.eddyizm.tempus.model

import androidx.annotation.Keep
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** On-disk package size of one downloaded track (filesDir/offline_packages/<id>). */
@Keep
@Entity(tableName = "offline_package")
data class OfflinePackage @JvmOverloads constructor(
    @PrimaryKey
    @ColumnInfo(name = "song_id")
    val songId: String,
    @ColumnInfo(name = "package_size")
    val packageSize: Long = 0,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = 0,
    @ColumnInfo(name = "last_played_at", defaultValue = "0")
    val lastPlayedAt: Long = 0,
)
