package com.example.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Handles the action buttons on update notifications.
 *
 *  - Update: opens the app on the Manage Apps tab and starts the update for
 *            that app (download, then install). An already downloaded APK is
 *            installed from the page without downloading again.
 *  - Ignore: marks the app as ignored for that exact version, so no further
 *            notification (or download) is produced for it. A newer version
 *            shows up again.
 */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        if (intent.action == ACTION_IGNORE_ALL) {
            val packages = intent.getStringArrayListExtra(EXTRA_PACKAGE_NAMES) ?: arrayListOf()
            val names = intent.getStringArrayListExtra(EXTRA_VERSION_NAMES) ?: arrayListOf()
            val codes = intent.getIntArrayExtra(EXTRA_VERSION_CODES) ?: intArrayOf()
            for (i in packages.indices) {
                NotificationHelper.ignoreVersion(
                    context,
                    packages[i],
                    codes.getOrElse(i) { 0 },
                    names.getOrElse(i) { "" }
                )
            }
            NotificationHelper.cancelUpdateNotifications(context)
            Log.i("NotificationAction", "Ignored ${packages.size} updates")
            return
        }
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
                // Open Manage Apps and let the app start the update itself, so the
                // download progress and the install prompt happen on that page.
                val apkPath = intent.getStringExtra(EXTRA_APK_PATH)
                NotificationHelper.openManageAppsForUpdate(context, packageName, apkPath)
                Log.i("NotificationAction", "Opening Manage Apps to update $packageName")
            }
        }
    }

    companion object {
        const val ACTION_UPDATE = "com.mahmuduls.appstore.ACTION_NOTIF_UPDATE"
        const val ACTION_IGNORE = "com.mahmuduls.appstore.ACTION_NOTIF_IGNORE"
        const val ACTION_IGNORE_ALL = "com.mahmuduls.appstore.ACTION_NOTIF_IGNORE_ALL"
        const val EXTRA_PACKAGE_NAME = "package_name"
        const val EXTRA_PACKAGE_NAMES = "package_names"
        const val EXTRA_VERSION_NAMES = "version_names"
        const val EXTRA_VERSION_CODES = "version_codes"
        const val EXTRA_VERSION_NAME = "version_name"
        const val EXTRA_VERSION_CODE = "version_code"
        const val EXTRA_APK_PATH = "apk_path"
    }
}
