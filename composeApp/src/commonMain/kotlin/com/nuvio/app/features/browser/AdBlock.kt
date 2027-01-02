package com.nuvio.app.features.browser

import com.nuvio.app.features.webresolver.urlHost

/** Where the bundled host list lives and who made it; shown in About and the README. */
internal const val ADBLOCK_LIST_RESOURCE = "files/adblock/hosts.txt"

/** The second bundled list: ad-network servers from EasyList and AdGuard Mobile (see its header for licences). */
internal const val ADBLOCK_SERVERS_RESOURCE = "files/adblock/hosts-adservers.txt"

/** WebKit refuses a content rule list above this many rules. */
internal const val IOS_MAX_CONTENT_RULES = 150_000

/** Bumped when the shape of the rules changes, so a rule list compiled by an older build is never reused. */
private const val RULE_FORMAT = "rules-v2-url-filter"

/**
 * The built-in ad host list and the decisions made from it. A host matches when it, or one of its parent
 * domains (never a bare top-level domain), is listed: "ads.tracker.example" is blocked by "tracker.example",
 * "notracker.example" is not. The page the person typed (and its own subdomains) is never blocked.
 */
internal class AdBlockList private constructor(
    private val hosts: Set<String>,
    /** The smaller base list (AdAway) this one extends: iOS compiles it when the full list cannot be compiled. */
    val core: AdBlockList? = null,
) {

    val size: Int get() = hosts.size

    /** Stable id of the list content; a compiled iOS rule list is cached under it. */
    val hash: String by lazy { fnv1a64Hex(RULE_FORMAT + "\n" + hosts.sorted().joinToString("\n")) }

    /** True when [host] or a parent domain of it is on the list. */
    fun isListedHost(host: String?): Boolean {
        val normalized = host?.trim()?.trimEnd('.')?.lowercase().orEmpty()
        if (normalized.isEmpty()) return false
        if (normalized in hosts) return true
        var rest = normalized
        while (true) {
            val dot = rest.indexOf('.')
            if (dot < 0) return false
            rest = rest.substring(dot + 1)
            // A single label left is a top-level domain: never matched as a parent.
            if (!rest.contains('.')) return false
            if (rest in hosts) return true
        }
    }

    /**
     * True when a request for [requestUrl] (a sub-resource, a popup, a redirect hop) must be dropped.
     * [typedUrl] is the address the person typed or tapped to open: that site is never blocked.
     */
    fun shouldBlock(requestUrl: String, typedUrl: String?): Boolean {
        val host = urlHost(requestUrl) ?: return false
        val typedHost = urlHost(typedUrl)
        if (typedHost != null && isSameSite(host, typedHost)) return false
        return isListedHost(host)
    }

    /**
     * Content rule list JSON for WebKit, one rule per listed host. The host sits in `url-filter`, which WebKit matches
     * against the requested URL: `if-domain` would be matched against the top page instead and never fire for a
     * sub-resource. `third-party` leaves the page the person opened (and its own subdomains) alone.
     */
    fun contentRuleListJson(): String = buildString {
        append('[')
        hosts.sorted().forEachIndexed { index, host ->
            if (index > 0) append(',')
            append("""{"trigger":{"url-filter":"^[^:]+://+([^:/]+\\.)?""")
            append(host.replace(".", "\\\\."))
            append("""[:/]","load-type":["third-party"]},"action":{"type":"block"}}""")
        }
        append(']')
    }

    /** Number of rules [contentRuleListJson] holds. */
    fun contentRuleCount(): Int = hosts.size

    companion object {
        val Empty = AdBlockList(emptySet())

        /** The [extra] list on top of the [core] list; [AdBlockList.core] of the result is the core alone. */
        fun parseLayered(core: String, extra: String): AdBlockList {
            val base = parse(core)
            val all = LinkedHashSet(base.hosts).apply { addAll(parse(extra).hosts) }
            return AdBlockList(all, core = base.takeIf { it.size > 0 && it.size < all.size })
        }

        /** Reads one host per line; blank lines, `#` comments and anything that is not a plain host are skipped. */
        fun parse(text: String): AdBlockList {
            val hosts = LinkedHashSet<String>()
            text.lineSequence().forEach { raw ->
                val line = raw.trim().lowercase()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                if (line.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' } && line.contains('.')) {
                    hosts += line.trim('.')
                }
            }
            return AdBlockList(hosts)
        }
    }
}

/** True when the two hosts are one site: equal, or one is a subdomain of the other. */
internal fun isSameSite(first: String, second: String): Boolean {
    val a = first.trimEnd('.').lowercase()
    val b = second.trimEnd('.').lowercase()
    return a == b || a.endsWith(".$b") || b.endsWith(".$a")
}

private fun fnv1a64Hex(text: String): String {
    var hash = 0xcbf29ce484222325uL
    for (byte in text.encodeToByteArray()) {
        hash = (hash xor byte.toUByte().toULong()) * 0x100000001b3uL
    }
    return hash.toString(16).padStart(16, '0')
}
