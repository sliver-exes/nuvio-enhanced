package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlatformDolbyDecoderPolicyTest {
    @Test
    fun googleDevicesAndDevicesThatAlreadyFailedHideThePlatformDecoders() {
        assertTrue(shouldHidePlatformDolbyDecoders("Google", failedBefore = false))
        assertTrue(shouldHidePlatformDolbyDecoders("google", failedBefore = false))
        assertTrue(shouldHidePlatformDolbyDecoders("samsung", failedBefore = true))
    }

    @Test
    fun otherDevicesKeepThePlatformDecoders() {
        assertFalse(shouldHidePlatformDolbyDecoders("samsung", failedBefore = false))
        assertFalse(shouldHidePlatformDolbyDecoders("OnePlus", failedBefore = false))
        assertFalse(shouldHidePlatformDolbyDecoders(null, failedBefore = false))
    }

    @Test
    fun onlyDolbyNamedDecodersOfTheDolbyFamilyAreHidden() {
        val eac3 = "audio/eac3"
        assertTrue(isHiddenPlatformDolbyDecoder(eac3, "c2.dolby.eac3.decoder.eac3", hidePlatformDecoders = true))
        assertTrue(isHiddenPlatformDolbyDecoder("audio/ac3", "OMX.Dolby.AC3", hidePlatformDecoders = true))
        assertTrue(isHiddenPlatformDolbyDecoder("audio/eac3-joc", "c2.dolby.eac3.decoder.eac3", hidePlatformDecoders = true))
        assertFalse(isHiddenPlatformDolbyDecoder(eac3, "c2.dolby.eac3.decoder.eac3", hidePlatformDecoders = false))
        assertFalse(isHiddenPlatformDolbyDecoder(eac3, "c2.android.eac3.decoder", hidePlatformDecoders = true))
        assertFalse(isHiddenPlatformDolbyDecoder("audio/mp4a-latm", "c2.dolby.aac.decoder", hidePlatformDecoders = true))
    }

    @Test
    fun aDolbyDecoderFailureTriggersTheFfmpegRetry() {
        assertTrue(isPlatformDolbyDecoderFailure(true, "c2.dolby.eac3.decoder.eac3", "audio/eac3"))
        assertTrue(isPlatformDolbyDecoderFailure(true, "c2.dolby.eac3.decoder.eac3", null))
        assertFalse(isPlatformDolbyDecoderFailure(false, "c2.dolby.eac3.decoder.eac3", "audio/eac3"))
        assertFalse(isPlatformDolbyDecoderFailure(true, "ffmpegLavc60.3.100-eac3", "audio/eac3"))
        assertFalse(isPlatformDolbyDecoderFailure(true, null, "audio/eac3"))
        assertFalse(isPlatformDolbyDecoderFailure(true, "c2.dolby.eac3.decoder.eac3", "video/hevc"))
    }
}
