package com.nuvio.app.features.fork

// fork:player:media-info - libmpv properties to [ForkMediaRaw]. The same code serves Android (libmpv) and iOS (MPVKit):
// both read the property by name and return null when mpv has no value.

/** Reads the current file's facts; [property] returns the string value of an mpv property or null when unavailable. */
internal fun forkMpvMediaRaw(property: (String) -> String?): ForkMediaRaw {
    fun prop(name: String): String? = property(name)?.trim()?.takeIf { it.isNotEmpty() }
    fun long(name: String): Long? = prop(name)?.toDoubleOrNull()?.toLong()?.takeIf { it > 0 }
    fun int(name: String): Int? = prop(name)?.toDoubleOrNull()?.toInt()?.takeIf { it > 0 }
    fun double(name: String): Double? = prop(name)?.toDoubleOrNull()?.takeIf { it > 0.0 }
    fun flag(name: String): Boolean = prop(name) == "yes"

    val count = (prop("track-list/count")?.toIntOrNull() ?: 0).coerceIn(0, 200)
    var video: ForkVideoRaw? = null
    val audio = mutableListOf<ForkAudioRaw>()
    val subtitles = mutableListOf<ForkSubtitleRaw>()
    for (i in 0 until count) {
        val base = "track-list/$i"
        val selected = flag("$base/selected")
        when (prop("$base/type")) {
            "video" -> {
                if (video != null && !selected) continue
                if (prop("$base/albumart") == "yes") continue
                val hwdec = prop("hwdec-current")
                val pixelFormat = prop("video-params/pixelformat")
                video = ForkVideoRaw(
                    codec = prop("$base/codec"),
                    profile = prop("$base/codec-profile"),
                    width = int("$base/demux-w") ?: int("video-params/w"),
                    height = int("$base/demux-h") ?: int("video-params/h"),
                    displayWidth = int("video-params/dw"),
                    displayHeight = int("video-params/dh"),
                    frameRate = double("$base/demux-fps") ?: double("container-fps"),
                    bitrateBps = long("$base/demux-bitrate") ?: long("video-bitrate"),
                    bitDepth = pixelFormat?.let(::forkBitDepthOfPixelFormat),
                    transfer = forkTransferOfMpvGamma(prop("video-params/gamma")),
                    primaries = prop("video-params/primaries"),
                    dolbyVisionProfile = prop("$base/dolby-vision-profile"),
                    decoder = prop("$base/decoder-desc"),
                    hardwareDecoder = when {
                        hwdec == null -> null
                        hwdec == "no" -> false
                        else -> true
                    },
                )
            }
            "audio" -> audio += ForkAudioRaw(
                codec = prop("$base/codec"),
                channels = int("$base/demux-channel-count"),
                channelLayout = prop("$base/demux-channels"),
                bitrateBps = long("$base/demux-bitrate"),
                sampleRate = int("$base/demux-samplerate"),
                language = prop("$base/lang"),
                title = prop("$base/title"),
                selected = selected,
                default = flag("$base/default"),
            )
            "sub" -> subtitles += ForkSubtitleRaw(
                format = prop("$base/codec"),
                language = prop("$base/lang"),
                title = prop("$base/title"),
                forced = flag("$base/forced"),
                default = flag("$base/default"),
                selected = selected,
                external = flag("$base/external"),
            )
        }
    }
    return ForkMediaRaw(
        container = prop("file-format"),
        fileSizeBytes = long("file-size"),
        bitrateBps = null,
        durationMs = double("duration")?.let { (it * 1000).toLong() },
        video = video,
        audio = audio,
        subtitles = subtitles,
    )
}

/** mpv gamma names to "pq", "hlg" or "sdr"; a name that says nothing about the range stays null. */
internal fun forkTransferOfMpvGamma(gamma: String?): String? = when (gamma?.trim()?.lowercase()) {
    "pq" -> "pq"
    "hlg" -> "hlg"
    "bt.1886", "srgb", "gamma2.2", "gamma2.4", "gamma2.6", "gamma1.8", "gamma2.8", "bt.709" -> "sdr"
    else -> null
}

/** yuv420p10le is 10-bit; only names that state the depth, or the plain 8-bit formats, give an answer. */
internal fun forkBitDepthOfPixelFormat(format: String): Int? {
    val f = format.trim().lowercase()
    Regex("""p(9|10|12|14|16)(le|be)?$""").find(f)?.let { return it.groupValues[1].toInt() }
    return if (f in EIGHT_BIT_FORMATS) 8 else null
}

private val EIGHT_BIT_FORMATS = setOf(
    "yuv420p", "yuv422p", "yuv444p", "yuvj420p", "yuvj422p", "yuvj444p", "nv12", "nv21", "rgb24", "bgr24", "rgba", "bgra",
)
