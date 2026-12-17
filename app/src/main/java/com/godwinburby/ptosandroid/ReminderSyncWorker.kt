package com.godwinburby.ptosandroid

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File

/**
 * Serialises all Python reads and Android alarm updates across the foreground
 * Activity and WorkManager. This prevents overlapping schedule snapshots.
 */
object ReminderSyncCoordinator {
    @Synchronized
    fun sync(context: Context, workspace: String) {
        val appContext = context.applicationContext
        if (!Python.isStarted()) Python.start(AndroidPlatform(appContext))
        val module = Python.getInstance().getModule("ptos_android_server")
        val remindersJson = module.callAttr("get_native_reminders_json", workspace).toString()
        ReminderScheduler.sync(appContext, remindersJson)
    }
}

class ReminderSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("ptos_android_settings", Context.MODE_PRIVATE)
        val workspace = prefs.getString("workspace_path", "/storage/emulated/0/ptos-data")
            ?: "/storage/emulated/0/ptos-data"
        val folder = File(workspace)
        if (!folder.isDirectory ||
            !File(folder, "config/config.toml").isFile ||
            !File(folder, "records").isDirectory ||
            !File(folder, "notes").isDirectory) {
            return Result.success()
        }
        return try {
            ReminderSyncCoordinator.sync(applicationContext, workspace)
            Result.success()
        } catch (_: Throwable) {
            Result.retry()
        }
    }
}
