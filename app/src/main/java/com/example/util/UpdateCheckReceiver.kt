package com.example.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * AlarmManager trigger for background update checks.
 *
 * It does no network work itself: it enqueues [UpdateCheckWorker] (which has a
 * wakelock/network constraint and survives this broadcast finishing) and arms
 * the next alarm. That keeps notifications + auto-download working while the
 * app is closed.
 */
class UpdateCheckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val prefs = context.getSharedPreferences("drive_store_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("auto_update_check", true)) return

        try {
            val request = androidx.work.OneTimeWorkRequestBuilder<UpdateCheckWorker>()
                .setConstraints(
                    androidx.work.Constraints.Builder()
                        .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                        .build()
                )
                .addTag("update_check_alarm")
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
