package com.nuvio.app.features.player

import android.os.Build
import androidx.media3.common.MimeTypes

/**
 * Whether the platform's own Dolby AC-3/E-AC-3 MediaCodec decoders (`c2.dolby.*`) may be used.
 *
 * Commit bb94cb1c1 hid them on every device after `c2.dolby.eac3.decoder.eac3` crashed on a Pixel 10 Pro
 * (4K HEVC Dolby Vision + E-AC-3 download). That is the only device the crash was seen on, so the
 * block now applies to Google devices, and to any device where a Dolby decoder failed in this process.
 * Everything else decodes AC-3/E-AC-3 with the platform decoder when one exists and keeps the bundled
 * ffmpeg decoder as the fallback.
 */
internal object PlatformDolbyDecoderPolicy {
    @Volatile
    private var failedInThisProcess = false

    fun hidePlatformDecoders(): Boolean =
        shouldHidePlatformDolbyDecoders(Build.MANUFACTURER, failedInThisProcess)

    /** Called when a platform Dolby decoder failed; the next player built uses ffmpeg for Dolby audio. */
    fun markFailed() {
        failedInThisProcess = true
    }

    fun alreadyFailed(): Boolean = failedInThisProcess
}

internal fun shouldHidePlatformDolbyDecoders(manufacturer: String?, failedBefore: Boolean): Boolean =
    failedBefore || manufacturer.equals("google", ignoreCase = true)

internal fun isDolbyFamilyMime(mimeType: String): Boolean =
    mimeType == MimeTypes.AUDIO_AC3 || mimeType == MimeTypes.AUDIO_E_AC3 || mimeType == MimeTypes.AUDIO_E_AC3_JOC

/** True when the decoder called [decoderName] for [mimeType] must not be offered to the audio renderer. */
internal fun isHiddenPlatformDolbyDecoder(mimeType: String, decoderName: String, hidePlatformDecoders: Boolean): Boolean =
    hidePlatformDecoders && isDolbyFamilyMime(mimeType) && decoderName.contains("dolby", ignoreCase = true)

/** A decoding or init failure that names a Dolby platform decoder and so is worth one retry with ffmpeg. */
internal fun isPlatformDolbyDecoderFailure(errorCodeIsDecoderFailure: Boolean, decoderName: String?, mimeType: String?): Boolean =
    errorCodeIsDecoderFailure &&
        decoderName?.contains("dolby", ignoreCase = true) == true &&
        (mimeType == null || isDolbyFamilyMime(mimeType))
