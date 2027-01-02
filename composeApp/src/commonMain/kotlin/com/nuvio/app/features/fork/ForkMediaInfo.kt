package com.nuvio.app.features.fork

import com.nuvio.app.features.player.formatSampleRate
import com.nuvio.app.features.player.resolutionLabel
import kotlin.math.roundToInt
import kotlin.math.roundToLong

// fork:player:media-info - what the player reports about the file it is playing, as raw facts, and the rows the info
// sheet shows. Engines (ExoPlayer, libmpv on Android, libmpv on iOS) fill [ForkMediaRaw]; a field the engine does not
// know stays null and its row is left out. Nothing here estimates a value.

data class ForkMediaRaw(
    val container: String? = null,
    val fileSizeBytes: Long? = null,
    /** Whole-file bitrate as the engine reports it, in bits per second. */
    val bitrateBps: Long? = null,
    val durationMs: Long? = null,
    val video: ForkVideoRaw? = null,
    val audio: List<ForkAudioRaw> = emptyList(),
    val subtitles: List<ForkSubtitleRaw> = emptyList(),
)

data class ForkVideoRaw(
    val codec: String? = null,
    val profile: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val displayWidth: Int? = null,
    val displayHeight: Int? = null,
    val frameRate: Double? = null,
    val bitrateBps: Long? = null,
    val bitDepth: Int? = null,
    /** "pq", "hlg" or "sdr"; null when the stream does not say. */
    val transfer: String? = null,
    val primaries: String? = null,
    val dolbyVisionProfile: String? = null,
    val hdr10Plus: Boolean = false,
    val decoder: String? = null,
    /** True for a hardware decoder, false for software, null when the engine cannot tell. */
    val hardwareDecoder: Boolean? = null,
)

data class ForkAudioRaw(
    val codec: String? = null,
    val channels: Int? = null,
    /** The engine's own layout name (mpv: "5.1(side)"), when it gives one. */
    val channelLayout: String? = null,
    val bitrateBps: Long? = null,
    val sampleRate: Int? = null,
    val language: String? = null,
    val title: String? = null,
    val selected: Boolean = false,
    val default: Boolean = false,
)

data class ForkSubtitleRaw(
    val format: String? = null,
    val language: String? = null,
    val title: String? = null,
    val forced: Boolean = false,
    val default: Boolean = false,
    val selected: Boolean = false,
    val external: Boolean = false,
)

internal enum class ForkInfoKey {
    Container, FileSize, Bitrate, Duration, Source,
    Codec, Profile, Resolution, DisplayResolution, FrameRate, BitDepth, DynamicRange, ColorSpace, Decoder, Decoding,
    Channels, SampleRate, Language, Title, Forced, Default, External,
}

internal enum class ForkSectionKind { General, Video, Audio, Subtitle }

/** A row shows [value]; a [flag] row has no text and reads "Yes". */
/** The Decoding row carries "hardware" or "software"; the sheet words it. */
internal data class ForkInfoRow(val key: ForkInfoKey, val value: String = "", val flag: Boolean = false)

/** [number] counts the tracks of an audio or subtitle kind from 1. */
internal data class ForkInfoSection(
    val kind: ForkSectionKind,
    val rows: List<ForkInfoRow>,
    val number: Int = 0,
    val selected: Boolean = false,
)

