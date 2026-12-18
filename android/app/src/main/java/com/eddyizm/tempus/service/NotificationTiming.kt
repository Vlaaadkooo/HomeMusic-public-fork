package com.eddyizm.tempus.service

import android.os.SystemClock
import android.util.Log
import com.eddyizm.tempus.BuildConfig
import java.util.concurrent.atomic.AtomicLong

/**
 * Debug-only timestamps for the media notification path: track transition, notification creation
 * and metadata delivery. Does nothing outside debug builds.
 */
internal object NotificationTiming {
    private const val TAG = "NotificationTiming"
    private val transitionAt = AtomicLong(0L)

    fun transition(mediaId: String?, reason: Int) {
        if (!BuildConfig.DEBUG) return
        transitionAt.set(SystemClock.elapsedRealtime())
        Log.d(TAG, "transition mediaId=$mediaId reason=$reason")
    }

    fun notificationCreated(metadataTitle: CharSequence?) {
        if (!BuildConfig.DEBUG) return
        Log.d(TAG, "notification created +${sinceTransition()}ms title=$metadataTitle")
    }

    fun metadataSent(mediaId: String?, metadataTitle: CharSequence?) {
        if (!BuildConfig.DEBUG) return
        Log.d(TAG, "metadata sent +${sinceTransition()}ms mediaId=$mediaId title=$metadataTitle")
    }

    private fun sinceTransition(): Long {
        val at = transitionAt.get()
        return if (at == 0L) -1L else SystemClock.elapsedRealtime() - at
    }
}
