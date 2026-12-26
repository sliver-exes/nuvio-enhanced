package com.nuvio.app.features.rclone

import android.content.Context
import java.io.File

internal actual object RcloneFiles {
    @Volatile
    private var root: File? = null

    fun initialize(context: Context) {
        root = context.applicationContext.filesDir.resolve("rclone")
    }

    actual fun directory(): String? = root?.also { it.mkdirs() }?.absolutePath

    actual fun read(name: String): String? =
        root?.resolve(name)
            ?.takeIf { it.isFile }
            ?.let { runCatching { it.readText() }.getOrNull() }

    actual fun write(name: String, text: String): Boolean {
        val target = root?.resolve(name) ?: return false
        return runCatching {
            val directory = target.parentFile ?: return false
            directory.mkdirs()
            val temporary = directory.resolve(".${target.name}.tmp")
            temporary.writeText(text)
            if (!temporary.renameTo(target)) {
                temporary.copyTo(target, overwrite = true)
                temporary.delete()
            }
            true
        }.getOrDefault(false)
    }

    actual fun delete(name: String) {
        runCatching { root?.resolve(name)?.delete() }
    }
}