internal fun forkMediaInfoSections(raw: ForkMediaRaw, sourceHost: String?): List<ForkInfoSection> = buildList {
    val general = buildRows {
        text(ForkInfoKey.Container, raw.container?.let(::forkContainerLabel))
        text(ForkInfoKey.FileSize, raw.fileSizeBytes?.let(::forkFormatFileSize))
        text(ForkInfoKey.Bitrate, (raw.bitrateBps ?: forkAverageBitrate(raw.fileSizeBytes, raw.durationMs))?.let(::forkFormatBitrate))
        text(ForkInfoKey.Duration, raw.durationMs?.let(::forkFormatDuration))
        text(ForkInfoKey.Source, sourceHost)
    }
    if (general.isNotEmpty()) add(ForkInfoSection(ForkSectionKind.General, general))

    raw.video?.let { v ->
        val rows = buildRows {
            text(ForkInfoKey.Codec, forkCodecLabel(v.codec))
            text(ForkInfoKey.Profile, v.profile.clean())
            text(ForkInfoKey.Resolution, forkResolution(v.width, v.height))
            val sameAsOriginal = v.displayWidth == v.width && v.displayHeight == v.height
            if (!sameAsOriginal) text(ForkInfoKey.DisplayResolution, forkResolution(v.displayWidth, v.displayHeight))
            text(ForkInfoKey.FrameRate, v.frameRate?.let(::forkFormatFrameRate))
            text(ForkInfoKey.Bitrate, v.bitrateBps?.let(::forkFormatBitrate))
            text(ForkInfoKey.BitDepth, v.bitDepth?.takeIf { it > 0 }?.let { "$it-bit" })
            text(ForkInfoKey.DynamicRange, forkDynamicRange(v))
            text(ForkInfoKey.ColorSpace, forkColorLabel(v.primaries))
            text(ForkInfoKey.Decoder, v.decoder.clean())
            text(
                ForkInfoKey.Decoding,
                when (v.hardwareDecoder) {
                    true -> "hardware"
                    false -> "software"
                    null -> null
                },
            )
        }
        if (rows.isNotEmpty()) add(ForkInfoSection(ForkSectionKind.Video, rows))
    }

    raw.audio.forEachIndexed { index, a ->
        val rows = buildRows {
            text(ForkInfoKey.Codec, forkCodecLabel(a.codec))
            text(ForkInfoKey.Channels, forkFormatChannels(a.channels, a.channelLayout))
            text(ForkInfoKey.Bitrate, a.bitrateBps?.let(::forkFormatBitrate))
            text(ForkInfoKey.SampleRate, a.sampleRate?.takeIf { it > 0 }?.let(::formatSampleRate))
            text(ForkInfoKey.Language, a.language.clean())
            text(ForkInfoKey.Title, a.title.clean())
            flag(ForkInfoKey.Default, a.default)
        }
        if (rows.isNotEmpty()) add(ForkInfoSection(ForkSectionKind.Audio, rows, number = index + 1, selected = a.selected))
    }

    raw.subtitles.forEachIndexed { index, s ->
        val rows = buildRows {
            text(ForkInfoKey.Codec, s.format.clean()?.let(::forkSubtitleFormatLabel))
            text(ForkInfoKey.Language, s.language.clean())
            text(ForkInfoKey.Title, s.title.clean())
            flag(ForkInfoKey.Forced, s.forced)
            flag(ForkInfoKey.Default, s.default)
            flag(ForkInfoKey.External, s.external)
        }
        if (rows.isNotEmpty()) add(ForkInfoSection(ForkSectionKind.Subtitle, rows, number = index + 1, selected = s.selected))
    }
}

private class RowBuilder {
    val out = mutableListOf<ForkInfoRow>()
    fun text(key: ForkInfoKey, value: String?) {
        if (!value.isNullOrBlank()) out += ForkInfoRow(key, value)
    }
    fun flag(key: ForkInfoKey, on: Boolean) {
        if (on) out += ForkInfoRow(key, flag = true)
    }
}

private inline fun buildRows(block: RowBuilder.() -> Unit): List<ForkInfoRow> = RowBuilder().apply(block).out

private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() && !it.equals("und", true) && !it.equals("unknown", true) }

/** Size over duration, the whole-file average that ffprobe also reports; null unless both are known. */
internal fun forkAverageBitrate(sizeBytes: Long?, durationMs: Long?): Long? {
    if (sizeBytes == null || durationMs == null || sizeBytes <= 0L || durationMs <= 0L) return null
    return sizeBytes * 8_000L / durationMs
}

/** 3600000 -> "1:00:00", 59000 -> "0:59"; a duration of zero or less is unknown. */
internal fun forkFormatDuration(ms: Long): String? {
    if (ms <= 0L) return null
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "$h:${m.pad2()}:${s.pad2()}" else "$m:${s.pad2()}"
}

private fun Long.pad2(): String = if (this < 10) "0$this" else "$this"

/** Bits per second as "8.5 Mbps", "640 kbps" or "900 bps"; zero or less is unknown. */
internal fun forkFormatBitrate(bps: Long): String? = when {
    bps <= 0L -> null
    bps >= 1_000_000L -> "${oneDecimal(bps / 1_000_000.0)} Mbps"
    bps >= 1_000L -> "${(bps / 1_000.0).roundToLong()} kbps"
    else -> "$bps bps"
}

/** Binary units, one decimal: "1.4 GB", "712 MB"; zero or less is unknown. */
internal fun forkFormatFileSize(bytes: Long): String? {
    if (bytes <= 0L) return null
    val kb = 1024.0
    return when {
        bytes >= kb * kb * kb -> "${oneDecimal(bytes / (kb * kb * kb))} GB"
        bytes >= kb * kb -> "${oneDecimal(bytes / (kb * kb))} MB"
        bytes >= kb -> "${(bytes / kb).roundToLong()} KB"
        else -> "$bytes B"
    }
}

internal fun forkFormatFrameRate(fps: Double): String? {
    if (fps <= 0.0) return null
    val thousandths = (fps * 1000).roundToLong()
    val whole = thousandths / 1000
    val frac = (thousandths % 1000).toString().padStart(3, '0').trimEnd('0')
    return (if (frac.isEmpty()) "$whole" else "$whole.$frac") + " fps"
}

private fun oneDecimal(value: Double): String {
    val tenths = (value * 10).roundToInt()
    val whole = tenths / 10
    val frac = tenths % 10
    return if (frac == 0) "$whole" else "$whole.$frac"
}

/** "3840 × 2160 (4K)"; null unless both sides are known. */
internal fun forkResolution(width: Int?, height: Int?): String? {
    if (width == null || height == null || width <= 0 || height <= 0) return null
    return "$width × $height (${resolutionLabel(width, height)})"
}

