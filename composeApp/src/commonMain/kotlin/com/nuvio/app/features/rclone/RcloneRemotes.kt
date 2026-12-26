package com.nuvio.app.features.rclone

/** One remote of an rclone.conf. [supported] is false when this build has no backend for [type]. */
internal data class RcloneRemote(val name: String, val type: String?, val supported: Boolean)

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
        fun flush() {
            name?.let { remotes += RcloneRemote(it, type, type in SUPPORTED_TYPES) }
        }
        for (raw in config.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith('#') || line.startsWith(';')) continue
            if (line.startsWith('[') && line.endsWith(']')) {
                flush()
                name = line.substring(1, line.length - 1)
                type = null
            } else if (name != null) {
                val eq = line.indexOf('=')
                if (eq > 0 && line.substring(0, eq).trim() == "type") type = line.substring(eq + 1).trim()
            }
        }
        flush()
        return remotes
    }
}
