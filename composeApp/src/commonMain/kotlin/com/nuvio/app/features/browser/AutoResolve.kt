package com.nuvio.app.features.browser

import com.nuvio.app.features.webresolver.HiddenWebResolverHost
import com.nuvio.app.features.webresolver.WebResolverBrowserState
import com.nuvio.app.features.webresolver.WebResolverCapture
import com.nuvio.app.features.webresolver.WebResolverRequest
import com.nuvio.app.features.webresolver.DOM_SCAN_SCRIPT
import com.nuvio.app.features.webresolver.isBlockingChallenge
import com.nuvio.app.features.webresolver.parseDomScan
import com.nuvio.app.features.webresolver.rankCandidateUrls
import com.nuvio.app.features.webresolver.urlHost
import com.nuvio.app.features.webresolver.isHttpUrl
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume

/** At most this many controls are pressed, and the whole search ends after [AUTO_BUDGET_MS]. */
internal const val AUTO_MAX_STEPS = 3
internal const val AUTO_BUDGET_MS = 25_000L
private const val AUTO_LOAD_WAIT_MS = 8_000L
private const val AUTO_SETTLE_MS = 3_000L
private const val AUTO_POLL_MS = 500L

/** Why the automatic search gave up; the sheet words it and offers "Open in browser". */
internal enum class FindFailure { Challenge, NothingFound, TimedOut }

internal sealed interface AutoResult {
    /** Verified files, best first; [steps] controls were pressed to get them. */
    class Found(val files: List<ProbedMirror>, val pageUrl: String, val steps: Int, val clicked: List<String>) : AutoResult

    /** [pageUrl] is where the hidden page stood when the search stopped: the visible browser opens there. */
    class Failed(val reason: FindFailure, val pageUrl: String, val steps: Int) : AutoResult
}

/** A visible button or link in the top frame of the page. */
internal data class ClickControl(val index: Int, val text: String, val href: String?)

/** What the search needs from a (hidden) page; the app's is [HiddenAutoPage], a test brings its own. */
internal interface AutoPage {
    val userAgent: String?
    suspend fun scan(): String?
    suspend fun controls(): List<ClickControl>
    suspend fun click(control: ClickControl)
    suspend fun currentUrl(): String?
    suspend fun cookie(url: String): String?

    /** Downloads the view captured since the last call. */
    fun takeCaptures(): List<WebResolverCapture>
}

/** Per host: the control text that led to the file last time, tried before the generic match. */
internal class HostRecipes(private val store: HostMemoryStore = AppHostMemoryStore) {
    private fun key(url: String?) = urlHost(url)?.let { "browser_recipe_$it" }
    fun get(url: String?): String? = key(url)?.let(store::load)?.takeIf { it.isNotBlank() }
    fun save(url: String?, text: String) {
        store.save(key(url) ?: return, text)
    }
}

private val LIKELY_DOWNLOAD = Regex("download|generate|get link|continue", RegexOption.IGNORE_CASE)

/**
 * The control to press next, or null. A control whose link goes to an ad host is never chosen, nor one already
 * pressed. The remembered recipe text wins over the generic match (download, direct download, download now,
 * generate, get link, continue).
 */
internal fun chooseControl(
    controls: List<ClickControl>,
    recipe: String?,
    adBlock: AdBlockList?,
    pageUrl: String,
    clicked: Set<String>,
): ClickControl? {
    val allowed = controls.filter { control ->
        control.text.isNotBlank() && control.text.lowercase() !in clicked &&
            !(adBlock != null && control.href != null && isHttpUrl(control.href) && adBlock.shouldBlock(control.href, pageUrl))
    }
    if (recipe != null) allowed.firstOrNull { it.text.equals(recipe, ignoreCase = true) }?.let { return it }
    return allowed.firstOrNull { LIKELY_DOWNLOAD.containsMatchIn(it.text) }
}

/**
 * Finds the file behind a web page with no help from the person: the link itself, then the page's own links and the
 * downloads it triggers (strictly checked), and when there are none, one likely Download control pressed per step
 * (at most [AUTO_MAX_STEPS]) inside [budgetMs]. A bot check ends it at once as [FindFailure.Challenge].
 */
