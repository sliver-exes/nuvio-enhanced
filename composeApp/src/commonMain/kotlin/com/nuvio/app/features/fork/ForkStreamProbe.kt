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
import androidx.compose.runtime.rememberUpdatedState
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
import com.nuvio.app.features.downloads.BROWSER_USER_AGENT
import com.nuvio.app.features.downloads.isHostRefusalStatus
import com.nuvio.app.features.downloads.refusalBackoffMillis
import com.nuvio.app.features.player.sanitizePlaybackHeaders
import com.nuvio.app.core.ui.NuvioToastController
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
import nuvio.composeapp.generated.resources.streams_tag_blocked
import nuvio.composeapp.generated.resources.streams_tag_gone
import nuvio.composeapp.generated.resources.streams_tag_unplayable
import nuvio.composeapp.generated.resources.streams_probe_warn_blocked
import nuvio.composeapp.generated.resources.streams_probe_warn_gone
import nuvio.composeapp.generated.resources.streams_probe_warn_other
import nuvio.composeapp.generated.resources.streams_probe_play_anyway
import org.jetbrains.compose.resources.getString
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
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

private const val STREAM_PROBE_TIMEOUT_MS = 15_000L

/** The player's second User-Agent, asked when a host refuses a browser one (PlayerPlaybackNetworking.FALLBACK_USER_AGENT). */
internal const val STREAM_PROBE_FALLBACK_UA = "NuvioPlayer/1.0"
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

/**
 * Pure: the verdict on one reply. 2xx with a file signature is a file, 2xx text is a page. Dead (with its code) only for
 * an answer playback cannot get past: 401/403 (already asked again the way the player and the downloader do), 404, 410
 * and the other plain client errors. 429, 408, 425, 416 and 5xx are passing states the player retries: no verdict.
 */
internal fun classifyStreamProbe(reply: MirrorReply?): StreamLinkProbe {
    if (reply == null) return StreamLinkProbe(null, StreamLinkKind.Unknown)
    val status = reply.status
    if (status in INCONCLUSIVE_ERRORS || status >= 500) return StreamLinkProbe(status, StreamLinkKind.Unknown)
    if (status >= 400) return StreamLinkProbe(status, StreamLinkKind.Dead)
    if (status !in 200..299 || status == 204) return StreamLinkProbe(status, StreamLinkKind.Unknown)
    val type = reply.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    return when {
        signatureKind(reply.body) != null -> StreamLinkProbe(status, StreamLinkKind.File)
        isPageReply(type, reply.body) -> StreamLinkProbe(status, StreamLinkKind.Page)
        else -> StreamLinkProbe(status, StreamLinkKind.Unknown)
    }
}

private val INCONCLUSIVE_ERRORS = setOf(408, 416, 425, 429)

/**
 * The requests one probe may make, in order, each with the wait before it: exactly what playback sends (the link's own
 * headers with [sanitizePlaybackHeaders], a browser User-Agent when it has none), then, like the player, the same with the
 * fallback User-Agent when the first was a browser one, then, like the downloader, the first request again after the
 * first refusal backoff. Only a refusal (401/403/429) moves on to the next; any other answer ends the probe.
 */
internal fun streamProbeAttempts(proxyHeaders: Map<String, String>?): List<Pair<Map<String, String>, Long>> {
    val base = sanitizePlaybackHeaders(proxyHeaders)
    val agentKey = base.keys.firstOrNull { it.equals("User-Agent", ignoreCase = true) }
    val primary = if (agentKey != null) base else base + ("User-Agent" to BROWSER_USER_AGENT)
    val agent = primary.entries.first { it.key.equals("User-Agent", ignoreCase = true) }.value
    return buildList {
        add(primary to 0L)
        if (agent.trim().startsWith("Mozilla/", ignoreCase = true)) {
            add(primary.filterKeys { !it.equals("User-Agent", ignoreCase = true) }.plus("User-Agent" to STREAM_PROBE_FALLBACK_UA) to 0L)
        }
        add(primary to refusalBackoffMillis(1))
    }
}

/**
 * Probes [stream]'s link with the request playback sends (a Range GET with the link's own headers and the player's
 * User-Agent rules), asking again after a refusal the way the player and the downloader do. Null when it is not worth
 * a look. A timeout, a network error or a passing state gives no verdict.
 */
