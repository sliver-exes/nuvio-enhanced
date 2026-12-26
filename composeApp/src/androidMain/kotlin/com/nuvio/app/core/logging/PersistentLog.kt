package com.nuvio.app.core.logging

import java.io.File

/**
 * The log lines worth keeping across a kill or crash, in two files: `session.log` for the running
 * process and `previous.log` for the one before it. [rotate] runs once at launch.
 */
internal class PersistentLog(
    private val directory: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    private val current = File(directory, "session.log")
    private val previous = File(directory, "previous.log")

    /** Moves the last session's file to `previous.log` and returns its lines. */
    @Synchronized
    fun rotate(): List<String> {
        directory.mkdirs()
        if (current.isFile && current.length() > 0L) {
            previous.delete()
            current.renameTo(previous)
        }
        return if (previous.isFile) previous.readLines() else emptyList()
    }

    @Synchronized
    fun append(text: String) {
        directory.mkdirs()
        current.appendText(text.trimEnd('\n') + "\n")
        if (current.length() > maxBytes) trim()
    }

    // Keep the newest half so one long session cannot grow the file without bound.
    private fun trim() {
        val lines = current.readLines()
        current.writeText(lines.drop(lines.size / 2).joinToString("\n", postfix = "\n"))
    }

    private companion object {
        const val DEFAULT_MAX_BYTES = 256L * 1024L
    }
}

/** Warnings and errors, and the memory lines that explain a kill. Everything else stays in memory only. */
internal fun shouldPersistLogEntry(entry: InAppLogEntry): Boolean =
    entry.level.ordinal >= InAppLogLevel.Warn.ordinal || entry.tag.startsWith("Player/Memory")

internal fun crashLogText(timestamp: String, threadName: String, error: Throwable): String =
    "$timestamp [Error] [App/Crash] uncaught exception on thread $threadName\n" +
        error.stackTraceToString().take(MAX_CRASH_TRACE_CHARS)

private const val MAX_CRASH_TRACE_CHARS = 8_000
