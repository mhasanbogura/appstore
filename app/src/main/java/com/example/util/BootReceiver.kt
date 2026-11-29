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
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return

        val prefs = context.getSharedPreferences("drive_store_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("auto_update_check", true)) return

        try {
            val request = androidx.work.OneTimeWorkRequestBuilder<UpdateCheckWorker>()
                .setConstraints(
                    androidx.work.Constraints.Builder()
                        .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                        .build()
                )
                .addTag("update_check_boot")
                .build()
            androidx.work.WorkManager.getInstance(context).enqueueUniqueWork(
                "update_check_now",
                androidx.work.ExistingWorkPolicy.KEEP,
                request
            )
        } catch (_: Exception) { }

        AutoDownloadHelper.scheduleNextCheck(context)
    }
}
