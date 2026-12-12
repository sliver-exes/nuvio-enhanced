package com.nuvio.app.features.downloads

/** Shown when a download's body is a web page or API reply rather than the video. */
internal const val DOWNLOAD_NOT_MEDIA_MESSAGE =
    "The link returned a web page instead of the video. Try another source."

/** How many leading bytes of a body the classifier needs. */
internal const val NON_MEDIA_SNIFF_BYTES = 512

/**
 * True when a response is a web page, JSON, plain text or XML rather than media. An expired debrid or
 * host link usually answers 200 with one of these, which would otherwise be saved as the video.
 * [firstBytes] is the start of the body (or of the finished file); empty means "not known".
 * Media types (any video or audio type, application/octet-stream, mpegurl, ...) pass on their type alone,
 * but a body that starts like a page is still refused, since some hosts label pages as octet-stream.
 */
internal fun looksLikeNonMediaResponse(contentType: String?, firstBytes: ByteArray?): Boolean {
    if (firstBytes != null && firstBytes.isNotEmpty()) {
        if (startsLikeTextDocument(firstBytes)) return true
        // A known container start wins over the header: some hosts label real video text/plain or html.
        if (startsLikeMediaContainer(firstBytes)) return false
    }
    val type = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    return type.isNotEmpty() && isNonMediaContentType(type)
}

/**
 * True only for types that are certainly a page or API reply (html, xhtml, json). Used where no body
 * bytes exist yet: text/plain and xml do not count, because some hosts label real video that way and
 * the byte sniff at completion still catches those pages.
 */
internal fun looksLikePageContentType(contentType: String?): Boolean {
    val type = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    return type == "text/html" || type == "application/xhtml+xml" ||
        type == "application/json" || type == "text/json" || type.endsWith("+json")
}

private fun startsLikeMediaContainer(bytes: ByteArray): Boolean {
    fun ascii(from: Int, text: String): Boolean =
        bytes.size >= from + text.length && text.indices.all { bytes[from + it] == text[it].code.toByte() }
    val boxes = listOf("ftyp", "moov", "mdat", "free", "skip", "wide", "styp", "sidx", "moof")
    return boxes.any { ascii(4, it) } ||
        (bytes.size >= 4 && bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte()) ||
        // MPEG-TS: sync byte at the start of two consecutive 188-byte packets, so text starting with 'G' is not taken for it.
        (bytes.size > 188 && bytes[0] == 0x47.toByte() && bytes[188] == 0x47.toByte()) ||
        ascii(0, "RIFF") || ascii(0, "FLV") || ascii(0, "ID3") || ascii(0, "OggS") || ascii(0, "fLaC")
}

private fun isNonMediaContentType(type: String): Boolean =
    type == "text/html" || type == "application/xhtml+xml" ||
        type == "text/plain" || type == "text/xml" || type == "application/xml" ||
        type == "application/json" || type == "text/json" ||
        type.endsWith("+json") || type.endsWith("+xml")

private fun startsLikeTextDocument(bytes: ByteArray): Boolean {
    val index = firstContentIndex(bytes)
    if (index >= bytes.size) return false
    return bytes[index] == '{'.code.toByte() || startsLikeHtmlDocument(bytes) || leadingMarkup(bytes, index).startsWith("<?xml")
}

/** True when the body opens with a doctype or an html tag, after any BOM and blanks. */
internal fun startsLikeHtmlDocument(bytes: ByteArray): Boolean {
    val index = firstContentIndex(bytes)
    if (index >= bytes.size) return false
    val text = leadingMarkup(bytes, index)
    return text.startsWith("<!doctype") || text.startsWith("<html")
}

/** Up to 16 lowercased characters from [index], or empty when the body does not open with '<'. */
private fun leadingMarkup(bytes: ByteArray, index: Int): String {
    if (index >= bytes.size || bytes[index] != '<'.code.toByte()) return ""
    val head = StringBuilder()
    var cursor = index
    while (cursor < bytes.size && head.length < 16) {
        head.append((bytes[cursor].toInt() and 0xFF).toChar().lowercaseChar())
        cursor++
    }
    return head.toString()
}

/** Index of the first byte after an optional UTF-8 BOM and leading whitespace. */
private fun firstContentIndex(bytes: ByteArray): Int {
    var index = 0
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) index = 3
    while (index < bytes.size && isWhitespace(bytes[index])) index++
    return index
}

private fun isWhitespace(byte: Byte): Boolean =
    byte == ' '.code.toByte() || byte == '\t'.code.toByte() || byte == '\n'.code.toByte() || byte == '\r'.code.toByte()
