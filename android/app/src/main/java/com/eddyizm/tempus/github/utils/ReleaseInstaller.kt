package com.eddyizm.tempus.github.utils

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import com.eddyizm.tempus.R
import java.io.File

object ReleaseInstaller {
    private var pendingFile: File? = null

    /** Returns null when [file] is a valid update for this app, otherwise an error message. */
    @JvmStatic
    fun validate(context: Context, file: File): String? {
        if (!file.exists()) return "file not found"
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val archive = pm.getPackageArchiveInfo(file.absolutePath, flags)
            ?: return "not an APK"
        if (archive.packageName != context.packageName) return "package mismatch"

        val current = try {
            pm.getPackageInfo(context.packageName, flags)
        } catch (e: PackageManager.NameNotFoundException) {
            return "app not found"
        }
        @Suppress("DEPRECATION")
        val archiveCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archive.longVersionCode
        } else {
            archive.versionCode.toLong()
        }
        @Suppress("DEPRECATION")
        val currentCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            current.longVersionCode
        } else {
            current.versionCode.toLong()
        }
        if (archiveCode < currentCode) return "older version"

        @Suppress("DEPRECATION")
        val archiveSigners = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archive.signingInfo?.apkContentsSigners
        } else {
            archive.signatures
        }
        @Suppress("DEPRECATION")
        val currentSigners = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            current.signingInfo?.apkContentsSigners
        } else {
            current.signatures
        }
        if (archiveSigners.isNullOrEmpty() || currentSigners.isNullOrEmpty() ||
            archiveSigners.toSet() != currentSigners.toSet()
        ) return "signature mismatch"
        return null
    }

    /**
     * Validates [file] and hands it to the system package installer. Opens the unknown-sources
     * setting when the install permission is missing; [retryPending] resumes the install on return.
     */
    @JvmStatic
    fun install(activity: Activity, file: File): Boolean {
        val error = validate(activity, file)
        if (error != null) {
            Toast.makeText(activity, activity.getString(R.string.github_update_invalid_apk, error), Toast.LENGTH_LONG).show()
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            pendingFile = file
            Toast.makeText(activity, R.string.github_update_allow_install, Toast.LENGTH_LONG).show()
            try {
                activity.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")
                    )
                )
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(
                    activity,
                    activity.getString(R.string.github_update_install_failed, e.message ?: ""),
                    Toast.LENGTH_LONG
                ).show()
            }
            return false
        }
        pendingFile = null
        return launchInstaller(activity, file)
    }

    /** Called when the activity resumes: continues an install that was waiting for permission. */
    @JvmStatic
    fun retryPending(activity: Activity) {
        val file = pendingFile ?: return
        if (!file.exists()) {
            pendingFile = null
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) return
        pendingFile = null
        install(activity, file)
    }

    private fun launchInstaller(activity: Activity, file: File): Boolean {
        return try {
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.homemusic.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            activity.startActivity(intent)
            true
        } catch (e: Exception) {
            Toast.makeText(
                activity,
                activity.getString(R.string.github_update_install_failed, e.message ?: ""),
                Toast.LENGTH_LONG
            ).show()
            false
        }
    }
}
