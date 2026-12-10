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
 * Media types (video/*, audio/*, application/octet-stream, mpegurl, ...) pass on their type alone,
 * but a body that starts like a page is still refused, since some hosts label pages as octet-stream.
 */
internal fun looksLikeNonMediaResponse(contentType: String?, firstBytes: ByteArray?): Boolean {
    val type = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    if (type.isNotEmpty() && isNonMediaContentType(type)) return true
    return firstBytes != null && startsLikeTextDocument(firstBytes)
}

private fun isNonMediaContentType(type: String): Boolean =
    type == "text/html" || type == "application/xhtml+xml" ||
        type == "text/plain" || type == "text/xml" || type == "application/xml" ||
        type == "application/json" || type == "text/json" ||
        type.endsWith("+json") || type.endsWith("+xml")

private fun startsLikeTextDocument(bytes: ByteArray): Boolean {
    var index = 0
    // UTF-8 BOM.
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) index = 3
    while (index < bytes.size && isWhitespace(bytes[index])) index++
    if (index >= bytes.size) return false
    if (bytes[index] == '{'.code.toByte()) return true
    if (bytes[index] != '<'.code.toByte()) return false
    val head = StringBuilder()
    var cursor = index
    while (cursor < bytes.size && head.length < 16) {
        head.append((bytes[cursor].toInt() and 0xFF).toChar().lowercaseChar())
        cursor++
    }
    val text = head.toString()
    return text.startsWith("<!doctype") || text.startsWith("<html") || text.startsWith("<?xml")
}

private fun isWhitespace(byte: Byte): Boolean =
    byte == ' '.code.toByte() || byte == '\t'.code.toByte() || byte == '\n'.code.toByte() || byte == '\r'.code.toByte()
