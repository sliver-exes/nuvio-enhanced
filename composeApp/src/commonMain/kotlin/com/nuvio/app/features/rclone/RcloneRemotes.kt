package com.nuvio.app.features.rclone

/** One remote of an rclone.conf. [supported] is false when this build has no backend for [type]. */
internal data class RcloneRemote(
    val name: String,
    val type: String?,
    val supported: Boolean,
    /** For a crypt remote, the `remote = name:path` it wraps. */
    val wraps: String? = null,
    /**
     * For a combine, union or alias remote, the names of the remotes it is built from. Their files show up in it
     * too, which the remote list says ("Also in ...").
     */
    val members: List<String> = emptyList(),
)

/**
 * Reads the remotes out of rclone.conf text. config/listremotes only returns names and config/dump is not
 * on the allowlist (it carries the secrets), so the type comes from the file itself. A remote whose type this
 * build does not compile in is listed as not supported instead of being opened.
 */
internal object RcloneRemotes {
    /** The backends compiled into native/rclone/nuviorclone/core.go. */
    val SUPPORTED_TYPES: Set<String> = setOf(
        "dropbox", "drive", "onedrive", "pcloud", "mega", "s3", "b2", "webdav", "sftp", "ftp", "http",
        "crypt", "union", "alias", "combine", "local",
    )

    fun parse(config: String): List<RcloneRemote> {
        val remotes = mutableListOf<RcloneRemote>()
        var name: String? = null
        var type: String? = null
        var wraps: String? = null
        var upstreams: String? = null
        fun flush() {
            name?.let {
                val members = when (type) {
                    "combine", "union" -> upstreamRemotes(type, upstreams.orEmpty())
                    "alias" -> listOfNotNull(wraps?.substringBefore(':', "")?.takeIf { base -> base.isNotEmpty() })
                    else -> emptyList()
                }
                remotes += RcloneRemote(it, type, type in SUPPORTED_TYPES, wraps.takeIf { type == "crypt" }, members)
            }
        }
        for (raw in config.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith('#') || line.startsWith(';')) continue
            if (line.startsWith('[') && line.endsWith(']')) {
                flush()
                name = line.substring(1, line.length - 1)
                type = null
                wraps = null
                upstreams = null
            } else if (name != null) {
                val eq = line.indexOf('=')
                if (eq > 0) {
                    when (line.substring(0, eq).trim()) {
                        "type" -> type = line.substring(eq + 1).trim()
                        "remote" -> wraps = line.substring(eq + 1).trim()
                        "upstreams" -> upstreams = line.substring(eq + 1).trim()
                    }
                }
            }
        }
        flush()
        return remotes
    }

    /**
     * The remote names inside an `upstreams` value: combine writes `dir=remote:path` words, union `remote:path` words
     * (an optional `:ro` or similar flag after the path). A word without a colon is a local path and names no remote.
     */
    fun upstreamRemotes(type: String?, value: String): List<String> =
        value.split(' ', '\t')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { word ->
                val target = if (type == "combine") word.substringAfter('=', word) else word
                if (':' !in target) null else target.substringBefore(':').takeIf { it.isNotEmpty() }
            }
            .distinct()

    /** The switched-on remotes of [remotes] whose files [remote] shows too: "Also in Nuvio". */
    fun alsoIn(remote: String, remotes: List<RcloneRemote>, active: Set<String>): List<String> =
        remotes.filter { it.name != remote && it.name in active && remote in it.members }.map { it.name }
}