internal suspend fun autoFindDirectLink(
    startUrl: String,
    page: AutoPage,
    http: MirrorProbeHttp,
    adBlock: AdBlockList?,
    recipes: HostRecipes,
    budgetMs: Long = AUTO_BUDGET_MS,
    loadWaitMs: Long = AUTO_LOAD_WAIT_MS,
    settleMs: Long = AUTO_SETTLE_MS,
    pollMs: Long = AUTO_POLL_MS,
): AutoResult {
    var lastUrl = startUrl
    var steps = 0
    val clicked = ArrayList<String>()
    try {
        return withTimeout(budgetMs) {
            val tried = HashSet<String>()
            val captures = HashMap<String, WebResolverCapture>()

            suspend fun probe(urls: List<String>, pageUrl: String): List<ProbedMirror> =
                probeAllCandidates(
                    candidates = urls, pageHeaders = emptyMap(), pageUrl = pageUrl,
                    cookieFor = { url -> page.cookie(url) }, userAgent = page.userAgent, http = http,
                    headersFor = { url -> captures[url]?.headers },
                ).rankedFiles()

            // The link itself may already be the file.
            tried += startUrl
            probe(listOf(startUrl), startUrl).takeIf { it.isNotEmpty() }?.let { return@withTimeout AutoResult.Found(it, startUrl, 0, emptyList()) }

            for (step in 0..AUTO_MAX_STEPS) {
                val window = if (step == 0) loadWaitMs else settleMs
                var waited = 0L
                while (true) {
                    val pageUrl = page.currentUrl() ?: lastUrl
                    lastUrl = pageUrl
                    val scan = page.scan()
                    if (isBlockingChallenge(scan)) return@withTimeout AutoResult.Failed(FindFailure.Challenge, pageUrl, steps)
                    val fresh = ArrayList<String>()
                    page.takeCaptures().forEach { capture ->
                        captures[capture.url] = capture
                        if (tried.add(capture.url)) fresh += capture.url
                    }
                    fresh += rankCandidateUrls(parseDomScan(scan), pageUrl, acceptArchives = true).filter { tried.add(it) }
                    if (fresh.isNotEmpty()) {
                        val files = probe(fresh, pageUrl)
                        if (files.isNotEmpty()) return@withTimeout AutoResult.Found(files, pageUrl, steps, clicked.toList())
                    }
                    if (waited >= window) break
                    delay(pollMs)
                    waited += pollMs
                }
                if (step == AUTO_MAX_STEPS) break
                val pageUrl = page.currentUrl() ?: lastUrl
                val control = chooseControl(page.controls(), recipes.get(startUrl)?.takeIf { step == 0 }, adBlock, pageUrl, clicked.map { it.lowercase() }.toSet())
                    ?: return@withTimeout AutoResult.Failed(FindFailure.NothingFound, pageUrl, steps)
                clicked += control.text
                steps++
                page.click(control)
            }
            AutoResult.Failed(FindFailure.NothingFound, page.currentUrl() ?: lastUrl, steps)
        }.also { result ->
            // The control pressed last is the one that led to the file.
            if (result is AutoResult.Found && result.clicked.isNotEmpty()) recipes.save(startUrl, result.clicked.last())
        }
    } catch (timeout: TimeoutCancellationException) {
        return AutoResult.Failed(FindFailure.TimedOut, lastUrl, steps)
    }
}

private const val CONTROLS_SCRIPT =
    "(function(){var o=[];var els=document.querySelectorAll('a,button,input[type=button],input[type=submit],[role=button]');" +
        "for(var i=0;i<els.length;i++){var e=els[i];var r=e.getBoundingClientRect();var c=getComputedStyle(e);" +
        "if(r.width<8||r.height<8||c.display==='none'||c.visibility==='hidden'||e.disabled)continue;" +
        "var t=(e.innerText||e.value||e.getAttribute('aria-label')||'').replace(/\\s+/g,' ').trim().slice(0,80);" +
        "o.push(i+'\\t'+t+'\\t'+(e.tagName==='A'?e.href:''));}return o.join('\\n');})()"

private fun clickScript(index: Int) =
    "(function(){var e=document.querySelectorAll('a,button,input[type=button],input[type=submit],[role=button]')[$index];" +
        "if(!e)return 'no';if(e.tagName==='A')e.target='_self';e.click();return 'ok';})()"

/** [AutoPage] over the hidden web view (top frame only: the scripts never reach an iframe). */
internal class HiddenAutoPage(
    private val state: WebResolverBrowserState,
    private val captures: Channel<WebResolverCapture>,
) : AutoPage {
    override val userAgent: String? get() = state.userAgent

    private suspend fun evaluate(script: String): String? = suspendCancellableCoroutine { continuation ->
        val run = state.evaluateScript
        if (run == null) continuation.resume(null) else run(script) { if (continuation.isActive) continuation.resume(it) }
    }

    override suspend fun scan(): String? = evaluate(DOM_SCAN_SCRIPT)

    override suspend fun controls(): List<ClickControl> = evaluate(CONTROLS_SCRIPT).orEmpty().lineSequence().mapNotNull { line ->
        val parts = line.split('\t')
        val index = parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
        ClickControl(index, parts.getOrNull(1).orEmpty(), parts.getOrNull(2)?.takeIf { it.isNotBlank() })
    }.toList()

    override suspend fun click(control: ClickControl) {
        evaluate(clickScript(control.index))
    }

    override suspend fun currentUrl(): String? = state.currentUrl?.invoke()

    override suspend fun cookie(url: String): String? = suspendCancellableCoroutine { continuation ->
        val read = state.readCookieHeader
        if (read == null) continuation.resume(null) else read(url) { if (continuation.isActive) continuation.resume(it) }
    }

    override fun takeCaptures(): List<WebResolverCapture> {
        val out = ArrayList<WebResolverCapture>()
        while (true) out += captures.tryReceive().getOrNull() ?: break
        return out
    }
}

/** The app's search: a hidden web view with the ad list on, the shared cookie store, then [autoFindDirectLink]. */
internal suspend fun defaultAutoResolve(url: String): AutoResult {
    val list = bundledAdBlockList()
    val request = WebResolverRequest(url = url, acceptArchives = true, browser = true, adBlock = list.takeIf { it.size > 0 })
    return HiddenWebResolverHost.withSession(request) { state, captures ->
        autoFindDirectLink(url, HiddenAutoPage(state, captures), platformMirrorProbeHttp, list, HostRecipes())
    }
}
