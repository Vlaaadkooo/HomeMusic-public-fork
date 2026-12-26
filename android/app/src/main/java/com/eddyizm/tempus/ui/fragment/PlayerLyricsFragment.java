package com.eddyizm.tempus.ui.fragment;

import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;

import com.eddyizm.tempus.R;
import com.eddyizm.tempus.databinding.InnerFragmentPlayerLyricsBinding;
import com.eddyizm.tempus.service.MediaService;
import com.eddyizm.tempus.subsonic.models.Child;
import com.eddyizm.tempus.subsonic.models.Line;
import com.eddyizm.tempus.subsonic.models.LyricsList;
import com.eddyizm.tempus.util.LyricsTimeline;
import com.eddyizm.tempus.util.MusicUtil;
import com.eddyizm.tempus.util.Preferences;
import com.eddyizm.tempus.viewmodel.PlayerBottomSheetViewModel;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.android.material.button.MaterialButton;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.ArrayList;
import java.util.List;

@OptIn(markerClass = UnstableApi.class)
public class PlayerLyricsFragment extends Fragment {
    private static final String TAG = "PlayerLyricsFragment";

    private InnerFragmentPlayerLyricsBinding bind;
    private PlayerBottomSheetViewModel playerBottomSheetViewModel;
    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    private MediaBrowser mediaBrowser;
    private Handler syncLyricsHandler;
    private Runnable syncLyricsRunnable;

    private String currentLyrics;
    private LyricsList currentLyricsList;
    private String currentDescription;
    private int currentStatus = PlayerBottomSheetViewModel.LYRICS_STATUS_IDLE;

