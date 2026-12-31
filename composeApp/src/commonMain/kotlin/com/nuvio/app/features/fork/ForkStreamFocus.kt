package com.nuvio.app.features.fork

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Where the streams screen should land: the addon tab ([tabFilter], null is "All"), and the stream
 * [streamKey] inside it. A request made by the streams screen itself, just before it opens the player,
 * is not [armed] until that screen has left the composition, so it is applied by the screen that
 * shows when the player is left; a request made from elsewhere (Downloads) is armed at once.
 */
internal data class StreamFocusRequest(
    val videoId: String,
    val streamKey: String?,
    val addonId: String?,
    val tabFilter: String?,
    val armed: Boolean = true,
)

internal object ForkStreamFocus {
    private val _pending = MutableStateFlow<StreamFocusRequest?>(null)
    val pending: StateFlow<StreamFocusRequest?> = _pending

    fun request(request: StreamFocusRequest) {
        _pending.value = request
    }

    /** The screen that made a pending request has gone: the next one to show applies it. */
    fun arm() {
        _pending.value = _pending.value?.takeIf { !it.armed }?.copy(armed = true) ?: _pending.value
    }

    fun has(videoId: String): Boolean = _pending.value?.videoId == videoId

    fun clear(request: StreamFocusRequest? = null) {
        if (request == null || _pending.value == request) _pending.value = null
    }
}

/** A stable identity of a stream, kept on a download: its url, else infoHash and file index, else its name. */
internal object ForkStreamKeys {
    fun of(stream: StreamItem): String {
        val url = stream.url?.trim()?.takeIf { it.isNotEmpty() }
        if (url != null) return "url:$url"
        val hash = stream.p2pInfoHash
        if (hash != null) return "hash:$hash" + (stream.p2pFileIdx?.let { "#$it" } ?: "")
        return "name:${stream.streamLabel}"
    }

    /** The same text the streams list puts at the end of a card's key (StreamsScreen.streamCardRenderKey). */
    fun renderTail(stream: StreamItem): String =
        stream.url ?: stream.infoHash ?: stream.clientResolve?.infoHash ?: stream.streamLabel

    /** Streams of [groups] that [key] names, [addonId] first. */
    fun find(groups: List<AddonStreamGroup>, key: String, addonId: String?): StreamItem? {
        val ordered = groups.sortedBy { if (it.addonId == addonId) 0 else 1 }
        ordered.forEach { group -> group.streams.firstOrNull { of(it) == key }?.let { return it } }
        return null
    }
}

/** The order of the streams list's items, recorded while its content is built, so a stream's row can be found. */
internal class ForkKeyIndex {
    private val keys = ArrayList<Any?>()

    fun reset() = keys.clear()

    fun add(key: Any?) {
        keys.add(key)
    }

    /** Row of the card whose key ends in [tail]; a key that also names [addonId] wins. -1 when it is not listed. */
    fun indexFor(tail: String, addonId: String?): Int {
        var first = -1
        keys.forEachIndexed { index, key ->
            val text = key as? String ?: return@forEachIndexed
            if (!(text.endsWith(":$tail") || text.contains(":$tail:"))) return@forEachIndexed
            if (addonId != null && text.contains(":$addonId:")) return index
            if (first < 0) first = index
        }
        return first
    }
}

internal class IndexingListScope(
    private val delegate: LazyListScope,
    private val index: ForkKeyIndex,
) : LazyListScope by delegate {
    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        index.add(key)
        delegate.item(key, contentType, content)
    }

    override fun items(
        count: Int,
        key: ((index: Int) -> Any)?,
        contentType: (index: Int) -> Any?,
        itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
    ) {
        for (i in 0 until count) index.add(key?.invoke(i))
        delegate.items(count, key, contentType, itemContent)
    }
}

internal data class FocusPlan(
    /** Wait for more groups to arrive before doing anything. */
    val waiting: Boolean,
    /** The tab to show; applied when it differs from the current one. */
    val tab: String?,
    val selectTab: Boolean,
    val target: StreamItem?,
    /** Nothing more to do after this step (found, or nothing to find). */
    val finished: Boolean,
)

/** What to do now for [request] given the streams loaded so far. Pure, so a test can run it. */
internal fun planFocus(
    request: StreamFocusRequest,
    groups: List<AddonStreamGroup>,
    selectedFilter: String?,
    anyLoading: Boolean,
): FocusPlan {
    val wantedTab = request.tabFilter
    val tabListed = wantedTab == null || groups.any { it.addonId == wantedTab }
    if (!tabListed && anyLoading) return FocusPlan(waiting = true, tab = null, selectTab = false, target = null, finished = false)
    val tab = if (tabListed) wantedTab else null
    val target = request.streamKey?.let { ForkStreamKeys.find(groups, it, request.addonId ?: tab) }
    if (target == null && anyLoading && request.streamKey != null) {
        return FocusPlan(waiting = true, tab = tab, selectTab = tab != selectedFilter, target = null, finished = false)
    }
    return FocusPlan(
        waiting = false,
        tab = tab,
        selectTab = tab != selectedFilter,
        target = target,
        finished = true,
    )
}
