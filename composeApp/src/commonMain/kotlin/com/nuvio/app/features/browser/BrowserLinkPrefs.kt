package com.nuvio.app.features.browser

import com.nuvio.app.features.downloads.DownloadsSettingsStorage
import com.nuvio.app.features.webresolver.isHttpUrl
import com.nuvio.app.features.webresolver.urlHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where an http(s) link that a stream or the app wants to show is opened. */
internal enum class WebLinkTarget { NuvioBrowser, External }

/** Device-level "Open web links in" preference; the in-app browser is the default so a link never leaves the app. */
internal object WebLinkSettings {
    private const val KEY = "web_links_open_in"

    private val _state = MutableStateFlow(WebLinkTarget.NuvioBrowser)
    val state: StateFlow<WebLinkTarget> = _state.asStateFlow()
    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        _state.value = if (DownloadsSettingsStorage.loadString(KEY) == "external") WebLinkTarget.External else WebLinkTarget.NuvioBrowser
    }

    fun current(): WebLinkTarget {
        ensureLoaded()
        return _state.value
    }

    fun set(target: WebLinkTarget) {
        ensureLoaded()
        DownloadsSettingsStorage.saveString(KEY, if (target == WebLinkTarget.External) "external" else "nuvio")
        _state.value = target
    }

    /** The settings row toggles between the two choices. */
    fun cycle() = set(if (current() == WebLinkTarget.NuvioBrowser) WebLinkTarget.External else WebLinkTarget.NuvioBrowser)
}

/**
 * The one place an external stream link is routed. An http(s) link goes to the in-app browser when [target] is
 * [WebLinkTarget.NuvioBrowser]; every other scheme (nuvio://, magnet:, app links) and the "External browser"
 * choice go to [openExternal]. Returns whether the link was opened.
 */
internal fun openStreamWebLink(
    url: String,
    target: WebLinkTarget,
    openInBrowser: (String) -> Unit,
    openExternal: (String) -> Boolean,
): Boolean {
    if (target == WebLinkTarget.NuvioBrowser && isHttpUrl(url)) {
        openInBrowser(url)
        return true
    }
    return openExternal(url)
}

/** The primary button of a file row. */
internal enum class MirrorAction { Play, Download }

/** What the browser remembers about one site: the kind of file its page last handed over and what the person did with it. */
internal data class HostMemoryEntry(val kind: MirrorKind?, val action: MirrorAction?)

/** A small string store; the app's is [DownloadsSettingsStorage], a test passes a map. */
internal interface HostMemoryStore {
    fun load(key: String): String?
    fun save(key: String, value: String)
}

internal object AppHostMemoryStore : HostMemoryStore {
    override fun load(key: String): String? = DownloadsSettingsStorage.loadString(key)
    override fun save(key: String, value: String) = DownloadsSettingsStorage.saveString(key, value)
}

/**
 * Per site (the page host the person was on): the last file kind its Download button handed over ("a video inside a
 * ZIP") and the last action the person took with it. That action is the primary button next time.
 */
internal class HostFileMemory(private val store: HostMemoryStore = AppHostMemoryStore) {
    private fun key(pageUrl: String?): String? = urlHost(pageUrl)?.let { "browser_host_$it" }

    fun entry(pageUrl: String?): HostMemoryEntry? {
        val raw = store.load(key(pageUrl) ?: return null) ?: return null
        val fields = raw.split(';').mapNotNull { part -> part.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        return HostMemoryEntry(
            kind = fields["kind"]?.let { name -> MirrorKind.entries.firstOrNull { it.name == name } },
            action = fields["action"]?.let { name -> MirrorAction.entries.firstOrNull { it.name == name } },
        )
    }

    fun rememberKind(pageUrl: String?, kind: MirrorKind) = write(pageUrl) { it.copy(kind = kind) }

    fun rememberAction(pageUrl: String?, action: MirrorAction) = write(pageUrl) { it.copy(action = action) }

    private fun write(pageUrl: String?, change: (HostMemoryEntry) -> HostMemoryEntry) {
        val key = key(pageUrl) ?: return
        val next = change(entry(pageUrl) ?: HostMemoryEntry(null, null))
        store.save(key, listOfNotNull(next.kind?.let { "kind=${it.name}" }, next.action?.let { "action=${it.name}" }).joinToString(";"))
    }
}

/**
 * Which button leads for [mirror]: the remembered action when it still applies (Play only where the file can be
 * played), else Play for something playable and Download for the rest.
 */
internal fun primaryActionFor(remembered: MirrorAction?, mirror: ProbedMirror?): MirrorAction {
    val playable = mirror?.canPlay() == true
    if (remembered == MirrorAction.Download) return MirrorAction.Download
    if (remembered == MirrorAction.Play && playable) return MirrorAction.Play
    return if (playable) MirrorAction.Play else MirrorAction.Download
}
