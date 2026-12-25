package com.eddyizm.tempus.ui.fragment;

import android.content.ComponentName;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.core.content.res.ResourcesCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import androidx.viewpager2.widget.ViewPager2;

import com.eddyizm.tempus.R;
import com.eddyizm.tempus.databinding.FragmentPlayerBottomSheetBinding;
import com.eddyizm.tempus.databinding.PlayerHeaderBottomSheetBinding;
import com.eddyizm.tempus.glide.CustomGlideRequest;
import com.eddyizm.tempus.service.MediaManager;
import com.eddyizm.tempus.service.MediaService;
import com.eddyizm.tempus.homemusic.YandexHeart;
import com.eddyizm.tempus.subsonic.models.Child;
import com.eddyizm.tempus.subsonic.models.PlayQueue;
import com.eddyizm.tempus.ui.activity.MainActivity;
import com.eddyizm.tempus.ui.fragment.pager.PlayerControllerVerticalPager;
import com.bumptech.glide.Glide;
import com.eddyizm.tempus.util.Constants;
import com.eddyizm.tempus.util.FavoriteRegistry;
import com.eddyizm.tempus.util.MusicUtil;
import com.eddyizm.tempus.util.RadioCoverArtDownloader;
import com.eddyizm.tempus.util.Preferences;
import com.eddyizm.tempus.viewmodel.PlayerBottomSheetViewModel;
import com.google.android.material.elevation.SurfaceColors;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.Objects;
import java.util.stream.IntStream;

@OptIn(markerClass = UnstableApi.class)
public class PlayerBottomSheetFragment extends Fragment {
    private static final String TAG = "PlayerBottomSheetFragment";
    private static final int YANDEX_MINI_HEIGHT_DP = 64;
    private static final int YANDEX_MINI_SIDE_MARGIN_DP = 16;
    private static final int YANDEX_MINI_BOTTOM_MARGIN_DP = 12;
    private static final int YANDEX_MINI_RADIUS_DP = 24;
    private static final int YANDEX_MINI_COVER_SIZE_DP = 44;
    private static final int YANDEX_MINI_COVER_RADIUS_DP = 10;
    private static final int YANDEX_MINI_TITLE_SIZE_SP = 14;
    private static final int YANDEX_MINI_ARTIST_SIZE_SP = 12;
    private static final int YANDEX_MINI_TEXT_MARGIN_DP = 12;
    private static final int YANDEX_MINI_BUTTON_SIZE_DP = 22;
    private static final int YANDEX_MINI_PLAY_BUTTON_SIZE_DP = 26;
    private static final int YANDEX_MINI_BUTTON_SPACING_DP = 8;
    private static final int YANDEX_MINI_HEART_MARGIN_DP = 12;

    private boolean yandexSkin;
    private boolean remoteVisible = false;
    private String remoteCover = null;
    private String remoteMediaSignature = null;
    private FragmentPlayerBottomSheetBinding bind;
    private PlayerHeaderBottomSheetBinding headerBinding;
    private CompoundButton yandexHeartButton;
    private int yandexBackdropColor;

    private PlayerBottomSheetViewModel playerBottomSheetViewModel;
    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    private Handler progressBarHandler;
    private Runnable progressBarRunnable;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        bind = FragmentPlayerBottomSheetBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        boolean yandex = Preferences.PLAYER_SKIN_YANDEX.equals(Preferences.getPlayerSkin());
        View headerView = inflater.inflate(
                yandex ? R.layout.player_header_bottom_sheet_yandex : R.layout.player_header_bottom_sheet,
                bind.playerHeaderContainer, false);
        headerBinding = PlayerHeaderBottomSheetBinding.bind(headerView);
        bind.playerHeaderContainer.addView(headerView);
        applySkin(yandex);

        playerBottomSheetViewModel = new ViewModelProvider(requireActivity()).get(PlayerBottomSheetViewModel.class);

        customizeBottomSheetAction();
        if (yandex) initYandexHeader();
        initViewPager();
        setHeaderBookmarksButton();
        com.eddyizm.tempus.lan.LanRemoteSession.state().observe(getViewLifecycleOwner(), this::renderRemote);

        if (getActivity() instanceof MainActivity) {
            MainActivity activity = (MainActivity) getActivity();
            if (activity.isBottomSheetExpanded()) {
                headerBinding.getRoot().setAlpha(0f);
                headerBinding.getRoot().setVisibility(View.GONE);
                setHeaderBackdropAlpha(0f);
            }
        }

