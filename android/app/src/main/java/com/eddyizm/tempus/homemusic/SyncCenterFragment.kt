package com.eddyizm.tempus.homemusic

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.eddyizm.tempus.R
import com.eddyizm.tempus.databinding.FragmentSyncCenterBinding
import com.eddyizm.tempus.ui.activity.MainActivity
import com.eddyizm.tempus.util.Preferences
import com.google.android.material.color.MaterialColors

/**
 * «Синхронизация»: the queues waiting for the Hub, the last successful sync, the last errors and a button that
 * sends the listening events and the catalog favorite commands now.
 */
class SyncCenterFragment : Fragment() {
    private var _bind: FragmentSyncCenterBinding? = null
    private val bind get() = _bind!!

    private val handler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var sending = false
    private var activityRef: MainActivity? = null
    private var isLandscape = false

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activityRef = activity as? MainActivity
        isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _bind = FragmentSyncCenterBinding.inflate(inflater, container, false)
        return bind.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        bind.toolbar.setNavigationOnClickListener { findNavController().navigateUp() }
        bind.syncSendNow.setOnClickListener { sendNow() }
    }

    override fun onStart() {
        super.onStart()
        activityRef?.let { activity ->
            activity.setBottomNavigationBarVisibility(false)
            activity.setBottomSheetVisibility(false)
            activity.setNavigationDrawerLock(true)
            activity.setSystemBarsVisibility(!isLandscape)
        }
    }

    override fun onStop() {
        super.onStop()
        activityRef?.let { activity ->
            activity.setBottomSheetVisibility(true)
            if (isLandscape) {
                activity.setNavigationDrawerLock(false)
            } else if (Preferences.getEnableDrawerOnPortrait()) {
                activity.setNavigationDrawerLock(false)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroyView() {
        handler.removeCallbacks(tick)
        _bind = null
        super.onDestroyView()
    }

    private fun refresh() {
        val request = ++generation
        HomeMusic.io.execute {
            val result = runCatching { HomeMusicSync.status() }
            HomeMusic.main.post {
                if (request != generation || _bind == null) return@post
                result.onSuccess { render(it) }.onFailure { renderUnreadable() }
            }
        }
    }

    private fun render(status: SyncStatus) {
        val bind = _bind ?: return
        val counts = syncCenterCounts(status)
        bind.syncLikesCount.text = counts.likes.toString()
        bind.syncDislikesCount.text = counts.dislikes.toString()
        bind.syncListensCount.text = counts.listens.toString()
        bind.syncLikesDetail.text =
            getString(R.string.homemusic_sync_center_catalog_count, status.pendingCatalogFavorites)
        bind.syncLikesDetail.visibility = if (status.pendingCatalogFavorites > 0) View.VISIBLE else View.GONE

        val lastSync = syncCenterTime(status.lastSyncAt)
        bind.syncLastSyncValue.text = lastSync ?: getString(R.string.homemusic_sync_center_never_synced)
        bind.syncLastSyncValue.setTextColor(
            MaterialColors.getColor(bind.syncLastSyncValue,
                if (lastSync != null) com.google.android.material.R.attr.colorOnSurface
                else com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY)
        )

        val lines = mutableListOf<String>()
        status.lastError?.takeIf { it.isNotBlank() }?.let { error ->
            val at = syncCenterTime(status.lastErrorAt)
            lines += if (at != null) {
                getString(R.string.homemusic_sync_center_last_error, error, at)
            } else {
                getString(R.string.homemusic_sync_center_last_error_plain, error)
            }
        }
        val failures = syncCenterFailures(status)
        if (failures > 0) lines += getString(R.string.homemusic_sync_center_failures, failures)
        if (status.quarantinedPlayEvents > 0) {
            lines += getString(R.string.homemusic_sync_center_quarantined, status.quarantinedPlayEvents)
        }
        if (lines.isEmpty()) {
            bind.syncErrorValue.text = getString(R.string.homemusic_sync_center_no_errors)
            bind.syncErrorValue.setTextColor(
                MaterialColors.getColor(bind.syncErrorValue,
                    com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY)
            )
        } else {
            bind.syncErrorValue.text = lines.joinToString("\n")
            bind.syncErrorValue.setTextColor(
                MaterialColors.getColor(bind.syncErrorValue,
                    com.google.android.material.R.attr.colorError, Color.GRAY)
            )
        }
    }

    private fun renderUnreadable() {
        val bind = _bind ?: return
        bind.syncErrorValue.text = getString(R.string.homemusic_sync_center_unreadable)
        bind.syncErrorValue.setTextColor(
            MaterialColors.getColor(bind.syncErrorValue,
                com.google.android.material.R.attr.colorError, Color.GRAY)
        )
    }

    private fun sendNow() {
        val bind = _bind ?: return
        if (sending) return
        sending = true
        bind.syncSendNow.isEnabled = false
        bind.syncProgress.visibility = View.VISIBLE
        HomeMusic.io.execute {
            val error = triggerSyncCenterFlush(
                flushPlays = { HubPlays.flushNow() },
                flushFavorites = { CatalogFavorites.flushNow() },
            )
            HomeMusic.main.post {
                sending = false
                val current = _bind ?: return@post
                current.syncProgress.visibility = View.GONE
                current.syncSendNow.isEnabled = true
                if (error != null) {
                    val context = context
                    if (context != null) {
                        val message = error.message ?: error.javaClass.simpleName
                        Toast.makeText(context, getString(R.string.homemusic_sync_center_failed, message),
                            Toast.LENGTH_LONG).show()
                    }
                }
                refresh()
            }
        }
    }

    companion object {
        private const val REFRESH_MS = 1_500L
    }
}
