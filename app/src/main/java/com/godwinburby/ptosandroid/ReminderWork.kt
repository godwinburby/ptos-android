package com.godwinburby.ptosandroid

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object ReminderWork {
    private const val TAG = "PTOSReminderWork"
    private const val PERIODIC_NAME = "ptos-native-reminder-sync"
    private const val BOOT_NAME = "ptos-native-reminder-boot-sync"

    fun ensurePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<ReminderSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.NOT_REQUIRED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_NAME, ExistingPeriodicWorkPolicy.UPDATE, request
        )
        Log.d(TAG, "Periodic reminder reconciliation ensured")
    }

    fun syncSoon(context: Context) {
        val request = OneTimeWorkRequestBuilder<ReminderSyncWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            BOOT_NAME, ExistingWorkPolicy.REPLACE, request
        )
        ReminderDiagnostics.record(context, "One-time reminder sync enqueued: workId=${request.id}")
        Log.i(TAG, "One-time reminder sync enqueued: workId=${request.id}")
    }
}