        return view;
    }

    @Override
    public void onStart() {
        super.onStart();

        initializeMediaBrowser();
        bindMediaController();
    }

    @Override
    public void onStop() {
        releaseMediaBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        // #777: cancel the self-reposting progress updater. Otherwise its pending
        // Handler message keeps this destroyed fragment alive — and, via the
        // MediaBrowser the runnable captures, the whole MainActivity and its
        // cover-art bitmaps — leaking ~3MB per Activity recreation until OOM.
        if (progressBarHandler != null) {
            progressBarHandler.removeCallbacks(progressBarRunnable);
        }
        remoteVisible = false;
        remoteCover = null;
        remoteMediaSignature = null;
        yandexHeartButton = null;
        yandexBackdropColor = 0;
        headerBinding = null;
        bind = null;
    }

    private void applySkin(boolean yandex) {
        yandexSkin = yandex;
        Log.d(TAG, "Player skin: " + (yandex ? Preferences.PLAYER_SKIN_YANDEX : Preferences.PLAYER_SKIN_CLASSIC));
        if (yandex && headerBinding != null) applyYandexHeaderStyle();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /** Styles the Yandex mini-player pill; the classic header is left untouched. */
    private void applyYandexHeaderStyle() {
        View root = headerBinding.getRoot();
        Context context = root.getContext();
        boolean night = YandexHeart.isNightMode(context);
        int background = YandexHeart.yandexMiniBackgroundColor(night);
        int titleColor = YandexHeart.yandexMiniTitleColor(night);
        int artistColor = YandexHeart.yandexMiniArtistColor(night);
        yandexBackdropColor = YandexHeart.yandexMiniBackdropColor(context);
        bind.playerHeaderContainer.setBackgroundColor(yandexBackdropColor);

        GradientDrawable pill = new GradientDrawable();
        pill.setShape(GradientDrawable.RECTANGLE);
        pill.setColor(background);
        pill.setCornerRadius(dp(YANDEX_MINI_RADIUS_DP));
        root.setBackground(pill);

        ViewGroup.LayoutParams rootParams = root.getLayoutParams();
        if (rootParams instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) rootParams;
            params.width = ViewGroup.LayoutParams.MATCH_PARENT;
            params.height = dp(YANDEX_MINI_HEIGHT_DP);
            params.topMargin = 0;
            params.bottomMargin = dp(YANDEX_MINI_BOTTOM_MARGIN_DP);
            params.setMarginStart(dp(YANDEX_MINI_SIDE_MARGIN_DP));
            params.setMarginEnd(dp(YANDEX_MINI_SIDE_MARGIN_DP));
            root.setLayoutParams(params);
        }
        ViewGroup.LayoutParams containerParams = bind.playerHeaderContainer.getLayoutParams();
        if (containerParams != null) {
            containerParams.height = dp(YANDEX_MINI_HEIGHT_DP + YANDEX_MINI_BOTTOM_MARGIN_DP);
            bind.playerHeaderContainer.setLayoutParams(containerParams);
        }

        View cover = headerBinding.playerHeaderMediaCoverImage;
        ViewGroup.LayoutParams coverParams = cover.getLayoutParams();
        if (coverParams != null) {
            coverParams.width = dp(YANDEX_MINI_COVER_SIZE_DP);
            coverParams.height = dp(YANDEX_MINI_COVER_SIZE_DP);
            cover.setLayoutParams(coverParams);
        }
        GradientDrawable coverShape = new GradientDrawable();
        coverShape.setShape(GradientDrawable.RECTANGLE);
        coverShape.setColor(context.getColor(R.color.homemusic_yandex_sheet_cover_placeholder));
        coverShape.setCornerRadius(dp(YANDEX_MINI_COVER_RADIUS_DP));
        cover.setBackground(coverShape);
        cover.setClipToOutline(true);

        TextView title = headerBinding.playerHeaderMediaTitleLabel;
        title.setTextColor(titleColor);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, YANDEX_MINI_TITLE_SIZE_SP);
        title.setSingleLine(true);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        applyYandexStartMargin(title, dp(YANDEX_MINI_TEXT_MARGIN_DP));
        android.graphics.Typeface medium = ResourcesCompat.getFont(context, R.font.inter_medium);
        if (medium != null) title.setTypeface(medium);

        TextView artist = headerBinding.playerHeaderMediaArtistLabel;
        artist.setTextColor(artistColor);
        artist.setTextSize(TypedValue.COMPLEX_UNIT_SP, YANDEX_MINI_ARTIST_SIZE_SP);
        artist.setSingleLine(true);
        artist.setMaxLines(1);
        artist.setEllipsize(TextUtils.TruncateAt.END);
        applyYandexStartMargin(artist, dp(YANDEX_MINI_TEXT_MARGIN_DP));
        android.graphics.Typeface regular = ResourcesCompat.getFont(context, R.font.inter_regular);
        if (regular != null) artist.setTypeface(regular);

        headerBinding.playerHeaderRemoteButton.setVisibility(View.GONE);
        headerBinding.playerHeaderSeekBar.setVisibility(View.GONE);
        headerBinding.playerHeaderBookmarkMediaButton.setVisibility(View.GONE);
        headerBinding.playerHeaderRewindMediaButton.setVisibility(View.GONE);
        headerBinding.playerHeaderFastForwardMediaButton.setVisibility(View.GONE);

        View prev = root.findViewById(R.id.player_header_prev_media_button);
        View next = headerBinding.playerHeaderNextMediaButton;
        View play = headerBinding.playerHeaderButton;
        View heart = root.findViewById(R.id.player_header_heart_media_button);
        applyYandexButtonGeometry(prev, YANDEX_MINI_BUTTON_SIZE_DP, YANDEX_MINI_BUTTON_SPACING_DP);
        applyYandexButtonGeometry(play, YANDEX_MINI_PLAY_BUTTON_SIZE_DP, YANDEX_MINI_BUTTON_SPACING_DP);
        applyYandexButtonGeometry(next, YANDEX_MINI_BUTTON_SIZE_DP, YANDEX_MINI_BUTTON_SPACING_DP);
        applyYandexButtonGeometry(heart, YANDEX_MINI_BUTTON_SIZE_DP, YANDEX_MINI_HEART_MARGIN_DP);

        ColorStateList iconTint = ColorStateList.valueOf(titleColor);
        if (prev != null) ViewCompat.setBackgroundTintList(prev, iconTint);
        ViewCompat.setBackgroundTintList(next, iconTint);
        ViewCompat.setBackgroundTintList(play, iconTint);

        if (heart instanceof CompoundButton) {
            yandexHeartButton = (CompoundButton) heart;
            YandexHeart.applyYandexHeartToggle(yandexHeartButton, background);
        }
    }

    /** Fades the solid app backdrop with the mini-player header so the expanded player stays full-bleed. */
    public void setHeaderBackdropAlpha(float alpha) {
        if (!yandexSkin || bind == null) return;
        float clamped = Math.max(0f, Math.min(1f, alpha));
        bind.playerHeaderContainer.setBackgroundColor(
                ColorUtils.setAlphaComponent(yandexBackdropColor, Math.round(clamped * 255f)));
    }

    private void applyYandexStartMargin(View view, int px) {
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
            margins.setMarginStart(px);
            view.setLayoutParams(margins);
        }
    }

    private void applyYandexButtonGeometry(@Nullable View view, int sizeDp, int endMarginDp) {
        if (view == null) return;
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params != null) {
            params.width = dp(sizeDp);
            params.height = dp(sizeDp);
            if (params instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
                margins.setMarginStart(0);
                margins.setMarginEnd(dp(endMarginDp));
            }
            view.setLayoutParams(params);
        }
        view.setPadding(0, 0, 0, 0);
    }

    private void initYandexHeader() {
        if (!yandexSkin || bind == null || headerBinding == null) return;
        ImageButton prev = headerBinding.getRoot().findViewById(R.id.player_header_prev_media_button);
        if (prev != null) {
            prev.setOnClickListener(view -> {
                if (com.eddyizm.tempus.lan.LanRemoteSession.isActive()) {
                    com.eddyizm.tempus.lan.LanRemoteSession.command("previous");
                } else {
                    View exoPrev = bind.getRoot().findViewById(R.id.exo_prev);
                    if (exoPrev != null) exoPrev.performClick();
                }
            });
        }
        if (yandexHeartButton != null) {
            yandexHeartButton.setEnabled(false);
            com.eddyizm.tempus.homemusic.HubTracks.observeHeart(yandexHeartButton,
                    () -> playerBottomSheetViewModel.getLiveMedia().getValue());
            yandexHeartButton.setOnClickListener(v -> {
                Child media = playerBottomSheetViewModel.getLiveMedia().getValue();
                if (media != null) playerBottomSheetViewModel.setFavorite(requireContext(), media);
            });
        }
        playerBottomSheetViewModel.getLiveMedia().observe(getViewLifecycleOwner(), media -> {
            if (headerBinding == null || yandexHeartButton == null) return;
            if (media == null) {
                yandexHeartButton.setEnabled(false);
                yandexHeartButton.setChecked(false);
            } else {
                yandexHeartButton.setEnabled(true);
                yandexHeartButton.setChecked(FavoriteRegistry.resolve(
                        FavoriteRegistry.Kind.SONG, media.getId(), media.getStarred() != null));
            }
        });
    }

    private void customizeBottomSheetBackground() {
        headerBinding.getRoot().setBackgroundColor(SurfaceColors.getColorForElevation(requireContext(), 8));
    }

    private void customizeBottomSheetAction() {
        headerBinding.playerHeaderRemoteButton.setOnClickListener(v -> com.eddyizm.tempus.lan.LanDevicePicker.toggle(requireActivity()));
        headerBinding.getRoot().setOnClickListener(view -> ((MainActivity) requireActivity()).expandBottomSheet());
    }

    private void initViewPager() {
        bind.playerBodyLayout.playerBodyBottomSheetViewPager.setOrientation(ViewPager2.ORIENTATION_VERTICAL);
        bind.playerBodyLayout.playerBodyBottomSheetViewPager.setAdapter(new PlayerControllerVerticalPager(this));
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaController.releaseFuture(mediaBrowserListenableFuture);
    }

    private void bindMediaController() {
        mediaBrowserListenableFuture.addListener(() -> {
            try {
                MediaBrowser mediaBrowser = mediaBrowserListenableFuture.get();

                mediaBrowser.setShuffleModeEnabled(Preferences.isShuffleModeEnabled());
                mediaBrowser.setRepeatMode(Preferences.getRepeatMode());

                setMediaControllerListener(mediaBrowser);
                // HomeMusic: a recommendation that was added loses its ✨
                com.eddyizm.tempus.homemusic.HubSmart.INSTANCE.getVersion().observe(getViewLifecycleOwner(), v -> {
                    com.eddyizm.tempus.subsonic.models.Child media = playerBottomSheetViewModel.getLiveMedia().getValue();
                    if (bind != null) com.eddyizm.tempus.homemusic.HubSmartUi.decorateArtist(headerBinding.playerHeaderMediaArtistLabel, media != null ? media.getId() : null);
                });
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, MoreExecutors.directExecutor());
    }

    private void setMediaControllerListener(MediaBrowser mediaBrowser) {
        defineProgressBarHandler(mediaBrowser);
        setMediaControllerUI(mediaBrowser);
        setMetadata(mediaBrowser.getMediaMetadata());
        setContentDuration(mediaBrowser.getContentDuration());
        setPlayingState(mediaBrowser.isPlaying());
        setHeaderMediaController();
        setHeaderNextButtonState(mediaBrowser.hasNextMediaItem());

        mediaBrowser.addListener(new Player.Listener() {
            @Override
            public void onMediaMetadataChanged(@NonNull MediaMetadata mediaMetadata) {
                setMediaControllerUI(mediaBrowser);
                setMetadata(mediaMetadata);
                setContentDuration(mediaBrowser.getContentDuration());
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                setPlayingState(isPlaying);
            }

            @Override
            public void onSkipSilenceEnabledChanged(boolean skipSilenceEnabled) {
                Player.Listener.super.onSkipSilenceEnabledChanged(skipSilenceEnabled);
            }

            @Override
            public void onEvents(Player player, Player.Events events) {
                setHeaderNextButtonState(mediaBrowser.hasNextMediaItem());
            }

            @Override
            public void onShuffleModeEnabledChanged(boolean shuffleModeEnabled) {
                Preferences.setShuffleModeEnabled(shuffleModeEnabled);
            }

            @Override
            public void onRepeatModeChanged(int repeatMode) {
                Preferences.setRepeatMode(repeatMode);
            }
        });
    }

    private void setMetadata(MediaMetadata mediaMetadata) {
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive() || bind == null) return;
        if (mediaMetadata.extras != null) {
            playerBottomSheetViewModel.setLiveMedia(getViewLifecycleOwner(), mediaMetadata.extras.getString("type"), mediaMetadata.extras.getString("id"));
            playerBottomSheetViewModel.setLiveAlbum(getViewLifecycleOwner(), mediaMetadata.extras.getString("type"), mediaMetadata.extras.getString("albumId"));
            playerBottomSheetViewModel.setLiveArtist(getViewLifecycleOwner(), mediaMetadata.extras.getString("type"), mediaMetadata.extras.getString("artistId"));
            playerBottomSheetViewModel.setLiveDescription(mediaMetadata.extras.getString("description", null));

            String type = mediaMetadata.extras.getString("type");

            if (Objects.equals(type, Constants.MEDIA_TYPE_RADIO)) {
                // For radio: keep header consistent with full player
                String stationName = mediaMetadata.extras.getString(
                        "stationName",
                        mediaMetadata.artist != null ? String.valueOf(mediaMetadata.artist) : ""
                );

                String artist = mediaMetadata.extras.getString("radioArtist", "");
                String title = mediaMetadata.extras.getString("radioTitle", "");

                String mainTitle;
                if (!TextUtils.isEmpty(artist) && !TextUtils.isEmpty(title)) {
                    mainTitle = artist + " - " + title;
                } else if (!TextUtils.isEmpty(title)) {
                    mainTitle = title;
                } else if (!TextUtils.isEmpty(artist)) {
                    mainTitle = artist;
                } else {
                    mainTitle = stationName;
                }

                headerBinding.playerHeaderMediaTitleLabel.setText(mainTitle);
                headerBinding.playerHeaderMediaArtistLabel.setText(stationName);

                headerBinding.playerHeaderMediaTitleLabel.setVisibility(!TextUtils.isEmpty(mainTitle) ? View.VISIBLE : View.GONE);
                headerBinding.playerHeaderMediaArtistLabel.setVisibility(!TextUtils.isEmpty(stationName) ? View.VISIBLE : View.GONE);
            } else {
                // Default (music, podcast, etc.)
                headerBinding.playerHeaderMediaTitleLabel.setText(mediaMetadata.extras.getString("title"));
                headerBinding.playerHeaderMediaArtistLabel.setText(
                        mediaMetadata.artist != null
                                ? mediaMetadata.artist
                                : ""
                );
                // HomeMusic: ✨ before the artist of a smart shuffle's recommendation
                com.eddyizm.tempus.homemusic.HubSmartUi.decorateArtist(headerBinding.playerHeaderMediaArtistLabel,
                        mediaMetadata.extras.getString("id"));

                headerBinding.playerHeaderMediaTitleLabel.setVisibility(mediaMetadata.extras.getString("title") != null && !Objects.equals(mediaMetadata.extras.getString("title"), "") ? View.VISIBLE : View.GONE);
                headerBinding.playerHeaderMediaArtistLabel.setVisibility(
                        mediaMetadata.extras.getString("artist") != null && !Objects.equals(mediaMetadata.extras.getString("artist"), "")
                                ? View.VISIBLE
                                : View.GONE);
            }

            if (Constants.MEDIA_TYPE_RADIO.equals(mediaMetadata.extras.getString("type"))) {
                com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> request = Glide.with(requireContext())
                        .load(mediaMetadata.artworkUri)
                        .apply(CustomGlideRequest.createRequestOptions(requireContext(),
                                mediaMetadata.extras.getString("coverArtId"), CustomGlideRequest.ResourceType.Radio));
                request = RadioCoverArtDownloader.applyLocalFileSignature(request, mediaMetadata.artworkUri);
                request.into(headerBinding.playerHeaderMediaCoverImage);
            } else {
                CustomGlideRequest.Builder
                        .from(requireContext(), mediaMetadata.extras.getString("coverArtId"), CustomGlideRequest.ResourceType.Song)
                        .build()
                        .into(headerBinding.playerHeaderMediaCoverImage);
            }
        }
    }


    private void setMediaControllerUI(MediaBrowser mediaBrowser) {
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive() || bind == null) return;
        if (yandexSkin) {
            headerBinding.playerHeaderRemoteButton.setVisibility(View.GONE);
            headerBinding.playerHeaderSeekBar.setVisibility(View.GONE);
            headerBinding.playerHeaderBookmarkMediaButton.setVisibility(View.GONE);
            headerBinding.playerHeaderRewindMediaButton.setVisibility(View.GONE);
            headerBinding.playerHeaderFastForwardMediaButton.setVisibility(View.GONE);
            headerBinding.playerHeaderNextMediaButton.setVisibility(View.VISIBLE);
            return;
        }
        if (mediaBrowser.getMediaMetadata().extras != null) {
            switch (mediaBrowser.getMediaMetadata().extras.getString("type", Constants.MEDIA_TYPE_MUSIC)) {
                case Constants.MEDIA_TYPE_PODCAST:
                    headerBinding.playerHeaderFastForwardMediaButton.setVisibility(View.VISIBLE);
                    headerBinding.playerHeaderRewindMediaButton.setVisibility(View.VISIBLE);
                    headerBinding.playerHeaderNextMediaButton.setVisibility(View.GONE);
                    break;
                case Constants.MEDIA_TYPE_MUSIC:
                default:
                    headerBinding.playerHeaderFastForwardMediaButton.setVisibility(View.GONE);
                    headerBinding.playerHeaderRewindMediaButton.setVisibility(View.GONE);
                    headerBinding.playerHeaderNextMediaButton.setVisibility(View.VISIBLE);
                    break;
            }
        }
    }

    private void setContentDuration(long duration) {
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive() || bind == null) return;
        headerBinding.playerHeaderSeekBar.setMax((int) (duration / 1000));
    }

    private void setProgress(MediaBrowser mediaBrowser) {
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive()) {
            if (bind != null) headerBinding.playerHeaderSeekBar.setProgress((int)
                    (com.eddyizm.tempus.lan.LanRemoteSession.current().positionAt(android.os.SystemClock.elapsedRealtime()) / 1000), true);
            return;
        }
        if (bind != null)
            headerBinding.playerHeaderSeekBar.setProgress((int) (mediaBrowser.getCurrentPosition() / 1000), true);
    }

    private void setPlayingState(boolean isPlaying) {
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive() || bind == null) return;
        headerBinding.playerHeaderButton.setChecked(isPlaying);
        runProgressBarHandler(isPlaying);
    }

    private void setHeaderMediaController() {
        headerBinding.playerHeaderButton.setOnClickListener(view -> {
            if (com.eddyizm.tempus.lan.LanRemoteSession.isActive())
                com.eddyizm.tempus.lan.LanRemoteSession.command(com.eddyizm.tempus.lan.LanRemoteSession.current().getPlayWhenReady() ? "pause" : "play");
            else bind.getRoot().findViewById(R.id.exo_play_pause).performClick();
        });
        headerBinding.playerHeaderNextMediaButton.setOnClickListener(view -> {
            if (com.eddyizm.tempus.lan.LanRemoteSession.isActive()) com.eddyizm.tempus.lan.LanRemoteSession.command("next");
            else bind.getRoot().findViewById(R.id.exo_next).performClick();
        });
        headerBinding.playerHeaderRewindMediaButton.setOnClickListener(view -> bind.getRoot().findViewById(R.id.exo_rew).performClick());
        headerBinding.playerHeaderFastForwardMediaButton.setOnClickListener(view -> bind.getRoot().findViewById(R.id.exo_ffwd).performClick());
    }

    private void setHeaderNextButtonState(boolean isEnabled) {
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive() || bind == null) return;
        headerBinding.playerHeaderNextMediaButton.setEnabled(isEnabled);
        headerBinding.playerHeaderNextMediaButton.setAlpha(isEnabled ? (float) 1.0 : (float) 0.3);
    }

    public View getPlayerHeader() {
        return bind != null ? headerBinding.getRoot() : null;
    }

    private void renderRemote(com.eddyizm.tempus.lan.LanRemoteState state) {
        if (bind == null) return;
        headerBinding.playerHeaderRemoteButton.setSelected(state.getActive());
        headerBinding.playerHeaderRemoteButton.setContentDescription(
                state.getActive() ? getString(R.string.lan_controlling, state.getName()) : getString(R.string.lan_play_on));
        androidx.appcompat.widget.TooltipCompat.setTooltipText(headerBinding.playerHeaderRemoteButton,
                headerBinding.playerHeaderRemoteButton.getContentDescription());
        boolean wasRemote = remoteVisible;
        remoteVisible = state.getActive();
        if (remoteVisible) {
            if (!wasRemote) ((MainActivity) requireActivity()).setBottomSheetInPeek(true);
            com.eddyizm.tempus.subsonic.models.Child song = com.eddyizm.tempus.lan.LanRemoteSession.currentSong();
            String signature = song.getId() + ":" + song.getAlbumId() + ":" + song.getArtistId();
            if (!Objects.equals(remoteMediaSignature, signature)) {
                remoteMediaSignature = signature;
                String type = song.getId().isEmpty() ? null : Constants.MEDIA_TYPE_MUSIC;
                playerBottomSheetViewModel.setLiveMedia(getViewLifecycleOwner(), type, song.getId());
                playerBottomSheetViewModel.setLiveAlbum(getViewLifecycleOwner(), TextUtils.isEmpty(song.getAlbumId()) ? null : type, song.getAlbumId());
                playerBottomSheetViewModel.setLiveArtist(getViewLifecycleOwner(), TextUtils.isEmpty(song.getArtistId()) ? null : type, song.getArtistId());
                playerBottomSheetViewModel.setLiveDescription(null);
            }
            headerBinding.playerHeaderMediaTitleLabel.setText(state.getTitle().isEmpty() ? getString(R.string.lan_no_track) : state.getTitle());
            headerBinding.playerHeaderMediaTitleLabel.setVisibility(View.VISIBLE);
            headerBinding.playerHeaderMediaArtistLabel.setText(getString(R.string.lan_device_status, state.getName(),
                    getString(state.getError() != 0 ? state.getError() : state.getConnected() ? R.string.lan_remote_active : R.string.lan_connecting)));
            headerBinding.playerHeaderMediaArtistLabel.setVisibility(View.VISIBLE);
            headerBinding.playerHeaderButton.setChecked(state.getPlayWhenReady());
            headerBinding.playerHeaderButton.setEnabled(state.getConnected() && state.getCount() > 0);
            headerBinding.playerHeaderNextMediaButton.setVisibility(View.VISIBLE);
            headerBinding.playerHeaderNextMediaButton.setEnabled(state.getConnected() && state.getHasNext());
            headerBinding.playerHeaderNextMediaButton.setAlpha(state.getConnected() ? 1f : .3f);
            headerBinding.playerHeaderRewindMediaButton.setVisibility(View.GONE);
            headerBinding.playerHeaderFastForwardMediaButton.setVisibility(View.GONE);
            headerBinding.playerHeaderBookmarkMediaButton.setVisibility(View.GONE);
            headerBinding.playerHeaderSeekBar.setMax((int) (state.getDuration() / 1000));
            headerBinding.playerHeaderSeekBar.setProgress((int) (state.getPosition() / 1000));
            if (!Objects.equals(remoteCover, state.getCoverId())) {
                remoteCover = state.getCoverId();
                CustomGlideRequest.Builder.from(requireContext(), remoteCover.isEmpty() ? null : remoteCover,
                        CustomGlideRequest.ResourceType.Song).build().into(headerBinding.playerHeaderMediaCoverImage);
            }
        } else if (wasRemote) {
            remoteCover = null;
            remoteMediaSignature = null;
            headerBinding.playerHeaderButton.setEnabled(true);
            if (mediaBrowserListenableFuture != null && mediaBrowserListenableFuture.isDone()) {
                try {
                    MediaBrowser player = mediaBrowserListenableFuture.get();
                    setMediaControllerUI(player); setMetadata(player.getMediaMetadata());
                    setPlayingState(player.isPlaying()); setContentDuration(player.getContentDuration());
                    setHeaderNextButtonState(player.hasNextMediaItem()); setProgress(player);
                    if (player.getMediaItemCount() == 0) ((MainActivity) requireActivity()).setBottomSheetInPeek(false);
                } catch (Exception ignored) { }
            }
        }
    }

    public void goBackToFirstPage() {
        if (getContext() == null || !isAdded() || getView() == null) return;
        bind.playerBodyLayout.playerBodyBottomSheetViewPager.setCurrentItem(0, false);
        goToControllerPage();
    }

    public void goToControllerPage() {
        if (getContext() == null || !isAdded() || getView() == null || bind == null) return;
        // The outer vertical pager may still be on the queue page (1); switch it
        // back to the player page (0) as well, otherwise the inner pager change
        // below is not visible (issue #10).
        bind.playerBodyLayout.playerBodyBottomSheetViewPager.setCurrentItem(0, false);
        PlayerControllerVerticalPager playerControllerVerticalPager = (PlayerControllerVerticalPager) bind.playerBodyLayout.playerBodyBottomSheetViewPager.getAdapter();
        if (playerControllerVerticalPager != null) {
            PlayerControllerFragment playerControllerFragment = (PlayerControllerFragment) playerControllerVerticalPager.getRegisteredFragment(0);
            if (playerControllerFragment != null) {
                playerControllerFragment.goToControllerPage();
            }
        }
    }

    public void goToLyricsPage() {
        if (getContext() == null || !isAdded() || getView() == null) return;
        PlayerControllerVerticalPager playerControllerVerticalPager = (PlayerControllerVerticalPager) bind.playerBodyLayout.playerBodyBottomSheetViewPager.getAdapter();
        if (playerControllerVerticalPager != null) {
            PlayerControllerFragment playerControllerFragment = (PlayerControllerFragment) playerControllerVerticalPager.getRegisteredFragment(0);
            if (playerControllerFragment != null) {
                playerControllerFragment.goToLyricsPage();
            }
        }
    }

    public void goToQueuePage() {
        if (getContext() == null || !isAdded() || getView() == null) return;
        bind.playerBodyLayout.playerBodyBottomSheetViewPager.setCurrentItem(1, true);
    }

    public void setPlayerControllerVerticalPagerDraggableState(Boolean isDraggable) {
        ViewPager2 playerControllerVerticalPager = (ViewPager2) bind.playerBodyLayout.playerBodyBottomSheetViewPager;
        playerControllerVerticalPager.setUserInputEnabled(isDraggable);
    }

    private void defineProgressBarHandler(MediaBrowser mediaBrowser) {
        progressBarHandler = new Handler();
        progressBarRunnable = () -> {
            setProgress(mediaBrowser);
            progressBarHandler.postDelayed(progressBarRunnable, 1000);
        };
    }

    private void runProgressBarHandler(boolean isPlaying) {
        if (isPlaying) {
            progressBarHandler.postDelayed(progressBarRunnable, 1000);
        } else {
            progressBarHandler.removeCallbacks(progressBarRunnable);
        }
    }

    private void setHeaderBookmarksButton() {
        if (yandexSkin) {
            if (headerBinding != null) headerBinding.playerHeaderBookmarkMediaButton.setVisibility(View.GONE);
            return;
        }
        if (Preferences.isSyncronizationEnabled()) {
            playerBottomSheetViewModel.getPlayQueue().observeForever(new Observer<PlayQueue>() {
                @Override
                public void onChanged(PlayQueue playQueue) {
                    playerBottomSheetViewModel.getPlayQueue().removeObserver(this);

                    if (bind == null || com.eddyizm.tempus.lan.LanRemoteSession.isActive()) return;

                    if (playQueue != null && playQueue.getEntries() != null && !playQueue.getEntries().isEmpty()) {
                        int index = IntStream.range(0, playQueue.getEntries().size()).filter(ix -> playQueue.getEntries().get(ix).getId().equals(playQueue.getCurrent())).findFirst().orElse(-1);

                        if (index != -1) {
                            headerBinding.playerHeaderBookmarkMediaButton.setVisibility(View.VISIBLE);
                            headerBinding.playerHeaderBookmarkMediaButton.setOnClickListener(v -> {
                                MediaManager.startQueue(mediaBrowserListenableFuture, playQueue.getEntries(), index, "queue");
                                headerBinding.playerHeaderBookmarkMediaButton.setVisibility(View.GONE);
                            });
                        }
                    } else {
                        headerBinding.playerHeaderBookmarkMediaButton.setVisibility(View.GONE);
                        headerBinding.playerHeaderBookmarkMediaButton.setOnClickListener(null);
                    }
                }
            });

            headerBinding.playerHeaderBookmarkMediaButton.setOnLongClickListener(v -> {
                headerBinding.playerHeaderBookmarkMediaButton.setVisibility(View.GONE);
                return true;
            });

            new Handler().postDelayed(() -> {
                if (bind != null)
                    headerBinding.playerHeaderBookmarkMediaButton.setVisibility(View.GONE);
            }, Preferences.getSyncCountdownTimer() * 1000L);
        }
    }
}
