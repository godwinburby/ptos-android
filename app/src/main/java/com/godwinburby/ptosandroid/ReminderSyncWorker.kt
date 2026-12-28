package com.godwinburby.ptosandroid

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONArray
import java.io.File

/**
 * Serialises all Python reads and Android alarm updates across the foreground
 * Activity and WorkManager. This prevents overlapping schedule snapshots.
 */
object ReminderSyncCoordinator {
    private const val TAG = "PTOSReminderSync"

    @Synchronized
    fun sync(context: Context, workspace: String) {
        val startedAt = System.currentTimeMillis()
        val appContext = context.applicationContext
        Log.i(TAG, "Reminder sync started: source=coordinator workspace=$workspace")
        if (!Python.isStarted()) {
            Log.i(TAG, "Starting Chaquopy Python runtime for reminder sync")
            Python.start(AndroidPlatform(appContext))
        }
        val python = Python.getInstance()
        val module = python.getModule("ptos_android_server")
        val remindersJson = module.callAttr("get_native_reminders_json", workspace).toString()
        val reminders = JSONArray(remindersJson)
        Log.i(TAG, "PTOS reminder calculation returned ${reminders.length()} reminder(s)")
        ReminderScheduler.sync(appContext, remindersJson)
        Log.i(TAG, "Reminder sync completed in ${System.currentTimeMillis() - startedAt} ms")

        // File monitoring is independent of Termux, Flask notifications and the
        // WebView. Resolve the configured To-do path through PTOS itself.
        try {
            val watchModule = python.getModule("ptos_android_todo_watch")
            val todoFilePath = watchModule.callAttr("get_native_todo_file_path", workspace).toString()
            TodoFileObserverManager.start(appContext, todoFilePath)
        } catch (error: Throwable) {
            Log.e(TAG, "Could not start To-do file monitoring", error)
        }
    }
}

class ReminderSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val startedAt = System.currentTimeMillis()
        val prefs = applicationContext.getSharedPreferences("ptos_android_settings", Context.MODE_PRIVATE)
        val workspace = prefs.getString("workspace_path", "/storage/emulated/0/ptos-data")
            ?: "/storage/emulated/0/ptos-data"
        Log.i("PTOSReminderWorker", "Worker started: id=$id workspace=$workspace")
        val folder = File(workspace)
        if (!folder.isDirectory ||
            !File(folder, "config/config.toml").isFile ||
            !File(folder, "records").isDirectory ||
            !File(folder, "notes").isDirectory) {
            Log.w("PTOSReminderWorker", "Workspace validation failed; reminder sync skipped")
            return Result.success()
        }
        return try {
            ReminderSyncCoordinator.sync(applicationContext, workspace)
            Log.i("PTOSReminderWorker", "Worker succeeded in ${System.currentTimeMillis() - startedAt} ms")
            Result.success()
        } catch (error: Throwable) {
            Log.e("PTOSReminderWorker", "Worker failed; WorkManager will retry", error)
            Result.retry()
        }
    }
}
