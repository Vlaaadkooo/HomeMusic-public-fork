package com.eddyizm.tempus.ui.fragment.bottomsheetdialog;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.ToggleButton;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.res.ResourcesCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.fragment.NavHostFragment;

import com.eddyizm.tempus.R;
import com.bumptech.glide.Glide;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.transition.Transition;
import com.eddyizm.tempus.glide.CustomGlideRequest;
import com.eddyizm.tempus.homemusic.HomeSongSheet;
import com.eddyizm.tempus.homemusic.HubDislikes;
import com.eddyizm.tempus.homemusic.HubTracks;
import com.eddyizm.tempus.homemusic.HubWave;
import com.eddyizm.tempus.homemusic.YandexHeart;
import com.eddyizm.tempus.model.Download;
import com.eddyizm.tempus.repository.PlaylistRepository;
import com.eddyizm.tempus.service.MediaManager;
import com.eddyizm.tempus.service.MediaService;
import com.eddyizm.tempus.subsonic.models.Child;
import com.eddyizm.tempus.ui.activity.MainActivity;
import com.eddyizm.tempus.ui.dialog.PlaylistChooserDialog;
import com.eddyizm.tempus.ui.dialog.RatingDialog;
import com.eddyizm.tempus.util.AssetLinkUtil;
import com.eddyizm.tempus.util.Constants;
import com.eddyizm.tempus.util.DownloadUtil;
import com.eddyizm.tempus.util.ExternalAudioReader;
import com.eddyizm.tempus.util.MappingUtil;
import com.eddyizm.tempus.util.MusicUtil;
import com.eddyizm.tempus.util.Preferences;
import com.eddyizm.tempus.viewmodel.HomeViewModel;
import com.eddyizm.tempus.viewmodel.PlaylistPageViewModel;
import com.eddyizm.tempus.viewmodel.SongBottomSheetViewModel;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.snackbar.Snackbar;
import com.google.common.util.concurrent.ListenableFuture;

import com.eddyizm.tempus.util.ExternalAudioWriter;
import com.eddyizm.tempus.util.FavoriteRegistry;

import java.util.ArrayList;
import java.util.Collections;

@UnstableApi
public class SongBottomSheetDialog extends BottomSheetDialogFragment implements View.OnClickListener {
    private HomeViewModel homeViewModel;
    private SongBottomSheetViewModel songBottomSheetViewModel;
    private Child song;
    private boolean fromPlayer;

    private TextView downloadButton;
    private TextView removeButton;
    private ChipGroup assetLinkChipGroup;
    private Chip songLinkChip;
    private Chip albumLinkChip;
    private Chip artistLinkChip;
    private AssetLinkUtil.AssetLink currentSongLink;
    private AssetLinkUtil.AssetLink currentAlbumLink;
    private AssetLinkUtil.AssetLink currentArtistLink;

    private boolean isFirstBatch = true;
    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    private static final String TAG = "SongBottomSheetDialog";

    private boolean yandexSkin;
    private boolean yandexDownloaded;
    private View yandexWaveBanner;
    private ImageView yandexWaveBannerImage;
    private View yandexWaveBannerScrim;
    private ImageView yandexQuickFavoriteIcon;
    private ImageView yandexQuickDownloadIcon;
    private TextView yandexQuickFavoriteLabel;
    private TextView yandexQuickDownloadLabel;
    private CustomTarget<Bitmap> yandexBannerCoverTarget;

    @Nullable
    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        yandexSkin = Preferences.PLAYER_SKIN_YANDEX.equals(Preferences.getPlayerSkin());
        View view = inflater.inflate(
                yandexSkin ? R.layout.bottom_sheet_song_dialog_yandex : R.layout.bottom_sheet_song_dialog,
                container,
                false
        );

        Bundle args = getArguments();
        if (args == null || (song = args.getParcelable(Constants.TRACK_OBJECT)) == null) {
            dismissAllowingStateLoss();
            return view;
        }

        fromPlayer = args.getBoolean(HomeSongSheet.ARG_FROM_PLAYER, false);

