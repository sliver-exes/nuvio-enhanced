@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import com.nuvio.app.features.downloads.SeekCaches
import com.nuvio.app.features.downloads.observePlayerResponse
import com.nuvio.app.features.downloads.responseSupportsRanges

/**
 * Whether the first HTTP response says the server cannot serve byte ranges. Headers are matched
 * case-insensitively; an empty map (local files, sources that report nothing) is never "no range".
 */
internal fun isNoRangeHttpResponse(uri: Uri, responseHeaders: Map<String, List<String>>): Boolean {
    if (!isReportingHttpResponse(uri, responseHeaders)) return false
    return !responseSupportsRanges(statusCode = 200, acceptRanges = responseHeaders.header("Accept-Ranges"), contentRange = responseHeaders.header("Content-Range"))
}

private fun isReportingHttpResponse(uri: Uri, responseHeaders: Map<String, List<String>>) =
    (uri.scheme == "http" || uri.scheme == "https") && responseHeaders.isNotEmpty()

private fun Map<String, List<String>>.header(name: String) =
    entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

/**
 * Picks [noRange] for a source whose server cannot serve ranges, [rangeCapable] otherwise.
 *
 * Without range support every seek re-reads the file from byte 0, so a Matroska file with its Cues at
 * the end makes the player pull the whole file before it starts. [noRange] is built with
 * `FLAG_DISABLE_SEEK_FOR_CUES`, which plays such a file straight through (the same rule FFmpeg's
 * http.c applies by marking a stream without Accept-Ranges as non-seekable). It is not set for
 * range-capable servers, where seeking to the Cues is cheap and gives a seekable stream.
 *
 * A source read from a seek cache that is still filling is local, so it shows no headers, but its Cues
 * are as far away as the server's: it takes [noRange] too until the cache is complete.
 */
internal class NoRangeAwareExtractorsFactory(
    private val rangeCapable: ExtractorsFactory,
    noRange: () -> ExtractorsFactory,
) : ExtractorsFactory {
    private val noRange by lazy(noRange)

    override fun createExtractors(): Array<Extractor> = rangeCapable.createExtractors()

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        if (isReportingHttpResponse(uri, responseHeaders)) {
            observePlayerResponse(uri.toString(), responseHeaders.header("Accept-Ranges"), responseHeaders.header("Content-Range"))
        }
        return (if (isNoRangeHttpResponse(uri, responseHeaders) || SeekCaches.isGrowing(uri.toString())) noRange else rangeCapable)
            .createExtractors(uri, responseHeaders)
    }
}
