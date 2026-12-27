package com.nuvio.app.features.rclone

import com.nuvio.app.features.library.LibraryClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What the Cloud settings show for a remote. [Unknown] until an index run or a playback start has reported. */
internal enum class RemoteHealthKind { Unknown, Ok, AuthExpired, Unreachable, Error }

/** [detail] is a cleaned excerpt of rclone's own error text (see [RcloneHealthLogic.clean]); null when [kind] is Ok or Unknown. */
internal data class RemoteHealth(val kind: RemoteHealthKind, val atMs: Long, val detail: String? = null)

/** Pure parts of the remote health: sorting an error into a kind, and keeping secrets out of what is shown. */
internal object RcloneHealthLogic {
    private const val DETAIL_MAX = 120

    // Only wording that says the sign-in itself is dead. A bare "token" or "oauth" is not here: rclone words a failed
    // token refresh over a bad network as "couldn't fetch token: ... dial tcp ... i/o timeout"
    // (lib/oauthutil/oauthutil.go:377), which is an unreachable server, not an expired sign-in.
    private val authHints = listOf(
        "unauthorized", "unauthorised", "invalid_grant", "invalid_client", "unauthorized_client", "token expired",
        "refresh token", "config reconnect", "expired_access_token", "invalid_access_token", "authentication failed",
        "auth failed", "login failed",
    )
    // HTTP codes only as whole numbers, so an id or a size that contains 401 is not an auth error.
    private val authCodes = Regex("""\b401\b""")

    // A 403 or "permission denied" on its own says this folder or account may not read something, not that the
    // sign-in is dead (one folder of a remote can be forbidden while the rest lists). Only with auth wording above
    // does it count as an expired sign-in; otherwise it is an Error whose detail starts with [ACCESS_DENIED].
    private val deniedHints = listOf("access denied", "permission denied", "forbidden", "insufficient permission")
    private val deniedCodes = Regex("""\b403\b""")
    private val rateLimitHints = listOf("ratelimit", "rate limit", "rate_limit", "too many requests", "quota")
    const val ACCESS_DENIED = "Access denied"
    private val networkHints = listOf(
        "did not answer", "timeout", "timed out", "connection refused", "connection reset", "no such host",
        "no route to host", "network is unreachable", "dial tcp", "i/o timeout", "tls handshake", "unexpected eof",
    )
    private val networkCodes = Regex("""\b50[234]\b""")

    /** 403 or permission wording, and not a rate limit (Drive words those as a 403 too). */
    fun isAccessDenied(message: String?): Boolean {
        val text = message.orEmpty().lowercase()
        if (rateLimitHints.any { it in text }) return false
        return deniedHints.any { it in text } || deniedCodes.containsMatchIn(text)
    }

    fun classify(message: String?): RemoteHealthKind {
        val text = message.orEmpty().lowercase()
        return when {
            authHints.any { it in text } || authCodes.containsMatchIn(text) -> RemoteHealthKind.AuthExpired
            networkHints.any { it in text } || networkCodes.containsMatchIn(text) || text.endsWith("eof") -> RemoteHealthKind.Unreachable
            else -> RemoteHealthKind.Error
        }
    }

    /** What a run reports when the remote's root listing came back with nothing at all (not merely no videos). */
    const val EMPTY_INDEX = "This remote looks empty: check its folder and, for a crypt remote, its passwords"

    // key=value or key: value pairs that carry secrets, bearer tokens, and the query part of URLs.
    private val secretPair = Regex("""(?i)\b(pass(?:word)?|pwd|secret|token|access_token|refresh_token|client_secret|key|authorization|sig|signature)\b\s*[=:]\s*("[^"]*"|'[^']*'|\S+)""")
    private val bearer = Regex("""(?i)\b(bearer|basic)\s+[A-Za-z0-9._~+/=-]+""")
    private val urlQuery = Regex("""\?[^\s"']+""")
    private val urlUser = Regex("""(?i)(https?|ftp|sftp)://[^/\s:@]+:[^/\s@]+@""")

    /** The first line of [message] with secrets blanked and cut to a short excerpt. Never the raw text. */
    fun clean(message: String?): String? {
        val line = message.orEmpty().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        val safe = line
            .replace(urlUser) { "${it.groupValues[1]}://" }
            .replace(urlQuery, "")
            .replace(bearer) { "${it.groupValues[1]} ***" }
            .replace(secretPair) { "${it.groupValues[1]}=***" }
        return if (safe.length <= DETAIL_MAX) safe else safe.take(DETAIL_MAX - 1) + "…"
    }

    fun failure(message: String?, atMs: Long): RemoteHealth {
        val kind = classify(message)
        val detail = clean(message)
        if (kind == RemoteHealthKind.Error && isAccessDenied(message)) {
            val text = if (detail.isNullOrEmpty()) ACCESS_DENIED else "$ACCESS_DENIED: $detail"
            return RemoteHealth(kind, atMs, if (text.length <= DETAIL_MAX) text else text.take(DETAIL_MAX - 1) + "…")
        }
        return RemoteHealth(kind, atMs, detail)
    }

    fun ok(atMs: Long): RemoteHealth = RemoteHealth(RemoteHealthKind.Ok, atMs)
}

/**
 * Last known state per remote, kept in memory. It is fed by what indexing and playback already do (one call each, no
 * polling of its own), so a remote shows Unknown until one of them has run in this session.
 */
internal object RcloneHealth {
    private val _state = MutableStateFlow<Map<String, RemoteHealth>>(emptyMap())
    val state: StateFlow<Map<String, RemoteHealth>> = _state.asStateFlow()

    fun recordOk(remote: String) {
        _state.update { it + (remote to RcloneHealthLogic.ok(LibraryClock.nowEpochMs())) }
    }

    fun recordFailure(remote: String, error: Throwable) {
        _state.update { it + (remote to RcloneHealthLogic.failure(error.message, LibraryClock.nowEpochMs())) }
    }

    /** A run of [remote] is starting: the last run's verdict no longer describes it. */
    fun clear(remote: String) {
        _state.update { if (remote in it) it - remote else it }
    }

    /** Records Ok unless the remote already shows it, so a long run does not rewrite the state on every page. */
    fun confirmOk(remote: String) {
        if (_state.value[remote]?.kind != RemoteHealthKind.Ok) recordOk(remote)
    }

    fun forget() {
        _state.value = emptyMap()
    }
}
