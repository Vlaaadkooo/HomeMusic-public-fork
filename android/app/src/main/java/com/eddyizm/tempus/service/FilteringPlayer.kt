package com.eddyizm.tempus.service

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.SparseBooleanArray
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import java.util.IdentityHashMap

@UnstableApi
class FilteringPlayer(player: Player) : ForwardingPlayer(player) {

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var maskActive = false
    private var releaseScheduled = false
    private var stableSince = 0L
    private var maskStartMs = 0L

    private val listeners = IdentityHashMap<Player.Listener, Player.Listener>()

    private val checkRunnable = Runnable { maybeRelease() }

    fun beginPromotionMask() {
        maskActive = true
        releaseScheduled = false
        stableSince = 0L
        maskStartMs = SystemClock.elapsedRealtime()
        scheduleCheck()
    }

    fun endPromotionMask() {
        if (!maskActive) return
        releaseScheduled = true
        scheduleCheck()
    }

    fun ensurePromotionMask() {
        if (!maskActive) beginPromotionMask()
    }

    fun isMaskActive(): Boolean = maskActive

    private fun effective(): Boolean {
        if (!maskActive) return false
        val raw = super.getWrappedPlayer()
        if (!raw.playWhenReady) return false
        val state = raw.playbackState
        if (state == Player.STATE_IDLE || state == Player.STATE_ENDED) return false
        if (raw.playerError != null) return false
        return true
    }

