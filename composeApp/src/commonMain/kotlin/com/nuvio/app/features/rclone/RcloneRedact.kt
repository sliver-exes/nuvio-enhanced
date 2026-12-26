package com.nuvio.app.features.rclone

import com.nuvio.app.core.logging.InAppLogger

/**
 * Nothing about a cloud account may reach a log line: tokens, passwords, the text of rclone.conf, or a signed
 * download URL. Everything that is logged or shown as an error from the rclone code goes through [redact] first.
 * The rules are deliberately blunt (a false positive costs a few characters of a log line, a miss leaks a login).
 */
internal object RcloneRedact {
    const val HIDDEN = "<hidden>"
    const val CONFIG_HIDDEN = "<rclone config text hidden>"
    private const val MAX_CHARS = 500

    private val sectionLine = Regex("""^\s*\[[^\]\r\n]+]\s*$""")
    private val assignmentLine = Regex("""^\s*[A-Za-z_][\w.-]*\s*=\s*\S""")
    private val encryptedConfig = Regex("""RCLONE_ENCRYPT_V\d+:[\s\S]*""")
    private val urlQuery = Regex("""(https?://[^\s"'<>?#]+)[?#][^\s"'<>]*""", RegexOption.IGNORE_CASE)
    private val urlUserInfo = Regex("""(\b[a-z][a-z0-9+.-]*://)[^/\s@"']+@""", RegexOption.IGNORE_CASE)
    private val authHeader = Regex("""\b((?:proxy-)?authorization)\s*[:=]\s*[^\r\n"']+""", RegexOption.IGNORE_CASE)
    private val bearerOrBasic = Regex("""\b(Basic|Bearer)\s+[A-Za-z0-9+/=._~-]{6,}""", RegexOption.IGNORE_CASE)
    private val jsonSecret = Regex(
        """("(?:[A-Za-z0-9_]*(?:token|pass|secret|key|user|auth|pwd|credential|sig)[A-Za-z0-9_]*)"\s*:\s*)"(?:[^"\\]|\\.)*"""",
        RegexOption.IGNORE_CASE,
    )
    private val assignedSecret = Regex(
        """\b([A-Za-z0-9_]*(?:token|pass|secret|key|user|auth|pwd|credential|sig)[A-Za-z0-9_]*)(\s*[=:]\s*)("[^"]*"|'[^']*'|[^\s,;&"']+)""",
        RegexOption.IGNORE_CASE,
    )
    private val opaqueBlob = Regex("""[A-Za-z0-9+/_-]{32,}={0,2}""")

    fun redact(text: String): String {
        if (text.isEmpty()) return text
        if (looksLikeConfig(text)) return CONFIG_HIDDEN
        var out = text
        out = out.replace(encryptedConfig, CONFIG_HIDDEN)
        out = out.replace(urlQuery) { it.groupValues[1] + "?…" }
        out = out.replace(urlUserInfo) { it.groupValues[1] + HIDDEN + "@" }
        out = out.replace(authHeader) { it.groupValues[1] + ": " + HIDDEN }
        out = out.replace(bearerOrBasic) { it.groupValues[1] + " " + HIDDEN }
        out = out.replace(jsonSecret) { it.groupValues[1] + "\"" + HIDDEN + "\"" }
        out = out.replace(assignedSecret) { it.groupValues[1] + it.groupValues[2] + HIDDEN }
        out = out.replace(opaqueBlob, HIDDEN)
        return if (out.length <= MAX_CHARS) out else out.take(MAX_CHARS) + "…"
    }

    /** A section header with settings under it, or several "key = value" lines: the shape of an rclone.conf. */
    fun looksLikeConfig(text: String): Boolean {
        if (text.indexOf('=') < 0) return false
        val lines = text.lines()
        val assignments = lines.count { assignmentLine.containsMatchIn(it) }
        val sections = lines.count { sectionLine.matches(it) }
        return (sections >= 1 && assignments >= 1) || assignments >= 3
    }
}

/** The rclone code's log: redacted, then into the in-app log (memory, plus the diagnostics sink's filtered subset). */
internal object RcloneLog {
    private const val TAG = "Rclone"

    fun info(message: String) = InAppLogger.info(TAG, RcloneRedact.redact(message))

    fun warn(message: String) = InAppLogger.warn(TAG, RcloneRedact.redact(message))
}
