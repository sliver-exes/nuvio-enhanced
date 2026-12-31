package com.nuvio.app.features.tracking

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.settings.SettingsGroupDivider
import com.nuvio.app.features.settings.SettingsSwitchRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_tracking_in_app_rating
import nuvio.composeapp.generated.resources.settings_tracking_in_app_rating_description
import nuvio.composeapp.generated.resources.settings_tracking_rating_provider
import nuvio.composeapp.generated.resources.settings_tracking_rating_provider_description
import org.jetbrains.compose.resources.stringResource

/**
 * fork:tracking:rating-prefs - 4.3.1's device-local rating choices on top of upstream's single rating source:
 * the "In-app rating" switch (off hides the rating UI and stops writes) and a switch per connected tracker
 * (off keeps that tracker out of the rating writes). The values live in the same per-profile keys 4.3.1 wrote
 * (see [ForkRatingPrefsStorage]), so what users chose then still applies after the update.
 */
internal data class ForkRatingPrefsState(
    val profileId: Int = -1,
    val inAppEnabled: Boolean = true,
    val disabledProviders: Set<TrackingProviderId> = emptySet(),
)

internal object ForkRatingPrefs {
    private val _state = MutableStateFlow(ForkRatingPrefsState())
    val state: StateFlow<ForkRatingPrefsState> = _state.asStateFlow()

    /** Reads the stored choices of [profileId]; a profile that never chose gets rating on and every tracker enabled. */
    internal fun load(profileId: Int): ForkRatingPrefsState = ForkRatingPrefsState(
        profileId = profileId,
        inAppEnabled = ForkRatingPrefsStorage.loadInAppEnabled(profileId) ?: true,
        disabledProviders = ForkRatingPrefsStorage.loadDisabledProviders(profileId)
            .orEmpty()
            .split(',')
            .mapNotNull(TrackingProviderId::fromStorage)
            .toSet(),
    )

    private fun current(): ForkRatingPrefsState {
        val profileId = ProfileRepository.activeProfileId
        if (_state.value.profileId != profileId) _state.value = load(profileId)
        return _state.value
    }

    fun inAppEnabled(): Boolean = current().inAppEnabled

    fun providerEnabled(id: TrackingProviderId): Boolean = id !in current().disabledProviders

    fun setInAppEnabled(enabled: Boolean) {
        val profileId = current().profileId
        _state.update { it.copy(inAppEnabled = enabled) }
        ForkRatingPrefsStorage.saveInAppEnabled(profileId, enabled)
    }

    fun setProviderEnabled(id: TrackingProviderId, enabled: Boolean) {
        val profileId = current().profileId
        val next = _state.value.disabledProviders.let { if (enabled) it - id else it + id }
        _state.update { it.copy(disabledProviders = next) }
        ForkRatingPrefsStorage.saveDisabledProviders(profileId, next.joinToString(",") { it.storageId })
    }

    /** Settings rows under the rating-source row: the in-app switch, then one switch per connected rating tracker. */
    @Composable
    fun SettingsRows(isTablet: Boolean, connected: Set<TrackingProviderId>) {
        current() // loads the active profile's choices before the first read
        val shown by state.collectAsState()
        val providers = TrackingProviderRegistry.ratingProviders().map { it.providerId }.filter { it in connected }
        if (providers.isEmpty()) return
        SettingsGroupDivider(isTablet = isTablet)
        SettingsSwitchRow(
            title = stringResource(Res.string.settings_tracking_in_app_rating),
            description = stringResource(Res.string.settings_tracking_in_app_rating_description),
            checked = shown.inAppEnabled,
            isTablet = isTablet,
            onCheckedChange = ::setInAppEnabled,
        )
        if (!shown.inAppEnabled) return
        providers.forEach { id ->
            SettingsGroupDivider(isTablet = isTablet)
            SettingsSwitchRow(
                title = stringResource(Res.string.settings_tracking_rating_provider, id.displayName),
                description = stringResource(Res.string.settings_tracking_rating_provider_description, id.displayName),
                checked = id !in shown.disabledProviders,
                isTablet = isTablet,
                onCheckedChange = { setProviderEnabled(id, it) },
            )
        }
    }
}

/** Device-local, per profile; kept out of the profile sync payload like in 4.3.1. */
internal expect object ForkRatingPrefsStorage {
    fun loadDisabledProviders(profileId: Int): String?
    fun saveDisabledProviders(profileId: Int, value: String)
    fun loadInAppEnabled(profileId: Int): Boolean?
    fun saveInAppEnabled(profileId: Int, enabled: Boolean)
}
