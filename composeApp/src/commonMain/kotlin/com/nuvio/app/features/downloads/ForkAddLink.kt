package com.nuvio.app.features.downloads

import com.nuvio.app.features.browser.MirrorProbeHttp
import com.nuvio.app.features.browser.firstHttpUrlIn
import com.nuvio.app.features.browser.mirrorFileName
import com.nuvio.app.features.browser.platformMirrorProbeHttp
import com.nuvio.app.features.browser.totalSize
import com.nuvio.app.features.browser.VERIFY_BYTES
import com.nuvio.app.features.webresolver.isHttpUrl
import com.nuvio.app.features.webresolver.isLandingPageResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** What one probe of a pasted link found (fork:downloads:add-link, issue 450 item 25). */
internal sealed interface AddLinkProbe {
    /** A file: [fileName] from Content-Disposition or the URL, [sizeBytes] when the server says it. */
    data class File(val url: String, val fileName: String, val sizeBytes: Long?, val supportsRange: Boolean) : AddLinkProbe

    /** An HTML page (a file host's landing page): the in-app browser can find the file. */
    data class Page(val url: String) : AddLinkProbe

    /** No usable answer: [reason] is "HTTP 404" or "no answer". */
    data class Failed(val reason: String) : AddLinkProbe
}

/**
 * The "Add link" download of the Downloads screen: one probe for the name and size, then the normal downloader
 * ([DownloadsRepository.enqueueFromUrl] through [com.nuvio.app.features.browser.BrowserDownloadArtwork.start], so the
 * record gets its poster from the file name as every other link download does). Nothing here touches the request
 * engine: segments, resume and adaptive connections are the downloader's.
 */
internal object ForkAddLink {
    private const val PROBE_TIMEOUT_MS = 8_000L

    /** The first http(s) link in [text] (the clipboard or shared text), or null. */
    fun urlIn(text: String?): String? = firstHttpUrlIn(text)?.takeIf { isHttpUrl(it) }

    /**
     * One GET of the first bytes (Range), off the main thread. Any 2xx that is not HTML is a file, whatever its type:
     * the downloader takes any file, so a pdf or an iso is fine. A transport failure is retried once.
     */
    suspend fun probe(url: String, http: MirrorProbeHttp = platformMirrorProbeHttp, timeoutMs: Long = PROBE_TIMEOUT_MS): AddLinkProbe {
        val target = url.trim()
        if (!isHttpUrl(target)) return AddLinkProbe.Failed("not a web link")
        return withContext(Dispatchers.Default) {
            var reply = null as com.nuvio.app.features.browser.MirrorReply?
            for (attempt in 0..1) {
                reply = try {
                    withTimeout(timeoutMs) { http.request("GET", target, emptyMap(), "bytes=0-${VERIFY_BYTES - 1}", VERIFY_BYTES) }
                } catch (e: TimeoutCancellationException) {
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (reply != null) break
            }
            val got = reply ?: return@withContext AddLinkProbe.Failed("no answer")
            if (got.status !in 200..299 || got.status == 204) return@withContext AddLinkProbe.Failed("HTTP ${got.status}")
            val type = got.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            val name = mirrorFileName(got.headers["content-disposition"], got.url).ifBlank { mirrorFileName(null, target) }
            val hasDisposition = !got.headers["content-disposition"].isNullOrBlank()
            if (!hasDisposition && isLandingPageResponse(type, got.body)) return@withContext AddLinkProbe.Page(got.url)
            AddLinkProbe.File(
                url = target,
                fileName = name.ifBlank { "download" },
                sizeBytes = totalSize(got),
                supportsRange = got.status == 206 && got.headers["content-range"]?.startsWith("bytes", ignoreCase = true) == true,
            )
        }
    }
}

/**
 * Links handed to the Add link sheet from outside the Downloads screen (an Android share, the share chooser):
 * the screen takes the link once and opens the sheet on it.
 */
internal object ForkAddLinkRequests {
    private val _pending = MutableStateFlow<String?>(null)
    val pending: StateFlow<String?> = _pending.asStateFlow()

    fun offer(url: String) {
        _pending.value = url
    }

    fun consume(url: String) {
        if (_pending.value == url) _pending.value = null
    }
}

/** A link shared into the app that asks whether to open it in the browser or download it. */
internal object ForkShareLink {
    private val _pending = MutableStateFlow<String?>(null)
    val pending: StateFlow<String?> = _pending.asStateFlow()

    fun offer(url: String) {
        _pending.value = url
    }

    fun clear() {
        _pending.value = null
    }
}