    private fun maybeRelease() {
        if (!maskActive) {
            handler.removeCallbacks(checkRunnable)
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (!effective()) {
            unmask()
            return
        }
        if (releaseScheduled) {
            val raw = super.getWrappedPlayer()
            if (raw.playbackState == Player.STATE_READY && raw.isPlaying && !raw.isLoading) {
                if (stableSince == 0L) stableSince = now
                if (now - stableSince >= SETTLE_MS) {
                    unmask()
                    return
                }
            } else {
                stableSince = 0L
            }
        }
        if (maskStartMs != 0L && now - maskStartMs >= TIMEOUT_MS) {
            unmask()
            return
        }
        scheduleCheck()
    }

    private fun unmask() {
        maskActive = false
        releaseScheduled = false
        stableSince = 0L
        handler.removeCallbacks(checkRunnable)
    }

    private fun scheduleCheck() {
        handler.removeCallbacks(checkRunnable)
        if (maskActive) handler.postDelayed(checkRunnable, CHECK_INTERVAL_MS)
    }

    override fun getPlaybackState(): Int {
        return if (maskActive && effective()) Player.STATE_READY else super.getPlaybackState()
    }

    override fun isPlaying(): Boolean {
        return if (maskActive && effective()) true else super.isPlaying()
    }

    override fun isLoading(): Boolean {
        return if (maskActive && effective()) false else super.isLoading()
    }

    override fun addListener(listener: Player.Listener) {
        synchronized(listeners) {
            if (listeners.containsKey(listener)) return
            val wrapper = FilteringListener(listener)
            listeners[listener] = wrapper
            super.addListener(wrapper)
        }
    }

    override fun removeListener(listener: Player.Listener) {
        synchronized(listeners) {
            val wrapper = listeners.remove(listener)
            if (wrapper != null) super.removeListener(wrapper) else super.removeListener(listener)
        }
    }

    private inner class FilteringListener(private val target: Player.Listener) : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val eff = this@FilteringPlayer.effective()
            if (!eff) {
                target.onEvents(player, events)
                this@FilteringPlayer.maybeRelease()
                return
            }
            val ints = ArrayList<Int>()
            for (i in 0 until events.size()) {
                val e = events.get(i)
                if (e == Player.EVENT_PLAYBACK_STATE_CHANGED ||
                    e == Player.EVENT_IS_PLAYING_CHANGED ||
                    e == Player.EVENT_IS_LOADING_CHANGED
                ) continue
                ints.add(e)
            }
            if (ints.isNotEmpty()) {
                target.onEvents(player, buildEvents(ints))
            }
            this@FilteringPlayer.maybeRelease()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val eff = this@FilteringPlayer.effective()
            if (eff) {
                if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                    this@FilteringPlayer.unmask()
                    target.onPlaybackStateChanged(playbackState)
                }
                this@FilteringPlayer.maybeRelease()
                return
            }
            target.onPlaybackStateChanged(playbackState)
            this@FilteringPlayer.maybeRelease()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val eff = this@FilteringPlayer.effective()
            if (eff) {
                this@FilteringPlayer.maybeRelease()
                return
            }
            target.onIsPlayingChanged(isPlaying)
            this@FilteringPlayer.maybeRelease()
        }

        override fun onIsLoadingChanged(isLoading: Boolean) {
            val eff = this@FilteringPlayer.effective()
            if (eff) {
                this@FilteringPlayer.maybeRelease()
                return
            }
            target.onIsLoadingChanged(isLoading)
            this@FilteringPlayer.maybeRelease()
        }

        override fun onLoadingChanged(isLoading: Boolean) {
            val eff = this@FilteringPlayer.effective()
            if (eff) {
                this@FilteringPlayer.maybeRelease()
                return
            }
            target.onLoadingChanged(isLoading)
            this@FilteringPlayer.maybeRelease()
        }

        override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) {
            val eff = this@FilteringPlayer.effective()
            if (eff) {
                if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                    this@FilteringPlayer.unmask()
                    target.onPlayerStateChanged(playWhenReady, playbackState)
                }
                this@FilteringPlayer.maybeRelease()
                return
            }
            target.onPlayerStateChanged(playWhenReady, playbackState)
            this@FilteringPlayer.maybeRelease()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) {
                this@FilteringPlayer.unmask()
                target.onPlayWhenReadyChanged(playWhenReady, reason)
                this@FilteringPlayer.maybeRelease()
                return
            }
            val eff = this@FilteringPlayer.effective()
            if (eff) {
                this@FilteringPlayer.maybeRelease()
                return
            }
            target.onPlayWhenReadyChanged(playWhenReady, reason)
            this@FilteringPlayer.maybeRelease()
        }

        override fun onPlayerError(error: PlaybackException) {
            this@FilteringPlayer.unmask()
            target.onPlayerError(error)
            this@FilteringPlayer.maybeRelease()
        }

        override fun onPlayerErrorChanged(error: PlaybackException?) {
            target.onPlayerErrorChanged(error)
            this@FilteringPlayer.maybeRelease()
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            target.onTimelineChanged(timeline, reason); this@FilteringPlayer.maybeRelease()
        }
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            target.onMediaItemTransition(mediaItem, reason); this@FilteringPlayer.maybeRelease()
        }
        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            target.onTracksChanged(tracks); this@FilteringPlayer.maybeRelease()
        }
        override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
            target.onMediaMetadataChanged(mediaMetadata); this@FilteringPlayer.maybeRelease()
        }
        override fun onPlaylistMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
            target.onPlaylistMetadataChanged(mediaMetadata); this@FilteringPlayer.maybeRelease()
        }
        override fun onAvailableCommandsChanged(commands: Player.Commands) {
            target.onAvailableCommandsChanged(commands); this@FilteringPlayer.maybeRelease()
        }
        override fun onTrackSelectionParametersChanged(params: androidx.media3.common.TrackSelectionParameters) {
            target.onTrackSelectionParametersChanged(params); this@FilteringPlayer.maybeRelease()
        }
        override fun onPlaybackSuppressionReasonChanged(reason: Int) {
            target.onPlaybackSuppressionReasonChanged(reason); this@FilteringPlayer.maybeRelease()
        }
        override fun onRepeatModeChanged(repeatMode: Int) {
            target.onRepeatModeChanged(repeatMode); this@FilteringPlayer.maybeRelease()
        }
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            target.onShuffleModeEnabledChanged(shuffleModeEnabled); this@FilteringPlayer.maybeRelease()
        }
        override fun onPositionDiscontinuity(reason: Int) {
            target.onPositionDiscontinuity(reason); this@FilteringPlayer.maybeRelease()
        }
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            target.onPositionDiscontinuity(oldPosition, newPosition, reason); this@FilteringPlayer.maybeRelease()
        }
        override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
            target.onPlaybackParametersChanged(playbackParameters); this@FilteringPlayer.maybeRelease()
        }
        override fun onSeekBackIncrementChanged(increment: Long) {
            target.onSeekBackIncrementChanged(increment); this@FilteringPlayer.maybeRelease()
        }
        override fun onSeekForwardIncrementChanged(increment: Long) {
            target.onSeekForwardIncrementChanged(increment); this@FilteringPlayer.maybeRelease()
        }
        override fun onMaxSeekToPreviousPositionChanged(position: Long) {
            target.onMaxSeekToPreviousPositionChanged(position); this@FilteringPlayer.maybeRelease()
        }
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            target.onAudioSessionIdChanged(audioSessionId); this@FilteringPlayer.maybeRelease()
        }
        override fun onAudioAttributesChanged(audioAttributes: androidx.media3.common.AudioAttributes) {
            target.onAudioAttributesChanged(audioAttributes); this@FilteringPlayer.maybeRelease()
        }
        override fun onVolumeChanged(volume: Float) {
            target.onVolumeChanged(volume); this@FilteringPlayer.maybeRelease()
        }
        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) {
            target.onSkipSilenceEnabledChanged(skipSilenceEnabled); this@FilteringPlayer.maybeRelease()
        }
        override fun onDeviceInfoChanged(deviceInfo: androidx.media3.common.DeviceInfo) {
            target.onDeviceInfoChanged(deviceInfo); this@FilteringPlayer.maybeRelease()
        }
        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) {
            target.onDeviceVolumeChanged(volume, muted); this@FilteringPlayer.maybeRelease()
        }
        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
            target.onVideoSizeChanged(videoSize); this@FilteringPlayer.maybeRelease()
        }
        override fun onSurfaceSizeChanged(width: Int, height: Int) {
            target.onSurfaceSizeChanged(width, height); this@FilteringPlayer.maybeRelease()
        }
        override fun onRenderedFirstFrame() {
            target.onRenderedFirstFrame(); this@FilteringPlayer.maybeRelease()
        }

        override fun onMetadata(metadata: androidx.media3.common.Metadata) {
            target.onMetadata(metadata); this@FilteringPlayer.maybeRelease()
        }
    }

    private fun buildEvents(ints: List<Int>): Player.Events {
        val sparse = SparseBooleanArray()
        for (e in ints) sparse.put(e, true)
        val flagSetCtor = androidx.media3.common.FlagSet::class.java.getDeclaredConstructor(SparseBooleanArray::class.java)
        flagSetCtor.isAccessible = true
        val flagSet = flagSetCtor.newInstance(sparse)
        val eventsCtor = Player.Events::class.java.getDeclaredConstructor(androidx.media3.common.FlagSet::class.java)
        eventsCtor.isAccessible = true
        return eventsCtor.newInstance(flagSet) as Player.Events
    }

    companion object {
        private const val SETTLE_MS = 250L
        private const val TIMEOUT_MS = 5000L
        private const val CHECK_INTERVAL_MS = 50L
    }
}
