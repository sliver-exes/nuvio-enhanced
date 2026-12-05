package com.nuvio.app.features.addons

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.addons_update_existing_body
import nuvio.composeapp.generated.resources.addons_update_existing_button
import nuvio.composeapp.generated.resources.addons_update_existing_title
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun UpdateExistingAddonDialog(
    manifest: AddonManifest,
    onUpdate: () -> Unit,
    onDismiss: () -> Unit,
) {
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.addons_update_existing_title),
    ) {
        Text(
            text = stringResource(Res.string.addons_update_existing_body, manifest.name),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.nuvio.colors.textSecondary,
        )
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.addons_update_existing_button),
                onClick = onUpdate,
                style = DialogButtonStyle.Primary,
            )
        }
    }
}
