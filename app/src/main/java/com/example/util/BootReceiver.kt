package com.example.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Re-arms the background update chain after a reboot so notifications keep
 * arriving when the app has not been opened.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val isBoot = action == Intent.ACTION_BOOT_COMPLETED || action.contains("QUICKBOOT_POWERON")
        // Alarms and WorkManager are cleared when the app is updated or the phone
        // reboots. Re-arm both so background checks keep running while closed.
        if (!isBoot && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val prefs = context.getSharedPreferences("drive_store_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("auto_update_check", true)) return

        try {
            val constraints = androidx.work.Constraints.Builder()
                .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                .build()
            val workManager = androidx.work.WorkManager.getInstance(context)
            val request = androidx.work.OneTimeWorkRequestBuilder<UpdateCheckWorker>()
                .setConstraints(constraints)
                .addTag("update_check_boot")
                .build()
            workManager.enqueueUniqueWork(
                "update_check_now",
                androidx.work.ExistingWorkPolicy.KEEP,
                request
            )
            val intervalMinutes = AutoDownloadHelper.checkIntervalMinutes(prefs).coerceAtLeast(15).toLong()
            val periodic = androidx.work.PeriodicWorkRequestBuilder<UpdateCheckWorker>(
                intervalMinutes, java.util.concurrent.TimeUnit.MINUTES
            )
                .setInitialDelay(intervalMinutes, java.util.concurrent.TimeUnit.MINUTES)
                .setConstraints(constraints)
                .addTag("update_check")
                .build()
            workManager.enqueueUniquePeriodicWork(
                "update_check",
                androidx.work.ExistingPeriodicWorkPolicy.UPDATE,
                periodic
            )
        } catch (_: Exception) { }

        AutoDownloadHelper.scheduleNextCheck(context)
    }
}
