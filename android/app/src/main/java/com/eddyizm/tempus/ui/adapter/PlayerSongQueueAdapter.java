package com.eddyizm.tempus.ui.adapter;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.core.content.res.ResourcesCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.media3.session.MediaBrowser;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.RequestBuilder;
import com.eddyizm.tempus.R;
import com.eddyizm.tempus.databinding.ItemPlayerQueueSongBinding;
import com.eddyizm.tempus.glide.CustomGlideRequest;
import com.eddyizm.tempus.interfaces.ClickCallback;
import com.eddyizm.tempus.interfaces.MediaIndexCallback;
import com.eddyizm.tempus.service.DownloaderManager;
import com.eddyizm.tempus.service.MediaManager;
import com.eddyizm.tempus.subsonic.models.Child;
import com.eddyizm.tempus.util.DownloadUtil;
import com.eddyizm.tempus.util.Constants;
import com.eddyizm.tempus.util.ExternalAudioReader;
import com.eddyizm.tempus.util.MusicUtil;
import com.eddyizm.tempus.util.Preferences;
import com.eddyizm.tempus.util.FavoriteRegistry;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

public class PlayerSongQueueAdapter extends RecyclerView.Adapter<PlayerSongQueueAdapter.ViewHolder> {
    private static final String TAG = "PlayerSongQueueAdapter";
    private static final int YANDEX_ROW_HEIGHT_DP = 72;
    private static final int YANDEX_COVER_SIZE_DP = 54;
    private static final int YANDEX_COVER_RADIUS_DP = 10;
    private static final int YANDEX_PLAY_CIRCLE_SIZE_DP = 32;
    private static final int YANDEX_ICON_SIZE_DP = 24;
    private static final int YANDEX_DOWNLOAD_COLOR = 0xFF4CD964;
    private static final int YANDEX_DRAG_HANDLE_COLOR = 0xD9FFFFFF;
    private static final int YANDEX_SUBTITLE_COLOR = 0xA6FFFFFF;
    private static final int YANDEX_CURRENT_ROW_BACKGROUND = 0x1FFFFFFF;
    private final ClickCallback click;
    private final boolean yandexSkin;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    private List<Child> songs;
    private final Map<String, Boolean> downloadStatusCache = new ConcurrentHashMap<>();
    private String currentPlayingId;
    private boolean isPlaying;
    private List<Integer> currentPlayingPositions = Collections.emptyList();

    public PlayerSongQueueAdapter(ClickCallback click) {
        this.click = click;
        this.songs = Collections.emptyList();
        this.yandexSkin = Preferences.PLAYER_SKIN_YANDEX.equals(Preferences.getPlayerSkin());
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemPlayerQueueSongBinding view = ItemPlayerQueueSongBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        if (yandexSkin) styleYandexRow(view);
        return new ViewHolder(view);
    }

    private static int dp(View view, float value) {
        return Math.round(value * view.getResources().getDisplayMetrics().density);
    }

