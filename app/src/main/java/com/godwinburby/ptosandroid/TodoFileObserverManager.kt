package com.godwinburby.ptosandroid

import android.content.Context
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File

/**
 * Watches the directory containing PTOS's configured todo.txt file.
 *
 * Watching the parent directory (rather than only the file inode) also catches
 * editors that save by writing a temporary file and renaming it over todo.txt.
 */
object TodoFileObserverManager {
    private const val TAG = "PTOSFileObserver"
    private const val DEBOUNCE_MS = 700L
    private val WATCH_MASK =
        FileObserver.CLOSE_WRITE or
        FileObserver.MOVED_TO or
        FileObserver.CREATE or
        FileObserver.DELETE or
        FileObserver.MOVED_FROM or
        FileObserver.ATTRIB

    private val lock = Any()
    private val handler = Handler(Looper.getMainLooper())
    private var observer: FileObserver? = null
    private var observedFilePath: String? = null
    private var pendingSync: Runnable? = null

    fun start(context: Context, todoFilePath: String) {
        val target = try {
            File(todoFilePath).canonicalFile
        } catch (error: Exception) {
            Log.e(TAG, "Cannot resolve configured To-do path", error)
            return
        }
        val parent = target.parentFile
        if (parent == null || !parent.isDirectory || target.name.isBlank()) {
            Log.w(TAG, "Cannot watch To-do file; parent directory is unavailable: $todoFilePath")
            return
        }

        synchronized(lock) {
            if (observedFilePath == target.absolutePath && observer != null) {
                Log.d(TAG, "Already watching configured To-do file: ${target.absolutePath}")
                return
            }

            observer?.stopWatching()
            observer = null
            observedFilePath = null
            pendingSync?.let(handler::removeCallbacks)
            pendingSync = null

            val appContext = context.applicationContext
            ReminderDiagnostics.record(appContext, "Observer starting: directory=${parent.absolutePath} target=${target.name}")
            Log.i(TAG, "Starting directory watch: directory=${parent.absolutePath} target=${target.name}")
            val nextObserver = object : FileObserver(parent.absolutePath, WATCH_MASK) {
                override fun onEvent(event: Int, path: String?) {
                    // Keep diagnostics for all events in this small, dedicated directory.
                    // This reveals editors that save through temporary/backup filenames.
                    ReminderDiagnostics.record(appContext, "Filesystem event: mask=0x${event.toString(16)} path=$path target=${target.name}")
                    Log.d(TAG, "Filesystem event: mask=0x${event.toString(16)} path=$path target=${target.name}")
                    if (path != target.name || (event and WATCH_MASK) == 0) return
                    ReminderDiagnostics.record(appContext, "Configured To-do file changed; scheduling reminder sync")
                    Log.i(TAG, "Configured To-do file changed; scheduling reminder sync")
                    scheduleSync(appContext)
                }
            }
            nextObserver.startWatching()
            observer = nextObserver
            observedFilePath = target.absolutePath
            Log.i(TAG, "Directory watch active for ${target.absolutePath}")
        }
    }

    private fun scheduleSync(context: Context) {
        synchronized(lock) {
            pendingSync?.let(handler::removeCallbacks)
            val task = Runnable {
                synchronized(lock) { pendingSync = null }
                ReminderDiagnostics.record(context, "File-change debounce elapsed; requesting WorkManager reminder sync")
                Log.i(TAG, "File-change debounce elapsed; requesting WorkManager reminder sync")
                ReminderWork.syncSoon(context)
            }
            pendingSync = task
            handler.postDelayed(task, DEBOUNCE_MS)
        }
    }
}
