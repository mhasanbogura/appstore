package com.example.util

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/**
 * Shared background auto-update logic used by UpdateCheckWorker and
 * UpdateCheckReceiver. Downloads APKs to the same folder/file naming the
 * foreground downloader uses, so both paths stay compatible.
 */
object AutoDownloadHelper {
    private const val TAG = "AutoDownload"

    /** Check/retry interval in minutes. Migrates the legacy hours pref; fresh default 15 min. */
    fun checkIntervalMinutes(prefs: android.content.SharedPreferences): Int {
        val minutes = prefs.getInt("check_interval_minutes", -1)
        if (minutes > 0) return minutes
        if (prefs.contains("notif_interval_hours")) {
            return prefs.getInt("notif_interval_hours", 24).coerceIn(1, 48) * 60
        }
        return 15
    }

    /** Human-readable interval: "5 minutes", "1 hour", "2 hours", ... */
    fun formatInterval(minutes: Int): String {
        return when {
            minutes < 60 -> "$minutes minutes"
            minutes == 60 -> "1 hour"
            else -> "${minutes / 60} hours"
        }
    }

    fun downloadsDir(context: Context): File {
        return context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.cacheDir
    }

    fun apkFileFor(context: Context, packageName: String, versionCode: Int): File {
        return File(downloadsDir(context), "${packageName}_${versionCode}.apk")
    }

    fun isValidApk(context: Context, file: File): Boolean {
        return try {
            file.exists() && file.length() > 0 &&
                context.packageManager.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_ACTIVITIES) != null
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Downloads the APK for the given Drive file. Returns the downloaded file
     * on success, or an already-cached valid file. Returns null on failure.
     */
    fun downloadApk(
        context: Context,
        driveFileId: String,
        downloadUrl: String,
        packageName: String,
        versionCode: Int,
        fileName: String = ""
    ): File? {
        if (driveFileId.isBlank() && downloadUrl.isBlank()) return null
        return try {
            val dir = downloadsDir(context)
            val targetName = targetName(packageName, versionCode, fileName)
            // Delete stale cached files for this package (other versions, legacy naming)
            dir.listFiles()?.forEach { f ->
                if (f.name.startsWith("${packageName}_") && f.name != targetName &&
                    (f.name.endsWith(".apk") || f.name.endsWith(".tmp"))
                ) {
                    f.delete()
                }
            }
            val existingFile = File(dir, targetName)
            if (isValidApk(context, existingFile)) {
                Log.i(TAG, "Using cached APK for $packageName")
                return existingFile
            } else if (existingFile.exists()) {
                existingFile.delete()
            }

            val tmpFile = File(dir, "$targetName.tmp")
            if (tmpFile.exists()) tmpFile.delete()

            val urls = if (driveFileId.startsWith("manifest_")) {
                listOfNotNull(downloadUrl.takeIf { it.isNotBlank() })
            } else {
                listOfNotNull(
                    "https://drive.google.com/uc?export=download&id=$driveFileId".takeIf { driveFileId.isNotBlank() },
                    downloadUrl.takeIf { it.isNotBlank() }
                )
            }
            if (urls.isEmpty()) return null

            val client = okhttp3.OkHttpClient.Builder()
                .connectTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(180, java.util.concurrent.TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()

            for (url in urls) {
                try {
                    val request = okhttp3.Request.Builder().url(url).build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) throw Exception("Server returned ${response.code}")
                        val body = response.body ?: throw Exception("Empty response body")
                        body.byteStream().use { input ->
                            FileOutputStream(tmpFile).use { output ->
                                val buffer = ByteArray(65536)
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    output.write(buffer, 0, read)
                                }
                                output.fd.sync()
                            }
                        }
                    }
                    tmpFile.renameTo(existingFile)
                    if (isValidApk(context, existingFile)) {
                        Log.i(TAG, "Downloaded APK for $packageName")
                        return existingFile
                    }
                    existingFile.delete()
                } catch (e: Exception) {
                    Log.w(TAG, "Download via $url failed for $packageName: ${e.message}")
                    if (tmpFile.exists()) tmpFile.delete()
                }
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "Auto-download failed for $packageName", e)
            null
        }
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent? {
        return try {
            val authority = "${context.packageName}.fileprovider"
            val apkUri: Uri = FileProvider.getUriForFile(context, authority, apkFile)
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to build install intent", e)
            null
        }
    }

