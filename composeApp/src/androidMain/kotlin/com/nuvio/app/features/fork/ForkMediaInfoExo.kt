package com.nuvio.app.features.fork

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import com.nuvio.app.features.player.CustomDefaultTrackNameProvider
import java.io.File
import kotlin.math.roundToInt

// fork:player:media-info - ExoPlayer's Format and track list as [ForkMediaRaw]. Only what the Format states is read;
// a field the container or stream does not carry stays null.

internal object ForkExoMediaInfo {
    fun read(player: Player, videoDecoder: String?): ForkMediaRaw {
        val uri = player.currentMediaItem?.localConfiguration?.uri
        val localSize = uri?.takeIf { it.scheme == "file" }?.path?.let { File(it) }?.takeIf { it.isFile }?.length()
        return fromTracks(
            tracks = player.currentTracks,
            durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0 },
            fileSizeBytes = localSize,
            videoDecoder = videoDecoder,
        )
    }

    fun fromTracks(tracks: Tracks, durationMs: Long?, fileSizeBytes: Long?, videoDecoder: String?): ForkMediaRaw {
        var video: ForkVideoRaw? = null
        val audio = mutableListOf<ForkAudioRaw>()
        val subtitles = mutableListOf<ForkSubtitleRaw>()
        var container: String? = null
        for (group in tracks.groups) {
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                val selected = group.isTrackSelected(i)
                if (container == null) container = format.containerMimeType
                when (group.type) {
                    C.TRACK_TYPE_VIDEO -> if (video == null || selected) video = videoOf(format, videoDecoder)
                    C.TRACK_TYPE_AUDIO -> audio += audioOf(format, selected)
                    C.TRACK_TYPE_TEXT -> subtitles += subtitleOf(format, selected)
                }
            }
        }
        return ForkMediaRaw(
            container = container,
            fileSizeBytes = fileSizeBytes,
            durationMs = durationMs,
            video = video,
            audio = audio,
            subtitles = subtitles,
        )
    }

    private fun videoOf(f: Format, decoder: String?): ForkVideoRaw {
        val codecs = f.codecs.orEmpty()
        val ratio = f.pixelWidthHeightRatio
        return ForkVideoRaw(
            codec = forkExoVideoCodec(f),
            profile = forkVideoProfile(codecs),
            width = f.width.takeIf { it > 0 },
            height = f.height.takeIf { it > 0 },
            displayWidth = if (f.width > 0 && ratio > 0f) (f.width * ratio).roundToInt() else null,
            displayHeight = f.height.takeIf { it > 0 },
            frameRate = f.frameRate.takeIf { it > 0f }?.toDouble(),
            bitrateBps = f.averageBitrate.takeIf { it > 0 }?.toLong(),
            bitDepth = f.colorInfo?.lumaBitdepth?.takeIf { it > 0 } ?: forkHevcBitDepth(codecs),
            transfer = when (f.colorInfo?.colorTransfer) {
                C.COLOR_TRANSFER_ST2084 -> "pq"
                C.COLOR_TRANSFER_HLG -> "hlg"
                C.COLOR_TRANSFER_SDR -> "sdr"
                else -> null
            },
            primaries = when (f.colorInfo?.colorSpace) {
                C.COLOR_SPACE_BT709 -> "bt.709"
                C.COLOR_SPACE_BT601 -> "bt.601"
                C.COLOR_SPACE_BT2020 -> "bt.2020"
                else -> null
            },
            dolbyVisionProfile = forkDolbyVisionProfile(codecs),
            decoder = decoder,
            hardwareDecoder = decoder?.let(::forkIsHardwareDecoder),
        )
    }

    private fun audioOf(f: Format, selected: Boolean) = ForkAudioRaw(
        codec = CustomDefaultTrackNameProvider.resolveCodecName(f.sampleMimeType, f.codecs) ?: f.sampleMimeType,
        channels = f.channelCount.takeIf { it > 0 },
        bitrateBps = f.averageBitrate.takeIf { it > 0 }?.toLong(),
        sampleRate = f.sampleRate.takeIf { it > 0 },
        language = f.language,
        title = f.label,
        selected = selected,
        default = f.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0,
    )

    private fun subtitleOf(f: Format, selected: Boolean) = ForkSubtitleRaw(
        format = f.sampleMimeType,
        language = f.language,
        title = f.label,
        forced = f.selectionFlags and C.SELECTION_FLAG_FORCED != 0,
        default = f.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0,
        selected = selected,
    )
}

/** Dolby Vision streams carry a generic MIME type; the base codec is in the codecs string. */
internal fun forkExoVideoCodec(f: Format): String? {
    val codecs = f.codecs.orEmpty().lowercase()
    if (f.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION) {
        return when {
            codecs.startsWith("dvhe") || codecs.startsWith("dvh1") -> "HEVC"
            codecs.startsWith("dvav") || codecs.startsWith("dva1") -> "AVC"
            codecs.startsWith("dav1") -> "AV1"
            else -> null
        }
    }
    return CustomDefaultTrackNameProvider.resolveCodecName(f.sampleMimeType, f.codecs) ?: f.sampleMimeType
}

/** "avc1.640028" is High profile, level 4.0; "hvc1.2.4.L150" is Main 10. Other strings give no profile. */
internal fun forkVideoProfile(codecs: String): String? {
    val c = codecs.trim().lowercase()
    val avc = Regex("""^avc[13]\.([0-9a-f]{2})[0-9a-f]{2}([0-9a-f]{2})""").find(c)
    if (avc != null) {
        val profile = when (avc.groupValues[1].toInt(16)) {
            66 -> "Baseline"
            77 -> "Main"
            88 -> "Extended"
            100 -> "High"
            110 -> "High 10"
            122 -> "High 4:2:2"
            244 -> "High 4:4:4"
            else -> return null
        }
        val level = avc.groupValues[2].toInt(16)
        return "$profile, level ${level / 10}.${level % 10}"
    }
    val hevc = Regex("""^h(?:ev|vc)1\.(\d+)\.""").find(c)
    if (hevc != null) {
        return when (hevc.groupValues[1]) {
            "1" -> "Main"
            "2" -> "Main 10"
            else -> null
        }
    }
    return null
}

internal fun forkHevcBitDepth(codecs: String): Int? {
    val c = codecs.trim().lowercase()
    return if (c.startsWith("hvc1.2.") || c.startsWith("hev1.2.")) 10 else null
}

/** "dvhe.08.06" is Dolby Vision profile 8. */
internal fun forkDolbyVisionProfile(codecs: String): String? =
    Regex("""^(?:dvhe|dvh1|dvav|dva1|dav1)\.(\d{2})""").find(codecs.trim().lowercase())?.groupValues?.get(1)?.toInt()?.toString()

/** Decoder names that Android gives software codecs; null when the name says neither way. */
internal fun forkIsHardwareDecoder(name: String): Boolean? {
    val n = name.lowercase()
    return when {
        n.contains("omx.google") || n.contains("c2.android") || n.contains("ffmpeg") || n.contains("software") -> false
        n.contains("omx.") || n.contains("c2.") || n.contains("mediacodec") -> true
        else -> null
    }
}
