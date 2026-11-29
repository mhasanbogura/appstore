package com.example.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.MainActivity
import java.io.File

/**
 * Handles the action buttons on update notifications.
 *
 *  - Update: installs the already downloaded APK when it is still there,
 *            otherwise opens the app on the updates tab.
 *  - Ignore: marks the app as ignored for that exact version, so no further
 *            notification (or download) is produced for it. A newer version
 *            shows up again.
 */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val packageName = intent.getStringExtra(EXTRA_PACKAGE_NAME) ?: return
        val versionName = intent.getStringExtra(EXTRA_VERSION_NAME) ?: ""
        val versionCode = intent.getIntExtra(EXTRA_VERSION_CODE, 0)

        when (intent.action) {
            ACTION_IGNORE -> {
                NotificationHelper.ignoreVersion(context, packageName, versionCode, versionName)
                Log.i("NotificationAction", "Ignored $packageName version $versionName")
            }
            ACTION_UPDATE -> {
                // The user acted on it, so drop the notification either way.
                NotificationHelper.cancelUpdateNotifications(context, packageName)
                val apkPath = intent.getStringExtra(EXTRA_APK_PATH)
                val installed = if (!apkPath.isNullOrBlank()) {
                    try {
                        val file = File(apkPath)
                        if (AutoDownloadHelper.isValidApk(context, file)) {
                            InstallReceiver.installFromFile(context, file, packageName)
                            true
                        } else false
                    } catch (_: Exception) {
                        false
                    }
                } else false
                if (!installed) {
                    try {
                        context.startActivity(Intent(context, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                            putExtra("open_tab", 2)
                        })
                    } catch (e: Exception) {
                        Log.e("NotificationAction", "Could not open app for $packageName", e)
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_UPDATE = "com.mahmuduls.appstore.ACTION_NOTIF_UPDATE"
        const val ACTION_IGNORE = "com.mahmuduls.appstore.ACTION_NOTIF_IGNORE"
        const val EXTRA_PACKAGE_NAME = "package_name"
        const val EXTRA_VERSION_NAME = "version_name"
        const val EXTRA_VERSION_CODE = "version_code"
        const val EXTRA_APK_PATH = "apk_path"
    }
}
