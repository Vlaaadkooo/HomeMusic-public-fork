package com.eddyizm.tempus.repository;

import androidx.lifecycle.LiveData;

import com.eddyizm.tempus.App;
import com.eddyizm.tempus.database.AppDatabase;
import com.eddyizm.tempus.database.dao.LyricsDao;
import com.eddyizm.tempus.model.LyricsCache;
import com.eddyizm.tempus.util.OfflinePackageStore;

public class LyricsRepository {
    private final LyricsDao lyricsDao = AppDatabase.getInstance().lyricsDao();

    public LyricsCache getLyrics(String songId) {
        GetLyricsThreadSafe getLyricsThreadSafe = new GetLyricsThreadSafe(lyricsDao, songId);
        Thread thread = new Thread(getLyricsThreadSafe);
        thread.start();

        try {
            thread.join();
            return getLyricsThreadSafe.getLyrics();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }

        return null;
    }

    public LiveData<LyricsCache> observeLyrics(String songId) {
        return lyricsDao.observeOne(songId);
    }

    public LyricsCache getLyricsByArtistTitle(String artist, String title) {
        if (artist == null || title == null) return null;
        GetByArtistTitleThreadSafe getter = new GetByArtistTitleThreadSafe(lyricsDao, artist, title);
        Thread thread = new Thread(getter);
        thread.start();
        try {
            thread.join();
            LyricsCache cache = getter.getLyrics();
            if (cache == null) {
                // Secondary fallback is best-effort; no package read here.
            }
            return cache;
        } catch (InterruptedException e) {
            e.printStackTrace();
        }
        return null;
    }

    public void insert(LyricsCache lyricsCache) {
        InsertThreadSafe insert = new InsertThreadSafe(lyricsDao, lyricsCache);
        Thread thread = new Thread(insert);
        thread.start();
    }

    public void delete(String songId) {
        DeleteThreadSafe delete = new DeleteThreadSafe(lyricsDao, songId);
        Thread thread = new Thread(delete);
        thread.start();
    }

    private static class GetByArtistTitleThreadSafe implements Runnable {
        private final LyricsDao lyricsDao;
        private final String artist;
        private final String title;
        private LyricsCache lyricsCache;

        public GetByArtistTitleThreadSafe(LyricsDao lyricsDao, String artist, String title) {
            this.lyricsDao = lyricsDao;
            this.artist = artist;
            this.title = title;
        }

        @Override
        public void run() {
            lyricsCache = lyricsDao.getByArtistTitle(artist, title);
            if (lyricsCache == null && com.eddyizm.tempus.App.getContext() != null) {
                // Offline package fallback is keyed by song id; secondary lookup cannot resolve it.
            }
        }

        public LyricsCache getLyrics() {
            return lyricsCache;
        }
    }

    private static class GetLyricsThreadSafe implements Runnable {
        private final LyricsDao lyricsDao;
        private final String songId;
        private LyricsCache lyricsCache;

        public GetLyricsThreadSafe(LyricsDao lyricsDao, String songId) {
            this.lyricsDao = lyricsDao;
            this.songId = songId;
        }

        @Override
        public void run() {
            lyricsCache = lyricsDao.getOne(songId);
            if (lyricsCache == null) {
                lyricsCache = OfflinePackageStore.readLyrics(App.getContext(), songId);
            }
        }

        public LyricsCache getLyrics() {
            return lyricsCache;
        }
    }

    private static class InsertThreadSafe implements Runnable {
        private final LyricsDao lyricsDao;
        private final LyricsCache lyricsCache;

        public InsertThreadSafe(LyricsDao lyricsDao, LyricsCache lyricsCache) {
            this.lyricsDao = lyricsDao;
            this.lyricsCache = lyricsCache;
        }

        @Override
        public void run() {
            lyricsDao.insert(lyricsCache);
            OfflinePackageStore.writeAsync(App.getContext(), lyricsCache.getSongId());
        }
    }

    private static class DeleteThreadSafe implements Runnable {
        private final LyricsDao lyricsDao;
        private final String songId;

        public DeleteThreadSafe(LyricsDao lyricsDao, String songId) {
            this.lyricsDao = lyricsDao;
            this.songId = songId;
        }

        @Override
        public void run() {
            lyricsDao.delete(songId);
            OfflinePackageStore.writeAsync(App.getContext(), songId);
        }
    }
}