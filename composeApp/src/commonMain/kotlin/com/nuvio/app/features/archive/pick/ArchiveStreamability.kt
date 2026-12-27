package com.nuvio.app.features.archive.pick

import com.nuvio.app.features.archive.zip.ZipEntryMapping
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.archive_why_compressed
import nuvio.composeapp.generated.resources.archive_why_corrupt
import nuvio.composeapp.generated.resources.archive_why_encrypted
import nuvio.composeapp.generated.resources.archive_why_missing_part
import nuvio.composeapp.generated.resources.archive_why_solid
import org.jetbrains.compose.resources.StringResource

/** Why an entry cannot be played straight from its archive (MATRIX.md: StreamMapper "NotStreamable(reason)"). */
internal sealed interface NotStreamable {
    data object Compressed : NotStreamable
    data object Solid : NotStreamable
    data class Encrypted(val needsPassword: Boolean = true) : NotStreamable
    data class MissingParts(val parts: List<Int>) : NotStreamable
    data object Corrupt : NotStreamable
}

internal object ArchiveStreamability {
    /** Null when the entry streams as is; otherwise the reason. Zip mappings only, Part B maps its own formats. */
    fun reasonFor(mapping: ZipEntryMapping, encrypted: Boolean = false): NotStreamable? = when {
        encrypted -> NotStreamable.Encrypted()
        mapping is ZipEntryMapping.Compressed -> NotStreamable.Compressed
        else -> null
    }

    fun text(reason: NotStreamable): StringResource = when (reason) {
        NotStreamable.Compressed -> Res.string.archive_why_compressed
        NotStreamable.Solid -> Res.string.archive_why_solid
        is NotStreamable.Encrypted -> Res.string.archive_why_encrypted
        is NotStreamable.MissingParts -> Res.string.archive_why_missing_part
        NotStreamable.Corrupt -> Res.string.archive_why_corrupt
    }

    /** First missing part number for the "Part %1$d missing" text. */
    fun firstMissing(reason: NotStreamable): Int? = (reason as? NotStreamable.MissingParts)?.parts?.minOrNull()
}
