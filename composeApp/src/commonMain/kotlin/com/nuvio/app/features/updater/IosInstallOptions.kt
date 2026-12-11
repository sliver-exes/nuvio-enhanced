package com.nuvio.app.features.updater

enum class IosInstallOption { LiveContainer, SideStore, AltStore, ShareIpa, Safari, Cancel }

/**
 * Option order for the iOS update sheet: the host this process runs in first (LiveContainer when
 * it hosts us, SideStore otherwise), then AltStore, the share sheet, Safari and Cancel.
 */
internal fun iosInstallOptions(host: LiveContainerMode): List<IosInstallOption> = listOf(
    if (host == LiveContainerMode.None) IosInstallOption.SideStore else IosInstallOption.LiveContainer,
    IosInstallOption.AltStore,
    IosInstallOption.ShareIpa,
    IosInstallOption.Safari,
    IosInstallOption.Cancel,
)

/** An update is only installable on iOS when its asset is an IPA; an Android-only release must not be offered. */
internal fun AppUpdate.hasIpaAsset(): Boolean = assetName.endsWith(".ipa", ignoreCase = true)

internal fun altStoreInstallUrl(ipaUrl: String): String = "altstore://install?url=${percentEncode(ipaUrl)}"
