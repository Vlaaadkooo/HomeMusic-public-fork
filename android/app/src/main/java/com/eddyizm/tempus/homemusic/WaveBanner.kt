package com.eddyizm.tempus.homemusic

/**
 * Pure calculation of the "wave by track" banner state on the player screen.
 *
 * Online, the banner is shown and clickable: tapping starts the wave for the current track.
 * Offline, the banner stays visible for a suitable track but becomes non-clickable and shows
 * a reason instead of the track line. The text itself is resolved by the caller from the
 * returned [WaveBannerState.reason].
 */
object WaveBanner {

    enum class Reason { ONLINE, FORCED_OFFLINE, NO_NETWORK, SERVER_UNREACHABLE, NOT_APPLICABLE }

    data class State(val visible: Boolean, val clickable: Boolean, val reason: Reason)

    @JvmStatic
    fun state(
        hubEnabled: Boolean,
        mediaPresent: Boolean,
        dislikesApplies: Boolean,
        seedPresent: Boolean,
        forcedOffline: Boolean,
        connected: Boolean,
        effectiveOffline: Boolean,
    ): State {
        val suitable = hubEnabled && mediaPresent && dislikesApplies && seedPresent
        if (!suitable) return State(false, false, Reason.NOT_APPLICABLE)
        val offline = forcedOffline || !connected || effectiveOffline
        if (!offline) return State(true, true, Reason.ONLINE)
        val reason = when {
            forcedOffline -> Reason.FORCED_OFFLINE
            !connected -> Reason.NO_NETWORK
            else -> Reason.SERVER_UNREACHABLE
        }
        return State(true, false, reason)
    }
}