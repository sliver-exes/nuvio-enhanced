package com.nuvio.app.features.webresolver

import com.nuvio.app.features.browser.AdBlockList
import com.nuvio.app.features.browser.IOS_MAX_CONTENT_RULES
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.WebKit.WKContentRuleList
import platform.WebKit.WKContentRuleListStore
import platform.WebKit.WKWebViewConfiguration

private const val RULE_ID_PREFIX = "nuvio-adblock-"

/**
 * The compiled ad rule lists of the browser's web views (fork:browser:adblock-lists). All state is touched on the main
 * thread only. The list's hash and JSON are built off it. A list compiles at most once per content: the result (or the
 * failure) is remembered for the session, web views that open while it compiles wait for the same compile, and a list
 * WebKit refuses, or one above WebKit's rule limit, falls back to its smaller core (the AdAway list) instead of being
 * retried for every web view.
 */
internal object ForkIosAdRules {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val compiled = HashMap<String, WKContentRuleList>()
    private val failed = HashSet<String>()
    private val waiting = HashMap<String, MutableList<(WKContentRuleList?) -> Unit>>()

    /**
     * Adds the rules of [list] to [configuration]. [onReady] runs once: as soon as the store has answered (a missing list
     * compiles in the background, so the first page does not wait for it) or at once when nothing can be compiled.
     */
    fun install(configuration: WKWebViewConfiguration, list: AdBlockList, onReady: () -> Unit) {
        var ready = false
        val ok = { if (!ready) { ready = true; onReady() } }
        obtain(list, whenNotInStore = ok) { rules ->
            if (rules != null) configuration.userContentController.addContentRuleList(rules)
            ok()
        }
    }

    private fun obtain(list: AdBlockList, whenNotInStore: () -> Unit, done: (WKContentRuleList?) -> Unit) {
        val core = list.core
        if (list.contentRuleCount() > IOS_MAX_CONTENT_RULES) {
            // More rules than WebKit accepts in one list: the core list stands in, the full one is never compiled.
            if (core != null) obtain(core, whenNotInStore, done) else { whenNotInStore(); done(null) }
            return
        }
        scope.launch {
            val id = RULE_ID_PREFIX + list.hash // sorts and joins the hosts once; memoized in the list
            withContext(Dispatchers.Main) { step(list, id, whenNotInStore, done) }
        }
    }

    private fun step(list: AdBlockList, id: String, whenNotInStore: () -> Unit, done: (WKContentRuleList?) -> Unit) {
        val core = list.core
        val finish: (WKContentRuleList?) -> Unit = { rules ->
            if (rules == null && core != null) obtain(core, whenNotInStore, done) else done(rules)
        }
        compiled[id]?.let { return finish(it) }
        if (id in failed) return finish(null)
        waiting[id]?.let {
            it += finish
            whenNotInStore()
            return
        }
        val store = WKContentRuleListStore.defaultStore()
        if (store == null) {
            failed += id
            return finish(null)
        }
        waiting[id] = mutableListOf(finish)
        fun settle(rules: WKContentRuleList?) {
            if (rules != null) compiled[id] = rules else failed += id
            val callbacks = waiting.remove(id).orEmpty()
            callbacks.forEach { it(rules) }
            if (rules != null) removeOlderLists(store, keep = id)
        }
        store.lookUpContentRuleListForIdentifier(id) { cached: WKContentRuleList?, _ ->
            if (cached != null) {
                settle(cached)
            } else {
                whenNotInStore()
                scope.launch {
                    val json = list.contentRuleListJson()
                    withContext(Dispatchers.Main) {
                        store.compileContentRuleListForIdentifier(id, json) { rules: WKContentRuleList?, _ -> settle(rules) }
                    }
                }
            }
        }
    }

    /** Lists compiled for an older content of the list are dropped, so the store does not keep a 6 MB list per update. */
    private fun removeOlderLists(store: WKContentRuleListStore, keep: String) {
        store.getAvailableContentRuleListIdentifiers { identifiers ->
            identifiers.orEmpty().mapNotNull { it as? String }
                .filter { it.startsWith(RULE_ID_PREFIX) && it != keep && !compiled.containsKey(it) }
                .forEach { store.removeContentRuleListForIdentifier(it) { } }
        }
    }
}
