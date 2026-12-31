package com.nuvio.app.features.profiles

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioInputField
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioSurfaceCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * Fork-only profile editor pieces, plugged into [ProfileEditScreen] through `ForkSyncHooks`:
 * the primary profile's biometric unlock switch (enable/disable behind the PIN) and the custom
 * background image URL card (f0cdc52e2, Alberto Vinaroz).
 */

/** Biometric unlock switch for the primary profile; draws nothing for other profiles. */
@Composable
internal fun ForkProfileBiometricSection(profile: NuvioProfile?) {
    if (profile == null || profile.profileIndex != 1) return
    val scope = rememberCoroutineScope()
    val pinEnabled = profile.pinEnabled
    var configured by remember(profile.profileIndex, profile.userId) { mutableStateOf(false) }
    var showEnablePin by remember { mutableStateOf(false) }
    var showDisablePin by remember { mutableStateOf(false) }
    var setupFailed by remember { mutableStateOf(false) }
    var disableFailed by remember { mutableStateOf(false) }

    LaunchedEffect(profile.profileIndex, profile.userId) {
        configured = if (profile.userId.isBlank()) {
            false
        } else {
            try {
                ProfileBiometricAuth.isConfigured(1, profile.userId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Do not show the switch as off when its state could not be read.
                true
            }
        }
    }
    val available = remember(configured, pinEnabled) {
        runCatching { ProfileBiometricAuth.isAvailable() }.getOrDefault(false)
    }
    if (!available && !configured) return

    ForkSwitchRow(
        title = stringResource(Res.string.profile_biometric_unlock),
        description = when {
            !pinEnabled -> stringResource(Res.string.profile_biometric_requires_pin)
            !available -> stringResource(Res.string.profile_biometric_unavailable)
            configured -> stringResource(Res.string.profile_biometric_enabled_description)
            else -> stringResource(Res.string.profile_biometric_disabled_description)
        },
        checked = configured,
        enabled = pinEnabled && available,
        onCheckedChange = { on -> if (on) showEnablePin = true else showDisablePin = true },
    )
    if (configured) {
        Text(
            text = stringResource(Res.string.profile_biometric_privacy_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (showEnablePin) {
        PinEntryDialog(
            profileName = stringResource(Res.string.profile_enable_biometric_for, profile.name),
            onVerify = { pin -> ProfileRepository.verifyPin(profile.profileIndex, pin) },
            onVerified = {
                showEnablePin = false
                scope.launch {
                    val result = try {
                        ProfileBiometricAuth.enable(1, profile.userId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        ProfileBiometricResult.Failed
                    }
                    when (result) {
                        ProfileBiometricResult.Success -> configured = true
                        ProfileBiometricResult.Cancelled,
                        ProfileBiometricResult.FallbackRequested,
                        -> Unit
                        else -> setupFailed = true
                    }
                }
            },
            onDismiss = { showEnablePin = false },
        )
    }

    if (showDisablePin) {
        PinEntryDialog(
            profileName = stringResource(Res.string.profile_disable_biometric_for, profile.name),
            onVerify = { pin -> ProfileRepository.verifyPin(profile.profileIndex, pin) },
            onVerified = {
                showDisablePin = false
                scope.launch {
                    val removed = try {
                        withContext(Dispatchers.IO) { ProfileBiometricAuth.disable(1, profile.userId) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                    configured = !removed
                    disableFailed = !removed
                }
            },
            onDismiss = { showDisablePin = false },
        )
    }

    if (setupFailed) {
        NuvioStatusModal(
            title = stringResource(Res.string.profile_biometric_setup_title),
            message = stringResource(Res.string.profile_biometric_setup_failed),
            isVisible = true,
            confirmText = stringResource(Res.string.action_ok),
            onConfirm = { setupFailed = false },
            onDismiss = { setupFailed = false },
        )
    }
    if (disableFailed) {
        NuvioStatusModal(
            title = stringResource(Res.string.profile_security),
            message = stringResource(Res.string.profile_biometric_disable_failed),
            isVisible = true,
            confirmText = stringResource(Res.string.action_ok),
            onConfirm = { disableFailed = false },
            onDismiss = { disableFailed = false },
        )
    }
}

/** "Custom background image URL" card; the screen owns the text and the invalid flag. */
@Composable
internal fun ForkProfileBackgroundUrlCard(
    input: String,
    invalid: Boolean,
    onInputChange: (String) -> Unit,
) {
    NuvioSurfaceCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(Res.string.profile_custom_background_url),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(Res.string.profile_custom_background_url_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            NuvioInputField(
                value = input,
                onValueChange = onInputChange,
                placeholder = stringResource(Res.string.profile_custom_background_url_placeholder),
            )
            if (invalid) {
                Text(
                    text = stringResource(Res.string.profile_background_url_invalid),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun ForkSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                uncheckedTrackColor = MaterialTheme.colorScheme.outlineVariant,
            ),
        )
    }
}

/** One-button notice, used when removing a PIN left local lock data behind. */
@Composable
internal fun ForkProfileSecurityNotice(message: String?, onDismiss: () -> Unit) {
    if (message == null) return
    NuvioStatusModal(
        title = stringResource(Res.string.profile_security),
        message = message,
        isVisible = true,
        confirmText = stringResource(Res.string.action_ok),
        onConfirm = onDismiss,
        onDismiss = onDismiss,
    )
}
