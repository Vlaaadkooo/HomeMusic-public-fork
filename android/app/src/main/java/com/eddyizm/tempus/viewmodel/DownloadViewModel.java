package com.eddyizm.tempus.viewmodel;

import android.app.Application;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.documentfile.provider.DocumentFile;
import androidx.media3.common.util.UnstableApi;

import com.eddyizm.tempus.model.Download;
import com.eddyizm.tempus.model.DownloadStack;
import com.eddyizm.tempus.repository.DownloadRepository;
import com.eddyizm.tempus.service.DownloadProgressState;
import com.eddyizm.tempus.service.DownloadScreenStatus;
import com.eddyizm.tempus.service.DownloaderService;
import com.eddyizm.tempus.subsonic.models.Child;
import com.eddyizm.tempus.ui.adapter.DownloadGrouping;
import com.eddyizm.tempus.util.ExternalAudioReader;
import com.eddyizm.tempus.util.ExternalAudioIndexer;
import com.eddyizm.tempus.util.Preferences;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@UnstableApi
public class DownloadViewModel extends AndroidViewModel {
    private static final String TAG = "DownloadViewModel";
    public static final int REFRESH_FAILED = -2;

    private final DownloadRepository downloadRepository;
    private final ExecutorService backgroundExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "download-refresh");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean refreshing = new AtomicBoolean(false);

    private final MutableLiveData<List<Child>> downloadedTrackSample = new MutableLiveData<>(null);
    private final MutableLiveData<ArrayList<DownloadStack>> viewStack = new MutableLiveData<>(new ArrayList<>());
    private final MutableLiveData<Integer> refreshResult = new MutableLiveData<>();
    private final MutableLiveData<DownloadScreenStatus> screenStatus =
            new MutableLiveData<>(DownloadScreenStatus.idle());
    private volatile String indexedExternalUri;

    public DownloadViewModel(@NonNull Application application) {
        super(application);

        downloadRepository = new DownloadRepository();

        initViewStack(new DownloadStack(
                DownloadGrouping.normalizeView(Preferences.getDefaultDownloadViewType()),
                null));
    }

    public LiveData<List<Child>> getDownloadedTracks(LifecycleOwner owner) {
        downloadRepository.getLiveDownload().observe(owner, downloads -> downloadedTrackSample.postValue(new ArrayList<Child>(downloads)));
        indexExternalFolder();
        return downloadedTrackSample;
    }

    private void indexExternalFolder() {
        String directoryUri = Preferences.getDownloadDirectoryUri();
        if (directoryUri == null) {
            indexedExternalUri = null;
            return;
        }
        if (directoryUri.equals(indexedExternalUri)) return;
        indexedExternalUri = directoryUri;
        backgroundExecutor.execute(() -> {
            try {
                ExternalAudioIndexer.index(getApplication(), directoryUri);
            } catch (Exception exception) {
                Log.w(TAG, "External folder indexing failed", exception);
            } finally {
                publishScreenStatus();
            }
        });
    }

    public LiveData<ArrayList<DownloadStack>> getViewStack() {
        return viewStack;
    }

    public LiveData<Integer> getRefreshResult() {
        return refreshResult;
    }

    public LiveData<DownloadScreenStatus> getScreenStatus() {
        return screenStatus;
    }

    /** Re-reads running downloads; the screen polls this while it is visible. */
    public void refreshScreenStatus() {
        publishScreenStatus();
    }

    /** The grouping currently shown at the top level, used to check the filter menu. */
    public String getActiveViewType() {
        ArrayList<DownloadStack> stack = viewStack.getValue();
        if (stack == null || stack.isEmpty() || stack.get(0) == null) {
            return DownloadGrouping.normalizeView(Preferences.getDefaultDownloadViewType());
        }
        return DownloadGrouping.normalizeView(stack.get(0).getId());
    }

    /** Applies a grouping chosen in the filter menu and remembers it for the next launch. */
    public void selectViewType(String viewType) {
        String resolved = DownloadGrouping.normalizeView(viewType);
        Preferences.setDefaultDownloadViewType(resolved);
        initViewStack(new DownloadStack(resolved, null));
    }

    public void initViewStack(DownloadStack level) {
        String viewType = level == null
                ? DownloadGrouping.normalizeView(Preferences.getDefaultDownloadViewType())
                : DownloadGrouping.normalizeView(level.getId());
        String filterValue = level == null ? null : level.getView();

        ArrayList<DownloadStack> stack = new ArrayList<>();
        stack.add(new DownloadStack(viewType, filterValue));
        viewStack.setValue(stack);
    }

    public void pushViewStack(DownloadStack level) {
        ArrayList<DownloadStack> stack = viewStack.getValue();
        if (stack == null || stack.isEmpty()) {
            initViewStack(level);
            return;
        }
        if (level == null) return;

        ArrayList<DownloadStack> next = new ArrayList<>(stack);
        next.add(new DownloadStack(
                DownloadGrouping.normalizeView(level.getId()),
                level.getView()));
        viewStack.setValue(next);
    }

    public void popViewStack() {
        ArrayList<DownloadStack> stack = viewStack.getValue();
        if (stack == null || stack.size() <= 1) return;

        ArrayList<DownloadStack> next = new ArrayList<>(stack);
        next.remove(next.size() - 1);
        viewStack.setValue(next);
    }

    /**
     * Re-indexes the selected folder and removes download rows whose file disappeared. Runs on a
     * single background thread, never twice at once, and always clears its progress state.
     */
    public void refreshExternalDownloads() {
        if (!refreshing.compareAndSet(false, true)) {
            publishScreenStatus();
            return;
        }

        publishScreenStatus();
        backgroundExecutor.execute(() -> {
            try {
                String directoryUri = Preferences.getDownloadDirectoryUri();
                if (directoryUri == null) {
                    refreshResult.postValue(-1);
                    return;
                }

                ExternalAudioIndexer.index(getApplication(), directoryUri);
                List<Download> downloads = downloadRepository.getAllDownloads();
                if (downloads == null || downloads.isEmpty()) {
                    refreshResult.postValue(0);
                    return;
                }

                ArrayList<Download> toRemove = new ArrayList<>();

                for (Download download : downloads) {
                    String uriString = download.getDownloadUri();
                    if (uriString == null || uriString.isEmpty()) {
                        continue;
                    }

                    Uri uri = Uri.parse(uriString);
                    if (uri.getScheme() == null || !uri.getScheme().equalsIgnoreCase("content")) {
                        continue;
                    }

                    DocumentFile file;
                    try {
                        file = DocumentFile.fromSingleUri(getApplication(), uri);
                    } catch (SecurityException exception) {
                        file = null;
                    }

                    if (file == null || !file.exists()) {
                        toRemove.add(download);
                    }
                }

                if (!toRemove.isEmpty()) {
                    ArrayList<String> ids = new ArrayList<>();
                    for (Download download : toRemove) {
                        ids.add(download.getId());
                        ExternalAudioReader.removeMetadata(download);
                    }

                    downloadRepository.delete(ids);
                    ExternalAudioReader.refreshCache();
                    refreshResult.postValue(ids.size());
                } else {
                    refreshResult.postValue(0);
                }
            } catch (Exception exception) {
                Log.w(TAG, "Refreshing downloads failed", exception);
                refreshResult.postValue(REFRESH_FAILED);
            } finally {
                refreshing.set(false);
                publishScreenStatus();
            }
        });
    }

    private void publishScreenStatus() {
        DownloadProgressState progress = DownloadProgressState.getInstance();
        DownloadScreenStatus status = DownloadScreenStatus.combine(
                refreshing.get(),
                progress.getEnqueuedCount(),
                progress.getResolvedCount(),
                progress.getCurrentTrackTitle(),
                DownloaderService.getBatchProgressTotal(),
                DownloaderService.getBatchProgressCompleted());
        screenStatus.postValue(status);
    }

    @Override
    protected void onCleared() {
        super.onCleared();
        backgroundExecutor.shutdown();
    }
}
