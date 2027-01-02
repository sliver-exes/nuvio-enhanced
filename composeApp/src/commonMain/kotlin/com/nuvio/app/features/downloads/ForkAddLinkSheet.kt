package com.nuvio.app.features.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.browser.BrowserDownloadArtwork
import com.nuvio.app.features.settings.SheetHeader
import com.nuvio.app.features.settings.SignInPrimaryButton
import com.nuvio.app.features.settings.sheetFieldColors
import com.nuvio.app.features.webresolver.WebResolverHost
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.addlink_failed
import nuvio.composeapp.generated.resources.addlink_field_hint
import nuvio.composeapp.generated.resources.addlink_field_label
import nuvio.composeapp.generated.resources.addlink_not_a_link
import nuvio.composeapp.generated.resources.addlink_page_note
import nuvio.composeapp.generated.resources.addlink_share_browser
import nuvio.composeapp.generated.resources.addlink_share_download
import nuvio.composeapp.generated.resources.addlink_share_title
import nuvio.composeapp.generated.resources.addlink_subtitle
import nuvio.composeapp.generated.resources.addlink_title
import nuvio.composeapp.generated.resources.addlink_unknown_size
import nuvio.composeapp.generated.resources.browser_mirror_checking
import nuvio.composeapp.generated.resources.browser_mirror_download
import nuvio.composeapp.generated.resources.browser_mirror_notice_failed
import nuvio.composeapp.generated.resources.browser_mirror_notice_queued
import nuvio.composeapp.generated.resources.browser_mirror_notice_started
import nuvio.composeapp.generated.resources.web_resolver_open
import org.jetbrains.compose.resources.stringResource

/** Waiting after the last keystroke before the link is probed; a pasted link is probed at once. */
private const val PROBE_DEBOUNCE_MS = 500L

/**
 * "Add link" (fork:downloads:add-link): paste a direct URL, see the file name and size from one probe, Download hands
 * it to the normal downloader. The sheet, field and button are the ones of the sign-in sheets; the probe runs off
 * the main thread ([ForkAddLink.probe]). [initialUrl] comes from the clipboard or from a shared link.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ForkAddLinkSheet(initialUrl: String, onDismiss: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var text by rememberSaveable { mutableStateOf(initialUrl) }
    var probe by remember { mutableStateOf<AddLinkProbe?>(null) }
    var checking by remember { mutableStateOf(false) }
    val link = remember(text) { ForkAddLink.urlIn(text) }
    val startedText = stringResource(Res.string.browser_mirror_notice_started)
    val queuedText = stringResource(Res.string.browser_mirror_notice_queued)
    val failedText = stringResource(Res.string.browser_mirror_notice_failed)

    LaunchedEffect(link) {
        probe = null
        if (link == null) {
            checking = false
            return@LaunchedEffect
        }
        checking = true
        // A link that arrived already filled in is probed at once; typing waits for a pause.
        if (link != initialUrl) delay(PROBE_DEBOUNCE_MS)
        probe = ForkAddLink.probe(link)
        checking = false
    }

    fun close() {
        scope.launch { dismissNuvioBottomSheet(sheetState, onDismiss) }
    }

    fun download(file: AddLinkProbe.File) {
        val result = BrowserDownloadArtwork.start(file.url, emptyMap(), file.fileName, null)
        NuvioToastController.show(
            when (result) {
                DownloadEnqueueResult.Queued -> queuedText
                DownloadEnqueueResult.Started, DownloadEnqueueResult.Replaced -> startedText
                else -> failedText
            },
        )
        if (result.isSuccess) close()
    }

    NuvioModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = tokens.spacing.sheetPadding, end = tokens.spacing.sheetPadding, bottom = tokens.spacing.sheetPadding),
        ) {
            SheetHeader(title = stringResource(Res.string.addlink_title), subtitle = stringResource(Res.string.addlink_subtitle))
            Spacer(modifier = Modifier.height(NuvioTokens.Space.s20))
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(stringResource(Res.string.addlink_field_label)) },
                placeholder = { Text(stringResource(Res.string.addlink_field_hint)) },
                leadingIcon = { Icon(imageVector = Icons.Rounded.Link, contentDescription = null, tint = tokens.colors.textMuted) },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(onGo = { (probe as? AddLinkProbe.File)?.let(::download) }),
                shape = tokens.shapes.button,
                colors = sheetFieldColors(),
            )
            Spacer(modifier = Modifier.height(NuvioTokens.Space.s14))
            val current = probe
            when {
                text.isNotBlank() && link == null -> Text(
                    text = stringResource(Res.string.addlink_not_a_link),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.danger,
                )
                checking -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s10)) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = tokens.colors.accent)
                    Text(
                        text = stringResource(Res.string.browser_mirror_checking),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.colors.textSecondary,
                    )
                }
                current is AddLinkProbe.File -> Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
                    Text(
                        text = current.fileName,
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = current.sizeBytes?.takeIf { it > 0L }?.let(::formatBytes) ?: stringResource(Res.string.addlink_unknown_size),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.colors.textSecondary,
                    )
                }
                current is AddLinkProbe.Page -> Text(
                    text = stringResource(Res.string.addlink_page_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textSecondary,
                )
                current is AddLinkProbe.Failed -> Text(
                    text = stringResource(Res.string.addlink_failed, current.reason),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.danger,
                )
            }
            Spacer(modifier = Modifier.height(NuvioTokens.Space.s20))
            val current2 = probe
            if (current2 is AddLinkProbe.Page) {
                SignInPrimaryButton(text = stringResource(Res.string.web_resolver_open)) {
                    WebResolverHost.openBrowser(current2.url)
                    close()
                }
            } else {
                SignInPrimaryButton(
                    text = stringResource(Res.string.browser_mirror_download),
                    enabled = current2 is AddLinkProbe.File && !checking,
                ) { (current2 as? AddLinkProbe.File)?.let(::download) }
            }
        }
    }
}

/** The clipboard's link, for prefilling the sheet; null when the clipboard holds no web link. */
internal fun clipboardLink(clipboardText: String?): String = ForkAddLink.urlIn(clipboardText).orEmpty()

/**
 * A link shared into the app: open it in the browser (as sharing did before) or download it. Drawn above the app
 * like the browser host; Download goes to the Downloads screen, where the Add link sheet opens on the link.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ForkShareLinkChooser(onDownload: (String) -> Unit) {
    val url by ForkShareLink.pending.collectAsStateWithLifecycle()
    val link = url ?: return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun finish(action: () -> Unit) {
        scope.launch { dismissNuvioBottomSheet(sheetState) { ForkShareLink.clear(); action() } }
    }
    NuvioModalBottomSheet(onDismissRequest = { ForkShareLink.clear() }, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = NuvioTokens.Space.s8)) {
            Text(
                text = stringResource(Res.string.addlink_share_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.nuvio.colors.textPrimary,
                modifier = Modifier.padding(horizontal = MaterialTheme.nuvio.spacing.screenHorizontal, vertical = NuvioTokens.Space.s8),
            )
            Text(
                text = link,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.nuvio.colors.textMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = MaterialTheme.nuvio.spacing.screenHorizontal, vertical = NuvioTokens.Space.s4),
            )
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.Language,
                title = stringResource(Res.string.addlink_share_browser),
                onClick = { finish { WebResolverHost.openBrowser(link) } },
            )
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.Link,
                title = stringResource(Res.string.addlink_share_download),
                onClick = { finish { onDownload(link) } },
            )
        }
    }
}
