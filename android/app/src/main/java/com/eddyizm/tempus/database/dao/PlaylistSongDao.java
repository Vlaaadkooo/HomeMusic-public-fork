package com.eddyizm.tempus.database.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.eddyizm.tempus.model.PlaylistSong;

import java.util.List;

@Dao
public interface PlaylistSongDao {
    @Query("SELECT * FROM playlist_song WHERE playlist_id = :playlistId")
    LiveData<List<PlaylistSong>> getSongsForPlaylist(String playlistId);

    // The rowid order is the order the songs were written in, which is the playlist's own.
    @Query("SELECT * FROM playlist_song WHERE playlist_id = :playlistId ORDER BY rowid")
    List<PlaylistSong> getSongsForPlaylistSync(String playlistId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAll(List<PlaylistSong> playlistSongs);

    @Query("DELETE FROM playlist_song WHERE playlist_id = :playlistId")
    void deleteForPlaylist(String playlistId);

    @Query("DELETE FROM playlist_song")
    void deleteAll();
}