    private final List<TextView> lineViews = new ArrayList<>();
    private final List<Integer> lineStarts = new ArrayList<>();
    private int activeIndex = -1;
    private long manualPauseUntil = 0L;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        bind = InnerFragmentPlayerLyricsBinding.inflate(inflater, container, false);
        playerBottomSheetViewModel = new ViewModelProvider(requireActivity()).get(PlayerBottomSheetViewModel.class);
        initOverlay();
        return bind.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        initPanelContent();
        observeDownloadState();
        bind.nowPlayingSongLyricsSrollView.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN || event.getAction() == MotionEvent.ACTION_MOVE) {
                manualPauseUntil = SystemClock.elapsedRealtime() + 3000L;
            }
            return false;
        });
    }

    @Override
    public void onStart() {
        super.onStart();
        initializeBrowser();
    }

    @Override
    public void onResume() {
        super.onResume();
        bindMediaController();
        requireActivity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    public void onPause() {
        super.onPause();
        releaseHandler();
        if (!Preferences.isDisplayAlwaysOn()) {
            requireActivity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    @Override
    public void onStop() {
        releaseBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        releaseHandler();
        lineViews.clear();
        lineStarts.clear();
        bind = null;
        currentLyrics = null;
        currentLyricsList = null;
        currentDescription = null;
    }

    private void initOverlay() {
        bind.syncLyricsTapButton.setOnClickListener(view -> playerBottomSheetViewModel.changeSyncLyricsState());
        bind.downloadLyricsButton.setOnClickListener(view -> {
            boolean saved = playerBottomSheetViewModel.downloadCurrentLyrics();
            if (getContext() != null) {
                Toast.makeText(requireContext(),
                        saved ? R.string.player_lyrics_download_success : R.string.player_lyrics_download_failure,
                        Toast.LENGTH_SHORT).show();
            }
        });
        bind.lyricsRetryButton.setOnClickListener(view -> {
            Child media = playerBottomSheetViewModel.getLiveMedia().getValue();
            playerBottomSheetViewModel.refreshMediaInfo(getViewLifecycleOwner(), media);
        });
    }

    private void initializeBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(),
                new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseHandler() {
        if (syncLyricsHandler != null) {
            syncLyricsHandler.removeCallbacks(syncLyricsRunnable);
            syncLyricsHandler = null;
        }
        syncLyricsRunnable = null;
    }

    private void releaseBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    private void bindMediaController() {
        mediaBrowserListenableFuture.addListener(() -> {
            try {
                mediaBrowser = mediaBrowserListenableFuture.get();
                defineProgressHandler();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, MoreExecutors.directExecutor());
    }

    private void initPanelContent() {
        playerBottomSheetViewModel.getLiveLyrics().observe(getViewLifecycleOwner(), lyrics -> {
            currentLyrics = lyrics;
            updatePanelContent();
        });
        playerBottomSheetViewModel.getLiveLyricsList().observe(getViewLifecycleOwner(), lyricsList -> {
            currentLyricsList = lyricsList;
            activeIndex = -1;
            updatePanelContent();
        });
        playerBottomSheetViewModel.getLiveDescription().observe(getViewLifecycleOwner(), description -> {
            currentDescription = description;
            updatePanelContent();
        });
        playerBottomSheetViewModel.getLyricsStatus().observe(getViewLifecycleOwner(), status -> {
            currentStatus = (status == null) ? PlayerBottomSheetViewModel.LYRICS_STATUS_IDLE : status;
            updatePanelContent();
        });
    }

    private void observeDownloadState() {
        playerBottomSheetViewModel.getLyricsCachedState().observe(getViewLifecycleOwner(), cached -> {
            if (bind != null) {
                MaterialButton downloadButton = (MaterialButton) bind.downloadLyricsButton;
                if (cached != null && cached) {
                    downloadButton.setIconResource(R.drawable.ic_done);
                    downloadButton.setContentDescription(getString(R.string.player_lyrics_downloaded_content_description));
                } else {
                    downloadButton.setIconResource(R.drawable.ic_download);
                    downloadButton.setContentDescription(getString(R.string.player_lyrics_download_content_description));
                }
            }
        });
    }

    private void updatePanelContent() {
        if (bind == null) return;
        bind.nowPlayingSongLyricsSrollView.smoothScrollTo(0, 0);
        activeIndex = -1;

        if (hasStructuredLyrics(currentLyricsList)) {
            buildLineViews(currentLyricsList);
            bind.nowPlayingSongLyricsSrollView.setVisibility(View.VISIBLE);
            bind.lyricsLinesContainer.setVisibility(View.VISIBLE);
            bind.nowPlayingSongLyricsTextView.setVisibility(View.GONE);
            bind.emptyDescriptionImageView.setVisibility(View.GONE);
            bind.titleEmptyDescriptionLabel.setVisibility(View.GONE);
            bind.lyricsProgressBar.setVisibility(View.GONE);
            bind.lyricsRetryButton.setVisibility(View.GONE);
            bind.syncLyricsTapButton.setVisibility(View.VISIBLE);
            bind.downloadLyricsButton.setVisibility(View.VISIBLE);
            bind.downloadLyricsButton.setEnabled(true);
            defineProgressHandler();
        } else if (hasText(currentLyrics)) {
            bind.lyricsLinesContainer.removeAllViews();
            lineViews.clear();
            lineStarts.clear();
            bind.nowPlayingSongLyricsSrollView.setVisibility(View.GONE);
            bind.nowPlayingSongLyricsTextView.setText(MusicUtil.getReadableLyrics(currentLyrics));
            bind.nowPlayingSongLyricsTextView.setVisibility(View.VISIBLE);
            bind.lyricsLinesContainer.setVisibility(View.GONE);
            bind.emptyDescriptionImageView.setVisibility(View.GONE);
            bind.titleEmptyDescriptionLabel.setVisibility(View.GONE);
            bind.lyricsProgressBar.setVisibility(View.GONE);
            bind.lyricsRetryButton.setVisibility(View.GONE);
            bind.syncLyricsTapButton.setVisibility(View.GONE);
            bind.downloadLyricsButton.setVisibility(View.VISIBLE);
            bind.downloadLyricsButton.setEnabled(true);
            releaseHandler();
        } else if (hasText(currentDescription)) {
            bind.lyricsLinesContainer.removeAllViews();
            lineViews.clear();
            lineStarts.clear();
            bind.nowPlayingSongLyricsSrollView.setVisibility(View.GONE);
            bind.nowPlayingSongLyricsTextView.setText(MusicUtil.getReadableLyrics(currentDescription));
            bind.nowPlayingSongLyricsTextView.setVisibility(View.VISIBLE);
            bind.lyricsLinesContainer.setVisibility(View.GONE);
            bind.emptyDescriptionImageView.setVisibility(View.GONE);
            bind.titleEmptyDescriptionLabel.setVisibility(View.GONE);
            bind.syncLyricsTapButton.setVisibility(View.GONE);
            bind.downloadLyricsButton.setVisibility(View.GONE);
            bind.downloadLyricsButton.setEnabled(false);
            releaseHandler();
        } else {
            bind.lyricsLinesContainer.removeAllViews();
            lineViews.clear();
            lineStarts.clear();
            bind.nowPlayingSongLyricsSrollView.setVisibility(View.GONE);
            bind.nowPlayingSongLyricsTextView.setVisibility(View.GONE);
            bind.lyricsLinesContainer.setVisibility(View.GONE);
            bind.emptyDescriptionImageView.setVisibility(View.VISIBLE);
            bind.titleEmptyDescriptionLabel.setVisibility(View.VISIBLE);
            if (currentStatus == PlayerBottomSheetViewModel.LYRICS_STATUS_SEARCHING) {
                bind.titleEmptyDescriptionLabel.setText(R.string.player_lyrics_searching);
                bind.lyricsProgressBar.setVisibility(View.VISIBLE);
                bind.lyricsRetryButton.setVisibility(View.GONE);
            } else if (currentStatus == PlayerBottomSheetViewModel.LYRICS_STATUS_OFFLINE) {
                bind.titleEmptyDescriptionLabel.setText(R.string.player_lyrics_offline);
                bind.lyricsProgressBar.setVisibility(View.GONE);
                bind.lyricsRetryButton.setVisibility(View.VISIBLE);
            } else if (currentStatus == PlayerBottomSheetViewModel.LYRICS_STATUS_NOT_FOUND) {
                bind.titleEmptyDescriptionLabel.setText(R.string.player_lyrics_not_found);
                bind.lyricsProgressBar.setVisibility(View.GONE);
                bind.lyricsRetryButton.setVisibility(View.VISIBLE);
            } else if (currentStatus == PlayerBottomSheetViewModel.LYRICS_STATUS_ERROR) {
                bind.titleEmptyDescriptionLabel.setText(R.string.player_lyrics_error);
                bind.lyricsProgressBar.setVisibility(View.GONE);
                bind.lyricsRetryButton.setVisibility(View.VISIBLE);
            } else {
                bind.titleEmptyDescriptionLabel.setText(R.string.description_empty_title);
                bind.lyricsProgressBar.setVisibility(View.GONE);
                bind.lyricsRetryButton.setVisibility(View.GONE);
            }
            bind.syncLyricsTapButton.setVisibility(View.GONE);
            bind.downloadLyricsButton.setVisibility(View.GONE);
            bind.downloadLyricsButton.setEnabled(false);
            releaseHandler();
        }
    }

    private void buildLineViews(LyricsList lyricsList) {
        bind.lyricsLinesContainer.removeAllViews();
        lineViews.clear();
        lineStarts.clear();
        List<Line> lines = lyricsList.getStructuredLyrics().get(0).getLine();
        if (lines == null) return;
        int activeColor = resolveColor(android.R.attr.textColorPrimary, R.color.lyricsTextColor);
        int inactiveColor = resolveColor(android.R.attr.textColorSecondary, R.color.shadowsLyricsTextColor);
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            TextView tv = new TextView(requireContext());
            tv.setText(line.getValue() == null ? "" : line.getValue().trim());
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
            tv.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
            tv.setPadding(0, 12, 0, 12);
            tv.setTextColor(inactiveColor);
            tv.setAlpha(0.55f);
            final int idx = i;
            final Integer start = line.getStart();
            tv.setOnClickListener(v -> {
                int seekTo = (start == null ? 0 : start) + 30;
                if (com.eddyizm.tempus.lan.LanRemoteSession.isActive()) {
                    com.eddyizm.tempus.lan.LanRemoteSession.command("seek", seekTo);
                } else if (mediaBrowser != null) {
                    mediaBrowser.seekTo(seekTo);
                }
            });
            bind.lyricsLinesContainer.addView(tv);
            lineViews.add(tv);
            lineStarts.add(start == null ? 0 : start);
        }
    }

    private void defineProgressHandler() {
        releaseHandler();
        if (!hasStructuredLyrics(currentLyricsList)) return;
        if (!currentLyricsList.getStructuredLyrics().get(0).getSynced()) {
            return;
        }
        syncLyricsHandler = new Handler();
        syncLyricsRunnable = new Runnable() {
            @Override
            public void run() {
                if (bind == null || syncLyricsHandler == null) return;
                tickLyrics();
                syncLyricsHandler.postDelayed(this, 250);
            }
        };
        syncLyricsHandler.post(syncLyricsRunnable);
    }

    private void tickLyrics() {
        if (bind == null || currentLyricsList == null || !hasStructuredLyrics(currentLyricsList)) return;
        List<Line> lines = currentLyricsList.getStructuredLyrics().get(0).getLine();
        if (lines == null || lines.isEmpty() || lineViews.isEmpty()) return;

        long pos = getPosition();
        int idx = LyricsTimeline.activeLineIndex(lines, pos);
        if (idx < 0) idx = 0;
        if (idx >= lineViews.size()) idx = lineViews.size() - 1;

        if (idx != activeIndex) {
            activeIndex = idx;
            applyStyles(idx);
            if (playerBottomSheetViewModel.getSyncLyricsState()
                    && SystemClock.elapsedRealtime() > manualPauseUntil
                    && idx >= 0) {
                final int targetIdx = idx;
                bind.lyricsLinesContainer.post(() -> scrollToLine(targetIdx));
            }
        }
        applyFill(idx, pos);
    }

    private void applyStyles(int active) {
        int activeColor = resolveColor(android.R.attr.textColorPrimary, R.color.lyricsTextColor);
        int inactiveColor = resolveColor(android.R.attr.textColorSecondary, R.color.shadowsLyricsTextColor);
        for (int i = 0; i < lineViews.size(); i++) {
            TextView tv = lineViews.get(i);
            boolean isActive = (i == active);
            tv.animate().cancel();
            if (isActive) {
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
                tv.setTextColor(activeColor);
                tv.animate().alpha(1f).scaleX(1.05f).scaleY(1.05f).setDuration(380).start();
            } else {
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
                tv.setTextColor(inactiveColor);
                tv.animate().alpha(0.5f).scaleX(1f).scaleY(1f).setDuration(380).start();
            }
            // Blur far lines on API 31+.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    if (Math.abs(i - active) > 2) {
                        tv.setRenderEffect(RenderEffect.createBlurEffect(6f, 6f, Shader.TileMode.CLAMP));
                    } else {
                        tv.setRenderEffect(null);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void applyFill(int idx, long pos) {
        if (idx < 0 || idx >= lineViews.size()) return;
        List<Line> lines = currentLyricsList.getStructuredLyrics().get(0).getLine();
        if (lines == null) return;
        String text = lines.get(idx).getValue();
        if (text == null) text = "";
        text = text.trim();
        TextView tv = lineViews.get(idx);
        long start = lineStarts.get(idx);
        long next = (idx + 1 < lineStarts.size()) ? lineStarts.get(idx + 1) : start + 5000L;
        if (next <= start) next = start + 1000L;
        double progress = (double) (pos - start) / (double) (next - start);
        if (progress < 0) progress = 0;
        if (progress > 1) progress = 1;
        progress = progress * 0.92;

        double[] cum = LyricsTimeline.sweepWeights(text);
        double[] res = LyricsTimeline.sweepAt(cum, progress);
        int lit = (int) res[0];
        if (lit > text.length()) lit = text.length();

        SpannableString spannable = new SpannableString(text);
        int accentColor = resolveColor(android.R.attr.colorAccent, R.color.lyricsTextColor);
        int baseColor = resolveColor(android.R.attr.textColorSecondary, R.color.shadowsLyricsTextColor);
        // Base (unfilled) part of the active line stays muted; the filled part uses
        // the bright accent color so the word-fill animation is actually visible.
        if (text.length() > 0) {
            spannable.setSpan(new ForegroundColorSpan(baseColor), 0, text.length(),
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (lit > 0) {
            spannable.setSpan(new ForegroundColorSpan(accentColor), 0, lit, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        tv.setText(spannable);
    }

    private void scrollToLine(int idx) {
        if (bind == null || idx < 0 || idx >= lineViews.size()) return;
        TextView tv = lineViews.get(idx);
        int top = tv.getTop();
        int bottom = tv.getBottom();
        int scroll = LyricsTimeline.scrollTarget(top, bottom, bind.nowPlayingSongLyricsSrollView.getHeight(), 0.28);
        bind.nowPlayingSongLyricsSrollView.smoothScrollTo(0, scroll);
    }

    private long getPosition() {
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive()) {
            return com.eddyizm.tempus.lan.LanRemoteSession.current().positionAt(SystemClock.elapsedRealtime());
        }
        if (mediaBrowser != null) {
            return mediaBrowser.getCurrentPosition();
        }
        return 0L;
    }

    private boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private boolean hasStructuredLyrics(LyricsList lyricsList) {
        return lyricsList != null
                && lyricsList.getStructuredLyrics() != null
                && !lyricsList.getStructuredLyrics().isEmpty()
                && lyricsList.getStructuredLyrics().get(0) != null
                && lyricsList.getStructuredLyrics().get(0).getLine() != null
                && !lyricsList.getStructuredLyrics().get(0).getLine().isEmpty();
    }

    private int resolveColor(int attr, int fallback) {
        try {
            TypedValue tv = new TypedValue();
            if (requireContext().getTheme().resolveAttribute(attr, tv, true)) {
                if (tv.resourceId != 0) return ContextCompat.getColor(requireContext(), tv.resourceId);
                return tv.data;
            }
        } catch (Exception ignored) {
        }
        return ContextCompat.getColor(requireContext(), fallback);
    }
}