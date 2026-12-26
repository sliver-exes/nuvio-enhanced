package com.nuvio.app.features.rclone

import com.nuvio.app.features.streams.StreamSubtitle
import kotlin.io.encoding.Base64

/** Everything the player needs to open one cloud file through the local read-only server. */
internal class RclonePlayback(
    val title: String,
    val url: String,
    val headers: Map<String, String>,
    val subtitles: List<StreamSubtitle>,
    val videoId: String,
)

/** Pure helpers for paths, URLs and sidecar subtitles; unit-tested. */
internal object RclonePaths {
    fun join(parent: String, name: String): String = if (parent.isEmpty()) name else "$parent/$name"

    fun parent(path: String): String = path.substringBeforeLast('/', "")

    fun name(path: String): String = path.substringAfterLast('/')

    /** The folders of [path] from the top, each with the path that opens it: "a/b" -> a, a/b. */
    fun crumbs(path: String): List<Pair<String, String>> {
        if (path.isEmpty()) return emptyList()
        var acc = ""
        return path.split('/').map { part ->
            acc = join(acc, part)
            part to acc
        }
    }

    /** Percent-encodes a path for a URL: UTF-8 bytes, everything but unreserved characters and '/'. */
    fun encodeUrlPath(path: String): String {
        val hex = "0123456789ABCDEF"
        val out = StringBuilder(path.length + 16)
        for (byte in path.encodeToByteArray()) {
            val v = byte.toInt() and 0xff
            val c = v.toChar()
            if (v < 128 && (c.isLetterOrDigit() || c == '-' || c == '.' || c == '_' || c == '~' || c == '/')) {
                out.append(c)
            } else {
                out.append('%').append(hex[v shr 4]).append(hex[v and 15])
            }
        }
        return out.toString()
    }

    fun fileUrl(baseUrl: String, path: String): String = baseUrl.trimEnd('/') + "/" + encodeUrlPath(path)

    fun basicAuthHeader(user: String, password: String): Map<String, String> =
        mapOf("Authorization" to "Basic " + Base64.encode("$user:$password".encodeToByteArray()))

    /** The id Continue Watching and resume use for a cloud file: stable per remote and path. */
    fun videoId(remote: String, path: String): String = "cloud:rclone:$remote:$path"

    /** Splits an id made by [videoId] back into remote and path, or null for any other id. */
    fun parseVideoId(videoId: String): Pair<String, String>? {
        val rest = videoId.removePrefix("cloud:rclone:").takeIf { videoId.startsWith("cloud:rclone:") } ?: return null
        val colon = rest.indexOf(':')
        if (colon <= 0 || colon == rest.length - 1) return null
        return rest.substring(0, colon) to rest.substring(colon + 1)
    }
}

internal object RcloneSubtitles {
    /**
     * Subtitle files from [folderSubtitles] that belong to [videoName]: same base name, optionally followed by a
     * language suffix ("Movie.en.srt" -> "en"). Matching ignores case. The result keeps the folder's order.
     */
    fun matching(videoName: String, folderSubtitles: List<String>): List<Pair<String, String>> {
        val base = videoName.substringBeforeLast('.').lowercase()
        return folderSubtitles.mapNotNull { sub ->
            val subBase = sub.substringBeforeLast('.')
            val lower = subBase.lowercase()
            when {
                lower == base -> sub to "und"
                lower.startsWith("$base.") -> {
                    val suffix = subBase.substring(base.length + 1)
                    sub to languageFrom(suffix)
                }
                else -> null
            }
        }
    }

    /**
     * "en", "pt-BR", "eng.forced", "forced.en" -> "en", "pt-BR", "eng", "en". Flag words (forced, sdh) are skipped.
     * Anything that is not language-like is "und".
     */
    fun languageFrom(suffix: String): String {
        val first = suffix.split('.').firstOrNull { it.lowercase() !in RcloneSmartSubtitles.flagWords } ?: return "und"
        val valid = first.length in 2..8 && first.all { it.isLetter() || it == '-' || it == '_' }
        return if (valid) first else "und"
    }
}
