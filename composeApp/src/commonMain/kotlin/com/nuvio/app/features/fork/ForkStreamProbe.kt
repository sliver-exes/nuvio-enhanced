package com.nuvio.app.features.fork

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import com.nuvio.app.core.ui.NuvioTokens
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.streams.StreamBadgeChipDefaults
import com.nuvio.app.features.streams.StreamBadgeChipSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import com.nuvio.app.features.browser.MirrorProbeHttp
import com.nuvio.app.features.browser.MirrorReply
import com.nuvio.app.features.browser.isPageReply
import com.nuvio.app.features.browser.platformMirrorProbeHttp
import com.nuvio.app.features.browser.signatureKind
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.webresolver.isHttpUrl
import com.nuvio.app.features.webresolver.isLoopbackUrl
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.streams_tag_page
import org.jetbrains.compose.resources.stringResource

/** What a cheap look at a stream's direct link found. The three FILE / PAGE / DEAD outcomes of MirrorProbe, plus "no answer". */
internal enum class StreamLinkKind { File, Page, Dead, Unknown }

internal data class StreamLinkProbe(
    /** The HTTP status the server answered, null when nothing answered. */
    val httpStatus: Int?,
    val kind: StreamLinkKind,
)

/** The tiny Range read of a stream link: enough bytes for a file signature (MPEG-TS needs 197). */
internal const val STREAM_PROBE_BYTES = 2048

/** Links probed at once, from a list of many rows. */
internal const val STREAM_PROBE_CONCURRENCY = 2

private const val STREAM_PROBE_TIMEOUT_MS = 5_000L
private const val STREAM_PROBE_DEBOUNCE_MS = 400L
private const val STREAM_PROBE_TTL_MS = 10 * 60_000L
private const val STREAM_PROBE_CACHE_MAX = 400

/** Path segments of an addon's own endpoints: asking one of these resolves (and may burn) a debrid link. */
private val RESOLVE_SEGMENTS = setOf("resolve", "playback", "redirect", "redirect-stream", "resolver", "play", "getstream")

/**
 * True for a link worth a look: a plain http(s) link the addon returned as it is. Never an addon's resolve or
 * playback endpoint, a torrent, a debrid or usenet stream, a stream that needs server preparation, or a loopback address.
 */
internal fun isProbeableStreamLink(stream: StreamItem): Boolean {
    val url = stream.url?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    if (!isHttpUrl(url) || isLoopbackUrl(url)) return false
    if (stream.clientResolve != null || stream.debridResolved || stream.isUsenet || stream.needsServerPreparation) return false
    if (!stream.infoHash.isNullOrBlank()) return false
    val path = url.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#')
    if (path.lowercase().split('/').any { it in RESOLVE_SEGMENTS }) return false
    return true
}

/** A stream that is a web page by its own shape: only an external address, nothing to play. */
internal fun StreamItem.isPageByShape(): Boolean = shouldOpenExternally

/** Pure: the verdict on one reply. 2xx with a file signature is a file, 2xx text is a page, 4xx/5xx is dead (with its code). */
internal fun classifyStreamProbe(reply: MirrorReply?): StreamLinkProbe {
    if (reply == null) return StreamLinkProbe(null, StreamLinkKind.Unknown)
    val status = reply.status
    if (status == 416) return StreamLinkProbe(status, StreamLinkKind.Unknown)
    if (status >= 400) return StreamLinkProbe(status, StreamLinkKind.Dead)
    if (status !in 200..299 || status == 204) return StreamLinkProbe(status, StreamLinkKind.Unknown)
    val type = reply.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    return when {
        signatureKind(reply.body) != null -> StreamLinkProbe(status, StreamLinkKind.File)
        isPageReply(type, reply.body) -> StreamLinkProbe(status, StreamLinkKind.Page)
        else -> StreamLinkProbe(status, StreamLinkKind.Unknown)
    }
}

/** Probes [stream]'s link once with a tiny Range GET, with the stream's own request headers. Null when it is not worth a look. */
internal suspend fun probeStreamLink(stream: StreamItem, http: MirrorProbeHttp = platformMirrorProbeHttp): StreamLinkProbe? {
    if (!isProbeableStreamLink(stream)) return null
    val headers = stream.behaviorHints.proxyHeaders?.request.orEmpty()
    val reply = try {
        withTimeout(STREAM_PROBE_TIMEOUT_MS) {
            http.request("GET", checkNotNull(stream.url).trim(), headers, "bytes=0-${STREAM_PROBE_BYTES - 1}", STREAM_PROBE_BYTES)
        }
    } catch (timeout: TimeoutCancellationException) {
        null
    }
    return classifyStreamProbe(reply)
}

