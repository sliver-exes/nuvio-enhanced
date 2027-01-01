package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.font.FontFamily
import com.nuvio.app.features.simkl.SimklPkceCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal const val MaxSubtitleFontBytes = 10 * 1024 * 1024

@Serializable
internal data class SubtitleFont(val id: String, val name: String, val legacyIds: List<String> = emptyList())

internal object SubtitleFonts {
    private val json = Json { ignoreUnknownKeys = true }

    fun installed(): List<SubtitleFont> = installedOrNull().orEmpty()

    /** Null when the list exists but cannot be read, so callers do not overwrite it with an empty one. */
    private fun installedOrNull(): List<SubtitleFont>? = runCatching {
        val bytes = SubtitleFontStorage.read("fonts.json") ?: return@runCatching emptyList<SubtitleFont>()
        migrateLegacyIds(
            json.decodeFromString<List<SubtitleFont>>(bytes.decodeToString()).filter {
                it.id.matches(Regex("custom-[a-f0-9-]{36}"))
            },
        )
    }.getOrNull()

    /** Maps an id saved before ids were derived from the file to the id the same font has now. */
    fun currentId(id: String): String =
        if (!id.startsWith("custom-")) id
        else runCatching { installed().firstOrNull { id in it.legacyIds }?.id }.getOrNull() ?: id

    fun import(name: String, bytes: ByteArray): SubtitleFont {
        require(isSupportedSubtitleFont(name, bytes))
        val fonts = installed()
        val id = subtitleFontId(bytes)
        fonts.firstOrNull { it.id == id }?.let { return it }
        val font = SubtitleFont(id, name.substringBeforeLast('.').take(80))
        SubtitleFontStorage.write(font.id, bytes)
        try {
            requireNotNull(SubtitleFontStorage.fontFamily(font.id))
            SubtitleFontStorage.write("fonts.json", Json.encodeToString(fonts + font).encodeToByteArray())
        } catch (error: Exception) {
            SubtitleFontStorage.remove(font.id)
            throw error
        }
        return font
    }

    fun remove(id: String) {
        installedOrNull()?.let { fonts ->
            SubtitleFontStorage.write("fonts.json", Json.encodeToString(fonts.filterNot { it.id == id }).encodeToByteArray())
            SubtitleFontStorage.remove(id)
        }
    }

    /**
     * Fonts imported with a random id are moved to the id of their content, so the same file has the
     * same id on every device. The old id stays in [SubtitleFont.legacyIds] for saved choices.
     */
    private fun migrateLegacyIds(fonts: List<SubtitleFont>): List<SubtitleFont> {
        if (fonts.all { isContentId(it.id) }) return fonts
        val migrated = LinkedHashMap<String, SubtitleFont>()
        val oldFiles = mutableListOf<String>()
        for (font in fonts) {
            val bytes = if (isContentId(font.id)) null else SubtitleFontStorage.read(font.id)
            if (bytes == null) {
                // Already content-addressed, or the file cannot be read: keep the entry as it is.
                val existing = migrated[font.id]
                migrated[font.id] = if (existing == null) font else existing.copy(legacyIds = (existing.legacyIds + font.legacyIds).distinct())
                continue
            }
            val id = subtitleFontId(bytes)
            SubtitleFontStorage.write(id, bytes)
            oldFiles += font.id
            val existing = migrated[id]
            val legacyIds = (font.legacyIds + font.id + existing?.legacyIds.orEmpty()).distinct()
            migrated[id] = SubtitleFont(id, existing?.name ?: font.name, legacyIds)
        }
        val result = migrated.values.toList()
        SubtitleFontStorage.write("fonts.json", Json.encodeToString(result).encodeToByteArray())
        oldFiles.forEach { SubtitleFontStorage.remove(it) }
        return result
    }

    // Version nibble 8 marks an id built by subtitleFontId; random ids are version 4.
    private fun isContentId(id: String): Boolean = id.getOrNull("custom-".length + 14) == '8'
}