    private void styleYandexRow(ItemPlayerQueueSongBinding item) {
        View root = item.getRoot();
        ViewGroup.LayoutParams rootParams = root.getLayoutParams();
        if (rootParams != null) {
            rootParams.height = dp(root, YANDEX_ROW_HEIGHT_DP);
            root.setLayoutParams(rootParams);
        }
        root.setMinimumHeight(dp(root, YANDEX_ROW_HEIGHT_DP));

        ImageView cover = item.queueSongCoverImageView;
        ConstraintLayout.LayoutParams coverParams = (ConstraintLayout.LayoutParams) cover.getLayoutParams();
        coverParams.width = dp(cover, YANDEX_COVER_SIZE_DP);
        coverParams.height = dp(cover, YANDEX_COVER_SIZE_DP);
        coverParams.setMargins(0, 0, 0, 0);
        cover.setLayoutParams(coverParams);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable coverShape = new GradientDrawable();
        coverShape.setShape(GradientDrawable.RECTANGLE);
        coverShape.setCornerRadius(dp(cover, YANDEX_COVER_RADIUS_DP));
        coverShape.setColor(Color.TRANSPARENT);
        cover.setBackground(coverShape);
        cover.setClipToOutline(true);

        View overlay = item.coverArtOverlay;
        ConstraintLayout.LayoutParams overlayParams = (ConstraintLayout.LayoutParams) overlay.getLayoutParams();
        overlayParams.width = dp(overlay, YANDEX_COVER_SIZE_DP);
        overlayParams.height = dp(overlay, YANDEX_COVER_SIZE_DP);
        overlayParams.setMargins(0, 0, 0, 0);
        overlay.setLayoutParams(overlayParams);
        overlay.setVisibility(View.GONE);

        ImageView playPause = item.playPauseIcon;
        ConstraintLayout.LayoutParams playParams = (ConstraintLayout.LayoutParams) playPause.getLayoutParams();
        playParams.width = dp(playPause, YANDEX_PLAY_CIRCLE_SIZE_DP);
        playParams.height = dp(playPause, YANDEX_PLAY_CIRCLE_SIZE_DP);
        playParams.startToStart = R.id.queue_song_cover_image_view;
        playParams.endToEnd = R.id.queue_song_cover_image_view;
        playParams.topToTop = R.id.queue_song_cover_image_view;
        playParams.bottomToBottom = R.id.queue_song_cover_image_view;
        playParams.startToEnd = ConstraintLayout.LayoutParams.UNSET;
        playParams.endToStart = ConstraintLayout.LayoutParams.UNSET;
        playParams.setMargins(0, 0, 0, 0);
        playPause.setLayoutParams(playParams);
        playPause.setBackgroundResource(R.drawable.bg_yandex_play_button);
        int playPadding = dp(playPause, 8);
        playPause.setPadding(playPadding, playPadding, playPadding, playPadding);
        playPause.setScaleType(ImageView.ScaleType.FIT_CENTER);

        TextView title = item.queueSongTitleTextView;
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setTextColor(Color.WHITE);
        Typeface titleTypeface = ResourcesCompat.getFont(title.getContext(), R.font.inter_bold);
        if (titleTypeface != null) title.setTypeface(titleTypeface);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setSelected(false);
        ConstraintLayout.LayoutParams titleParams = (ConstraintLayout.LayoutParams) title.getLayoutParams();
        titleParams.endToStart = R.id.download_indicator_icon;
        titleParams.endToEnd = ConstraintLayout.LayoutParams.UNSET;
        title.setLayoutParams(titleParams);

        TextView subtitle = item.queueSongSubtitleTextView;
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        subtitle.setTextColor(YANDEX_SUBTITLE_COLOR);
        Typeface subtitleTypeface = ResourcesCompat.getFont(subtitle.getContext(), R.font.inter_regular);
        if (subtitleTypeface != null) subtitle.setTypeface(subtitleTypeface);
        subtitle.setSingleLine(true);
        subtitle.setEllipsize(TextUtils.TruncateAt.END);
        subtitle.setSelected(false);

        item.ratingIndicatorImageView.setVisibility(View.GONE);

        ImageView download = item.downloadIndicatorIcon;
        ConstraintLayout.LayoutParams downloadParams = (ConstraintLayout.LayoutParams) download.getLayoutParams();
        downloadParams.width = dp(download, YANDEX_ICON_SIZE_DP);
        downloadParams.height = dp(download, YANDEX_ICON_SIZE_DP);
        downloadParams.setMarginEnd(dp(download, 12));
        download.setLayoutParams(downloadParams);
        ImageViewCompat.setImageTintList(download, ColorStateList.valueOf(YANDEX_DOWNLOAD_COLOR));

        ImageView dragHandle = item.queueSongHolderImage;
        ConstraintLayout.LayoutParams dragParams = (ConstraintLayout.LayoutParams) dragHandle.getLayoutParams();
        dragParams.width = dp(dragHandle, YANDEX_ICON_SIZE_DP);
        dragParams.height = dp(dragHandle, YANDEX_ICON_SIZE_DP);
        dragHandle.setLayoutParams(dragParams);
        ImageViewCompat.setImageTintList(dragHandle, ColorStateList.valueOf(YANDEX_DRAG_HANDLE_COLOR));
    }

