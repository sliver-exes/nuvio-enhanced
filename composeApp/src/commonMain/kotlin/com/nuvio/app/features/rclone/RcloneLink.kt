package com.nuvio.app.features.rclone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.ScreenActivityEffect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.rclone_link_action
import nuvio.composeapp.generated.resources.rclone_link_prompt
import org.jetbrains.compose.resources.stringResource

/**
 * Whether the "Use rclone? Connect in Account settings" link shows. It needs to be known that no config is
 * stored ([configOnDisk] false; null means not checked yet) and that rclone is not already connecting or connected.
 */
internal fun rcloneLinkVisible(configOnDisk: Boolean?, phase: RclonePhase): Boolean =
    configOnDisk == false && (phase == RclonePhase.Loading || phase == RclonePhase.NotConnected)

/**
 * A one-shot request to open the rclone sheet on Connected Services. Whoever sends the user to that page (settings
 * search, Discover's Connect button, Library) sets it; the rclone row opens the sheet and clears it.
 */
internal object RcloneSettingsFocus {
    private val _pending = MutableStateFlow(false)
    val pending: StateFlow<Boolean> = _pending.asStateFlow()

    fun request() {
        _pending.value = true
    }

    fun consume() {
        _pending.value = false
    }
}

/**
 * True while the link should show. The check reads the config file once per time the screen becomes active,
 * off the main thread, and only while [enabled] (the screen is on the page that offers the link).
 */
@Composable
internal fun rememberRcloneLinkVisible(enabled: Boolean): Boolean {
    var configOnDisk by remember { mutableStateOf<Boolean?>(null) }
    val state by RcloneLibrary.state.collectAsStateWithLifecycle()
    ScreenActivityEffect(enabled) { active ->
        if (active && enabled) configOnDisk = RcloneLibrary.hasConfig()
    }
    return enabled && rcloneLinkVisible(configOnDisk, state.phase)
}

/** Whether a config is stored: null until read. Library uses it to show the rclone row instead of the link. */
@Composable
internal fun rememberRcloneConfigured(enabled: Boolean): Boolean {
    var configOnDisk by remember { mutableStateOf<Boolean?>(null) }
    ScreenActivityEffect(enabled) { active ->
        if (active && enabled) configOnDisk = RcloneLibrary.hasConfig()
    }
    return enabled && configOnDisk == true
}

/** A small secondary row: the prompt, then the action in the accent colour. */
@Composable
internal fun RcloneLinkRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(Res.string.rclone_link_prompt) + " ",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(Res.string.rclone_link_action),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}
