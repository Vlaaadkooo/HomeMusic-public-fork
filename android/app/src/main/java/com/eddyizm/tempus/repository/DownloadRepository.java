package com.eddyizm.tempus.repository;

import androidx.lifecycle.LiveData;

import com.eddyizm.tempus.App;
import com.eddyizm.tempus.database.AppDatabase;
import com.eddyizm.tempus.database.dao.DownloadDao;
import com.eddyizm.tempus.database.dao.FavoriteDao;
import com.eddyizm.tempus.model.Download;
import com.eddyizm.tempus.model.Favorite;
import com.eddyizm.tempus.util.OfflineCoverArt;
import com.eddyizm.tempus.util.OfflinePackageStore;

import java.util.ArrayList;
import java.util.List;

public class DownloadRepository {
    private final DownloadDao downloadDao = AppDatabase.getInstance().downloadDao();

    public LiveData<List<Download>> getLiveDownload() {
        return downloadDao.getAll();
    }

    public List<Download> getAllDownloads() {
        GetAllDownloadsThreadSafe getDownloads = new GetAllDownloadsThreadSafe(downloadDao);
        Thread thread = new Thread(getDownloads);
        thread.start();

        try {
            thread.join();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }

        return getDownloads.getDownloads();
    }

    public Download getDownload(String id) {
        Download download = null;

        GetDownloadThreadSafe getDownloadThreadSafe = new GetDownloadThreadSafe(downloadDao, id);
        Thread thread = new Thread(getDownloadThreadSafe);
        thread.start();

        try {
            thread.join();
            download = getDownloadThreadSafe.getDownload();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }

        return download;
    }

    private static class GetAllDownloadsThreadSafe implements Runnable {
        private final DownloadDao downloadDao;
        private List<Download> downloads;

        public GetAllDownloadsThreadSafe(DownloadDao downloadDao) {
            this.downloadDao = downloadDao;
        }

        @Override
        public void run() {
            downloads = downloadDao.getAllSync();
        }

        public List<Download> getDownloads() {
            return downloads;
        }
    }

    private static class GetDownloadThreadSafe implements Runnable {
        private final DownloadDao downloadDao;
        private final String id;
        private Download download;

        public GetDownloadThreadSafe(DownloadDao downloadDao, String id) {
            this.downloadDao = downloadDao;
            this.id = id;
        }

        @Override
        public void run() {
            download = downloadDao.getOne(id);
        }

        public Download getDownload() {
            return download;
        }
    }

    public void insert(Download download) {
        InsertThreadSafe insert = new InsertThreadSafe(downloadDao, download);
        Thread thread = new Thread(insert);
        thread.start();
    }

    private static class InsertThreadSafe implements Runnable {
        private final DownloadDao downloadDao;
        private final Download download;

        public InsertThreadSafe(DownloadDao downloadDao, Download download) {
            this.downloadDao = downloadDao;
            this.download = download;
        }

        @Override
        public void run() {
            downloadDao.insert(download);
        }
    }

    public void update(String id) {
        UpdateThreadSafe update = new UpdateThreadSafe(downloadDao, id);
        Thread thread = new Thread(update);
        thread.start();
    }

    private static class UpdateThreadSafe implements Runnable {
        private final DownloadDao downloadDao;
        private final String id;

        public UpdateThreadSafe(DownloadDao downloadDao, String id) {
            this.downloadDao = downloadDao;
            this.id = id;
        }

        @Override
        public void run() {
            downloadDao.update(id);
        }
    }

    public void insertAll(List<Download> downloads) {
        InsertAllThreadSafe insertAll = new InsertAllThreadSafe(downloadDao, downloads);
        Thread thread = new Thread(insertAll);
        thread.start();
    }

    private static class InsertAllThreadSafe implements Runnable {
        private final DownloadDao downloadDao;
        private final List<Download> downloads;

        public InsertAllThreadSafe(DownloadDao downloadDao, List<Download> downloads) {
            this.downloadDao = downloadDao;
            this.downloads = downloads;
        }

        @Override
        public void run() {
            downloadDao.insertAll(downloads);
        }
    }

    public void deleteAll() {
        DeleteAllThreadSafe deleteAll = new DeleteAllThreadSafe(downloadDao);
        Thread thread = new Thread(deleteAll);
        thread.start();
    }

    private static class DeleteAllThreadSafe implements Runnable {
        private final DownloadDao downloadDao;

        public DeleteAllThreadSafe(DownloadDao downloadDao) {
            this.downloadDao = downloadDao;
        }

        @Override
        public void run() {
            downloadDao.deleteAll();
            OfflineCoverArt.eraseAll(App.getContext());
            OfflinePackageStore.eraseAll(App.getContext());
        }
    }

    public void delete(String id) {
        Thread thread = new Thread(() -> {
            String coverId = downloadDao.getOfflineCoverId(id);
            downloadDao.delete(id);
            cleanupCoverIfUnused(coverId);
            OfflinePackageStore.deleteSync(App.getContext(), id);
        });
        thread.start();
    }

    public void deleteByDownloadUri(String uri) {
        Thread thread = new Thread(() -> {
            List<String> ids = downloadDao.getIdsByDownloadUri(uri);
            List<String> coverIds = downloadDao.getOfflineCoverIdsByDownloadUri(uri);
            downloadDao.deleteByDownloadUri(uri);
            for (String coverId : coverIds) cleanupCoverIfUnused(coverId);
            for (String id : ids) OfflinePackageStore.deleteSync(App.getContext(), id);
        });
        thread.start();
    }

    public void delete(List<String> ids) {
        Thread thread = new Thread(() -> {
            List<String> coverIds = downloadDao.getOfflineCoverIdsByIds(ids);
            downloadDao.deleteByIds(ids);
            for (String coverId : coverIds) cleanupCoverIfUnused(coverId);
            for (String id : ids) OfflinePackageStore.deleteSync(App.getContext(), id);
        });
        thread.start();
    }

    /**
     * Stores the local cover on a row. Runs on the caller's background thread and retries briefly
     * because the row's insert is dispatched on its own thread.
     */
    public boolean updateOfflineCoverId(String id, String coverId) {
        for (int attempt = 0; attempt < 20; attempt++) {
            if (downloadDao.setOfflineCoverId(id, coverId) > 0) return true;
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    public void deleteOfflineCoverIfUnused(String coverId) {
        cleanupCoverIfUnused(coverId);
    }

    private void cleanupCoverIfUnused(String coverId) {
        if (coverId == null || coverId.isEmpty()) return;
        if (downloadDao.countByOfflineCoverId(coverId) == 0) {
            OfflineCoverArt.deleteLocalCover(App.getContext(), coverId);
        }
    }
}
