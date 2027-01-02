package com.nuvio.app.core.logging

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onSubscription

private const val DEFAULT_MAX_LOG_LINES = 3_000
private const val MAX_LOG_MESSAGE_CHARS = 2_000

internal expect fun currentInAppLogTimestamp(): String

enum class InAppLogLevel(val label: String) {
    Debug("Debug"),
    Info("Info"),
    Warn("Warn"),
    Error("Error"),
}

data class InAppLogEntry(
    val timestamp: String,
    val level: InAppLogLevel,
    val tag: String,
    val category: String,
    val message: String,
    val line: String,
)

/**
 * In-memory app log buffer shown from Settings -> Advanced -> Debugging.
 *
 * Entries live in memory so playback URLs, headers, or account state are not written to disk.
 * A platform may install a [sink] that keeps a filtered subset (see AppDiagnostics on Android)
 * so a kill or crash still leaves evidence for the next launch.
 */
object InAppLogger {
    val maxRetainedEntries: Int = DEFAULT_MAX_LOG_LINES

    private val maxLines = DEFAULT_MAX_LOG_LINES

    // fork:perf:logger-ring - appends are O(1) under a lock; the list copy is built only when someone reads
    // it (the debug page, a dump) instead of twice per log line.
    private val lock = SynchronizedObject()
    private val buffer = ArrayDeque<InAppLogEntry>()
    private val _entries = MutableStateFlow<List<InAppLogEntry>>(emptyList())

    /** Live entries for the debug page. Publishes a copy per change only while it is being collected. */
    val entries: Flow<List<InAppLogEntry>> = _entries.onSubscription { publish() }

    /** Called with every new entry, after it is stored. Must not throw; failures are ignored. */
    var sink: ((InAppLogEntry) -> Unit)? = null

    fun snapshot(): List<InAppLogEntry> = synchronized(lock) { buffer.toList() }

    /** Text-only view of [snapshot]. */
    fun lines(): List<String> = synchronized(lock) { buffer.map { it.line } }

    fun debug(tag: String, message: String) = log(InAppLogLevel.Debug, tag, message)
    fun info(tag: String, message: String) = log(InAppLogLevel.Info, tag, message)
    fun warn(tag: String, message: String) = log(InAppLogLevel.Warn, tag, message)
    fun error(tag: String, message: String) = log(InAppLogLevel.Error, tag, message)

    fun log(level: InAppLogLevel, tag: String, message: String) {
        val fullMessage = message.trim()
        if (fullMessage.isEmpty()) return
        val trimmedMessage = if (fullMessage.length <= MAX_LOG_MESSAGE_CHARS) {
            fullMessage
        } else {
            fullMessage.take(MAX_LOG_MESSAGE_CHARS) + "… (+${fullMessage.length - MAX_LOG_MESSAGE_CHARS} chars)"
        }

        val timestamp = currentInAppLogTimestamp()
        val safeTag = tag.trim().ifEmpty { "App" }
        val line = buildString {
            append(timestamp)
            append(" [")
            append(level.label)
            append("] [")
            append(safeTag)
            append("] ")
            append(trimmedMessage)
        }
        val entry = InAppLogEntry(
            timestamp = timestamp,
            level = level,
            tag = safeTag,
            category = deriveCategory(safeTag),
            message = trimmedMessage,
            line = line,
        )
        appendEntry(entry)
        sink?.let { runCatching { it(entry) } }
    }

    /** Puts lines kept from an earlier session at the top of the log, as they were written. */
    fun restore(lines: List<String>) {
        val restored = lines.filter { it.isNotBlank() }.map { raw ->
            InAppLogEntry(
                timestamp = "",
                level = InAppLogLevel.Info,
                tag = "Previous session",
                category = "App",
                message = raw,
                line = raw,
            )
        }
        if (restored.isEmpty()) return
        synchronized(lock) {
            val merged = (restored + buffer).takeLast(maxLines)
            buffer.clear()
            buffer.addAll(merged)
        }
        publishIfObserved()
    }

    fun logMpv(platform: String, prefix: String, level: String, message: String) {
        val normalizedLevel = when (level.trim().lowercase()) {
            "fatal", "error" -> InAppLogLevel.Error
            "warn", "warning" -> InAppLogLevel.Warn
            "info", "status" -> InAppLogLevel.Info
            else -> InAppLogLevel.Debug
        }
        val tag = buildString {
            append("MPV")
            val safePlatform = platform.trim()
            if (safePlatform.isNotEmpty()) {
                append('/')
                append(safePlatform)
            }
            val safePrefix = prefix.trim()
            if (safePrefix.isNotEmpty()) {
                append('/')
                append(safePrefix)
            }
        }
        log(normalizedLevel, tag, message)
    }

    fun redactUrl(url: String?, maxLength: Int = 180): String {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty()) return "<empty>"

