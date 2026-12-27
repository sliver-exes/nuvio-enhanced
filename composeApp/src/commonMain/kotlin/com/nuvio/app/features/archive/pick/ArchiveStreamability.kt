package com.nuvio.app.features.archive.pick

import com.nuvio.app.features.archive.NotStreamable
import com.nuvio.app.features.archive.zip.ZipEntryMapping
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.archive_why_compressed
import nuvio.composeapp.generated.resources.archive_why_corrupt
import nuvio.composeapp.generated.resources.archive_why_encrypted
import nuvio.composeapp.generated.resources.archive_why_missing_part
import nuvio.composeapp.generated.resources.archive_why_solid
import org.jetbrains.compose.resources.StringResource

/** Words and mapping for Part A's [NotStreamable] reasons. */
internal object ArchiveStreamability {
    /** Null when the zip entry streams as is; otherwise the reason. Part B's mappers give theirs through StreamMappers. */
    fun reasonFor(mapping: ZipEntryMapping, encrypted: Boolean = false): NotStreamable? = when {
        encrypted -> NotStreamable.Encrypted(needsPassword = true)
        mapping is ZipEntryMapping.Compressed -> NotStreamable.Compressed
        else -> null
    }

    fun text(reason: NotStreamable): StringResource = when (reason) {
        NotStreamable.Compressed -> Res.string.archive_why_compressed
        NotStreamable.Solid -> Res.string.archive_why_solid
        is NotStreamable.Encrypted -> Res.string.archive_why_encrypted
        is NotStreamable.MissingParts -> Res.string.archive_why_missing_part
        is NotStreamable.Corrupt -> Res.string.archive_why_corrupt
    }

    /** The first missing part's name for the "Part %1$s missing" text. */
    fun firstMissing(reason: NotStreamable): String? = (reason as? NotStreamable.MissingParts)?.names?.minOrNull()
}
