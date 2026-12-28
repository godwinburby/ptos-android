package com.godwinburby.ptosandroid

import android.content.Context
import android.util.Log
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
        val python = Python.getInstance()
        val module = python.getModule("ptos_android_server")
        val remindersJson = module.callAttr("get_native_reminders_json", workspace).toString()
        ReminderScheduler.sync(appContext, remindersJson)

        // File monitoring is independent of Termux, Flask notifications and the
        // WebView. Resolve the configured To-do path through PTOS itself.
        try {
            val watchModule = python.getModule("ptos_android_todo_watch")
            val todoFilePath = watchModule.callAttr("get_native_todo_file_path", workspace).toString()
            TodoFileObserverManager.start(appContext, todoFilePath)
        } catch (error: Throwable) {
            Log.e("PTOSReminderSync", "Could not start To-do file monitoring", error)
        }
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
