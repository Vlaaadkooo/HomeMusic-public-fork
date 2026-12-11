package com.eddyizm.tempus.ui.fragment;

import android.content.ComponentName;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.eddyizm.tempus.R;
import com.eddyizm.tempus.databinding.FragmentDownloadBinding;
import com.eddyizm.tempus.interfaces.ClickCallback;
import com.eddyizm.tempus.model.DownloadStack;
import com.eddyizm.tempus.navigation.NavigationController;
import com.eddyizm.tempus.service.DownloadScreenStatus;
import com.eddyizm.tempus.service.MediaManager;
import com.eddyizm.tempus.service.MediaService;
import com.eddyizm.tempus.subsonic.models.Child;
import com.eddyizm.tempus.ui.activity.MainActivity;
import com.eddyizm.tempus.ui.adapter.DownloadGrouping;
import com.eddyizm.tempus.ui.adapter.DownloadHorizontalAdapter;
import com.eddyizm.tempus.util.Constants;
import com.eddyizm.tempus.util.ExternalAudioReader;
import com.eddyizm.tempus.util.Preferences;
import com.eddyizm.tempus.viewmodel.DownloadViewModel;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.common.util.concurrent.ListenableFuture;

import android.content.Intent;
import android.app.Activity;
import android.net.Uri;
import android.widget.Toast;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

@UnstableApi
public class DownloadFragment extends Fragment implements ClickCallback {
    private static final String TAG = "DownloadFragment";
    private static final int REQUEST_CODE_PICK_DIRECTORY = 1002;
    private static final long PROGRESS_POLL_INTERVAL_MS = 500;

    private FragmentDownloadBinding bind;
    private MainActivity activity;
    private NavigationController navigationController;

    private DownloadViewModel downloadViewModel;

    private DownloadHorizontalAdapter downloadHorizontalAdapter;
    private List<Child> downloadedSongs;
    private OnBackPressedCallback downloadBackCallback;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    private MaterialToolbar materialToolbar;
    private boolean initialLoadComplete;

    private final Handler progressHandler = new Handler(Looper.getMainLooper());
    private final Runnable progressPoll = new Runnable() {
        @Override
        public void run() {
            if (bind == null) return;
            downloadViewModel.refreshScreenStatus();
            progressHandler.postDelayed(this, PROGRESS_POLL_INTERVAL_MS);
        }
    };

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();
        navigationController = activity.getNavigationController();

