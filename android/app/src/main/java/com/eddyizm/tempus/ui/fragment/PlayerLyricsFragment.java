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
import android.widget.ArrayAdapter;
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
import com.eddyizm.tempus.util.OfflineLyricsFetcher;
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
    private String lastRenderedSignature = null;
    private Toast actionToast;

    private void showActionToast(String msg) {
        if (getContext() == null) return;
        if (actionToast != null) actionToast.cancel();
        actionToast = Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT);
        actionToast.show();
    }

    private final List<TextView> lineViews = new ArrayList<>();
    private final List<Integer> lineStarts = new ArrayList<>();
    private int activeIndex = -1;
    private int lastLitIndex = -1;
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
        bind.nowPlayingSongLyricsTextView.setMovementMethod(new android.text.method.ScrollingMovementMethod());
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
        lastRenderedSignature = null;
        lastLitIndex = -1;
    }

    private void initOverlay() {
        bind.syncLyricsTapButton.setOnClickListener(view -> playerBottomSheetViewModel.changeSyncLyricsState());
        bind.downloadLyricsButton.setVisibility(View.GONE);
        bind.downloadLyricsButton.setEnabled(false);
        bind.lyricsMoreButton.setOnClickListener(this::showLyricsActionsMenu);
        bind.lyricsRetryButton.setOnClickListener(view -> {
            Child media = playerBottomSheetViewModel.getLiveMedia().getValue();
            playerBottomSheetViewModel.refreshMediaInfo(getViewLifecycleOwner(), media, true);
        });
    }

    private void showLyricsActionsMenu(View anchor) {
        final CharSequence[] items = new CharSequence[] {
                getString(R.string.player_lyrics_retry),
                "Очистить кэш и найти заново",
                "Найти текст по запросу...",
                "Скрыть неверный текст",
                "Скопировать данные для отчёта"
        };
        showThemedItemsDialog("Текст песни", items, (dialog, which) -> {
            Child media = playerBottomSheetViewModel.getLiveMedia().getValue();
            if (which == 0) {
                playerBottomSheetViewModel.refreshMediaInfo(getViewLifecycleOwner(), media, true);
            } else if (which == 1) {
                playerBottomSheetViewModel.clearLyricsCacheAndRefresh(getViewLifecycleOwner());
                showActionToast("Кэш очищен, ищу заново");
            } else if (which == 2) {
                showManualLyricsSearchDialog(media);
            } else if (which == 3) {
                playerBottomSheetViewModel.hideLyricsForCurrentMedia();
                showActionToast("Текст скрыт для этого трека");
            } else if (which == 4) {
                copyLyricsReport(media);
            }
        });
    }

    private boolean isDarkLyricsBackground() {
        return getLyricsBaseColor() == 0xFFF5F5F5;
    }

    private int lyricsDialogSurfaceColor() {
        return isDarkLyricsBackground() ? 0xF0222026 : 0xF7F4F1F5;
    }

    private int lyricsDialogTextColor() {
        return isDarkLyricsBackground() ? 0xFFF3F3F3 : 0xFF1A1A1A;
    }

    private com.google.android.material.dialog.MaterialAlertDialogBuilder themedLyricsDialogBuilder() {
        com.google.android.material.dialog.MaterialAlertDialogBuilder b = new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext());
        com.google.android.material.shape.MaterialShapeDrawable bg = new com.google.android.material.shape.MaterialShapeDrawable();
        bg.setShapeAppearanceModel(com.google.android.material.shape.ShapeAppearanceModel.builder()
                .setAllCorners(com.google.android.material.shape.CornerFamily.ROUNDED, dpToPx(24)).build());
        bg.setFillColor(android.content.res.ColorStateList.valueOf(lyricsDialogSurfaceColor()));
        b.setBackground(bg);
        return b;
    }

    private void showThemedItemsDialog(String title, CharSequence[] items, android.content.DialogInterface.OnClickListener listener) {
        if (getContext() == null) return;
        boolean darkBackground = isDarkLyricsBackground();
        int surface = lyricsDialogSurfaceColor();
        int textColor = lyricsDialogTextColor();

        ArrayAdapter<CharSequence> adapter = new ArrayAdapter<CharSequence>(requireContext(), android.R.layout.simple_list_item_1, items) {
            @NonNull
            @Override
            public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                TextView tv = v.findViewById(android.R.id.text1);
                tv.setTextColor(textColor);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
                tv.setPadding(dpToPx(20), dpToPx(14), dpToPx(20), dpToPx(14));
                tv.setMaxLines(2);
                return v;
            }
        };

        com.google.android.material.dialog.MaterialAlertDialogBuilder b = new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext());
        com.google.android.material.shape.MaterialShapeDrawable bg = new com.google.android.material.shape.MaterialShapeDrawable();
        bg.setShapeAppearanceModel(com.google.android.material.shape.ShapeAppearanceModel.builder()
                .setAllCorners(com.google.android.material.shape.CornerFamily.ROUNDED, dpToPx(24)).build());
        bg.setFillColor(android.content.res.ColorStateList.valueOf(surface));
        b.setBackground(bg);
        if (title != null) b.setTitle(title);
        b.setAdapter(adapter, listener);
        b.setNegativeButton(android.R.string.cancel, null);
        androidx.appcompat.app.AlertDialog dialog = b.create();
        dialog.show();
        if (dialog.getListView() != null) {
            dialog.getListView().setDivider(new android.graphics.drawable.ColorDrawable(darkBackground ? 0x22FFFFFF : 0x22000000));
            dialog.getListView().setDividerHeight(1);
        }
        android.widget.Button neg = dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE);
        if (neg != null) neg.setTextColor(textColor);
    }

    private void showManualLyricsSearchDialog(Child media) {
        if (getContext() == null) return;
        LinearLayout container = new LinearLayout(requireContext());
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = dpToPx(16);
        container.setPadding(pad, dpToPx(8), pad, 0);

        int textColor = lyricsDialogTextColor();
        int hintColor = (textColor & 0x00FFFFFF) | 0x99000000;

        final android.widget.EditText artistInput = new android.widget.EditText(requireContext());
        artistInput.setHint("Исполнитель");
        artistInput.setSingleLine(true);
        artistInput.setText(media != null && media.getArtist() != null ? media.getArtist() : "");
        artistInput.setTextColor(textColor);
        artistInput.setHintTextColor(hintColor);

        final android.widget.EditText titleInput = new android.widget.EditText(requireContext());
        titleInput.setHint("Название трека");
        titleInput.setSingleLine(true);
        titleInput.setText(media != null && media.getTitle() != null ? media.getTitle() : "");
        titleInput.setTextColor(textColor);
        titleInput.setHintTextColor(hintColor);

        container.addView(artistInput);
        container.addView(titleInput);

        androidx.appcompat.app.AlertDialog dialog = themedLyricsDialogBuilder()
                .setTitle("Найти текст")
                .setMessage("Измените запрос и выберите вариант из найденных.")
                .setView(container)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton("Автопоиск", (d, which) -> {
                    String artist = artistInput.getText() != null ? artistInput.getText().toString().trim() : "";
                    String title = titleInput.getText() != null ? titleInput.getText().toString().trim() : "";
                    playerBottomSheetViewModel.clearLyricsCacheAndRefresh(getViewLifecycleOwner(), artist, title);
                    showActionToast("Ищу текст по новому запросу");
                })
                .setPositiveButton("Показать варианты", (d2, which) -> {
                    String artist = artistInput.getText() != null ? artistInput.getText().toString().trim() : "";
                    String title = titleInput.getText() != null ? titleInput.getText().toString().trim() : "";
                    searchAndShowLyricsCandidates(media, artist, title);
                })
                .show();
        int btnColor = lyricsDialogTextColor();
        for (int id : new int[]{android.content.DialogInterface.BUTTON_POSITIVE, android.content.DialogInterface.BUTTON_NEGATIVE, android.content.DialogInterface.BUTTON_NEUTRAL}) {
            android.widget.Button btn = dialog.getButton(id);
            if (btn != null) btn.setTextColor(btnColor);
        }
        TextView msg = dialog.findViewById(android.R.id.message);
        if (msg != null) msg.setTextColor((btnColor & 0x00FFFFFF) | 0xCC000000);
    }

    private void searchAndShowLyricsCandidates(Child media, String artist, String title) {
        if (getContext() == null) return;
        showActionToast("Ищу варианты...");
        String album = media != null ? media.getAlbum() : null;
        Integer duration = media != null ? media.getDuration() : null;
        playerBottomSheetViewModel.searchLyricsCandidates(artist, title, album, duration, candidates -> {
            if (bind == null || getContext() == null) return;
            if (candidates == null || candidates.isEmpty()) {
                showActionToast("Варианты не найдены");
                return;
            }
            List<OfflineLyricsFetcher.LrclibTrack> limited = candidates.size() > 20 ? candidates.subList(0, 20) : candidates;
            CharSequence[] items = new CharSequence[limited.size()];
            for (int i = 0; i < limited.size(); i++) {
                OfflineLyricsFetcher.LrclibTrack t = limited.get(i);
                String a = t.artistName != null ? t.artistName : "?";
                String tt = t.trackName != null ? t.trackName : "?";
                boolean ovh = t.albumName != null && t.albumName.equals("lyrics.ovh");
                String source = ovh ? "lyrics.ovh" : "LRCLIB";
                String al = (t.albumName != null && !ovh) ? (" • " + t.albumName) : "";
                String sync = (t.syncedLyrics != null && !t.syncedLyrics.trim().isEmpty()) ? " [sync]" : " [plain]";
                items[i] = "[" + source + "] " + a + " — " + tt + al + sync;
            }
            showThemedItemsDialog("Выберите текст", items, (dialog, which) -> {
                OfflineLyricsFetcher.LrclibTrack selected = limited.get(which);
                playerBottomSheetViewModel.applyLyricsCandidate(getViewLifecycleOwner(), selected);
                showActionToast("Применяю выбранный вариант");
            });
        });
    }

    private void copyLyricsReport(Child media) {
        if (getContext() == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("Wrong lyrics report\n");
        sb.append("id=").append(media != null ? media.getId() : "null").append("\n");
        sb.append("title=").append(media != null ? media.getTitle() : "null").append("\n");
        sb.append("artist=").append(media != null ? media.getArtist() : "null").append("\n");
        sb.append("album=").append(media != null ? media.getAlbum() : "null").append("\n");
        android.content.ClipboardManager cm = (android.content.ClipboardManager) requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(android.content.ClipData.newPlainText("lyrics-report", sb.toString()));
            showActionToast("Данные для отчёта скопированы");
        }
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
                boolean isCached = cached != null && cached;
                bind.lyricsSavedIndicator.setVisibility(isCached ? View.VISIBLE : View.GONE);
                if (isCached) {
                    applySavedIndicatorStyle();
                }
            }
        });
    }

    private void applySavedIndicatorStyle() {
        if (bind == null) return;
        try {
            int base = getLyricsBaseColor(); // light on dark bg, dark on light bg
            boolean darkBackground = (base == 0xFFF5F5F5);
            android.graphics.drawable.Drawable bg = bind.lyricsSavedIndicator.getBackground();
            if (bg != null) {
                bg = bg.mutate();
                bg.setTint(darkBackground ? 0x66000000 : 0x66FFFFFF);
                bind.lyricsSavedIndicator.setBackground(bg);
            }
            bind.lyricsSavedIndicator.setImageTintList(android.content.res.ColorStateList.valueOf(darkBackground ? 0xFFFFFFFF : 0xFF1A1A1A));

            android.graphics.drawable.Drawable moreBg = bind.lyricsMoreButton.getBackground();
            if (moreBg != null) {
                moreBg = moreBg.mutate();
                moreBg.setTint(darkBackground ? 0x66000000 : 0x66FFFFFF);
                bind.lyricsMoreButton.setBackground(moreBg);
            }
            bind.lyricsMoreButton.setIconTint(android.content.res.ColorStateList.valueOf(darkBackground ? 0xFFFFFFFF : 0xFF1A1A1A));
        } catch (Exception ignored) {
        }
    }

    private void updatePanelContent() {
        if (bind == null) return;
        Child media = playerBottomSheetViewModel.getLiveMedia().getValue();
        bind.lyricsMoreButton.setVisibility(media != null ? View.VISIBLE : View.GONE);
        String signature = String.valueOf(currentStatus) + "|" + (currentLyrics == null ? "" : currentLyrics.hashCode())
                + "|" + (currentLyricsList == null ? "null" : System.identityHashCode(currentLyricsList))
                + "|" + (currentDescription == null ? "" : currentDescription.hashCode());
        if (signature.equals(lastRenderedSignature)) {
            return;
        }
        lastRenderedSignature = signature;
        bind.nowPlayingSongLyricsSrollView.scrollTo(0, 0);
        bind.nowPlayingSongLyricsTextView.scrollTo(0, 0);
        activeIndex = -1;
        lastLitIndex = -1;
        manualPauseUntil = 0L;
        applySavedIndicatorStyle();

        if (hasStructuredLyrics(currentLyricsList)) {
            buildLineViews(currentLyricsList);
            bind.nowPlayingSongLyricsSrollView.setVisibility(View.VISIBLE);
            bind.lyricsLinesContainer.setVisibility(View.VISIBLE);
            bind.nowPlayingSongLyricsTextView.setVisibility(View.GONE);
            bind.emptyDescriptionImageView.setVisibility(View.GONE);
            bind.titleEmptyDescriptionLabel.setVisibility(View.GONE);
            bind.lyricsProgressBar.setVisibility(View.GONE);
            bind.lyricsRetryButton.setVisibility(View.GONE);
            bind.syncLyricsTapButton.setVisibility(View.GONE);
            bind.downloadLyricsButton.setVisibility(View.GONE);
            bind.downloadLyricsButton.setEnabled(false);
            defineProgressHandler();
        } else if (hasText(currentLyrics)) {
            bind.lyricsLinesContainer.removeAllViews();
            lineViews.clear();
            lineStarts.clear();
            bind.nowPlayingSongLyricsSrollView.setVisibility(View.GONE);
            bind.nowPlayingSongLyricsTextView.setText(MusicUtil.getReadableLyrics(currentLyrics));
            bind.nowPlayingSongLyricsTextView.setTextColor(getLyricsBaseColor());
            bind.nowPlayingSongLyricsTextView.setShadowLayer(dpToPx(2), 0f, dpToPx(1), 0x55000000);
            bind.nowPlayingSongLyricsTextView.setVisibility(View.VISIBLE);
            bind.lyricsLinesContainer.setVisibility(View.GONE);
            bind.emptyDescriptionImageView.setVisibility(View.GONE);
            bind.titleEmptyDescriptionLabel.setVisibility(View.GONE);
            bind.lyricsProgressBar.setVisibility(View.GONE);
            bind.lyricsRetryButton.setVisibility(View.GONE);
            bind.syncLyricsTapButton.setVisibility(View.GONE);
            bind.downloadLyricsButton.setVisibility(View.GONE);
            bind.downloadLyricsButton.setEnabled(false);
            releaseHandler();
        } else if (hasText(currentDescription)) {
            bind.lyricsLinesContainer.removeAllViews();
            lineViews.clear();
            lineStarts.clear();
            bind.nowPlayingSongLyricsSrollView.setVisibility(View.GONE);
            bind.nowPlayingSongLyricsTextView.setText(MusicUtil.getReadableLyrics(currentDescription));
            bind.nowPlayingSongLyricsTextView.setTextColor(getLyricsBaseColor());
            bind.nowPlayingSongLyricsTextView.setShadowLayer(dpToPx(2), 0f, dpToPx(1), 0x55000000);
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
            } else if (currentStatus == PlayerBottomSheetViewModel.LYRICS_STATUS_HIDDEN) {
                bind.titleEmptyDescriptionLabel.setText("Текст скрыт для этого трека");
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
        int inactiveColor = getLyricsDimColor();
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            TextView tv = new TextView(requireContext());
            tv.setText(line.getValue() == null ? "" : line.getValue().trim());
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
            tv.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
            int padH = dpToPx(8);
            int padV = dpToPx(10);
            tv.setPadding(padH, padV, padH, padV);
            tv.setTextColor(inactiveColor);
            tv.setAlpha(0.45f);
            tv.setLineSpacing(dpToPx(2), 1f);
            tv.setShadowLayer(dpToPx(2), 0f, dpToPx(1), 0x55000000);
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
                syncLyricsHandler.postDelayed(this, 80);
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
            lastLitIndex = -1;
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
        int activeColor = getLyricsBaseColor();
        int inactiveColor = getLyricsDimColor();
        for (int i = 0; i < lineViews.size(); i++) {
            TextView tv = lineViews.get(i);
            boolean isActive = (i == active);
            tv.animate().cancel();
            int distance = Math.abs(i - active);
            float targetAlpha;
            if (isActive) {
                targetAlpha = 1f;
            } else if (distance == 1) {
                targetAlpha = 0.62f;
            } else if (distance == 2) {
                targetAlpha = 0.42f;
            } else {
                targetAlpha = 0.26f;
            }
            if (isActive) {
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f);
                tv.setTextColor(activeColor);
                tv.setScaleX(1f);
                tv.setScaleY(1f);
                tv.animate().alpha(targetAlpha).setDuration(180).start();
            } else {
                // Clear partial fill spans so past/future lines render as complete, readable lines.
                CharSequence plain = tv.getText();
                String plainText = plain == null ? "" : plain.toString();
                if (plain instanceof SpannableString) {
                    tv.setText(plainText);
                }
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
                tv.setTextColor(inactiveColor);
                tv.setScaleX(1f);
                tv.setScaleY(1f);
                tv.animate().alpha(targetAlpha).setDuration(180).start();
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    tv.setRenderEffect(null);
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
        // Let the active line reach full completion by the end of its time window.
        progress = Math.max(0d, Math.min(1d, progress));

        double[] cum = LyricsTimeline.sweepWeights(text);
        double[] res = LyricsTimeline.sweepAt(cum, progress);
        int lit = (int) res[0];
        double frac = (res.length > 1) ? res[1] : 0.0;
        if (lit > text.length()) lit = text.length();
        int fracBucket = (int) (frac * 10d); // quantize to reduce redundant redraws
        int fillKey = lit * 100 + fracBucket;
        if (fillKey == lastLitIndex) return;
        lastLitIndex = fillKey;

        SpannableString spannable = new SpannableString(text);
        int accentColor = getLyricsBaseColor();
        int baseColor = (getLyricsBaseColor() & 0x00FFFFFF) | 0x80FFFFFF; // ~50% for unfilled active line
        // Base (unfilled) part of the active line stays muted; the filled part uses
        // the bright color so the word-fill animation is actually visible.
        if (text.length() > 0) {
            spannable.setSpan(new ForegroundColorSpan(baseColor), 0, text.length(),
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (lit > 0) {
            spannable.setSpan(new ForegroundColorSpan(accentColor), 0, Math.min(lit, text.length()), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        // Soft edge on the current character for a smoother flow.
        if (lit < text.length() && frac > 0.01d) {
            int edgeAlpha = (int) (0x80 + (0xFF - 0x80) * Math.max(0d, Math.min(1d, frac)));
            int edgeColor = (accentColor & 0x00FFFFFF) | (edgeAlpha << 24);
            spannable.setSpan(new ForegroundColorSpan(edgeColor), lit, lit + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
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

    private int getLyricsBaseColor() {
        try {
            Integer bg = playerBottomSheetViewModel.getYandexBackgroundColor().getValue();
            if (bg != null) {
                double lum = (0.299 * android.graphics.Color.red(bg)
                        + 0.587 * android.graphics.Color.green(bg)
                        + 0.114 * android.graphics.Color.blue(bg)) / 255.0;
                return lum > 0.6 ? 0xFF1A1A1A : 0xFFF5F5F5;
            }
        } catch (Exception ignored) {
        }
        return resolveColor(android.R.attr.textColorPrimary, R.color.lyricsTextColor);
    }

    private int getLyricsDimColor() {
        return getLyricsBaseColor();
    }

    private int getLyricsAccentColor() {
        int base = getLyricsBaseColor();
        // Slightly brighter accent for active fill; keep high contrast.
        return base;
    }

    private int dpToPx(int dp) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, getResources().getDisplayMetrics()));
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