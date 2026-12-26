package com.nuvio.app.core.logging

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Makes the next launch able to explain the last exit: keeps a filtered copy of the log on disk,
 * writes uncaught exceptions to it before the process dies, and logs how the system says earlier
 * processes ended.
 */
internal object AppDiagnostics {
    fun install(context: Context) {
        val log = PersistentLog(File(context.filesDir, "logs"))
        val kept = runCatching { log.rotate() }.getOrDefault(emptyList())
        InAppLogger.restore(kept)
        InAppLogger.sink = { entry ->
            if (shouldPersistLogEntry(entry)) log.append(entry.line)
        }
        val chained = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { crashed, error ->
            runCatching {
                val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
                log.append(crashLogText(stamp, crashed.name, error))
            }
            chained?.uncaughtException(crashed, error)
        }
        // The exit-info call is an IPC to the system; keep it off the launch path.
        thread(name = "exit-diagnostics", isDaemon = true) {
            runCatching { logRecentProcessExits(context.applicationContext) }
        }
    }
}