        bind = FragmentDownloadBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        downloadViewModel = new ViewModelProvider(requireActivity()).get(DownloadViewModel.class);
        initialLoadComplete = false;

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        initAppBar();
        initDownloadedView();
    }

    @Override
    public void onStart() {
        super.onStart();

        initializeMediaBrowser();
        activity.toggleBottomNavigationBarVisibilityOnOrientationChange();
        activity.setBottomSheetVisibility(true);

        progressHandler.removeCallbacks(progressPoll);
        progressPoll.run();
    }

    @Override
    public void onStop() {
        progressHandler.removeCallbacks(progressPoll);
        releaseMediaBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        progressHandler.removeCallbacks(progressPoll);
        super.onDestroyView();
        bind = null;
    }

    private void initAppBar() {
        materialToolbar = bind.getRoot().findViewById(R.id.toolbar);

        activity.setSupportActionBar(materialToolbar);
        navigationController.setHamburgerMenuForLandscape(activity, materialToolbar);

        Objects.requireNonNull(materialToolbar.getOverflowIcon()).setTint(requireContext().getResources().getColor(R.color.titleTextColor, null));
    }

    private void initDownloadedView() {
        bind.downloadedRecyclerView.setHasFixedSize(true);

        downloadHorizontalAdapter = new DownloadHorizontalAdapter(this);
        bind.downloadedRecyclerView.setAdapter(downloadHorizontalAdapter);
        bind.downloadedRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));

        downloadBackCallback = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                List<DownloadStack> stack = downloadViewModel.getViewStack().getValue();
                if (stack != null && stack.size() > 1) {
                    downloadViewModel.popViewStack();
                } else {
                    activity.navController.navigateUp();
                }
            }
        };
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), downloadBackCallback);

        downloadViewModel.getDownloadedTracks(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), songs -> {
            if (songs == null) {
                initialLoadComplete = false;
                renderScreenStatus(downloadViewModel.getScreenStatus().getValue());
                return;
            }

            downloadedSongs = songs;
            initialLoadComplete = true;

            if (bind != null) {
                if (songs.isEmpty()) {
                    bind.emptyDownloadLayout.setVisibility(View.VISIBLE);
                    bind.downloadDownloadedSector.setVisibility(View.GONE);
                    bind.downloadedGroupByImageView.setVisibility(View.GONE);
                } else {
                    bind.emptyDownloadLayout.setVisibility(View.GONE);
                    bind.downloadDownloadedSector.setVisibility(View.VISIBLE);
                    bind.downloadedGroupByImageView.setVisibility(View.VISIBLE);

                    applyDownloadedView();
                }
            }

            renderScreenStatus(downloadViewModel.getScreenStatus().getValue());
        });

        downloadViewModel.getViewStack().observe(getViewLifecycleOwner(), stack -> applyDownloadedView());
        downloadViewModel.getScreenStatus().observe(getViewLifecycleOwner(), status -> renderScreenStatus(status));

        setupShuffleButton();

        downloadViewModel.getRefreshResult().observe(getViewLifecycleOwner(), count -> {
            if (count == null || bind == null) {
                return;
            }

            if (count == -1) {
                Toast.makeText(requireContext(), R.string.download_refresh_no_directory, Toast.LENGTH_SHORT).show();
            } else if (count == DownloadViewModel.REFRESH_FAILED) {
                Toast.makeText(requireContext(), R.string.download_refresh_failed, Toast.LENGTH_SHORT).show();
            } else if (count == 0) {
                Toast.makeText(requireContext(), R.string.download_refresh_no_changes, Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(
                        requireContext(),
                        getResources().getQuantityString(R.plurals.download_refresh_removed, count, count),
                        Toast.LENGTH_SHORT
                ).show();
            }
        });

        bind.downloadedGroupByImageView.setOnClickListener(view -> showPopupMenu(view, R.menu.download_popup_menu));
        bind.downloadedGoBackImageView.setOnClickListener(view -> downloadViewModel.popViewStack());
        bind.downloadedRefreshImageView.setOnClickListener(view -> downloadViewModel.refreshExternalDownloads());

        renderScreenStatus(downloadViewModel.getScreenStatus().getValue());
    }

    /**
     * One progress area for the initial database load, folder refresh/scanning and track
     * downloads. It stays hidden whenever nothing is running.
     */
    private void renderScreenStatus(@Nullable DownloadScreenStatus status) {
        if (bind == null) return;

        if (!initialLoadComplete) {
            bind.downloadProgressSector.setVisibility(View.VISIBLE);
            bind.downloadProgressBar.setIndeterminate(true);
            bind.downloadProgressStatus.setText(R.string.download_progress_loading);
            setRefreshButtonBusy(true);
            return;
        }

        boolean active = status != null && status.isActive();
        boolean refreshing = status != null && status.isRefreshing();
        setRefreshButtonBusy(refreshing);

        bind.downloadProgressSector.setVisibility(active ? View.VISIBLE : View.GONE);
        if (!active) return;

        if (status.isDeterminate()) {
            bind.downloadProgressBar.setIndeterminate(false);
            bind.downloadProgressBar.setProgress(status.getPercent());
        } else {
            bind.downloadProgressBar.setIndeterminate(true);
        }

        bind.downloadProgressStatus.setText(describeScreenStatus(status));
    }

    private void setRefreshButtonBusy(boolean busy) {
        if (bind == null) return;
        bind.downloadedRefreshImageView.setEnabled(!busy);
        bind.downloadedRefreshImageView.setAlpha(busy ? 0.4f : 1f);
    }

    private CharSequence describeScreenStatus(DownloadScreenStatus status) {
        if (status.isRefreshing()) {
            return getString(R.string.download_progress_refreshing);
        }
        if (status.getTotal() > 0) {
            if (status.getCurrentTitle() != null) {
                return getString(
                        R.string.download_progress_downloading_title,
                        status.getCurrentTitle(),
                        status.getCompleted(),
                        status.getTotal());
            }
            return getString(
                    R.string.download_progress_downloading,
                    status.getCompleted(),
                    status.getTotal());
        }
        return getString(R.string.download_progress_working);
    }

    private void applyDownloadedView() {
        List<DownloadStack> stack = downloadViewModel.getViewStack().getValue();
        if (bind == null || downloadedSongs == null || downloadedSongs.isEmpty() || stack == null || stack.isEmpty()) {
            return;
        }

        DownloadStack lastLevel = stack.get(stack.size() - 1);
        if (lastLevel == null) return;

        downloadHorizontalAdapter.setItems(
                displayViewFor(lastLevel),
                lastLevel.getId(),
                lastLevel.getView(),
                downloadedSongs);

        bind.downloadedGoBackImageView.setVisibility(stack.size() > 1 ? View.VISIBLE : View.GONE);
        downloadBackCallback.setEnabled(true);
    }

    /**
     * The stack stores the grouping type plus an optional filter value. With a value the screen
     * shows tracks, except inside an artist where it shows the artist's albums.
     */
    private String displayViewFor(DownloadStack level) {
        boolean topLevel = level.getView() == null;
        switch (level.getId()) {
            case Constants.DOWNLOAD_TYPE_TRACK:
                return Constants.DOWNLOAD_TYPE_TRACK;
            case Constants.DOWNLOAD_TYPE_ALBUM:
                return topLevel ? Constants.DOWNLOAD_TYPE_ALBUM : Constants.DOWNLOAD_TYPE_TRACK;
            case Constants.DOWNLOAD_TYPE_ARTIST:
                return topLevel ? Constants.DOWNLOAD_TYPE_ARTIST : Constants.DOWNLOAD_TYPE_ALBUM;
            case Constants.DOWNLOAD_TYPE_GENRE:
                return topLevel ? Constants.DOWNLOAD_TYPE_GENRE : Constants.DOWNLOAD_TYPE_TRACK;
            case Constants.DOWNLOAD_TYPE_YEAR:
                return topLevel ? Constants.DOWNLOAD_TYPE_YEAR : Constants.DOWNLOAD_TYPE_TRACK;
            case Constants.DOWNLOAD_TYPE_PLAYLIST:
                return topLevel ? Constants.DOWNLOAD_TYPE_PLAYLIST : Constants.DOWNLOAD_TYPE_TRACK;
            default:
                return Constants.DOWNLOAD_TYPE_TRACK;
        }
    }

    private void setupShuffleButton() {
        bind.shuffleDownloadedTextViewClickable.setOnClickListener(view -> {
            List<Child> songs = downloadHorizontalAdapter.getShuffling();

            if (songs != null && !songs.isEmpty()) {
                Collections.shuffle(songs);
                MediaManager.startQueue(mediaBrowserListenableFuture, songs, 0);
                activity.setBottomSheetInPeek(true);
            }
        });
    }

    private void showPopupMenu(View view, int menuResource) {
        PopupMenu popup = new PopupMenu(requireContext(), view);
        popup.getMenuInflater().inflate(menuResource, popup.getMenu());

        int activeMenuId = menuIdForViewType(downloadViewModel.getActiveViewType());
        for (int index = 0; index < popup.getMenu().size(); index++) {
            MenuItem item = popup.getMenu().getItem(index);
            if (item.getItemId() == R.id.menu_download_set_directory) continue;
            item.setCheckable(true);
            item.setChecked(item.getItemId() == activeMenuId);
        }

        popup.setOnMenuItemClickListener(menuItem -> {
            if (menuItem.getItemId() == R.id.menu_download_group_by_track) {
                return setDownloadViewModel(Constants.DOWNLOAD_TYPE_TRACK);
            }

            if (menuItem.getItemId() == R.id.menu_download_group_by_album) {
                return setDownloadViewModel(Constants.DOWNLOAD_TYPE_ALBUM);
            }

            if (menuItem.getItemId() == R.id.menu_download_group_by_artist) {
                return setDownloadViewModel(Constants.DOWNLOAD_TYPE_ARTIST);
            }

            if (menuItem.getItemId() == R.id.menu_download_group_by_genre) {
                return setDownloadViewModel(Constants.DOWNLOAD_TYPE_GENRE);
            }

            if (menuItem.getItemId() == R.id.menu_download_group_by_year) {
                return setDownloadViewModel(Constants.DOWNLOAD_TYPE_YEAR);
            }

            if (menuItem.getItemId() == R.id.menu_download_group_by_playlist) {
                return setDownloadViewModel(Constants.DOWNLOAD_TYPE_PLAYLIST);
            }

            if (menuItem.getItemId() == R.id.menu_download_set_directory) {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                startActivityForResult(intent, REQUEST_CODE_PICK_DIRECTORY);
                return true;
            }

            return false;
        });
        popup.show();
    }

    private boolean setDownloadViewModel(String downloadType) {
        downloadViewModel.selectViewType(downloadType);
        return true;
    }

    private int menuIdForViewType(String viewType) {
        switch (DownloadGrouping.normalizeView(viewType)) {
            case Constants.DOWNLOAD_TYPE_ALBUM:
                return R.id.menu_download_group_by_album;
            case Constants.DOWNLOAD_TYPE_ARTIST:
                return R.id.menu_download_group_by_artist;
            case Constants.DOWNLOAD_TYPE_GENRE:
                return R.id.menu_download_group_by_genre;
            case Constants.DOWNLOAD_TYPE_YEAR:
                return R.id.menu_download_group_by_year;
            case Constants.DOWNLOAD_TYPE_PLAYLIST:
                return R.id.menu_download_group_by_playlist;
            case Constants.DOWNLOAD_TYPE_TRACK:
            default:
                return R.id.menu_download_group_by_track;
        }
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    @Override
    public void onYearClick(Bundle bundle) {
        downloadViewModel.pushViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_YEAR, bundle.getString(Constants.DOWNLOAD_TYPE_YEAR)));
    }

    @Override
    public void onGenreClick(Bundle bundle) {
        downloadViewModel.pushViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_GENRE, bundle.getString(Constants.DOWNLOAD_TYPE_GENRE)));
    }

    @Override
    public void onArtistClick(Bundle bundle) {
        downloadViewModel.pushViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_ARTIST, bundle.getString(Constants.DOWNLOAD_TYPE_ARTIST)));
    }

    @Override
    public void onAlbumClick(Bundle bundle) {
        downloadViewModel.pushViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_ALBUM, bundle.getString(Constants.DOWNLOAD_TYPE_ALBUM)));
    }

    @Override
    public void onPlaylistClick(Bundle bundle) {
        downloadViewModel.pushViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_PLAYLIST, bundle.getString(Constants.DOWNLOAD_TYPE_PLAYLIST)));
    }

    @Override
    public void onMediaClick(Bundle bundle) {
        MediaManager.startQueue(mediaBrowserListenableFuture, bundle.getParcelableArrayList(Constants.TRACKS_OBJECT), bundle.getInt(Constants.ITEM_POSITION));
        activity.setBottomSheetInPeek(true);
    }

    @Override
    public void onMediaLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.songBottomSheetDialog, bundle);
    }

    @Override
    public void onDownloadGroupLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.downloadBottomSheetDialog, bundle);
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_CODE_PICK_DIRECTORY && resultCode == Activity.RESULT_OK) {
            Uri uri = data.getData();
            if (uri != null) {
                requireContext().getContentResolver().takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                );
                Preferences.setDownloadDirectoryUri(uri.toString());
                ExternalAudioReader.refreshCache();
                downloadViewModel.refreshExternalDownloads();
                Toast.makeText(requireContext(), "Download directory set", Toast.LENGTH_SHORT).show();
            }
        }
    }
}