internal suspend fun probeStreamLink(stream: StreamItem, http: MirrorProbeHttp = platformMirrorProbeHttp): StreamLinkProbe? {
    if (!isProbeableStreamLink(stream)) return null
    val url = checkNotNull(stream.url).trim()
    val reply = try {
        withTimeout(STREAM_PROBE_TIMEOUT_MS) {
            var last: MirrorReply? = null
            for ((headers, wait) in streamProbeAttempts(stream.behaviorHints.proxyHeaders?.request)) {
                if (wait > 0L) delay(wait)
                last = http.request("GET", url, headers, "bytes=0-${STREAM_PROBE_BYTES - 1}", STREAM_PROBE_BYTES)
                if (last == null || !isHostRefusalStatus(last.status)) break
            }
            last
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
    private val warned = HashSet<String>()

    /** True once for a link: the first tap on a tagged card warns, the next one plays. */
    fun firstWarning(url: String): Boolean = synchronized(lock) {
        if (warned.size >= STREAM_PROBE_CACHE_MAX) warned.clear()
        warned.add(url)
    }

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
     * The live download text of a stream card ("Downloading 42%", "Failed"), inside its name row. It is derived per row,
     * so a tick recomposes only a row whose text changed.
     */
    @Composable
    fun Tags(stream: StreamItem, modifier: Modifier = Modifier) {
        val badge = LocalForkDownloadBadge.current
        val liveText by remember(stream, badge) { derivedStateOf { badge?.textFor(stream) } }
        val download = liveText ?: return
        Row(modifier = modifier.padding(start = NuvioTokens.Space.s8)) { ForkTag(download) }
    }

    /**
     * The probe chips of a card, drawn in its top-right corner ([modifier] places them): "Page" for a web page, and for a
     * link playback cannot get past a plain word ("Blocked", "Gone", "Can't play") with the code in the chip when it
     * fits. The probe starts only when the card is composed (a visible row) and stays for 400 ms, so a fast scroll probes
     * nothing. Nothing is hidden: a tagged link is marked, never dropped.
     */
    @Composable
    fun CornerTags(stream: StreamItem, modifier: Modifier = Modifier) {
        val url = stream.url?.trim()
        val probe by produceState<StreamLinkProbe?>(initialValue = url?.let(scheduler::cached), stream.url) {
            if (value != null || url == null || !isProbeableStreamLink(stream)) return@produceState
            delay(STREAM_PROBE_DEBOUNCE_MS)
            value = scheduler.probe(stream)
        }
        val tags = streamTags(stream.isPageByShape(), probe)
        if (tags.isEmpty()) return
        Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
            val pageText = stringResource(Res.string.streams_tag_page)
            val blockedText = stringResource(Res.string.streams_tag_blocked)
            val goneText = stringResource(Res.string.streams_tag_gone)
            val unplayableText = stringResource(Res.string.streams_tag_unplayable)
            tags.forEach { tag ->
                val text = when (tag) {
                    is StreamTag.Page -> pageText
                    is StreamTag.Status -> {
                        val word = when (streamTagWord(tag.code)) {
                            StreamTagWord.Blocked -> blockedText
                            StreamTagWord.Gone -> goneText
                            StreamTagWord.Unplayable -> unplayableText
                        }
                        "$word · ${tag.code}"
                    }
                }
                ForkTag(text)
            }
        }
    }

    /**
     * Wraps a card's tap: a card the probe really tagged shows one small toast ("This link is blocked by the server, it
     * may not play", with "Play anyway") on the first tap; the toast action, or a second tap, plays. An untagged card
     * plays as before, at once.
     */
    @Composable
    fun guardedClick(stream: StreamItem, onClick: () -> Unit): () -> Unit {
        val scope = rememberCoroutineScope()
        val current by rememberUpdatedState(onClick)
        return remember(stream) {
            {
                val url = stream.url?.trim()
                val status = url?.let(scheduler::cached)?.takeIf { it.kind == StreamLinkKind.Dead }?.httpStatus
                if (url == null || status == null || !scheduler.firstWarning(url)) {
                    current()
                } else {
                    scope.launch {
                        val message = getString(
                            when (streamTagWord(status)) {
                                StreamTagWord.Blocked -> Res.string.streams_probe_warn_blocked
                                StreamTagWord.Gone -> Res.string.streams_probe_warn_gone
                                StreamTagWord.Unplayable -> Res.string.streams_probe_warn_other
                            },
                        )
                        NuvioToastController.show(
                            message = message,
                            durationMillis = 6_000L,
                            actionLabel = getString(Res.string.streams_probe_play_anyway),
                            onAction = { current() },
                        )
                    }
                }
            }
        }
    }
}

internal enum class StreamTagWord { Blocked, Gone, Unplayable }

/** Pure: the plain word for an error code: 401/403 Blocked, 404/410 Gone, any other real failure Can't play. */
internal fun streamTagWord(code: Int): StreamTagWord = when (code) {
    401, 403 -> StreamTagWord.Blocked
    404, 410 -> StreamTagWord.Gone
    else -> StreamTagWord.Unplayable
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
