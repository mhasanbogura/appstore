package com.example.util

import android.content.Context
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.local.AppDatabase
import com.example.data.repository.AppRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.io.File

/**
 * Background update check. This is the single place that talks to Drive and
 * decides what to do for every installed app with a newer version:
 *
 *  - auto-download off  -> post "Update Available" notification
 *  - auto-download on   -> download the APK into the temporary downloads
 *                          folder, then post "Update downloaded / tap to
 *                          install" (falls back to "Update Available" and a
 *                          retry when the download fails)
 *
 * It runs from WorkManager and from the AlarmManager chain (UpdateCheckReceiver),
 * so it works while the app is closed or in the background.
 */
class UpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("auto_update_check", true)) return Result.success()

        NotificationHelper.init(applicationContext)
        // Without POST_NOTIFICATIONS we can still download/cache APKs, we just
        // cannot tell the user about them. Never abort the whole check for it.
        val canNotify = notificationsAllowed()

        var hadFailures = false
        try {
            val apps = withTimeout(SYNC_TIMEOUT_MS) {
                val apiKey = prefs.getString("api_key", DEFAULT_API_KEY) ?: DEFAULT_API_KEY
                val db = AppDatabase.getDatabase(applicationContext)
                val repository = AppRepository(applicationContext, db.appDao)
                // Sync the real catalog from Drive first. Without this the check
                // only saw the old local list, so a new update was found only
                // after the app was opened.
                repository.syncFromDrive(FOLDER_ID, apiKey, deleteStale = false)
                repository.syncSubfolderFromDrive(FOLDER_ID, apiKey, "Android", "Android")
                val sharedIds = try {
                    val arr = org.json.JSONArray(prefs.getString("shared_folder_ids", "[]") ?: "[]")
                    (0 until arr.length()).map { arr.getString(it) }
                } catch (_: Exception) { emptyList() }
                for (folderId in sharedIds) {
                    repository.syncFromDrive(folderId, apiKey, deleteStale = false)
                }
                repository.syncJsonManifestFromDrive(FOLDER_ID, apiKey)
                repository.syncUpdatesFromDrive(FOLDER_ID, apiKey)
                repository.allApps.first()
            }
            prefs.edit().putString("cached_apps_list", apps.joinToString("|||") { app ->
                "${app.packageName}||${app.name}||${app.versionName}||${app.versionCode}||${app.driveModifiedTime}||${app.patchVersion}||${app.driveFileId}||${app.downloadUrl}||${app.fileName}||${app.updateCheck}"
            }).apply()
            hadFailures = checkAndNotify(apps, canNotify)
        } catch (_: Exception) {
            hadFailures = true
            // Network hiccup (common in the background): fall back to the last
            // cached manifest and still notify / download what we know about.
            val cached = readCachedApps(prefs)
            if (cached.isNotEmpty()) {
                hadFailures = checkAndNotify(cached, canNotify) || hadFailures
            }
        } finally {
            // Temporary APKs kept for fast install get cleaned up on every run,
            // even when the app was never opened.
            try {
                AutoDownloadHelper.cleanupOldDownloads(applicationContext)
            } catch (_: Exception) { }
        }

        scheduleRetryIfNeeded(hadFailures)
        // Keep the alarm chain alive whatever happened above.
        AutoDownloadHelper.scheduleNextCheck(applicationContext)
        return Result.success()
    }

    private fun notificationsAllowed(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()
        } else true
    }

    /** Returns true when at least one download failed and should be retried. */
    private fun checkAndNotify(apps: List<*>, canNotify: Boolean): Boolean {
        val installed = try {
            applicationContext.packageManager.getInstalledPackages(0).associate {
                it.packageName to PackageInfoCompat.getLongVersionCode(it).toInt()
            }
        } catch (_: Exception) { return true }
        if (installed.isEmpty()) return true

        val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val autoDownload = prefs.getBoolean("auto_download_updates", true)
        val selfPkg = applicationContext.packageName
        var hadFailures = false
        var notifiedCount = 0
        android.util.Log.d("UpdateCheck", "items=${apps.size} installed=${installed.size} autoDownload=$autoDownload canNotify=$canNotify")

        // First pass: find every app with a newer version.
        val updates = mutableListOf<CachedApp>()
        for (item in apps) {
            val app = if (item is CachedApp) item else {
                val a = item as? com.example.data.local.AppItem ?: continue
                CachedApp(a.packageName, a.name, a.versionName, a.versionCode, a.driveModifiedTime, a.patchVersion, a.driveFileId, a.downloadUrl, a.fileName, a.updateCheck)
            }
            if (!installed.containsKey(app.packageName)) continue
            // Self-update has its own path below (with the absurd-version guard).
            if (app.packageName == selfPkg) continue
            // Update.md disables updates for this app: never notify or download it.
            if (!app.updateCheck) continue
            // The user pressed "Ignore" for this version: stay quiet until a newer one appears.
            if (NotificationHelper.isVersionIgnored(applicationContext, app.packageName, app.versionCode, app.versionName)) continue
            try {
                val installedVerName = applicationContext.packageManager.getPackageInfo(app.packageName, 0).versionName ?: ""
                if (installedVerName.isEmpty()) continue
                val installedVerCode = installed[app.packageName] ?: 0
                val installedPatch = getInstalledPatchVersion(app.packageName)
                if (!isVersionNewer(
                        app.versionName, installedVerName,
                        app.versionCode, installedVerCode,
                        app.driveModifiedTime, 0L,
                        app.patchVersion, installedPatch
                    )
                ) continue
                updates.add(app)
            } catch (e: Exception) {
                android.util.Log.d("UpdateCheck", "check failed for ${app.packageName}: ${e.message}")
                hadFailures = true
            }
        }

        // One row per package, so the notification count is the real number of apps.
        val uniqueUpdates = updates.distinctBy { it.packageName }

        // One update: per-app notification ("App Name update available").
        // Two or more updates: one summary notification ("N app updates available").
        // N is the real number of apps that have an update now.
        if (canNotify) {
            val allAvailable = uniqueUpdates.map { app ->
                NotificationHelper.UpdateInfo(
                    app.name, app.versionName, app.packageName, app.versionCode, app.fileName
                )
            }
            var hasNew = false
            for (app in uniqueUpdates) {
                val versionKey = "${app.versionCode}:${app.versionName}"
                val notifyKey = "notified_ver_${app.packageName}"
                if (prefs.getString(notifyKey, null) != versionKey) {
                    prefs.edit().putString(notifyKey, versionKey).apply()
                    hasNew = true
                }
            }
            val lastSummaryCount = prefs.getInt("summary_update_count", 0)
            val shouldPost = when {
                allAvailable.isEmpty() -> false
                allAvailable.size >= 2 -> hasNew || lastSummaryCount != allAvailable.size
                else -> hasNew || lastSummaryCount > 0
            }
            if (shouldPost) {
                NotificationHelper.showUpdateNotifications(applicationContext, allAvailable)
                prefs.edit().putInt(
                    "summary_update_count",
                    if (allAvailable.size >= 2) allAvailable.size else 0
                ).apply()
                notifiedCount = allAvailable.size
            }
        }

        if (autoDownload) {
            val readyDownloads = mutableListOf<NotificationHelper.ReadyInfo>()
            var lastSignature = prefs.getString("ready_notification_sig", null)

            // Collect APKs that were already downloaded in earlier runs first, so
            // a new download increments the existing notification count instead
            // of restarting it from 1.
            val pendingDownloads = mutableListOf<CachedApp>()
            for (app in uniqueUpdates) {
                val versionKey = "${app.versionCode}:${app.versionName}"
                val readyKey = "ready_notified_ver_${app.packageName}"
                val storedReady = prefs.getString(readyKey, null)
                // The user already tapped Install for this version.
                if (storedReady == "handled:$versionKey") continue
                val cached = AutoDownloadHelper.findCachedApk(
                    applicationContext, app.packageName, app.versionCode, app.fileName
                )
                if (cached != null) {
                    if (canNotify) {
                        if (storedReady != versionKey) {
                            prefs.edit().putString(readyKey, versionKey).apply()
                        }
                        readyDownloads.add(
                            NotificationHelper.ReadyInfo(
                                app.name, app.versionName, app.packageName,
                                app.versionCode, cached.absolutePath, app.patchVersion
                            )
                        )
                    }
                } else {
                    pendingDownloads.add(app)
                }
            }

            if (canNotify) {
                val initialSignature = readySignature(readyDownloads)
                if (readyDownloads.isNotEmpty() && initialSignature != lastSignature) {
                    NotificationHelper.showReadyToInstallNotifications(applicationContext, readyDownloads)
                    prefs.edit().putString("ready_notification_sig", initialSignature).apply()
                    lastSignature = initialSignature
                }
            }

            // Download missing APKs one by one and refresh the notification right
            // after each one completes, so the count grows 1, 2, 3, ...
            for (app in pendingDownloads) {
                try {
                    val apk = AutoDownloadHelper.downloadApk(
                        applicationContext, app.driveFileId, app.downloadUrl,
                        app.packageName, app.versionCode, app.fileName
                    )
                    if (apk != null) {
                        if (canNotify) {
                            val versionKey = "${app.versionCode}:${app.versionName}"
                            val readyKey = "ready_notified_ver_${app.packageName}"
                            if (prefs.getString(readyKey, null) != versionKey) {
                                prefs.edit().putString(readyKey, versionKey).apply()
                            }
                            readyDownloads.add(
                                NotificationHelper.ReadyInfo(
                                    app.name, app.versionName, app.packageName,
                                    app.versionCode, apk.absolutePath, app.patchVersion
                                )
                            )
                            val signature = readySignature(readyDownloads)
                            if (signature != lastSignature) {
                                NotificationHelper.showReadyToInstallNotifications(applicationContext, readyDownloads)
                                prefs.edit().putString("ready_notification_sig", signature).apply()
                                lastSignature = signature
                            }
                        }
                    } else {
                        // Download failed: keep the notification and let the retry
                        // chain (scheduleRetryIfNeeded) try the APK again.
                        hadFailures = true
                    }
                } catch (e: Exception) {
                    android.util.Log.d("UpdateCheck", "download failed for ${app.packageName}: ${e.message}")
                    hadFailures = true
                }
            }

            if (canNotify && readyDownloads.isEmpty() && !lastSignature.isNullOrEmpty()) {
                NotificationHelper.cancelAllReadyNotifications(applicationContext)
                prefs.edit().putString("ready_notification_sig", "").apply()
            }
        }
        android.util.Log.d("UpdateCheck", "newer=${uniqueUpdates.size} notified=$notifiedCount")

        if (canNotify) {
            val driverVerName = prefs.getString("self_update_version_name", null)
            val driverVerCode = prefs.getInt("self_update_version_code", 0)
            val selfKey = "$driverVerCode:$driverVerName"
            if (driverVerName != null && driverVerCode > (installed[selfPkg] ?: 0) &&
                !NotificationHelper.isVersionIgnored(applicationContext, selfPkg, driverVerCode, driverVerName) &&
                prefs.getString("notified_ver_$selfPkg", null) != selfKey
            ) {
                NotificationHelper.showUpdateNotification(
                    applicationContext, "App Store", driverVerName, selfPkg, driverVerCode
                )
                prefs.edit().putString("notified_ver_$selfPkg", selfKey).apply()
            }
        }
        return hadFailures
    }

    /**
     * Failed sync/download retries: one-shot work after the configured check
     * interval, capped so a permanently broken APK does not loop forever.
     */
    private fun scheduleRetryIfNeeded(hadFailures: Boolean) {
        val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val workManager = androidx.work.WorkManager.getInstance(applicationContext)
        if (!hadFailures) {
            prefs.edit().putInt("update_retry_attempts", 0).apply()
            workManager.cancelUniqueWork("update_check_retry")
            return
        }
        if (!prefs.getBoolean("auto_download_updates", true)) {
            // Notification-only mode: nothing to retry, the periodic check covers it.
            prefs.edit().putInt("update_retry_attempts", 0).apply()
            return
        }
        val attempts = prefs.getInt("update_retry_attempts", 0)
        if (attempts >= MAX_RETRY_ATTEMPTS) return
        prefs.edit().putInt("update_retry_attempts", attempts + 1).apply()

        // Background retry cadence is fixed at 15 minutes.
        val minutes = RETRY_INTERVAL_MINUTES.toLong()
        val retry = androidx.work.OneTimeWorkRequestBuilder<UpdateCheckWorker>()
            .setInitialDelay(minutes, java.util.concurrent.TimeUnit.MINUTES)
            .setConstraints(
                androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                    .build()
            )
            .addTag("update_check_retry")
            .build()
        workManager.enqueueUniqueWork(
            "update_check_retry",
            androidx.work.ExistingWorkPolicy.REPLACE,
            retry
        )
    }

    private fun readySignature(downloads: List<NotificationHelper.ReadyInfo>): String =
        downloads.sortedBy { it.packageName }
            .joinToString("|") { "${it.packageName}:${it.versionCode}:${it.apkPath}" }

    private fun readCachedApps(prefs: android.content.SharedPreferences): List<CachedApp> {
        val appsJson = prefs.getString("cached_apps_list", "") ?: ""
        if (appsJson.isEmpty()) return emptyList()
        return appsJson.split("|||").mapNotNull { entry ->
            val parts = entry.split("||")
            if (parts.size < 6) return@mapNotNull null
            CachedApp(parts[0], parts[1], parts[2], parts[3].toIntOrNull() ?: return@mapNotNull null, parts[4].toLongOrNull() ?: 0L, parts[5], parts.getOrElse(6) { "" }, parts.getOrElse(7) { "" }, parts.getOrElse(8) { "" }, parts.getOrElse(9) { "true" } != "false")
        }
    }

    private data class CachedApp(
        val packageName: String, val name: String, val versionName: String,
        val versionCode: Int, val driveModifiedTime: Long, val patchVersion: String,
        val driveFileId: String = "", val downloadUrl: String = "", val fileName: String = "",
        val updateCheck: Boolean = true
    )

    private fun getInstalledPatchVersion(packageName: String): String {
        // Stored as one JSON object under "installed_patch_versions" in
        // drive_store_prefs, exactly like the UI reads it.
        val prefs = applicationContext.getSharedPreferences("drive_store_prefs", Context.MODE_PRIVATE)
        val json = prefs.getString("installed_patch_versions", "{}") ?: "{}"
        return try {
            org.json.JSONObject(json).optString(packageName, "")
        } catch (_: Exception) { "" }
    }

    private fun isVersionNewer(
        driveVersion: String, installedVersion: String,
        driveCode: Int, installedCode: Int,
        driveModifiedTime: Long, lastNotifiedTime: Long,
        drivePatchVersion: String, installedPatchVersion: String
    ): Boolean {
        if (driveCode != installedCode) return driveCode > installedCode
        val driveParts = driveVersion.split(".").map { it.toIntOrNull() ?: 0 }
        val installedParts = installedVersion.split(".").map { it.toIntOrNull() ?: 0 }
        val hasHuge = { parts: List<Int> -> parts.any { it >= 10000 } }
        if (!hasHuge(driveParts) && !hasHuge(installedParts)) {
            val maxLen = maxOf(driveParts.size, installedParts.size)
            for (i in 0 until maxLen) {
                val d = driveParts.getOrElse(i) { 0 }; val ins = installedParts.getOrElse(i) { 0 }
                if (d != ins) return d > ins
            }
        }
        // Same rule as the UI: a missing side counts as 0, so a patch-only
        // update still notifies (e.g. right after app data was cleared).
        if (drivePatchVersion.isNotEmpty() || installedPatchVersion.isNotEmpty()) {
            val dp = drivePatchVersion.split(".").map { it.toIntOrNull() ?: 0 }
            val ip = installedPatchVersion.split(".").map { it.toIntOrNull() ?: 0 }
            val maxLen = maxOf(dp.size, ip.size)
            for (i in 0 until maxLen) { val d = dp.getOrElse(i) { 0 }; val ins = ip.getOrElse(i) { 0 }; if (d != ins) return d > ins }
        }
        return false
    }

    companion object {
        private const val PREFS = "drive_store_prefs"
        private const val FOLDER_ID = "1PBrhSIvDk0QrgNS6XeTeA1RDLFPeTqKV"
        private const val DEFAULT_API_KEY = "AIzaSyAX7T6Vd75LnhQg15IydOLEYqjfGUT8TO8"
        private const val SYNC_TIMEOUT_MS = 120_000L
        private const val MAX_RETRY_ATTEMPTS = 6
        private const val RETRY_INTERVAL_MINUTES = 15
    }
}