    @Override
    public void onBindViewHolder(ViewHolder holder, int position) {
        Child song = songs.get(holder.getLayoutPosition());

        holder.item.queueSongTitleTextView.setText(song.getTitle());
        if (yandexSkin) {
            String artist = song.getArtist() != null ? song.getArtist() : "";
            holder.item.queueSongSubtitleTextView.setText(
                    com.eddyizm.tempus.homemusic.HubSmart.artistText(artist, song.getId()));
        } else {
            holder.item.queueSongSubtitleTextView.setText(
                    holder.itemView.getContext().getString(
                            R.string.song_subtitle_formatter,
                            com.eddyizm.tempus.homemusic.HubSmart.artistText(song.getArtist(), song.getId()), // ✨ for a smart shuffle's recommendation
                            MusicUtil.getReadableDurationString(song.getDuration(), false),
                            MusicUtil.getReadableAudioQualityString(song)
                    )
            );
        }

        RequestBuilder<Drawable> thumbnail = CustomGlideRequest.Builder
                        .from(holder.itemView.getContext(), song.getCoverArtId(), CustomGlideRequest.ResourceType.Song)
                        .build()
                        .sizeMultiplier(0.1f);

        CustomGlideRequest.Builder
                .from(holder.itemView.getContext(), song.getCoverArtId(), CustomGlideRequest.ResourceType.Song)
                .build()
                .thumbnail(thumbnail)
                .into(holder.item.queueSongCoverImageView);
        boolean disliked = false;
        try {
            disliked = com.eddyizm.tempus.homemusic.HubDislikes.isDisliked(song.getId());
        } catch (Exception ignored) {
        }
        final boolean isDisliked = disliked;
        MediaManager.getCurrentIndex(mediaBrowserListenableFuture, new MediaIndexCallback() {
            @Override
            public void onRecovery(int index) {
                boolean played = holder.getLayoutPosition() < index;
                float alpha = (played || isDisliked) ? 0.2f : 1.0f;
                holder.item.queueSongTitleTextView.setAlpha(alpha);
                holder.item.queueSongSubtitleTextView.setAlpha(alpha);
                holder.item.ratingIndicatorImageView.setAlpha(alpha);
            }
        });
        // Apply the disliked style immediately, so it does not wait for the index callback.
        if (isDisliked) {
            holder.item.queueSongTitleTextView.setAlpha(0.2f);
            holder.item.queueSongSubtitleTextView.setAlpha(0.2f);
            holder.item.ratingIndicatorImageView.setAlpha(0.2f);
        }

        boolean isDownloaded = false;

        if (Preferences.getDownloadDirectoryUri() == null) {
            DownloaderManager downloaderManager = DownloadUtil.getDownloadTracker(holder.itemView.getContext());
            if (downloaderManager != null) {
                isDownloaded = downloaderManager.isDownloaded(song.getId());
            }
        } else {
            isDownloaded = ExternalAudioReader.getUri(song) != null;
        }

        if (isDownloaded) {
            holder.item.downloadIndicatorIcon.setVisibility(View.VISIBLE);
        } else {
            holder.item.downloadIndicatorIcon.setVisibility(View.GONE);
        }

        if (yandexSkin) {
            holder.item.ratingIndicatorImageView.setVisibility(View.GONE);
        } else if (Preferences.showItemRating()) {
            boolean isStarred = FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, song.getId(), song.getStarred() != null);
            holder.item.ratingIndicatorImageView.setVisibility(isStarred || song.getUserRating() != null ? View.VISIBLE : View.GONE);

            holder.item.preferredIcon.setVisibility(isStarred ? View.VISIBLE : View.GONE);
            holder.item.ratingBarLayout.setVisibility(song.getUserRating() != null ? View.VISIBLE : View.GONE);

            if (song.getUserRating() != null) {
                holder.item.oneStarIcon.setImageDrawable(AppCompatResources.getDrawable(holder.itemView.getContext(), song.getUserRating() >= 1 ? R.drawable.ic_star : R.drawable.ic_star_outlined));
                holder.item.twoStarIcon.setImageDrawable(AppCompatResources.getDrawable(holder.itemView.getContext(), song.getUserRating() >= 2 ? R.drawable.ic_star : R.drawable.ic_star_outlined));
                holder.item.threeStarIcon.setImageDrawable(AppCompatResources.getDrawable(holder.itemView.getContext(), song.getUserRating() >= 3 ? R.drawable.ic_star : R.drawable.ic_star_outlined));
                holder.item.fourStarIcon.setImageDrawable(AppCompatResources.getDrawable(holder.itemView.getContext(), song.getUserRating() >= 4 ? R.drawable.ic_star : R.drawable.ic_star_outlined));
                holder.item.fiveStarIcon.setImageDrawable(AppCompatResources.getDrawable(holder.itemView.getContext(), song.getUserRating() >= 5 ? R.drawable.ic_star : R.drawable.ic_star_outlined));
            }
        } else {
            holder.item.ratingIndicatorImageView.setVisibility(View.GONE);
        }
        holder.itemView.setOnClickListener(v -> {
            if (com.eddyizm.tempus.lan.LanRemoteSession.isActive()) {
                int pos = holder.getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION) return;
                com.eddyizm.tempus.lan.LanRemoteState state = com.eddyizm.tempus.lan.LanRemoteSession.current();
                if (pos == state.getIndex()) com.eddyizm.tempus.lan.LanRemoteSession.command(state.getPlayWhenReady() ? "pause" : "play");
                else com.eddyizm.tempus.lan.LanRemoteSession.routeEdit("select", pos, pos);
                return;
            }
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    MediaBrowser mediaBrowser = mediaBrowserListenableFuture.get();
                    int pos = holder.getBindingAdapterPosition();
                    Child s = songs.get(pos);
                    if (currentPlayingId != null && currentPlayingId.equals(s.getId())) {
                        if (isPlaying) {
                            mediaBrowser.pause();
                        } else {
                            mediaBrowser.play();
                        }
                    } else {
                        mediaBrowser.seekTo(pos, 0);
                        mediaBrowser.play();
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Error obtaining MediaBrowser", e);
                }
            }, MoreExecutors.directExecutor());

        });
        bindPlaybackState(holder, song);
    }

    private void bindPlaybackState(@NonNull PlayerSongQueueAdapter.ViewHolder holder, @NonNull Child song) {
        boolean isCurrent = currentPlayingId != null && currentPlayingId.equals(song.getId());

        if (yandexSkin) {
            holder.item.coverArtOverlay.setVisibility(View.GONE);
            holder.itemView.setBackgroundColor(isCurrent ? YANDEX_CURRENT_ROW_BACKGROUND : Color.TRANSPARENT);
            if (isCurrent) {
                holder.item.playPauseIcon.setVisibility(View.VISIBLE);
                holder.item.playPauseIcon.setImageResource(isPlaying
                        ? R.drawable.ic_yandex_player_pause
                        : R.drawable.ic_yandex_player_play);
            } else {
                holder.item.playPauseIcon.setVisibility(View.INVISIBLE);
            }
            return;
        }

        if (isCurrent) {
            holder.item.playPauseIcon.setVisibility(View.VISIBLE);
            if (isPlaying) {
                holder.item.playPauseIcon.setImageResource(R.drawable.ic_pause);
            } else {
                holder.item.playPauseIcon.setImageResource(R.drawable.ic_play);
            }
            holder.item.coverArtOverlay.setVisibility(View.VISIBLE);
        } else {
            holder.item.playPauseIcon.setVisibility(View.INVISIBLE);
            holder.item.coverArtOverlay.setVisibility(View.INVISIBLE);
        }
    }
    
    public List<Child> getItems() {
        return this.songs;
    }

    public void setItems(List<Child> songs) {
        this.songs = songs;
        notifyDataSetChanged();
    }

    @Override
    public int getItemCount() {
        if (songs == null) {
            return 0;
        }
        return songs.size();
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    public void setMediaBrowserListenableFuture(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture) {
        this.mediaBrowserListenableFuture = mediaBrowserListenableFuture;
    }

    private long lastPlaybackStateChangeMs = 0;

    public void setPlaybackState(String mediaId, boolean playing) {
        long now = System.currentTimeMillis();
        if (mediaId != null && currentPlayingId != null && !mediaId.equals(currentPlayingId)
                && (now - lastPlaybackStateChangeMs) < 250) {
            return;
        }
        lastPlaybackStateChangeMs = now;
        applyPlaybackState(mediaId, playing);
    }

    private void applyPlaybackState(String mediaId, boolean playing) {
        String oldId = this.currentPlayingId;
        boolean oldPlaying = this.isPlaying;
        List<Integer> oldPositions = currentPlayingPositions;

        this.currentPlayingId = mediaId;
        this.isPlaying = playing;

        if (Objects.equals(oldId, mediaId) && oldPlaying == playing) {
            List<Integer> newPositionsCheck = mediaId != null ? findPositionsById(mediaId) : Collections.emptyList();
            if (oldPositions.equals(newPositionsCheck)) {
                return;
            }
        }

        currentPlayingPositions = mediaId != null ? findPositionsById(mediaId) : Collections.emptyList();

        for (int pos : oldPositions) {
            if (pos >= 0 && pos < songs.size()) {
                notifyItemChanged(pos, "payload_playback");
            }
        }
        for (int pos : currentPlayingPositions) {
            if (!oldPositions.contains(pos) && pos >= 0 && pos < songs.size()) {
                notifyItemChanged(pos, "payload_playback");
            }
        }
    }

    private List<Integer> findPositionsById(String id) {
        if (id == null) return Collections.emptyList();
        List<Integer> positions = new ArrayList<>();
        for (int i = 0; i < songs.size(); i++) {
            if (id.equals(songs.get(i).getId())) {
                positions.add(i);
            }
        }
        return positions;
    }

    public Child getItem(int id) {
        return songs.get(id);
    }

    public class ViewHolder extends RecyclerView.ViewHolder {
        ItemPlayerQueueSongBinding item;

        ViewHolder(ItemPlayerQueueSongBinding item) {
            super(item.getRoot());

            this.item = item;

            if (!yandexSkin) {
                item.queueSongTitleTextView.setSelected(true);
                item.queueSongSubtitleTextView.setSelected(true);
            }

            itemView.setOnClickListener(v -> onClick());
        }

        public void onClick() {
            Bundle bundle = new Bundle();
            bundle.putParcelableArrayList(Constants.TRACKS_OBJECT, new ArrayList<>(songs));
            bundle.putInt(Constants.ITEM_POSITION, getBindingAdapterPosition());

            click.onMediaClick(bundle);
        }
    }
}
