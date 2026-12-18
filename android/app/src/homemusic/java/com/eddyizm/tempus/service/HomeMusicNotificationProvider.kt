package com.eddyizm.tempus.service

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.eddyizm.tempus.util.Constants
import com.google.common.collect.ImmutableList

internal class NotificationActionOrder(val order: List<Int>, val compact: IntArray)

/**
 * Orders the notification actions as [dislike][transport][heart][others] and keeps at most five.
 * Input entries are SessionCommand.customAction values, with null for a transport button.
 * Returns null when neither dislike nor heart is present, so the default provider runs unchanged.
 */
internal fun arrangeNotificationActions(actions: List<String?>): NotificationActionOrder? {
    val dislike = actions.indexOfFirst { it == Constants.CUSTOM_COMMAND_TOGGLE_DISLIKE }
    val heart = actions.indexOfFirst {
        it == Constants.CUSTOM_COMMAND_TOGGLE_HEART_ON ||
            it == Constants.CUSTOM_COMMAND_TOGGLE_HEART_OFF ||
            it == Constants.CUSTOM_COMMAND_TOGGLE_HEART_LOADING
    }
    if (dislike < 0 && heart < 0) return null
    val transport = actions.indices.filter { actions[it] == null }
    val rest = actions.indices.filter { index ->
        index != dislike && index != heart && actions[index] != null
    }
    val ordered = buildList {
        if (dislike >= 0) add(dislike)
        addAll(transport)
        if (heart >= 0) add(heart)
        addAll(rest)
    }.take(5)
    val compact = ordered.indices.filter { actions[ordered[it]] == null }.toIntArray()
    return NotificationActionOrder(ordered, compact)
}

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class HomeMusicNotificationProvider(context: Context) : DefaultMediaNotificationProvider(context) {
    override fun getNotificationContentTitle(mediaMetadata: MediaMetadata): CharSequence? {
        val title = super.getNotificationContentTitle(mediaMetadata)
        NotificationTiming.notificationCreated(title)
        return title
    }

    override fun addNotificationActions(
        session: MediaSession,
        mediaButtonPreferences: ImmutableList<CommandButton>,
        notificationBuilder: NotificationCompat.Builder,
        actionFactory: MediaNotification.ActionFactory
    ): IntArray {
        val arrangement = arrangeNotificationActions(mediaButtonPreferences.map { it.sessionCommand?.customAction })
            ?: return super.addNotificationActions(session, mediaButtonPreferences, notificationBuilder, actionFactory)
        val ordered = ImmutableList.copyOf(arrangement.order.map { mediaButtonPreferences[it] })
        super.addNotificationActions(session, ordered, notificationBuilder, actionFactory)
        return arrangement.compact
    }
}
