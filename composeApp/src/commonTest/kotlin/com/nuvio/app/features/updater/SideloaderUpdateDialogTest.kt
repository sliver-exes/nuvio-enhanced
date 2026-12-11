package com.nuvio.app.features.updater

import kotlin.test.Test
import kotlin.test.assertEquals

class SideloaderUpdateDialogTest {
    private val ipa = "https://github.com/sliver-exes/nuvio-enhanced/releases/download/v1.2.3/Nuvio Enhanced.ipa"

    @Test
    fun installLinksCarryTheEncodedIpaUrl() {
        val encoded = "https%3A%2F%2Fgithub.com%2Fsliver-exes%2Fnuvio-enhanced%2Freleases%2Fdownload%2Fv1.2.3%2FNuvio%20Enhanced.ipa"
        assertEquals("sidestore://install?url=$encoded", sideStoreInstallUrl(ipa))
        assertEquals("livecontainer://install?url=$encoded", liveContainerInstallUrl(ipa))
    }

    @Test
    fun liveContainerPageUrlCarriesTheEncodedIpaInTheHash() {
        val encoded = "https%3A%2F%2Fgithub.com%2Fsliver-exes%2Fnuvio-enhanced%2Freleases%2Fdownload%2Fv1.2.3%2FNuvio%20Enhanced.ipa"
        assertEquals(
            "https://sliver-exes.github.io/nuvio-enhanced/lc-install.html#url=$encoded",
            liveContainerPageUrl(ipa),
        )
    }

    @Test
    fun liveContainerLaunchUrlTargetsTheUi() {
        assertEquals("livecontainer://livecontainer-launch?bundle-name=ui", LIVECONTAINER_OPEN_UI_URL)
    }

    @Test
    fun encodesNonAsciiAsUtf8() {
        assertEquals("%C3%A9", percentEncode("é"))
    }
}

class IosInstallOptionsTest {
    @Test
    fun outsideLiveContainerSideStoreLeads() {
        assertEquals(
            listOf(
                IosInstallOption.SideStore, IosInstallOption.AltStore, IosInstallOption.ShareIpa,
                IosInstallOption.Safari, IosInstallOption.Later, IosInstallOption.SkipVersion,
            ),
            iosInstallOptions(LiveContainerMode.None),
        )
    }

    @Test
    fun insideLiveContainerItLeadsInBothModes() {
        listOf(LiveContainerMode.Classic, LiveContainerMode.Multitask).forEach { mode ->
            assertEquals(
                listOf(
                    IosInstallOption.LiveContainer, IosInstallOption.AltStore, IosInstallOption.ShareIpa,
                    IosInstallOption.Safari, IosInstallOption.Later, IosInstallOption.SkipVersion,
                ),
                iosInstallOptions(mode),
            )
        }
    }

    @Test
    fun altStoreLinkCarriesTheEncodedIpaUrl() {
        assertEquals(
            "altstore://install?url=https%3A%2F%2Fexample.com%2Fa%20b.ipa",
            altStoreInstallUrl("https://example.com/a b.ipa"),
        )
    }

    @Test
    fun onlyIpaAssetsAreOffered() {
        fun update(name: String) = AppUpdate("v1", "v1", "", null, name, "https://example.com/$name", null)
        assertEquals(true, update("Nuvio.IPA").hasIpaAsset())
        assertEquals(false, update("Nuvio.apk").hasIpaAsset())
    }
}