/** Shared by every row: a small cache, and at most [STREAM_PROBE_CONCURRENCY] requests in flight. */
internal class StreamProbeScheduler(
    private val now: () -> Long,
    private val http: () -> MirrorProbeHttp = { platformMirrorProbeHttp },
    concurrency: Int = STREAM_PROBE_CONCURRENCY,
) {
    private val gate = Semaphore(concurrency)
    private val lock = SynchronizedObject()
    private val cache = LinkedHashMap<String, Pair<Long, StreamLinkProbe>>()

    fun cached(url: String): StreamLinkProbe? = synchronized(lock) {
        val hit = cache[url] ?: return@synchronized null
        if (now() - hit.first > STREAM_PROBE_TTL_MS) {
            cache.remove(url)
            null
        } else hit.second
    }

    suspend fun probe(stream: StreamItem): StreamLinkProbe? {
        val url = stream.url?.trim() ?: return null
        cached(url)?.let { return it }
        if (!isProbeableStreamLink(stream)) return null
        val result = try {
            gate.withPermit { probeStreamLink(stream, http()) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            null
        } ?: return null
        synchronized(lock) {
            if (cache.size >= STREAM_PROBE_CACHE_MAX) cache.remove(cache.keys.first())
            cache[url] = now() to result
        }
        return result
    }
}

/** The live download figures of the streams screen's title; the holder is stable, rows read their own text from it. */
internal val LocalForkDownloadBadge = staticCompositionLocalOf<DownloadBadgeSource?> { null }

internal object ForkStreamProbeHooks {
    private val scheduler = StreamProbeScheduler(now = { com.nuvio.app.features.downloads.DownloadsClock.nowEpochMs() })

    /**
     * The tags of a stream card, inside its name row: the live download ("Downloading 42%", "Failed"), "Page" for a web
     * page, the HTTP status ("403") for a link that answered with an error. The probe starts only when the card is
     * composed (a visible row) and stays for 400 ms, so a fast scroll probes nothing. Nothing is hidden: a link that
     * answers badly is tagged, never dropped. The download text is derived per row, so a tick recomposes only a row
     * whose text changed.
     */
    @Composable
    fun Tags(stream: StreamItem, modifier: Modifier = Modifier) {
        val url = stream.url?.trim()
        val probe by produceState<StreamLinkProbe?>(initialValue = url?.let(scheduler::cached), stream.url) {
            if (value != null || url == null || !isProbeableStreamLink(stream)) return@produceState
            delay(STREAM_PROBE_DEBOUNCE_MS)
            value = scheduler.probe(stream)
        }
        val badge = LocalForkDownloadBadge.current
        val liveText by remember(stream, badge) { derivedStateOf { badge?.textFor(stream) } }
        val tags = streamTags(stream.isPageByShape(), probe)
        val download = liveText
        if (tags.isEmpty() && download == null) return
        Row(
            modifier = modifier.padding(start = NuvioTokens.Space.s8),
            horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
        ) {
            if (download != null) ForkTag(download)
            tags.forEach { tag ->
                ForkTag(
                    when (tag) {
                        is StreamTag.Page -> stringResource(Res.string.streams_tag_page)
                        is StreamTag.Status -> tag.code.toString()
                    },
                )
            }
        }
    }
}

/**
 * The one tag look of the fork's additions: the stream list's own label pill (same colours, radius and type as the
 * source and size tags), but it grows with the font, cuts a long text with an ellipsis and is capped in width.
 */
@Composable
internal fun ForkTag(text: String, modifier: Modifier = Modifier) {
    val shape = StreamBadgeChipDefaults.shape
    Box(
        modifier = modifier
            .widthIn(max = FORK_TAG_MAX_WIDTH)
            .heightIn(min = StreamBadgeChipSize.STREAM.containerHeight)
            .clip(shape)
            .background(MaterialTheme.nuvio.colors.surfacePopover)
            .padding(horizontal = StreamBadgeChipDefaults.fileSizeHorizontalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = StreamBadgeChipDefaults.fileSizeFontSize,
                lineHeight = StreamBadgeChipDefaults.fileSizeLineHeight,
                fontWeight = FontWeight.Bold,
                letterSpacing = StreamBadgeChipDefaults.fileSizeLetterSpacing,
            ),
            color = MaterialTheme.nuvio.colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val FORK_TAG_MAX_WIDTH = 160.dp

internal sealed interface StreamTag {
    data object Page : StreamTag
    data class Status(val code: Int) : StreamTag
}

/** Pure: the tags a card shows. "Page" when the stream is a page by shape or its link answered with a page; the code of an error. */
internal fun streamTags(pageByShape: Boolean, probe: StreamLinkProbe?): List<StreamTag> = buildList {
    if (pageByShape || probe?.kind == StreamLinkKind.Page) add(StreamTag.Page)
    if (probe?.kind == StreamLinkKind.Dead && probe.httpStatus != null) add(StreamTag.Status(probe.httpStatus))
}
