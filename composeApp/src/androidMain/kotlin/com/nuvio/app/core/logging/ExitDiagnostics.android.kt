package com.nuvio.app.core.logging

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val EXIT_LOG_TAG = "App/Exit"
private const val EXIT_COUNT = 3
private const val TRACE_CHARS = 3_000

private const val REASON_CRASH_NATIVE = 5
private const val REASON_ANR = 6

internal fun exitReasonName(reason: Int): String = when (reason) {
    1 -> "EXIT_SELF"
    2 -> "SIGNALED"
    3 -> "LOW_MEMORY"
    4 -> "CRASH"
    5 -> "CRASH_NATIVE"
    6 -> "ANR"
    7 -> "INITIALIZATION_FAILURE"
    8 -> "PERMISSION_CHANGE"
    9 -> "EXCESSIVE_RESOURCE_USAGE"
    10 -> "USER_REQUESTED"
    11 -> "USER_STOPPED"
    12 -> "DEPENDENCY_DIED"
    13 -> "OTHER"
    14 -> "FREEZER"
    15 -> "PACKAGE_STATE_CHANGE"
    16 -> "PACKAGE_UPDATED"
    else -> "UNKNOWN($reason)"
}

internal fun importanceName(importance: Int): String = when (importance) {
    100 -> "FOREGROUND"
    125 -> "FOREGROUND_SERVICE"
    200 -> "VISIBLE"
    230 -> "PERCEPTIBLE"
    300 -> "SERVICE"
    325 -> "TOP_SLEEPING"
    350 -> "CANT_SAVE_STATE"
    400 -> "CACHED"
    1000 -> "GONE"
    else -> "UNKNOWN($importance)"
}

internal fun describeProcessExit(
    time: String,
    reason: Int,
    status: Int,
    importance: Int,
    pssKb: Long,
    rssKb: Long,
    description: String?,
): String = "previous exit at $time: reason=${exitReasonName(reason)} status=$status " +
    "importance=${importanceName(importance)} pss=${pssKb / 1024}MB rss=${rssKb / 1024}MB " +
    "description=${description?.takeIf { it.isNotBlank() } ?: "none"}"

/** Reads the system's record of how the last few processes of this app ended and logs one line each. */
internal fun logRecentProcessExits(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
    val exits = runCatching { manager.getHistoricalProcessExitReasons(null, 0, EXIT_COUNT) }
        .getOrElse {
            InAppLogger.warn(EXIT_LOG_TAG, "could not read exit reasons: ${InAppLogger.throwableSummary(it)}")
            return
        }
    val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    exits.forEach { info ->
        InAppLogger.warn(
            EXIT_LOG_TAG,
            describeProcessExit(
                time = format.format(Date(info.timestamp)),
                reason = info.reason,
                status = info.status,
                importance = info.importance,
                pssKb = info.pss,
                rssKb = info.rss,
                description = info.description,
            ),
        )
        if (info.reason == REASON_ANR || info.reason == REASON_CRASH_NATIVE) {
            val trace = runCatching {
                info.traceInputStream?.use { stream ->
                    String(stream.readNBytesCompat(TRACE_CHARS), Charsets.ISO_8859_1)
                }
            }.getOrNull()
            if (!trace.isNullOrBlank()) InAppLogger.warn(EXIT_LOG_TAG, "trace: " + printableTrace(trace))
        }
    }
}

private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val buffer = ByteArray(limit)
    var total = 0
    while (total < limit) {
        val read = read(buffer, total, limit - total)
        if (read < 0) break
        total += read
    }
    return buffer.copyOf(total)
}

/** A native crash trace is a protobuf; keep only what reads as text so the line stays useful. */
internal fun printableTrace(raw: String): String =
    raw.map { if (it.code in 32..126 || it == '\n') it else ' ' }
        .joinToString("")
        .replace(Regex(" {2,}"), " ")
        .trim()

internal fun formatProcessMemory(javaKb: Long?, nativeKb: Long?, graphicsKb: Long?, totalPssKb: Long?): String {
    fun mb(kb: Long?) = if (kb == null) "?" else "${kb / 1024}MB"
    return "java=${mb(javaKb)} native=${mb(nativeKb)} graphics=${mb(graphicsKb)} pss=${mb(totalPssKb)}"
}

/** This process's memory by Android's own accounting (Debug.MemoryInfo summary stats). */
internal fun processMemorySummary(): String {
    val info = Debug.MemoryInfo()
    Debug.getMemoryInfo(info)
    fun stat(key: String): Long? = info.getMemoryStat(key)?.toLongOrNull()
    return formatProcessMemory(
        javaKb = stat("summary.java-heap"),
        nativeKb = stat("summary.native-heap"),
        graphicsKb = stat("summary.graphics"),
        totalPssKb = stat("summary.total-pss"),
    )
}

internal fun trimLevelName(level: Int): String = when (level) {
    5 -> "RUNNING_MODERATE"
    10 -> "RUNNING_LOW"
    15 -> "RUNNING_CRITICAL"
    20 -> "UI_HIDDEN"
    40 -> "BACKGROUND"
    60 -> "MODERATE"
    80 -> "COMPLETE"
    else -> "UNKNOWN($level)"
}
