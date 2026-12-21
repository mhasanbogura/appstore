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
    private const val KEY_READY_IDS = "ready_notification_ids"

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

    private fun cancelAvailableNotification(context: Context, packageName: String) {
        try {
            val manager = NotificationManagerCompat.from(context)
            val updateId = updateNotifId(packageName)
            manager.cancel(updateId)
            forgetUpdateNotification(context, updateId)
        } catch (_: Exception) { }
    }

    /** Cancels every tracked ready notification except [keepId], which is updated in place. */
    private fun cancelReadyNotificationsExcept(context: Context, keepId: Int) {
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val manager = NotificationManagerCompat.from(context)
            val readyIds = prefs.getStringSet(KEY_READY_IDS, emptySet())?.toSet() ?: emptySet()
            val removed = mutableSetOf<String>()
            readyIds.forEach { id ->
                val intId = id.toIntOrNull() ?: return@forEach
                if (intId != keepId) {
                    manager.cancel(intId)
                    removed.add(id)
                }
            }
            if (removed.isNotEmpty()) {
                val updateIds = prefs.getStringSet(KEY_UPDATE_IDS, emptySet())?.toMutableSet()
                updateIds?.removeAll(removed)
                val remainingReady = readyIds.toMutableSet().apply { removeAll(removed) }
                val editor = prefs.edit().putStringSet(KEY_READY_IDS, remainingReady)
                if (updateIds != null) editor.putStringSet(KEY_UPDATE_IDS, updateIds)
                editor.apply()
            }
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
            prefs.edit().remove(KEY_UPDATE_IDS).remove(KEY_READY_IDS).apply()
        } catch (_: Exception) { }
    }

    /** Removes every "update downloaded / ready to install" notification. */
    fun cancelAllReadyNotifications(context: Context) {
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val manager = NotificationManagerCompat.from(context)
            val readyIds = prefs.getStringSet(KEY_READY_IDS, emptySet())?.toSet() ?: emptySet()
            readyIds.forEach { id -> id.toIntOrNull()?.let { manager.cancel(it) } }
            val updateIds = prefs.getStringSet(KEY_UPDATE_IDS, emptySet())?.toMutableSet()
            updateIds?.removeAll(readyIds)
            val editor = prefs.edit().remove(KEY_READY_IDS)
            if (updateIds != null) editor.putStringSet(KEY_UPDATE_IDS, updateIds)
            editor.apply()
        } catch (_: Exception) { }
    }

    private fun rememberReadyNotification(context: Context, notifId: Int) {
        rememberUpdateNotification(context, notifId)
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val ids = prefs.getStringSet(KEY_READY_IDS, emptySet())?.toMutableSet() ?: mutableSetOf()
            if (ids.add(notifId.toString())) {
                prefs.edit().putStringSet(KEY_READY_IDS, ids).apply()
            }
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
            val ids = prefs.getStringSet(KEY_UPDATE_IDS, emptySet())?.toMutableSet()
            if (ids != null && ids.remove(notifId.toString())) {
                prefs.edit().putStringSet(KEY_UPDATE_IDS, ids).apply()
            }
            val readyIds = prefs.getStringSet(KEY_READY_IDS, emptySet())?.toMutableSet()
            if (readyIds != null && readyIds.remove(notifId.toString())) {
                prefs.edit().putStringSet(KEY_READY_IDS, readyIds).apply()
            }
        } catch (_: Exception) { }
    }

    private fun updateNotifId(packageName: String) = ("notif_update_$packageName").hashCode()
    private fun readyNotifId(packageName: String) = ("notif_ready_$packageName").hashCode()
    private const val SUMMARY_UPDATE_ID = 0x5A17
    private const val SUMMARY_READY_ID = 0x5A18

    data class UpdateInfo(
        val appName: String,
        val versionName: String,
        val packageName: String,
        val versionCode: Int = 0,
        val fileName: String = ""
    )

    data class ReadyInfo(
        val appName: String,
        val versionName: String,
        val packageName: String,
        val versionCode: Int = 0,
        val apkPath: String,
        val patchVersion: String = ""
    )

    /** Marks a downloaded update as handled, so the worker does not notify it again. */
    fun markReadyHandled(context: Context, packageName: String, versionCode: Int, versionName: String) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("ready_notified_ver_$packageName", "handled:${versionCode}:${versionName}")
                .apply()
        } catch (_: Exception) { }
    }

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

    /** PendingIntent for "Install": opens MainActivity and starts the system installer. */
    private fun installPendingIntent(
        context: Context,
        packageName: String,
        apkPath: String,
        versionCode: Int,
        versionName: String,
        requestCode: Int,
        patchVersion: String = ""
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_tab", 2)
            putExtra("install_package", packageName)
            putExtra("install_apk_path", apkPath)
            putExtra("install_version_code", versionCode)
            putExtra("install_version_name", versionName)
            putExtra("install_patch_version", patchVersion)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** PendingIntent for "Install all": opens MainActivity and installs every downloaded APK. */
    private fun installAllPendingIntent(
        context: Context,
        downloads: List<ReadyInfo>,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_tab", 2)
            putStringArrayListExtra("install_all_packages", ArrayList(downloads.map { it.packageName }))
            putStringArrayListExtra("install_all_apk_paths", ArrayList(downloads.map { it.apkPath }))
            putExtra("install_all_version_codes", downloads.map { it.versionCode }.toIntArray())
            putStringArrayListExtra("install_all_version_names", ArrayList(downloads.map { it.versionName }))
            putStringArrayListExtra("install_all_patch_versions", ArrayList(downloads.map { it.patchVersion }))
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

    /**
     * Shows the downloaded-update notification(s). One update uses the per-app
     * notification. Two or more use one summary notification.
     */
    fun showReadyToInstallNotifications(context: Context, downloads: List<ReadyInfo>) {
        if (downloads.isEmpty()) {
            cancelAllReadyNotifications(context)
            return
        }
        // Replace stale ready notifications and the per-app "available"
        // notifications for downloaded apps. The current summary/single ready
        // notification is updated in place so the count changes without
        // flashing or re-alerting on every download.
        val keepId = if (downloads.size == 1) readyNotifId(downloads[0].packageName) else SUMMARY_READY_ID
        cancelReadyNotificationsExcept(context, keepId)
        downloads.forEach { u ->
            cancelAvailableNotification(context, u.packageName)
            val singleReadyId = readyNotifId(u.packageName)
            if (singleReadyId != keepId) {
                try {
                    NotificationManagerCompat.from(context).cancel(singleReadyId)
                    forgetUpdateNotification(context, singleReadyId)
                } catch (_: Exception) { }
            }
        }
        if (downloads.size == 1) {
            val u = downloads[0]
            showReadyToInstallNotification(
                context, u.appName, u.versionName, u.packageName, u.apkPath, u.versionCode, u.patchVersion
            )
            return
        }
        showMultipleReadyToInstallNotification(context, downloads)
    }

    private fun showMultipleReadyToInstallNotification(context: Context, downloads: List<ReadyInfo>) {
        val notifId = SUMMARY_READY_ID
        val packages = ArrayList(downloads.map { it.packageName })
        val contentIntent = installAllPendingIntent(context, downloads, notifId)
        val installAllAction = installAllPendingIntent(context, downloads, notifId + 1)

        val ignoreAllIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_IGNORE_ALL
            putStringArrayListExtra(NotificationActionReceiver.EXTRA_PACKAGE_NAMES, packages)
            putStringArrayListExtra(
                NotificationActionReceiver.EXTRA_VERSION_NAMES,
                ArrayList(downloads.map { it.versionName })
            )
            putExtra(NotificationActionReceiver.EXTRA_VERSION_CODES, downloads.map { it.versionCode }.toIntArray())
        }
        val ignoreAllAction = PendingIntent.getBroadcast(
            context,
            notifId + 2,
            ignoreAllIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_UPDATES_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("${downloads.size} app updates downloaded")
            .setContentText("Tap Install all to start or Ignore to dismiss.")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(contentIntent)
            .addAction(0, "Ignore", ignoreAllAction)
            .addAction(0, "Install all", installAllAction)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)

        try {
            val manager = NotificationManagerCompat.from(context)
            manager.notify(notifId, builder.build())
            rememberReadyNotification(context, notifId)
        } catch (e: SecurityException) {
            e.printStackTrace()
        }
    }

    fun showReadyToInstallNotification(
        context: Context,
        appName: String,
        versionName: String,
        packageName: String,
        apkPath: String,
        versionCode: Int = 0,
        patchVersion: String = ""
    ) {
        val notifId = readyNotifId(packageName)
        val contentIntent = installPendingIntent(
            context,
            packageName,
            apkPath,
            versionCode,
            versionName,
            notifId,
            patchVersion
        )
        val installAction = installPendingIntent(
            context,
            packageName,
            apkPath,
            versionCode,
            versionName,
            notifId + 1,
            patchVersion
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
            .setContentTitle("$appName update downloaded")
            .setContentText("Tap Install to start or Ignore to dismiss.")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(contentIntent)
            // "Install" on the right, "Ignore" on the left.
            .addAction(0, "Ignore", ignoreAction)
            .addAction(0, "Install", installAction)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)

        try {
            val manager = NotificationManagerCompat.from(context)
            manager.notify(notifId, builder.build())
            rememberReadyNotification(context, notifId)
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
