package com.eddyizm.tempus.database.dao;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.eddyizm.tempus.model.OfflinePackage;

import java.util.List;

@Dao
public interface OfflinePackageDao {
    @Query("SELECT * FROM offline_package WHERE song_id = :songId")
    OfflinePackage getOne(String songId);

    @Query("SELECT * FROM offline_package")
    List<OfflinePackage> getAll();

    @Query("SELECT package_size FROM offline_package WHERE song_id = :songId")
    Long getSize(String songId);

    @Query("SELECT COALESCE(SUM(package_size), 0) FROM offline_package")
    long getTotalSize();

    @Query("SELECT COUNT(*) FROM offline_package")
    int getCount();

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(OfflinePackage offlinePackage);

    @Query("UPDATE offline_package SET last_played_at = :timestamp WHERE song_id = :songId")
    int setLastPlayedAt(String songId, long timestamp);

    @Query("DELETE FROM offline_package WHERE song_id = :songId")
    void delete(String songId);

    @Query("DELETE FROM offline_package")
    void deleteAll();
}