        homeViewModel = new ViewModelProvider(requireActivity()).get(HomeViewModel.class);
        songBottomSheetViewModel = new ViewModelProvider(requireActivity()).get(SongBottomSheetViewModel.class);
        songBottomSheetViewModel.setSong(song);

        init(view);

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (song != null) {
            MappingUtil.observeExternalAudioRefresh(getViewLifecycleOwner(), this::updateDownloadButtons);
        }
        if (yandexSkin) {
            applyYandexSheetInsets(view);
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        if (yandexSkin) {
            makeYandexBottomSheetTransparent();
        }
        if (song != null) {
            initializeMediaBrowser();
        }
    }

    @Override
    public void onStop() {
        if (mediaBrowserListenableFuture != null) {
            releaseMediaBrowser();
        }
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        clearYandexBannerTarget();
        yandexWaveBanner = null;
        yandexWaveBannerImage = null;
        yandexWaveBannerScrim = null;
        yandexQuickFavoriteIcon = null;
        yandexQuickDownloadIcon = null;
        yandexQuickFavoriteLabel = null;
        yandexQuickDownloadLabel = null;
        super.onDestroyView();
    }

    private void init(View view) {
        HomeSongSheet.normalizeIcons(view.findViewById(R.id.option_linear_layout));

        ImageView coverSong = view.findViewById(R.id.song_cover_image_view);
        CustomGlideRequest.Builder
                .from(requireContext(), songBottomSheetViewModel.getSong().getCoverArtId(), CustomGlideRequest.ResourceType.Song)
                .build()
                .into(coverSong);

        TextView titleSong = view.findViewById(R.id.song_title_text_view);
        titleSong.setText(songBottomSheetViewModel.getSong().getTitle());

        titleSong.setSelected(true);

        TextView artistSong = view.findViewById(R.id.song_artist_text_view);
        String artistText = songBottomSheetViewModel.getSong().getArtist();
        if (yandexSkin) {
            Integer duration = songBottomSheetViewModel.getSong().getDuration();
            if (duration != null && duration > 0) {
                String durationText = MusicUtil.getReadableDurationString(duration, false);
                artistText = artistText != null && !artistText.isEmpty()
                        ? artistText + " • " + durationText
                        : durationText;
            }
        }
        artistSong.setText(artistText);

        initAssetLinkChips(view);
        bindAssetLinkView(coverSong, currentSongLink);
        bindAssetLinkView(titleSong, currentSongLink);
        bindAssetLinkView(artistSong, currentArtistLink != null ? currentArtistLink : currentSongLink);

        ToggleButton favoriteToggle = view.findViewById(R.id.button_favorite);
        HubTracks.observeHeart(favoriteToggle, () -> songBottomSheetViewModel.getSong());
        favoriteToggle.setChecked(FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, songBottomSheetViewModel.getSong().getId(), songBottomSheetViewModel.getSong().getStarred() != null));
        favoriteToggle.setOnClickListener(v -> {
            songBottomSheetViewModel.setFavorite(requireContext());
        });
        favoriteToggle.setOnLongClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.TRACK_OBJECT, song);

            RatingDialog dialog = new RatingDialog();
            dialog.setArguments(bundle);
            dialog.show(requireActivity().getSupportFragmentManager(), null);

            dismissBottomSheet();
            return true;
        });

        TextView playRadio = view.findViewById(R.id.play_radio_text_view);
        playRadio.setOnClickListener(v -> {
            MainActivity activity = (MainActivity) getActivity();
            if (activity == null) return;

            ListenableFuture<MediaBrowser> activityBrowserFuture = activity.getMediaBrowserListenableFuture();
            if (activityBrowserFuture == null) {
                Log.e(TAG, "MediaBrowser Future is null in MainActivity");
                return;
            }

            isFirstBatch = true;
            Toast.makeText(requireContext(), R.string.bottom_sheet_generating_instant_mix, Toast.LENGTH_SHORT).show();

            songBottomSheetViewModel.getInstantMix(activity, song).observe(activity, media -> {

                if (media == null || media.isEmpty()) return;
                if (getActivity() == null) return;

                MusicUtil.ratingFilter(media);

                if (isFirstBatch) {
                    isFirstBatch = false;
                    MediaManager.startQueue(activityBrowserFuture, media, 0);
                    if (!fromPlayer) activity.setBottomSheetInPeek(true);
                    if (isAdded()) {
                        dismissBottomSheet();
                    }
                } else {
                    MediaManager.enqueue(activityBrowserFuture, media, true);
                }
            });
        });

        TextView playNext = view.findViewById(R.id.play_next_text_view);
        playNext.setOnClickListener(v -> {
            MediaManager.enqueue(mediaBrowserListenableFuture, song, true);
            showMiniPlayer();
            dismissBottomSheet();
        });

        TextView addToQueue = view.findViewById(R.id.add_to_queue_text_view);
        addToQueue.setOnClickListener(v -> {
            MediaManager.enqueue(mediaBrowserListenableFuture, song, false);
            showMiniPlayer();
            dismissBottomSheet();
        });

        TextView rate = view.findViewById(R.id.rate_text_view);
        rate.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.TRACK_OBJECT, song);

            RatingDialog dialog = new RatingDialog();
            dialog.setArguments(bundle);
            dialog.show(requireActivity().getSupportFragmentManager(), null);

            dismissBottomSheet();
        });

        Bundle args = getArguments();
        String playlistId = args != null ? args.getString(Constants.PLAYLIST_ID) : null;
        String playlistName = args != null ? args.getString(Constants.PLAYLIST_NAME) : null;
        int itemPosition = args != null ? args.getInt(Constants.ITEM_POSITION, -1) : -1;

        downloadButton = view.findViewById(R.id.download_text_view);
        downloadButton.setOnClickListener(v -> {
            if (Preferences.getDownloadDirectoryUri() == null) {
                Download download = new Download(song);
                download.setPlaylistId(playlistId);
                download.setPlaylistName(playlistName);

                DownloadUtil.getDownloadTracker(requireContext()).download(
                        MappingUtil.mapDownload(song),
                        download
                );
            } else {
                ExternalAudioWriter.downloadToUserDirectory(requireContext(), song, playlistId, playlistName);
            }
            dismissBottomSheet();
        });

        removeButton = view.findViewById(R.id.remove_text_view);
        removeButton.setOnClickListener(v -> {
            if (Preferences.getDownloadDirectoryUri() == null) {
                DownloadUtil.getDownloadTracker(requireContext()).remove(
                        MappingUtil.mapDownload(song),
                        new Download(song)
                );
            } else {
                ExternalAudioReader.delete(song);
            }
            dismissBottomSheet();
        });

        updateDownloadButtons();

        TextView removeFromPlaylist = view.findViewById(R.id.remove_from_playlist_text_view);
        if (playlistId != null && itemPosition != -1) {
            removeFromPlaylist.setVisibility(View.VISIBLE);
            removeFromPlaylist.setOnClickListener(v -> {
                // Locals, so the callbacks below hold the song and the activity and not this
                // dismissed sheet until the answers come.
                Child song = this.song;
                MainActivity activity = (MainActivity) requireActivity();
                // Dismissed now, not on the response, so a rotation while the request is out
                // cannot bring the sheet back holding an index the server has already moved
                // past. Every callback below shows on the activity, whose binding is nulled
                // once it is destroyed. The page's view model owns the remove and the undo,
                // because the page's list has to drop the row at once and one write runs at a
                // time.
                dismissBottomSheet();
                PlaylistPageViewModel pageViewModel = new ViewModelProvider(activity).get(PlaylistPageViewModel.class);
                pageViewModel.removeSong(playlistId, itemPosition, new PlaylistRepository.AddToPlaylistCallback() {
                    @Override
                    public void onSuccess() {
                        if (activity.bind == null) return;
                        // The page refetches on the repository trigger after the undo lands, as
                        // it does after the remove.
                        Snackbar.make(activity.bind.playerBottomSheet, R.string.playlist_chooser_dialog_toast_remove_success, Snackbar.LENGTH_LONG)
                                .setAnchorView(activity.getSnackbarAnchor())
                                .setAction(R.string.song_bottom_sheet_undo, a -> pageViewModel.restoreSong(playlistId, song, itemPosition, new PlaylistRepository.PlaylistActionCallback() {
                                    @Override
                                    public void onSuccess() {
                                    }

                                    @Override
                                    public void onFailure() {
                                        if (activity.bind == null) return;
                                        Toast.makeText(activity, R.string.song_bottom_sheet_undo_failure, Toast.LENGTH_SHORT).show();
                                    }
                                }))
                                .show();
                    }

                    @Override
                    public void onFailure() {
                        if (activity.bind == null) return;
                        Toast.makeText(activity, R.string.playlist_chooser_dialog_toast_remove_failure, Toast.LENGTH_SHORT).show();
                    }

                    @Override
                    public void onAllSkipped() {
                    }
                });
            });
        }

        HomeSongSheet.bindRemoveFromLiked(this, view.findViewById(R.id.homemusic_remove_from_liked_text_view), song);
        HubDislikes.bindSheetRow(view.findViewById(R.id.homemusic_dislike_text_view), song, this::dismissBottomSheet);
        HubWave.bindSheetRow(view.findViewById(R.id.homemusic_wave_text_view), song, this::dismissBottomSheet, fromPlayer);
        HubWave.bindArtistSheetRow(view.findViewById(R.id.homemusic_wave_artist_text_view), song, this::dismissBottomSheet, fromPlayer);

        TextView addToPlaylist = view.findViewById(R.id.add_to_playlist_text_view);
        addToPlaylist.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putParcelableArrayList(Constants.TRACKS_OBJECT, new ArrayList<>(Collections.singletonList(song)));

            PlaylistChooserDialog dialog = new PlaylistChooserDialog();
            dialog.setArguments(bundle);
            dialog.show(requireActivity().getSupportFragmentManager(), null);

            dismissBottomSheet();
        });

        TextView goToAlbum = view.findViewById(R.id.go_to_album_text_view);
        goToAlbum.setOnClickListener(v -> songBottomSheetViewModel.getAlbum().observe(getViewLifecycleOwner(), album -> {
            if (album != null) {
                Bundle bundle = new Bundle();
                bundle.putParcelable(Constants.ALBUM_OBJECT, album);
                collapsePlayer();
                NavHostFragment.findNavController(this).navigate(R.id.albumPageFragment, bundle);
            } else
                Toast.makeText(requireContext(), getString(R.string.song_bottom_sheet_error_retrieving_album), Toast.LENGTH_SHORT).show();

            dismissBottomSheet();
        }));

        goToAlbum.setVisibility(songBottomSheetViewModel.getSong().getAlbumId() != null ? View.VISIBLE : View.GONE);

        TextView goToArtist = view.findViewById(R.id.go_to_artist_text_view);
        goToArtist.setOnClickListener(v -> songBottomSheetViewModel.getArtist().observe(getViewLifecycleOwner(), artist -> {
            if (artist != null) {
                Bundle bundle = new Bundle();
                bundle.putParcelable(Constants.ARTIST_OBJECT, artist);
                collapsePlayer();
                NavHostFragment.findNavController(this).navigate(R.id.artistPageFragment, bundle);
            } else
                Toast.makeText(requireContext(), getString(R.string.song_bottom_sheet_error_retrieving_artist), Toast.LENGTH_SHORT).show();

            dismissBottomSheet();
        }));

        goToArtist.setVisibility(songBottomSheetViewModel.getSong().getArtistId() != null ? View.VISIBLE : View.GONE);

        TextView share = view.findViewById(R.id.share_text_view);
        share.setOnClickListener(v -> songBottomSheetViewModel.shareTrack().observe(getViewLifecycleOwner(), sharedTrack -> {
            if (sharedTrack != null) {
                ClipboardManager clipboardManager = (ClipboardManager) requireActivity().getSystemService(Context.CLIPBOARD_SERVICE);
                ClipData clipData = ClipData.newPlainText(getString(R.string.app_name), sharedTrack.getUrl());
                clipboardManager.setPrimaryClip(clipData);
                refreshShares();
                dismissBottomSheet();
            } else {
                Toast.makeText(requireContext(), getString(R.string.share_unsupported_error), Toast.LENGTH_SHORT).show();
                dismissBottomSheet();
            }
        }));

        share.setVisibility(Preferences.isSharingEnabled() ? View.VISIBLE : View.GONE);

        HubTracks.adaptSheet(view, song, this::dismissBottomSheet);
        if (yandexSkin) {
            initYandexSheet(view, favoriteToggle);
        }
    }

    private void makeYandexBottomSheetTransparent() {
        if (!(getDialog() instanceof BottomSheetDialog)) return;
        BottomSheetDialog dialog = (BottomSheetDialog) getDialog();
        View sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (sheet != null) {
            sheet.setBackgroundColor(Color.TRANSPARENT);
            sheet.setBackgroundTintList(null);
        }
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
    }

    private void initYandexSheet(View view, ToggleButton favoriteToggle) {
        Context context = requireContext();
        styleYandexSheetRoot(view, context);

        TextView title = view.findViewById(R.id.song_title_text_view);
        if (title != null) {
            title.setTextColor(YandexHeart.yandexSheetTextPrimaryColor(context));
            Typeface bold = ResourcesCompat.getFont(context, R.font.inter_bold);
            if (bold != null) title.setTypeface(bold);
        }
        TextView artist = view.findViewById(R.id.song_artist_text_view);
        if (artist != null) {
            artist.setTextColor(YandexHeart.yandexSheetTextSecondaryColor(context));
            Typeface regular = ResourcesCompat.getFont(context, R.font.inter_regular);
            if (regular != null) artist.setTypeface(regular);
        }

        styleYandexAssetLinkChips(context);

        yandexWaveBanner = view.findViewById(R.id.yandex_sheet_wave_banner);
        yandexWaveBannerImage = view.findViewById(R.id.yandex_sheet_wave_banner_image);
        yandexWaveBannerScrim = view.findViewById(R.id.yandex_sheet_wave_banner_scrim);
        if (yandexWaveBanner != null) {
            TextView trackLine = view.findViewById(R.id.yandex_sheet_wave_banner_track);
            if (trackLine != null) {
                String titleText = song.getTitle() != null ? song.getTitle() : "";
                trackLine.setText(getString(R.string.homemusic_player_wave_banner_track, titleText));
            }
            HubWave.bindSheetRow(yandexWaveBanner, song, this::dismissBottomSheet, fromPlayer);
            if (yandexWaveBanner.getVisibility() == View.VISIBLE) {
                View duplicateRow = view.findViewById(R.id.homemusic_wave_text_view);
                if (duplicateRow != null) duplicateRow.setVisibility(View.GONE);
                loadYandexBannerBackground();
            }
        }

        int sheetBackground = YandexHeart.yandexSheetBackgroundColor(context);
        int primaryColor = YandexHeart.yandexSheetTextPrimaryColor(context);
        int quickBackground = YandexHeart.yandexQuickCircleColor(context);
        YandexHeart.applyYandexHeartToggle(favoriteToggle, sheetBackground);

        View quickFavorite = view.findViewById(R.id.yandex_sheet_quick_favorite);
        yandexQuickFavoriteIcon = view.findViewById(R.id.yandex_sheet_quick_favorite_icon);
        yandexQuickFavoriteLabel = view.findViewById(R.id.yandex_sheet_quick_favorite_label);
        if (yandexQuickFavoriteLabel != null) {
            yandexQuickFavoriteLabel.setTextColor(primaryColor);
        }
        if (quickFavorite != null) {
            quickFavorite.setOnClickListener(v -> favoriteToggle.performClick());
        }
        if (yandexQuickFavoriteIcon != null) {
            yandexQuickFavoriteIcon.setBackground(yandexCircleDrawable(quickBackground));
            YandexHeart.applyYandexHeartImage(yandexQuickFavoriteIcon, favoriteToggle.isChecked(), quickBackground);
            favoriteToggle.setOnCheckedChangeListener((buttonView, isChecked) ->
                    YandexHeart.applyYandexHeartImage(yandexQuickFavoriteIcon, isChecked, quickBackground));
        }

        View quickDownload = view.findViewById(R.id.yandex_sheet_quick_download);
        yandexQuickDownloadIcon = view.findViewById(R.id.yandex_sheet_quick_download_icon);
        yandexQuickDownloadLabel = view.findViewById(R.id.yandex_sheet_quick_download_label);
        if (yandexQuickDownloadIcon != null) {
            yandexQuickDownloadIcon.setBackground(yandexCircleDrawable(quickBackground));
        }
        if (quickDownload != null) {
            quickDownload.setOnClickListener(v -> {
                if (yandexDownloaded) {
                    removeButton.performClick();
                } else {
                    downloadButton.performClick();
                }
            });
        }
        updateYandexQuickDownload();
    }

    private void styleYandexSheetRoot(View root, Context context) {
        float density = getResources().getDisplayMetrics().density;
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        background.setColor(YandexHeart.yandexSheetBackgroundColor(context));
        float radius = 24f * density;
        background.setCornerRadii(new float[]{radius, radius, radius, radius, 0f, 0f, 0f, 0f});
        root.setBackground(background);
        root.setBackgroundTintList(null);

        View header = root.findViewById(R.id.yandex_sheet_header);
        if (header != null) header.setBackgroundColor(Color.TRANSPARENT);
        View quickActions = root.findViewById(R.id.yandex_sheet_quick_actions);
        if (quickActions != null) quickActions.setBackgroundColor(Color.TRANSPARENT);
        View scroll = root.findViewById(R.id.yandex_sheet_scroll);
        if (scroll != null) scroll.setBackgroundColor(Color.TRANSPARENT);
        View options = root.findViewById(R.id.option_linear_layout);
        if (options != null) options.setBackgroundColor(Color.TRANSPARENT);

        clearYandexBackground(root.findViewById(R.id.song_title_text_view));
        clearYandexBackground(root.findViewById(R.id.song_artist_text_view));
        clearYandexBackground(root.findViewById(R.id.yandex_sheet_wave_banner_text_container));
        clearYandexBackground(root.findViewById(R.id.yandex_sheet_wave_banner_title));
        clearYandexBackground(root.findViewById(R.id.yandex_sheet_wave_banner_track));
        clearYandexBackground(root.findViewById(R.id.yandex_sheet_quick_favorite_label));
        clearYandexBackground(root.findViewById(R.id.yandex_sheet_quick_download_label));

        View dragHandle = root.findViewById(R.id.yandex_sheet_drag_handle);
        if (dragHandle != null) {
            GradientDrawable handle = new GradientDrawable();
            handle.setShape(GradientDrawable.RECTANGLE);
            handle.setColor(YandexHeart.yandexSheetDragHandleColor(context));
            handle.setCornerRadius(2f * density);
            dragHandle.setBackground(handle);
        }
        View cover = root.findViewById(R.id.song_cover_image_view);
        if (cover != null) {
            GradientDrawable coverShape = new GradientDrawable();
            coverShape.setShape(GradientDrawable.RECTANGLE);
            coverShape.setColor(YandexHeart.yandexSheetCoverPlaceholderColor(context));
            coverShape.setCornerRadius(12f * density);
            cover.setBackground(coverShape);
        }
    }

    private void clearYandexBackground(@Nullable View view) {
        if (view != null) view.setBackgroundColor(Color.TRANSPARENT);
    }

    private GradientDrawable yandexCircleDrawable(int color) {
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(color);
        return circle;
    }

    private void styleYandexAssetLinkChips(Context context) {
        if (assetLinkChipGroup == null) return;
        assetLinkChipGroup.setBackgroundColor(Color.TRANSPARENT);
        int circleColor = YandexHeart.yandexQuickCircleColor(context);
        int primaryColor = YandexHeart.yandexSheetTextPrimaryColor(context);
        int secondaryColor = YandexHeart.yandexSheetTextSecondaryColor(context);
        for (int i = 0; i < assetLinkChipGroup.getChildCount(); i++) {
            View child = assetLinkChipGroup.getChildAt(i);
            if (!(child instanceof Chip)) continue;
            Chip chip = (Chip) child;
            chip.setChipBackgroundColor(ColorStateList.valueOf(circleColor));
            chip.setChipIconTint(ColorStateList.valueOf(secondaryColor));
            chip.setChipStrokeWidth(0f);
            chip.setTextColor(primaryColor);
        }
    }

    private void applyYandexSheetInsets(View root) {
        View options = root.findViewById(R.id.option_linear_layout);
        if (options == null) return;
        final int baseBottom = options.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            int bottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
            options.setPadding(options.getPaddingLeft(), options.getPaddingTop(),
                    options.getPaddingRight(), baseBottom + bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    private void loadYandexBannerBackground() {
        if (!yandexSkin || yandexWaveBanner == null || song == null) return;
        clearYandexBannerTarget();
        if (yandexWaveBannerImage != null) {
            yandexWaveBannerImage.setImageDrawable(null);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                yandexWaveBannerImage.setRenderEffect(null);
            }
        }
        if (yandexWaveBannerScrim != null) yandexWaveBannerScrim.setVisibility(View.GONE);
        String coverId = song.getCoverArtId();
        if (coverId == null || coverId.isEmpty()) return;

        CustomTarget<Bitmap> target = new CustomTarget<Bitmap>() {
            @Override
            public void onResourceReady(@NonNull Bitmap resource, @Nullable Transition<? super Bitmap> transition) {
                ImageView bannerImage = yandexWaveBannerImage;
                if (bannerImage == null || yandexWaveBanner == null) return;
                int size = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? 96 : 32;
                Bitmap small = Bitmap.createScaledBitmap(resource, size, size, true);
                bannerImage.setImageBitmap(small);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    bannerImage.setRenderEffect(
                            RenderEffect.createBlurEffect(28f, 28f, Shader.TileMode.CLAMP));
                }
                if (yandexWaveBannerScrim != null) yandexWaveBannerScrim.setVisibility(View.VISIBLE);
            }

            @Override
            public void onLoadCleared(@Nullable Drawable placeholder) {
            }
        };
        yandexBannerCoverTarget = target;
        CustomGlideRequest.loadCoverBitmap(requireContext().getApplicationContext(), coverId, target);
    }

    private void clearYandexBannerTarget() {
        if (yandexBannerCoverTarget == null) return;
        if (getContext() != null) {
            Glide.with(getContext().getApplicationContext()).clear(yandexBannerCoverTarget);
        }
        yandexBannerCoverTarget = null;
    }

    private void updateYandexQuickDownload() {
        if (!yandexSkin || yandexQuickDownloadIcon == null) return;
        Context context = getContext();
        if (context == null) return;
        int primaryColor = YandexHeart.yandexSheetTextPrimaryColor(context);
        yandexQuickDownloadIcon.setImageResource(
                yandexDownloaded ? R.drawable.ic_delete : R.drawable.ic_download);
        ImageViewCompat.setImageTintList(yandexQuickDownloadIcon, ColorStateList.valueOf(primaryColor));
        if (yandexQuickDownloadLabel != null) {
            yandexQuickDownloadLabel.setTextColor(primaryColor);
            yandexQuickDownloadLabel.setText(
                    yandexDownloaded ? R.string.song_bottom_sheet_remove : R.string.song_bottom_sheet_download);
        }
    }

    @Override
    public void onClick(View v) {
        dismissBottomSheet();
    }

    private void dismissBottomSheet() {
        dismiss();
    }

    /** After a queue change from a list: show the mini player. The full player stays as it is. */
    private void showMiniPlayer() {
        if (!fromPlayer) ((MainActivity) requireActivity()).setBottomSheetInPeek(true);
    }

    /** Before opening a page from the full player, so the page is not hidden behind it. */
    private void collapsePlayer() {
        if (fromPlayer) ((MainActivity) requireActivity()).setBottomSheetInPeek(true);
    }

    private void updateDownloadButtons() {
        if (downloadButton == null || removeButton == null || song == null) {
            return;
        }

        boolean downloaded;
        if (Preferences.getDownloadDirectoryUri() == null) {
            downloaded = DownloadUtil.getDownloadTracker(requireContext()).isDownloaded(song.getId());
        } else {
            downloaded = ExternalAudioReader.getUri(song) != null;
        }
        if (yandexSkin) {
            downloadButton.setVisibility(View.GONE);
            removeButton.setVisibility(View.GONE);
        } else {
            downloadButton.setVisibility(downloaded ? View.GONE : View.VISIBLE);
            removeButton.setVisibility(downloaded ? View.VISIBLE : View.GONE);
        }
        yandexDownloaded = downloaded;
        updateYandexQuickDownload();
    }

    private void initAssetLinkChips(View root) {
        assetLinkChipGroup = root.findViewById(R.id.asset_link_chip_group);
        songLinkChip = root.findViewById(R.id.asset_link_song_chip);
        albumLinkChip = root.findViewById(R.id.asset_link_album_chip);
        artistLinkChip = root.findViewById(R.id.asset_link_artist_chip);

        currentSongLink = bindAssetLinkChip(songLinkChip, AssetLinkUtil.TYPE_SONG, song.getId());
        currentAlbumLink = bindAssetLinkChip(albumLinkChip, AssetLinkUtil.TYPE_ALBUM, song.getAlbumId());
        currentArtistLink = bindAssetLinkChip(artistLinkChip, AssetLinkUtil.TYPE_ARTIST, song.getArtistId());
        syncAssetLinkGroupVisibility();
    }

    private AssetLinkUtil.AssetLink bindAssetLinkChip(@Nullable Chip chip, String type, @Nullable String id) {
        if (chip == null) return null;
        if (id == null || id.isEmpty()) {
            clearAssetLinkChip(chip);
            return null;
        }

        String label = getString(AssetLinkUtil.getLabelRes(type));
        AssetLinkUtil.AssetLink assetLink = AssetLinkUtil.buildAssetLink(type, id);
        if (assetLink == null) {
            clearAssetLinkChip(chip);
            return null;
        }

        chip.setText(getString(R.string.asset_link_chip_text, label, assetLink.id));
        chip.setVisibility(View.VISIBLE);

        chip.setOnClickListener(v -> {
            ((MainActivity) requireActivity()).openAssetLink(assetLink);
        });

        chip.setOnLongClickListener(v -> {
            AssetLinkUtil.copyToClipboard(requireContext(), assetLink);
            Toast.makeText(requireContext(), getString(R.string.asset_link_copied_toast, id), Toast.LENGTH_SHORT).show();
            return true;
        });

        return assetLink;
    }

    private void clearAssetLinkChip(@Nullable Chip chip) {
        if (chip == null) return;
        chip.setVisibility(View.GONE);
        chip.setText("");
        chip.setOnClickListener(null);
        chip.setOnLongClickListener(null);
    }

    private void syncAssetLinkGroupVisibility() {
        if (assetLinkChipGroup == null) return;
        if (yandexSkin) {
            assetLinkChipGroup.setVisibility(View.GONE);
            return;
        }
        boolean hasVisible = false;
        for (int i = 0; i < assetLinkChipGroup.getChildCount(); i++) {
            View child = assetLinkChipGroup.getChildAt(i);
            if (child.getVisibility() == View.VISIBLE) {
                hasVisible = true;
                break;
            }
        }
        assetLinkChipGroup.setVisibility(hasVisible ? View.VISIBLE : View.GONE);
    }

    private void bindAssetLinkView(@Nullable View view, @Nullable AssetLinkUtil.AssetLink assetLink) {
        if (view == null) return;
        if (assetLink == null) {
            if (!yandexSkin) AssetLinkUtil.clearLinkAppearance(view);
            view.setOnClickListener(null);
            view.setOnLongClickListener(null);
            view.setClickable(false);
            view.setLongClickable(false);
            return;
        }

        view.setClickable(true);
        view.setLongClickable(true);
        if (!yandexSkin) AssetLinkUtil.applyLinkAppearance(view);
        view.setOnClickListener(v -> ((MainActivity) requireActivity()).openAssetLink(assetLink, !AssetLinkUtil.TYPE_SONG.equals(assetLink.type)));
        view.setOnLongClickListener(v -> {
            AssetLinkUtil.copyToClipboard(requireContext(), assetLink);
            Toast.makeText(requireContext(), getString(R.string.asset_link_copied_toast, assetLink.id), Toast.LENGTH_SHORT).show();
            return true;
        });
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    private void refreshShares() {
        homeViewModel.refreshShares(requireActivity());
    }

}