    fun hasSignatureConflict(context: Context, apkFile: File, packageName: String): Boolean {
        return try {
            val installedInfo = context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                ?: return false
            val apkInfo = context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
                ?: return false
            val installedSigs = installedInfo.signatures?.map { it.toCharsString() }?.sorted() ?: return false
            val apkSigs = apkInfo.signatures?.map { it.toCharsString() }?.sorted() ?: return false
            installedSigs != apkSigs
        } catch (_: Exception) {
            false
        }
    }

    /** File name used for a downloaded APK (same naming as the foreground downloader). */
    fun targetName(packageName: String, versionCode: Int, fileName: String = ""): String {
        return fileName.takeIf { it.isNotBlank() }
            ?.replace("/", "_")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "${packageName}_${versionCode}.apk"
    }

    /** Returns the already-downloaded APK for this exact version, or null. */
    fun findCachedApk(context: Context, packageName: String, versionCode: Int, fileName: String = ""): File? {
        return try {
            val file = File(downloadsDir(context), targetName(packageName, versionCode, fileName))
            if (isValidApk(context, file)) file else null
        } catch (_: Exception) {
            null
        }
    }

    /** Auto-delete age in days from settings, clamped to 1..30. */
    fun autoDeleteDays(context: Context): Int {
        val prefs = context.getSharedPreferences("app_store_prefs", Context.MODE_PRIVATE)
        return (prefs.getString("auto_delete_days", "1")?.toIntOrNull() ?: 1).coerceIn(1, 30)
    }

    fun autoDeleteEnabled(context: Context): Boolean {
        return context.getSharedPreferences("drive_store_prefs", Context.MODE_PRIVATE)
            .getBoolean("auto_delete_downloads", true)
    }

    /**
     * Background cleanup of temporary APKs kept for fast install.
     * Deletes .apk/.tmp/.zip files older than the configured number of days in
     * the downloads folder and the cache dirs. Safe to call from a worker.
     *
     * @return number of files deleted
     */
    fun cleanupOldDownloads(context: Context, days: Int = autoDeleteDays(context)): Int {
        if (!autoDeleteEnabled(context)) return 0
        val cutoff = System.currentTimeMillis() - days.coerceIn(1, 30) * 86_400_000L
        var deleted = 0
        val dirs = listOfNotNull(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            context.cacheDir,
            context.externalCacheDir
        )
        for (dir in dirs) {
            try {
                if (!dir.exists()) continue
                dir.listFiles()?.forEach { file ->
                    val name = file.name
                    if ((name.endsWith(".apk") || name.endsWith(".zip") || name.endsWith(".tmp")) &&
                        file.isFile && file.lastModified() < cutoff
                    ) {
                        if (file.delete()) {
                            deleted++
                            Log.d(TAG, "Deleted old temporary download: $name")
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cleanup failed in ${dir.absolutePath}: ${e.message}")
            }
        }
        return deleted
    }

    /**
     * Arms the next background check so notifications/downloads keep running
     * while the app is closed. Exact alarms when allowed, otherwise inexact.
     */
    fun scheduleNextCheck(context: Context, delayMinutes: Int? = null) {
        val prefs = context.getSharedPreferences("drive_store_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("auto_update_check", true)) return
        val minutes = (delayMinutes ?: checkIntervalMinutes(prefs)).coerceAtLeast(5)
        val triggerAt = System.currentTimeMillis() + minutes * 60_000L
        val pendingIntent = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, UpdateCheckReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
        } catch (_: SecurityException) {
            try {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            } catch (_: Exception) { }
        } catch (_: Exception) { }
    }

    fun cancelScheduledChecks(context: Context) {
        try {
            val pendingIntent = PendingIntent.getBroadcast(
                context, 0,
                Intent(context, UpdateCheckReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.cancel(pendingIntent)
        } catch (_: Exception) { }
    }
}
