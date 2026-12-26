package com.nuvio.app.features.rclone

/** The call is not on the read-only allowlist, or its parameters are not allowed. Nothing reached rclone. */
internal class RcloneRejectedException(val method: String, reason: String) :
    IllegalArgumentException("rclone call $method rejected: $reason")

/**
 * rclone answered with an error. The message is rclone's own "error" text only: its reply also echoes the
 * request, which for serve/start holds the server password.
 */
internal class RcloneRpcException(val method: String, val status: Int, detail: String) :
    Exception("rclone $method failed ($status): $detail")

/** A call did not answer in time. The native call may still be running; the caller has moved on. */
internal class RcloneTimeoutException(val method: String, val timeoutMs: Long) :
    Exception("rclone $method did not answer in ${timeoutMs / 1000} s")
