package com.example.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.MainActivity

object NotificationHelper {
    private const val CHANNEL_UPDATES_ID = "app_store_updates"
    private const val CHANNEL_DOWNLOADS_ID = "app_store_downloads"
    private const val PREFS = "drive_store_prefs"
    private const val KEY_UPDATE_IDS = "update_notification_ids"

    fun init(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nameUpdates = "App Store Updates"
            val descUpdates = "Notifications when updates for your installed apps are available"
            val channelUpdates = NotificationChannel(
                CHANNEL_UPDATES_ID,
                nameUpdates,
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = descUpdates
            }

            val nameDownloads = "App Store Downloads"
            val descDownloads = "Notifications for download progress and completion statuses"
            val channelDownloads = NotificationChannel(
                CHANNEL_DOWNLOADS_ID,
                nameDownloads,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = descDownloads
            }

            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channelUpdates)
            manager.createNotificationChannel(channelDownloads)
        }
    }

    // ---------------------------------------------------------------- ignore

    /** True when the user pressed "Ignore" on this app for that exact version. */
    fun isVersionIgnored(
        context: Context,
        packageName: String,
        versionCode: Int,
        versionName: String = ""
    ): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ignoredCode = prefs.getInt("ignored_update_$packageName", -1)
        if (ignoredCode < 0) return false
        if (versionCode > 0 && ignoredCode > 0) return versionCode <= ignoredCode
        // Fall back to the version name when no usable version code was stored.
        val ignoredName = prefs.getString("ignored_update_name_$packageName", "") ?: ""
        return ignoredName.isNotEmpty() && ignoredName == versionName
    }

    /** Records the ignored version and removes every notification for that app. */
    fun ignoreVersion(context: Context, packageName: String, versionCode: Int, versionName: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("ignored_update_$packageName", versionCode.coerceAtLeast(0))
            .putString("ignored_update_name_$packageName", versionName)
            .apply()
        cancelUpdateNotifications(context, packageName)
    }

    fun cancelUpdateNotifications(context: Context, packageName: String) {
        try {
            val manager = NotificationManagerCompat.from(context)
            val updateId = updateNotifId(packageName)
            val readyId = readyNotifId(packageName)
            manager.cancel(updateId)
            manager.cancel(readyId)
            forgetUpdateNotification(context, updateId)
            forgetUpdateNotification(context, readyId)
        } catch (_: Exception) { }
    }

    /** Removes every "Update Available" / "Update downloaded" notification. */
    fun cancelUpdateNotifications(context: Context) {
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val manager = NotificationManagerCompat.from(context)
            prefs.getStringSet(KEY_UPDATE_IDS, emptySet())?.forEach { id ->
                id.toIntOrNull()?.let { manager.cancel(it) }
            }
            prefs.edit().remove(KEY_UPDATE_IDS).apply()
        } catch (_: Exception) { }
    }

    // Auto Updates off must also clear what is already on screen, so the posted
    // notification ids are tracked (per-package ids are not reversible).
    private fun rememberUpdateNotification(context: Context, notifId: Int) {
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val ids = prefs.getStringSet(KEY_UPDATE_IDS, emptySet())?.toMutableSet() ?: mutableSetOf()
            if (ids.add(notifId.toString())) {
                prefs.edit().putStringSet(KEY_UPDATE_IDS, ids).apply()
            }
        } catch (_: Exception) { }
    }

    private fun forgetUpdateNotification(context: Context, notifId: Int) {
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val ids = prefs.getStringSet(KEY_UPDATE_IDS, emptySet())?.toMutableSet() ?: return
            if (ids.remove(notifId.toString())) {
                prefs.edit().putStringSet(KEY_UPDATE_IDS, ids).apply()
            }
        } catch (_: Exception) { }
    }

    private fun updateNotifId(packageName: String) = ("notif_update_$packageName").hashCode()
    private fun readyNotifId(packageName: String) = ("notif_ready_$packageName").hashCode()
    private const val SUMMARY_UPDATE_ID = 0x5A17

    data class UpdateInfo(
        val appName: String,
        val versionName: String,
        val packageName: String,
        val versionCode: Int = 0,
        val fileName: String = ""
    )

    private fun actionPendingIntent(
        context: Context,
        action: String,
        packageName: String,
        versionName: String,
        versionCode: Int,
        apkPath: String?,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            this.action = action
            putExtra(NotificationActionReceiver.EXTRA_PACKAGE_NAME, packageName)
            putExtra(NotificationActionReceiver.EXTRA_VERSION_NAME, versionName)
            putExtra(NotificationActionReceiver.EXTRA_VERSION_CODE, versionCode)
            if (apkPath != null) putExtra(NotificationActionReceiver.EXTRA_APK_PATH, apkPath)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * Direct activity PendingIntent for the Update action. Android 14+ blocks
     * background activity starts from a broadcast receiver, so the action must
     * target MainActivity itself to open correctly when the app is closed.
     */
    private fun updatePendingIntent(
        context: Context,
        packageName: String,
        apkPath: String?,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_tab", 2)
            putExtra("update_package", packageName)
            if (!apkPath.isNullOrBlank()) putExtra("update_apk_path", apkPath)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * Opens the app on the Manage Apps tab and asks it to start the update for
     * [packageName] (download + install). Used by the "Update" notification action.
     */
    fun openManageAppsForUpdate(context: Context, packageName: String, apkPath: String? = null) {
        try {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("open_tab", 2)
                putExtra("update_package", packageName)
                if (!apkPath.isNullOrBlank()) putExtra("update_apk_path", apkPath)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            android.util.Log.e("NotificationHelper", "Could not open Manage Apps for $packageName", e)
        }
    }

    /** PendingIntent for "Update all": opens Manage Apps with every package to update. */
    private fun updateAllPendingIntent(
        context: Context,
        packageNames: ArrayList<String>,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_tab", 2)
            putStringArrayListExtra("update_all_packages", packageNames)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    // ------------------------------------------------------------ available

    /**
     * Shows the update notification(s) for the given updates. One update uses
     * the per-app notification. Two or more use one summary notification.
     */
    fun showUpdateNotifications(context: Context, updates: List<UpdateInfo>) {
        if (updates.isEmpty()) return
        if (updates.size == 1) {
            val u = updates[0]
            showUpdateNotification(context, u.appName, u.versionName, u.packageName, u.versionCode, u.fileName)
            return
        }
        showMultipleUpdatesNotification(context, updates)
    }

    private fun showMultipleUpdatesNotification(context: Context, updates: List<UpdateInfo>) {
        val notifId = SUMMARY_UPDATE_ID
        val packages = ArrayList(updates.map { it.packageName })
        val contentIntent = updateAllPendingIntent(context, packages, notifId)
        val updateAllAction = updateAllPendingIntent(context, packages, notifId + 1)

        val ignoreAllIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_IGNORE_ALL
            putStringArrayListExtra(NotificationActionReceiver.EXTRA_PACKAGE_NAMES, packages)
            putStringArrayListExtra(
                NotificationActionReceiver.EXTRA_VERSION_NAMES,
                ArrayList(updates.map { it.versionName })
            )
            putExtra(NotificationActionReceiver.EXTRA_VERSION_CODES, updates.map { it.versionCode }.toIntArray())
        }
        val ignoreAllAction = PendingIntent.getBroadcast(
            context,
            notifId + 2,
            ignoreAllIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Drop the old per-app "Update Available" cards so only the summary shows.
        try {
            val manager = NotificationManagerCompat.from(context)
            updates.forEach { u ->
                val singleId = updateNotifId(u.packageName)
                manager.cancel(singleId)
                forgetUpdateNotification(context, singleId)
            }
            val builder = NotificationCompat.Builder(context, CHANNEL_UPDATES_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("${updates.size} app updates available")
                .setContentText("Tap Update all to start or Ignore to dismiss.")
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(contentIntent)
                .addAction(0, "Ignore", ignoreAllAction)
                .addAction(0, "Update all", updateAllAction)
                .setAutoCancel(true)
            manager.notify(notifId, builder.build())
            rememberUpdateNotification(context, notifId)
        } catch (e: SecurityException) {
            e.printStackTrace()
        }
    }

    fun showUpdateNotification(
        context: Context,
        appName: String,
        versionName: String,
        packageName: String,
        versionCode: Int = 0,
        fileName: String = ""
    ) {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_tab", 2)
            putExtra("update_package", packageName)
        }
        val notifId = updateNotifId(packageName)
        val pendingIntent = PendingIntent.getActivity(
            context,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // "Update" installs the already downloaded APK when there is one,
        // otherwise it opens the app on the updates tab.
        val cachedApk = if (versionCode > 0) {
            AutoDownloadHelper.findCachedApk(context, packageName, versionCode, fileName)
        } else null
        val updateAction = updatePendingIntent(
            context,
            packageName,
            cachedApk?.absolutePath,
            notifId + 1
        )
        val ignoreAction = actionPendingIntent(
            context,
            NotificationActionReceiver.ACTION_IGNORE,
            packageName,
            versionName,
            versionCode,
            null,
            notifId + 2
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_UPDATES_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("$appName update available")
            .setContentText("Tap Update to start or Ignore to dismiss.")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            // Android draws actions left to right, so "Update" goes last to sit on the right.
            .addAction(0, "Ignore", ignoreAction)
            .addAction(0, "Update", updateAction)
            .setAutoCancel(true)

        try {
            val manager = NotificationManagerCompat.from(context)
            manager.notify(notifId, builder.build())
            rememberUpdateNotification(context, notifId)
        } catch (e: SecurityException) {
            e.printStackTrace()
        }
    }

    // ------------------------------------------------------------ downloaded

    fun showReadyToInstallNotification(
        context: Context,
        appName: String,
        versionName: String,
        packageName: String,
        apkPath: String,
        versionCode: Int = 0
    ) {
        val notifId = readyNotifId(packageName)
        val pendingIntent = updatePendingIntent(
            context,
            packageName,
            apkPath,
            notifId
        )
        val updateAction = updatePendingIntent(
            context,
            packageName,
            apkPath,
            notifId + 1
        )
        val ignoreAction = actionPendingIntent(
            context,
            NotificationActionReceiver.ACTION_IGNORE,
            packageName,
            versionName,
            versionCode,
            null,
            notifId + 2
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_UPDATES_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Update downloaded")
            .setContentText("Tap to install $versionName of $appName")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            // "Update" on the right, "Ignore" on the left.
            .addAction(0, "Ignore", ignoreAction)
            .addAction(0, "Update", updateAction)
            .setAutoCancel(true)

        try {
            val manager = NotificationManagerCompat.from(context)
            manager.notify(notifId, builder.build())
            rememberUpdateNotification(context, notifId)
        } catch (e: SecurityException) {
            e.printStackTrace()
        }
    }

    fun showDownloadCompleteNotification(context: Context, appName: String, packageName: String, isSuccess: Boolean) {
        val title = if (isSuccess) "Download Complete" else "Download Failed"
        val text = if (isSuccess) "$appName downloaded successfully and installation has started." else "An error occurred while downloading $appName"
        val notifId = ("notif_download_$packageName").hashCode()

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            putExtra("open_tab", 3)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS_ID)
            .setSmallIcon(if (isSuccess) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        try {
            val manager = NotificationManagerCompat.from(context)
            manager.notify(notifId, builder.build())
        } catch (e: SecurityException) {
            e.printStackTrace()
        }
    }
}
