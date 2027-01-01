package com.nuvio.app.features.settings

import androidx.compose.runtime.Composable
import com.nuvio.app.features.tracking.TrackingProviderId
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_tracking_connect_first
import org.jetbrains.compose.resources.stringResource

/**
 * AniList, WeTrakr and PublicMetaDB rate through `ForkRatingAdapter`; this lists them in the
 * Ratings source picker beside upstream's Trakt, Simkl and MDBList.
 * Used by `TrackingSettingsPage` (`// fork:sync:rating-sources`).
 */
@Composable
internal fun forkRatingSourceOptions(
    anilistConnected: Boolean,
    wetrakrConnected: Boolean,
    publicMetaDbConnected: Boolean,
): List<TrackingPickerOption<TrackingProviderId?>> = listOf(
    forkRatingOption(TrackingProviderId.ANILIST, TrackingBrand.ANILIST, anilistConnected),
    forkRatingOption(TrackingProviderId.WETRAKR, TrackingBrand.WETRAKR, wetrakrConnected),
    forkRatingOption(TrackingProviderId.PUBLICMETADB, TrackingBrand.PUBLICMETADB, publicMetaDbConnected),
)

@Composable
private fun forkRatingOption(
    id: TrackingProviderId,
    brand: TrackingBrand,
    connected: Boolean,
): TrackingPickerOption<TrackingProviderId?> = TrackingPickerOption(
    value = id,
    title = id.displayName,
    enabled = connected,
    unavailableReason = if (connected) null else stringResource(Res.string.settings_tracking_connect_first, brand.displayName),
)