/** Same file, same id on every device: a UUIDv8 built from the file's SHA-256. */
@OptIn(ExperimentalUuidApi::class)
internal fun subtitleFontId(bytes: ByteArray): String {
    val hash = SimklPkceCrypto.sha256(bytes).copyOf(16)
    hash[6] = ((hash[6].toInt() and 0x0f) or 0x80).toByte()
    hash[8] = ((hash[8].toInt() and 0x3f) or 0x80).toByte()
    return "custom-${Uuid.fromByteArray(hash)}"
}

internal fun isSupportedSubtitleFont(name: String, bytes: ByteArray): Boolean {
    if (name.substringAfterLast('.', "").lowercase() !in setOf("ttf", "otf")) return false
    if (bytes.size !in 12..MaxSubtitleFontBytes) return false
    val signature = bytes.take(4).map { it.toInt() and 255 }
    if (signature != listOf(0, 1, 0, 0) && bytes.decodeToString(0, 4) != "OTTO") return false
    fun uint16(offset: Int) = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
    fun uint32(offset: Int): Long = (0..3).fold(0L) { value, i -> (value shl 8) or (bytes[offset + i].toLong() and 255) }
    val tables = uint16(4)
    if (tables == 0 || 12L + tables * 16L > bytes.size) return false
    return (0 until tables).all { index ->
        val offset = 12 + index * 16
        val start = uint32(offset + 8)
        val length = uint32(offset + 12)
        start <= bytes.size && length <= bytes.size - start
    }
}

@Composable
internal fun rememberSubtitleLineHeightEm(id: String): Float? =
    produceState<Float?>(null, id) {
        value = withContext(Dispatchers.Default) { runCatching { SubtitleFontStorage.lineHeightEm(id) }.getOrNull() }
    }.value

@Composable
internal fun rememberSubtitleFontFamily(id: String): FontFamily {
    val family = produceState<FontFamily>(FontFamily.SansSerif, id) {
        value = withContext(Dispatchers.Default) {
            when (id) {
                "serif" -> FontFamily.Serif
                "mono" -> FontFamily.Monospace
                "default" -> SubtitleFontStorage.defaultFamily()
                "sans" -> FontFamily.SansSerif
                else -> runCatching { SubtitleFontStorage.fontFamily(id) }.getOrNull() ?: SubtitleFontStorage.defaultFamily()
            }
        }
    }
    return family.value
}

internal expect object SubtitleFontStorage {
    fun defaultFamily(): FontFamily
    fun read(name: String): ByteArray?
    fun write(name: String, bytes: ByteArray)
    fun remove(name: String)
    fun fontFamily(id: String): FontFamily?
    fun lineHeightEm(id: String): Float?
}

@Composable
internal expect fun rememberSubtitleFontImporter(onResult: (Result<SubtitleFont>) -> Unit): () -> Unit

internal fun subtitleFontLineHeightEm(bytes: ByteArray): Float? {
    if (bytes.size < 12) return null
    fun uint16(offset: Int) = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
    fun int16(offset: Int) = uint16(offset).toShort().toInt()
    fun uint32(offset: Int): Long = (0..3).fold(0L) { value, i -> (value shl 8) or (bytes[offset + i].toLong() and 255) }
    fun table(tag: String, minLength: Int): Int? {
        val count = uint16(4)
        if (12L + count * 16L > bytes.size) return null
        return (0 until count).firstNotNullOfOrNull { index ->
            val record = 12 + index * 16
            val start = uint32(record + 8)
            if (bytes.decodeToString(record, record + 4) == tag && start + minLength <= bytes.size) start.toInt() else null
        }
    }
    val head = table("head", 20) ?: return null
    val unitsPerEm = uint16(head + 18).takeIf { it > 0 } ?: return null
    val os2 = table("OS/2", 78)
    val winHeight = os2?.let { int16(it + 74) + int16(it + 76) } ?: 0
    val height = if (winHeight != 0) {
        winHeight
    } else {
        val hhea = table("hhea", 8) ?: return null
        int16(hhea + 4) - int16(hhea + 6)
    }
    return (height.toFloat() / unitsPerEm).takeIf { it > 0f }
}
