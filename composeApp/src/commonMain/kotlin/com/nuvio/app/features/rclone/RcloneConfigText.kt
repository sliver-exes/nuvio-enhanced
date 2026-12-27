package com.nuvio.app.features.rclone

import kotlin.io.encoding.Base64

/**
 * Turns what the user gave the rclone import (the paste box or a picked file) into the text of an rclone.conf.
 * Both paths end in [RcloneLibrary.importConfig], which calls [resolve], so the file picker and the paste box on
 * Android and iOS share this one reader.
 *
 * Accepted: a plain conf as is, an rclone-encrypted conf as is (the password prompt follows), or a conf as base64
 * (standard or URL-safe, padded or not, wrapped lines, an optional `data:...;base64,` prefix) that decodes to UTF-8
 * text holding at least one remote. The text is never logged: it holds secrets.
 */
internal object RcloneConfigText {
    private const val MAX_CHARS = 2_000_000
    private const val MAX_ENCODED_CHARS = MAX_CHARS / 3 * 4 + 8
    private const val BOM = '﻿'

    private val dataPrefix = Regex("""^data:[^,]*;base64,""", RegexOption.IGNORE_CASE)
    private val decoder = Base64.Default.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)

    /** The conf text to import, or null when [input] is neither a conf nor a base64 conf. */
    fun resolve(input: String): String? {
        val text = input.removePrefix(BOM.toString())
        if (text.isBlank() || text.length > MAX_ENCODED_CHARS) return null
        if (isConf(text)) return text.takeIf { it.length <= MAX_CHARS }
        val decoded = decodeBase64(text) ?: return null
        val conf = decoded.removePrefix(BOM.toString())
        if (conf.length > MAX_CHARS) return null
        return when (RcloneConfigCrypto.kind(conf)) {
            RcloneConfigCrypto.Kind.Plain -> conf.takeIf { isConf(it) && RcloneRemotes.parse(it).isNotEmpty() }
            else -> conf
        }
    }

    /**
     * What a password format held once opened: a plain conf, or a base64 conf (people run `base64 rclone.conf | openssl
     * enc ...` too). Null for anything else, an encrypted text included.
     */
    fun innerConf(text: String): String? {
        val direct = text.removePrefix(BOM.toString())
        if (RcloneConfigCrypto.kind(direct) == RcloneConfigCrypto.Kind.Plain && isConf(direct)) {
            return direct.takeIf { RcloneRemotes.parse(it).isNotEmpty() }
        }
        val decoded = decodeBase64(direct) ?: return null
        val conf = decoded.removePrefix(BOM.toString())
        return conf.takeIf {
            RcloneConfigCrypto.kind(it) == RcloneConfigCrypto.Kind.Plain && isConf(it) && RcloneRemotes.parse(it).isNotEmpty()
        }
    }

    /** A conf as the file reads: an encrypted one (any version header), or a section line in plain text. */
    private fun isConf(text: String): Boolean = when (RcloneConfigCrypto.kind(text)) {
        RcloneConfigCrypto.Kind.Plain -> text.lineSequence().any { it.trim().let { l -> l.startsWith('[') && l.endsWith(']') } }
        else -> true
    }

    private fun decodeBase64(text: String): String? {
        var body = text.filterNot { it.isWhitespace() }
        body = dataPrefix.replace(body, "")
        if (body.isEmpty()) return null
        body = body.trimEnd('=').replace('-', '+').replace('_', '/')
        return try {
            decoder.decode(body).decodeToString(throwOnInvalidSequence = true)
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: kotlin.text.CharacterCodingException) {
            null
        }
    }
}
