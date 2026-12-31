package com.nuvio.app.features.profiles

import com.nuvio.app.core.ui.NuvioToastController
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.profile_already_active
import org.jetbrains.compose.resources.getString

internal sealed interface RememberedStartup {
    data object None : RememberedStartup
    data class Enter(val profile: NuvioProfile) : RememberedStartup
    data class Unlock(val profile: NuvioProfile) : RememberedStartup
}

internal fun rememberedStartup(
    profiles: List<NuvioProfile>,
    rememberLastProfileEnabled: Boolean,
    hasEverSelectedProfile: Boolean,
    activeProfileIndex: Int,
): RememberedStartup {
    if (!rememberLastProfileEnabled || !hasEverSelectedProfile) return RememberedStartup.None
    val profile = profiles.find { it.profileIndex == activeProfileIndex } ?: return RememberedStartup.None
    return if (profile.pinEnabled) RememberedStartup.Unlock(profile) else RememberedStartup.Enter(profile)
}

internal fun routeProfileSelection(
    profile: NuvioProfile,
    isEditMode: Boolean,
    activeProfileIndex: Int? = null,
    onEditProfile: (NuvioProfile) -> Unit,
    onActiveProfileSelected: (NuvioProfile) -> Unit,
    onPinRequired: (NuvioProfile) -> Unit,
    onProfileSelected: (NuvioProfile) -> Unit,
) {
    when {
        isEditMode -> onEditProfile(profile)
        profile.profileIndex == activeProfileIndex -> onActiveProfileSelected(profile)
        profile.pinEnabled -> onPinRequired(profile)
        else -> onProfileSelected(profile)
    }
}

internal suspend fun showAlreadyActiveProfileToast(profile: NuvioProfile) {
    NuvioToastController.show(getString(Res.string.profile_already_active, profile.name))
}

// fork:app:profile-gate: restored-gate guards used by AppGate (PIN unlock survives recreation, edited profile survives recreation).
/**
 * Set once any profile has been selected in this process. A restored Activity can bring back a
 * saved gate screen of Main after the process was killed; nothing was verified in the new
 * process, so the gate must run again instead of showing a locked profile.
 */
internal object ProfileUnlockSession {
    var hasSelection: Boolean = false
        private set

    fun markSelected() {
        hasSelection = true
    }
}

internal fun shouldResetRestoredGate(gateIsMain: Boolean, selectedThisProcess: Boolean): Boolean =
    gateIsMain && !selectedThisProcess

internal fun profileEditRequiresUnlock(profile: NuvioProfile?): Boolean = profile?.pinEnabled == true

internal fun pinChangeMissingCurrentPin(profile: NuvioProfile?, currentPin: String?): Boolean =
    profile?.pinEnabled == true && currentPin.isNullOrBlank()

/**
 * Finds the profile to edit after the gate was restored with only its saved index. A profile with
 * a PIN is not returned: the PIN unlock that guards editing ran in the old process, so the user
 * goes back to the profile list and unlocks again.
 */
internal fun restoredEditProfile(index: Int?, profiles: List<NuvioProfile>): NuvioProfile? =
    index?.let { wanted -> profiles.firstOrNull { it.profileIndex == wanted && !profileEditRequiresUnlock(it) } }
