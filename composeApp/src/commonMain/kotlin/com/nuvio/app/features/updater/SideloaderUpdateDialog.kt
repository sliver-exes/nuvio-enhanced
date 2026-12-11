package com.nuvio.app.features.updater

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.build.InstalledVersion
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogSurface
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_later
import nuvio.composeapp.generated.resources.updates_copy_link
import nuvio.composeapp.generated.resources.updates_download_safari
import nuvio.composeapp.generated.resources.updates_open_altstore
import nuvio.composeapp.generated.resources.updates_share_ipa
import nuvio.composeapp.generated.resources.updates_ios_message
import nuvio.composeapp.generated.resources.updates_ios_versions
import nuvio.composeapp.generated.resources.updates_livecontainer_copied
import nuvio.composeapp.generated.resources.updates_livecontainer_will_close
import nuvio.composeapp.generated.resources.updates_open_livecontainer
import nuvio.composeapp.generated.resources.updates_open_livecontainer_app
import nuvio.composeapp.generated.resources.updates_open_sidestore
import nuvio.composeapp.generated.resources.updates_skip_version
import nuvio.composeapp.generated.resources.updates_title_available
import org.jetbrains.compose.resources.stringResource

internal fun storeSourceUrl(): String =
    "https://raw.githubusercontent.com/$GITHUB_OWNER/$GITHUB_REPO/main/store.json"

// Both handlers read the `url` query item on the `install` host: SideStore in
// SideStore/DeepLinks/URLHandler.swift, LiveContainer in LCAppListView.swift.
internal fun sideStoreInstallUrl(ipaUrl: String): String = "sidestore://install?url=${percentEncode(ipaUrl)}"

internal fun liveContainerInstallUrl(ipaUrl: String): String =
    "livecontainer://install?url=${percentEncode(ipaUrl)}"

// Classic-mode guests share LiveContainer's process: the guest hook answers livecontainer://install
// with a "restart" alert and drops the link. launch/ui is handled and returns to the LiveContainer UI.
internal const val LIVECONTAINER_OPEN_UI_URL = "livecontainer://livecontainer-launch?bundle-name=ui"

// Static page served from main /docs (docs/lc-install.html). Safari opens it, it redirects to
// livecontainer://install, which a cold-started LiveContainer UI handles.
internal fun liveContainerPageUrl(ipaUrl: String): String =
    "https://${GITHUB_OWNER.lowercase()}.github.io/$GITHUB_REPO/lc-install.html#url=${percentEncode(ipaUrl)}"

internal fun percentEncode(value: String): String = buildString {
    for (byte in value.encodeToByteArray()) {
        val code = byte.toInt() and 0xFF
        val c = code.toChar()
        if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "-._~") {
            append(c)
        } else {
            append('%')
            append("0123456789ABCDEF"[code shr 4])
            append("0123456789ABCDEF"[code and 0xF])
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SideloaderUpdateDialog(
    update: AppUpdate,
    onShareIpa: () -> Unit,
    onLater: () -> Unit,
    onSkipVersion: () -> Unit,
    onDismiss: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    val liveContainerClassic = remember { liveContainerMode() == LiveContainerMode.Classic }
    var linkCopied by remember { mutableStateOf(false) }
    // A missing sideloader makes the scheme fail; the source feed or release page still works.
    fun open(url: String) {
        runCatching { uriHandler.openUri(url) }.onFailure {
            runCatching { uriHandler.openUri(update.releaseUrl ?: storeSourceUrl()) }
        }
    }

    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.updates_title_available),
    ) {
        Text(
            text = stringResource(Res.string.updates_ios_message, update.title),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(
                Res.string.updates_ios_versions,
                InstalledVersion.name,
                VersionUtils.normalize(update.tag),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (liveContainerClassic) {
            Text(
                text = stringResource(Res.string.updates_livecontainer_will_close),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        if (linkCopied) {
            Text(
                text = stringResource(Res.string.updates_livecontainer_copied),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            iosInstallOptions(liveContainerMode()).forEachIndexed { index, option ->
                val style = if (index == 0) DialogButtonStyle.Primary else DialogButtonStyle.Secondary
                when (option) {
                    IosInstallOption.SideStore -> DialogButton(
                        text = stringResource(Res.string.updates_open_sidestore),
                        onClick = { open(sideStoreInstallUrl(update.assetUrl)) },
                        modifier = Modifier.fillMaxWidth(),
                        style = style,
                    )
                    IosInstallOption.LiveContainer -> DialogButton(
                        text = stringResource(Res.string.updates_open_livecontainer),
                        onClick = {
                            if (liveContainerClassic) {
                                openUrlAndQuit(liveContainerPageUrl(update.assetUrl))
                            } else {
                                open(liveContainerInstallUrl(update.assetUrl))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        style = style,
                    )
                    IosInstallOption.AltStore -> DialogButton(
                        text = stringResource(Res.string.updates_open_altstore),
                        onClick = { open(altStoreInstallUrl(update.assetUrl)) },
                        modifier = Modifier.fillMaxWidth(),
                        style = style,
                    )
                    IosInstallOption.ShareIpa -> DialogButton(
                        text = stringResource(Res.string.updates_share_ipa),
                        onClick = onShareIpa,
                        modifier = Modifier.fillMaxWidth(),
                        style = style,
                    )
                    IosInstallOption.Safari -> DialogButton(
                        text = stringResource(Res.string.updates_download_safari),
                        onClick = { open(update.assetUrl) },
                        modifier = Modifier.fillMaxWidth(),
                        style = style,
                    )
                    IosInstallOption.Later -> DialogButton(
                        text = stringResource(Res.string.action_later),
                        onClick = onLater,
                        modifier = Modifier.fillMaxWidth(),
                        style = style,
                    )
                    IosInstallOption.SkipVersion -> DialogButton(
                        text = stringResource(Res.string.updates_skip_version),
                        onClick = onSkipVersion,
                        modifier = Modifier.fillMaxWidth(),
                        style = style,
                    )
                }
                if (option == IosInstallOption.LiveContainer && liveContainerClassic) {
                    DialogButton(
                        text = stringResource(Res.string.updates_copy_link),
                        onClick = {
                            clipboard.setText(AnnotatedString(update.assetUrl))
                            linkCopied = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (linkCopied) {
                        DialogButton(
                            text = stringResource(Res.string.updates_open_livecontainer_app),
                            onClick = { open(LIVECONTAINER_OPEN_UI_URL) },
                            modifier = Modifier.fillMaxWidth(),
                            style = DialogButtonStyle.Primary,
                        )
                    }
                }
            }
        }
    }
}