/** Speaker layout from the engine's own name when it has one ("5.1(side)" is 5.1), else from the channel count. */
internal fun forkFormatChannels(channels: Int?, layout: String?): String? {
    val name = layout?.trim()?.lowercase().orEmpty()
    val fromLayout = when {
        name == "mono" -> "Mono"
        name == "stereo" -> "Stereo"
        Regex("""^\d\.\d""").containsMatchIn(name) -> name.substringBefore('(')
        else -> null
    }
    if (fromLayout != null) return fromLayout
    val count = channels?.takeIf { it > 0 } ?: return null
    return when (count) {
        1 -> "Mono"
        2 -> "Stereo"
        3 -> "2.1"
        4 -> "4.0"
        6 -> "5.1"
        7 -> "6.1"
        8 -> "7.1"
        else -> "$count channels"
    }
}

/** Dolby Vision wins over the base layer's transfer; null when the stream states neither. */
internal fun forkDynamicRange(v: ForkVideoRaw): String? {
    val dv = v.dolbyVisionProfile?.trim()?.takeIf { it.isNotEmpty() && it != "0" && !it.equals("none", true) }
    if (dv != null) return "Dolby Vision (profile $dv)"
    return when (v.transfer) {
        "pq" -> if (v.hdr10Plus) "HDR10+" else "HDR10"
        "hlg" -> "HLG"
        "sdr" -> "SDR"
        else -> null
    }
}

internal fun forkColorLabel(token: String?): String? {
    val t = token.clean() ?: return null
    val lower = t.lowercase()
    return when {
        lower.startsWith("bt.") -> t.uppercase()
        lower == "display-p3" -> "Display P3"
        lower == "dci-p3" -> "DCI-P3"
        else -> t
    }
}

/** A container as the engine names it: mpv's "matroska,webm" is Matroska, ExoPlayer's MIME type likewise. */
internal fun forkContainerLabel(raw: String): String? {
    val t = raw.trim().lowercase()
    if (t.isEmpty()) return null
    return when {
        "matroska" in t || "mkv" in t -> if ("webm" in t && "matroska" !in t) "WebM" else "Matroska"
        "webm" in t -> "WebM"
        "mp4" in t || "mov" in t || "m4a" in t -> if ("quicktime" in t) "QuickTime" else "MP4"
        "mpegts" in t || "mp2t" in t || t == "ts" -> "MPEG-TS"
        "avi" in t -> "AVI"
        "flv" in t -> "FLV"
        "hls" in t || "mpegurl" in t -> "HLS"
        "dash" in t -> "DASH"
        else -> raw.trim()
    }
}

/** One spelling per codec, whichever engine named it ("h264", "avc1", "AVC" and "H.264" all read "H.264 (AVC)"). */
internal fun forkCodecLabel(raw: String?): String? {
    val t = raw.clean() ?: return null
    val key = t.lowercase().replace("-", "").replace(".", "").replace("_", "").replace(" ", "")
    return when {
        key == "h264" || key == "avc" || key.startsWith("avc1") || key.startsWith("avc3") -> "H.264 (AVC)"
        key == "h265" || key == "hevc" || key.startsWith("hev1") || key.startsWith("hvc1") -> "H.265 (HEVC)"
        key == "av1" || key.startsWith("av01") -> "AV1"
        key == "vp9" || key.startsWith("vp09") -> "VP9"
        key == "vp8" -> "VP8"
        key == "mpeg4" -> "MPEG-4"
        key == "mpeg2video" || key == "mpeg2" -> "MPEG-2"
        key == "vc1" -> "VC-1"
        key == "aac" || key.startsWith("mp4a") -> "AAC"
        key == "ac3" -> "AC-3"
        key == "eac3" -> "E-AC-3"
        key == "eac3joc" -> "E-AC-3 JOC"
        key == "truehd" -> "TrueHD"
        key == "dts" -> "DTS"
        key == "dtshd" || key == "dtshdma" -> "DTS-HD"
        key == "mp3" -> "MP3"
        key == "opus" -> "Opus"
        key == "vorbis" -> "Vorbis"
        key == "flac" -> "FLAC"
        key.startsWith("pcm") -> "PCM"
        else -> t
    }
}

internal fun forkSubtitleFormatLabel(raw: String): String {
    val key = raw.trim().lowercase()
    return when (key) {
        "subrip", "srt", "application/x-subrip" -> "SubRip (SRT)"
        "ass", "ssa", "text/x-ssa" -> "ASS/SSA"
        "webvtt", "vtt", "text/vtt" -> "WebVTT"
        "hdmv_pgs_subtitle", "pgs", "pgssub", "application/pgs" -> "PGS"
        "dvd_subtitle", "dvdsub", "application/dvbsubs" -> "VobSub"
        "mov_text", "tx3g", "application/x-quicktime-tx3g" -> "MP4 text"
        "eia_608", "cea608", "application/cea-608" -> "CEA-608"
        "cea708", "application/cea-708" -> "CEA-708"
        else -> raw.trim()
    }
}
