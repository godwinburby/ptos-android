package com.godwinburby.ptosandroid

import android.content.Context
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import java.io.File

/**
 * Watches the directory containing PTOS's configured todo.txt file.
 *
 * Watching the parent directory (rather than only the file inode) also catches
 * editors that save by writing a temporary file and renaming it over todo.txt.
 */
object TodoFileObserverManager {
    private const val DEBOUNCE_MS = 700L
    private const val WATCH_MASK =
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
        } catch (_: Exception) {
            return
        }
        val parent = target.parentFile ?: return
        if (!parent.isDirectory || target.name.isBlank()) return

        synchronized(lock) {
            if (observedFilePath == target.absolutePath && observer != null) return

            observer?.stopWatching()
            observer = null
            observedFilePath = null
            pendingSync?.let(handler::removeCallbacks)
            pendingSync = null

            val appContext = context.applicationContext
            val nextObserver = object : FileObserver(parent.absolutePath, WATCH_MASK) {
                override fun onEvent(event: Int, path: String?) {
                    if (path != target.name || (event and WATCH_MASK) == 0) return
                    scheduleSync(appContext)
                }
            }
            nextObserver.startWatching()
            observer = nextObserver
            observedFilePath = target.absolutePath
        }
    }

    private fun scheduleSync(context: Context) {
        synchronized(lock) {
            pendingSync?.let(handler::removeCallbacks)
            val task = Runnable {
                synchronized(lock) { pendingSync = null }
                ReminderWork.syncSoon(context)
            }
            pendingSync = task
            handler.postDelayed(task, DEBOUNCE_MS)
        }
    }
}
