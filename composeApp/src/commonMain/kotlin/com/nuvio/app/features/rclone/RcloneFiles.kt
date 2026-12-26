package com.nuvio.app.features.rclone

/**
 * Durable app-private files for rclone: the imported rclone.conf and the small state file. Not the evictable
 * cache. Nothing here is ever logged.
 */
internal expect object RcloneFiles {
    /** Absolute path of the folder, created on first use, or null when the platform is not ready. */
    fun directory(): String?

    fun read(name: String): String?

    fun write(name: String, text: String): Boolean

    fun delete(name: String)
}

internal const val RCLONE_CONFIG_FILE = "rclone.conf"
