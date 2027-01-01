package com.nuvio.app.features.profiles

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.nuvio.app.features.streams.epochMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Offline PIN lockout. A PIN checked against the cached verifier has no server to rate-limit it,
 * so the device keeps the failure count and the lock under [PIN_ATTEMPT_STORAGE_OFFSET] + index.
 * Fork-only; `ProfileRepository.verifyPinLocally` calls it through `ForkSyncHooks`.
 */
internal object ProfilePinLockout {
    private val json = Json { ignoreUnknownKeys = true }

    private fun key(profileIndex: Int) = PIN_ATTEMPT_STORAGE_OFFSET + profileIndex

    private fun load(profileIndex: Int): PinAttemptState {
        val raw = ProfilePinCacheStorage.loadPayload(key(profileIndex)).orEmpty().trim()
        if (raw.isEmpty()) return PinAttemptState()
        return runCatching { json.decodeFromString<PinAttemptState>(raw) }.getOrDefault(PinAttemptState())
    }

    /** Seconds the profile stays locked, 0 when a PIN may be tried now. */
    fun lockedSeconds(profileIndex: Int): Int =
        load(profileIndex).remainingLockSeconds(epochMs(), bootUptimeMs(), bootId())

    /** Records a wrong PIN; returns the seconds it locks for, 0 while free attempts remain. */
    fun recordFailure(profileIndex: Int): Int {
        val next = load(profileIndex).afterFailure(epochMs(), bootUptimeMs(), bootId())
        ProfilePinCacheStorage.savePayload(key(profileIndex), json.encodeToString(next))
        return next.remainingLockSeconds(epochMs(), bootUptimeMs(), bootId())
    }

    fun clear(profileIndex: Int) = ProfilePinCacheStorage.removePayload(key(profileIndex))
}

/**
 * Removes the device-local lock data of a profile: the offline PIN verifier (Keystore/Keychain
 * backed) and the primary profile's biometric key. Returns false when either could not be
 * confirmed removed. Fork-only; called through `ForkSyncHooks`.
 */
internal suspend fun forgetLocalProfileLock(profileIndex: Int, userId: String, clearPinCache: Boolean): Boolean =
    withContext(NonCancellable) {
        withContext(Dispatchers.IO) {
            val cacheRemoved = if (clearPinCache) {
                runCatching { ProfilePinCacheStorage.removePayload(profileIndex) }.getOrDefault(false)
            } else {
                true
            }
            val biometricRemoved = runCatching { ProfileBiometricAuth.disable(profileIndex, userId) }.getOrDefault(false)
            cacheRemoved && biometricRemoved
        }
    }

/**
 * Hides a locked profile's edit screen behind its PIN (or biometric on the primary profile) for
 * this visit. Returns true while the gate is showing, so the caller draws nothing else.
 * Hook: `ProfileEditScreen` (`// fork:sync:edit-gate`).
 */
@Composable
internal fun ProfileEditLockGate(
    profile: NuvioProfile?,
    isNew: Boolean,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
): Boolean {
    var unlocked by rememberSaveable { mutableStateOf(false) }
    if (isNew || unlocked || !profileEditRequiresUnlock(profile) || profile == null) return false

    val biometricEligible = profile.profileIndex == 1 && profile.userId.isNotBlank()
    var biometricPending by remember { mutableStateOf(biometricEligible) }

    LaunchedEffect(profile.profileIndex, profile.userId) {
        if (!biometricEligible) return@LaunchedEffect
        val result = try {
            ProfileBiometricAuth.authenticate(profile.profileIndex, profile.userId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A platform failure is never an unlock; fall back to the PIN prompt.
            ProfileBiometricResult.Failed
        }
        if (result == ProfileBiometricResult.Success) unlocked = true else biometricPending = false
    }

    Box(modifier = modifier.background(MaterialTheme.colorScheme.background))
    if (!biometricPending) {
        PinEntryDialog(
            profileName = profile.name,
            onVerify = { pin -> ProfileRepository.verifyPin(profile.profileIndex, pin) },
            onVerified = { unlocked = true },
            onDismiss = onCancel,
        )
    }
    return true
}
