package com.nuvio.app.features.downloads

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.net.SocketException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException

/** The body ended before the length the server promised; the connection was cut, so the rest can be asked for again. */
internal class DownloadTruncatedException(message: String) : IOException(message)

/**
 * Whether [error] is a lost, reset or timed-out connection (or a missing network): something a later try
 * from the same byte can cure. HTTP statuses, "not media", a full disk and a bad certificate are not.
 */
internal fun isNetworkDrop(error: Throwable): Boolean {
    var cause: Throwable? = error
    var depth = 0
    while (cause != null && depth++ < 8) {
        when (cause) {
            is DownloadHttpException, is DownloadNotMediaException, is DownloadStorageFullException -> return false
            is CertificateException -> return false
            is DownloadTruncatedException, is SocketException, is UnknownHostException, is EOFException,
            is InterruptedIOException -> return true
            // OkHttp's "Too many follow-up requests" is a redirect loop, which retrying cannot cure.
            is ProtocolException -> if (cause.message.orEmpty().contains("unexpected end of stream")) return true
            is SSLException -> if (cause.cause == null) return true
        }
        cause = cause.cause
    }
    return false
}