        val withoutQuery = raw.substringBefore('?').substringBefore('#')
        val schemeSeparator = withoutQuery.indexOf("://")
        val withoutCredentials = if (schemeSeparator >= 0) {
            val prefix = withoutQuery.take(schemeSeparator + 3)
            val rest = withoutQuery.drop(schemeSeparator + 3)
            val slashIndex = rest.indexOf('/')
            val authority = if (slashIndex >= 0) rest.take(slashIndex) else rest
            val path = if (slashIndex >= 0) rest.drop(slashIndex) else ""
            prefix + authority.substringAfter('@') + redactPathKeys(path)
        } else {
            withoutQuery
        }
        return if (withoutCredentials.length <= maxLength) {
            withoutCredentials
        } else {
            withoutCredentials.take(maxLength) + "…"
        }
    }

    // Addons keep credentials and settings in the path: Torrentio's /realdebrid=KEY/, a base64 or JSON config segment
    // (/eyJ.../manifest.json, /%7B...%7D/), a long opaque token. fork:services:addon-url-redaction
    private fun redactPathKeys(path: String): String =
        path.split('/').joinToString("/") { segment ->
            val eq = segment.indexOf('=')
            when {
                eq >= 0 -> segment.take(eq + 1) + "<redacted>"
                isConfigSegment(segment) -> "<redacted>"
                else -> segment
            }
        }

    /** A path segment that is not a plain resource name: encoded JSON, base64 or a long token. */
    private fun isConfigSegment(segment: String): Boolean {
        if (segment.isEmpty()) return false
        val lower = segment.lowercase()
        if ('{' in segment || '|' in segment || "%7b" in lower || "%22" in lower || "%3d" in lower) return true
        // a file name such as manifest.json or tt0111161.json is not a token
        if ('.' in segment && segment.substringAfterLast('.').let { it.length <= 5 && it.all(Char::isLetterOrDigit) }) return false
        return segment.length >= 24
    }

    private val urlInText = Regex("""https?://[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)

    /** [text] with every URL in it reduced to [redactUrl]'s form, for messages that may quote a request URL. */
    fun redactUrlsIn(text: String): String =
        text.replace(urlInText) { redactUrl(it.value, maxLength = Int.MAX_VALUE) }

    fun headerKeys(headers: Map<String, String>?): String {
        val keys = headers.orEmpty().keys
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .sortedBy { it.lowercase() }
        return keys.joinToString(separator = ",").ifBlank { "none" }
    }

    private val secretQueryParam = Regex("""([?&](?:api_?key|token|access_token)=)[^&\s"]+""", RegexOption.IGNORE_CASE)

    /** [text] with the value of api key and token query parameters replaced, as in a request URL. */
    fun redactSecrets(text: String): String = text.replace(secretQueryParam, "$1…")

    fun throwableSummary(error: Throwable): String {
        val type = error::class.simpleName ?: "Throwable"
        val message = redactUrlsIn(redactSecrets(error.message?.trim().orEmpty()))
        return if (message.isBlank()) type else "$type: $message"
    }

    fun dump(): String = lines().joinToString(separator = "\n")

    fun clear() {
        synchronized(lock) { buffer.clear() }
        _entries.value = emptyList()
    }

    private fun appendEntry(entry: InAppLogEntry) {
        synchronized(lock) {
            if (buffer.size >= maxLines) buffer.removeFirst()
            buffer.addLast(entry)
        }
        publishIfObserved()
    }

    private fun publishIfObserved() {
        if (_entries.subscriptionCount.value > 0) publish()
    }

    private fun publish() {
        _entries.value = snapshot()
    }

    private fun deriveCategory(tag: String): String {
        val root = tag.substringBefore('/').substringBefore(':').trim()
        val normalized = root.lowercase()
        return when (normalized) {
            "mpv", "exoplayer", "player", "p2p", "pip" -> "Player"
            "streams", "stream", "debrid" -> "Streams"
            "addons", "addon" -> "Addon"
            "plugins", "plugin", "pluginruntime" -> "Plugin"
            "metadata", "tmdb", "mdblist", "trakt" -> "Metadata"
            "network", "http", "datasource", "supabase" -> "Network"
            "app", "application", "deeplink", "sync", "auth", "profile" -> "App"
            else -> root.toTitleCaseOrDefault("Other")
        }
    }

    private fun String.toTitleCaseOrDefault(default: String): String {
        val value = trim()
        if (value.isEmpty()) return default
        return value.take(1).uppercase() + value.drop(1).lowercase()
    }
}

/**
 * Small Swift/Java friendly facade. Swift calls this as InAppLogBridge.shared.*
 * from MPVPlayerBridge.swift.
 */
object InAppLogBridge {
    fun debug(tag: String, message: String) = InAppLogger.debug(tag, message)
    fun info(tag: String, message: String) = InAppLogger.info(tag, message)
    fun warn(tag: String, message: String) = InAppLogger.warn(tag, message)
    fun error(tag: String, message: String) = InAppLogger.error(tag, message)

    fun mpv(platform: String, prefix: String, level: String, message: String) {
        InAppLogger.logMpv(platform = platform, prefix = prefix, level = level, message = message)
    }
}
