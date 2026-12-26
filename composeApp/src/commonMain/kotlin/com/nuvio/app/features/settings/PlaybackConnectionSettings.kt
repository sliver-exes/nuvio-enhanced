package com.nuvio.app.features.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.nuvio.app.core.network.DataSaverState
import com.nuvio.app.core.network.NetworkPowerSettings
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * Whether battery saving or Data Saver may cut the connection during streaming and downloads,
 * with a way to the system screen that fixes it. Hidden on platforms without these settings (iOS).
 */
@Composable
internal fun PlaybackConnectionSettings(isTablet: Boolean) {
    if (!NetworkPowerSettings.supported) return
    var refresh by remember { mutableStateOf(0) }
    // The system screens are separate activities: read the state again when the user comes back.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh += 1 }
    val exempt = remember(refresh) { NetworkPowerSettings.isBatteryExempt() }
    val dataSaver = remember(refresh) { NetworkPowerSettings.dataSaverState() }
    SettingsSection(
        title = stringResource(Res.string.settings_connection_title),
        isTablet = isTablet,
    ) {
        SettingsGroup(isTablet = isTablet) {
            PlaybackSettingsNote(
                text = stringResource(
                    if (exempt) Res.string.settings_connection_battery_exempt
                    else Res.string.settings_connection_battery_limited,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                isTablet = isTablet,
            )
            if (!exempt) {
                SettingsClickableRow(
                    title = stringResource(Res.string.settings_connection_battery_action),
                    isTablet = isTablet,
                    onClick = NetworkPowerSettings::openBatteryExemption,
                )
            }
            if (dataSaver != DataSaverState.Unsupported) {
                SettingsGroupDivider(isTablet = isTablet)
                PlaybackSettingsNote(
                    text = stringResource(
                        when (dataSaver) {
                            DataSaverState.On -> Res.string.settings_connection_data_saver_on
                            DataSaverState.Exempt -> Res.string.settings_connection_data_saver_exempt
                            else -> Res.string.settings_connection_data_saver_off
                        },
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    isTablet = isTablet,
                )
                if (dataSaver == DataSaverState.On) {
                    SettingsClickableRow(
                        title = stringResource(Res.string.settings_connection_data_saver_action),
                        isTablet = isTablet,
                        onClick = NetworkPowerSettings::openDataSaverSettings,
                    )
                }
            }
        }
    }
}
