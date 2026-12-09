package com.nuvio.app.features.addons

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_install
import nuvio.composeapp.generated.resources.addons_deep_link_install_body
import nuvio.composeapp.generated.resources.addons_deep_link_install_title
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun DeepLinkAddonInstallDialog(
    manifestUrl: String,
    onInstall: () -> Unit,
    onDismiss: () -> Unit,
) {
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.addons_deep_link_install_title),
    ) {
        Text(
            text = stringResource(Res.string.addons_deep_link_install_body, InAppLogger.redactUrl(manifestUrl)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.nuvio.colors.textSecondary,
        )
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.action_install),
                onClick = onInstall,
                style = DialogButtonStyle.Primary,
            )
        }
    }
}
