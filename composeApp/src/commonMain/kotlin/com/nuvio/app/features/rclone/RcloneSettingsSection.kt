package com.nuvio.app.features.rclone

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.library.LibraryClock
import kotlinx.coroutines.delay
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.core.ui.background.appBackgroundCover
import com.nuvio.app.core.ui.nuvioConsumePointerEvents
import com.nuvio.app.features.home.components.HomeEmptyStateCard
import com.nuvio.app.features.livetv.rememberLiveTvPlaylistFilePicker
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_back
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_done
import nuvio.composeapp.generated.resources.action_play
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.compose_search_clear
import nuvio.composeapp.generated.resources.rclone_connect_action
import nuvio.composeapp.generated.resources.rclone_connect_message
import nuvio.composeapp.generated.resources.rclone_connect_title
import nuvio.composeapp.generated.resources.rclone_disconnect
import nuvio.composeapp.generated.resources.rclone_health_auth
import nuvio.composeapp.generated.resources.rclone_health_error
import nuvio.composeapp.generated.resources.rclone_health_hint_auth
import nuvio.composeapp.generated.resources.rclone_health_hint_error
import nuvio.composeapp.generated.resources.rclone_health_hint_unreachable
import nuvio.composeapp.generated.resources.rclone_health_huge_folders
import nuvio.composeapp.generated.resources.rclone_health_huge_hint
import nuvio.composeapp.generated.resources.rclone_health_retry_folders
import nuvio.composeapp.generated.resources.rclone_health_unreadable_folders
import nuvio.composeapp.generated.resources.rclone_health_ok
import nuvio.composeapp.generated.resources.rclone_health_unreachable
import nuvio.composeapp.generated.resources.rclone_howto_docs
import nuvio.composeapp.generated.resources.rclone_howto_steps
import nuvio.composeapp.generated.resources.rclone_howto_title
import nuvio.composeapp.generated.resources.rclone_index_charging
import nuvio.composeapp.generated.resources.rclone_index_net_hint
import nuvio.composeapp.generated.resources.rclone_index_on
import nuvio.composeapp.generated.resources.rclone_index_on_any
import nuvio.composeapp.generated.resources.rclone_index_on_wifi
import nuvio.composeapp.generated.resources.rclone_index_age_days
import nuvio.composeapp.generated.resources.rclone_index_age_hours
import nuvio.composeapp.generated.resources.rclone_index_age_minutes
import nuvio.composeapp.generated.resources.rclone_index_age_now
import nuvio.composeapp.generated.resources.rclone_index_none
import nuvio.composeapp.generated.resources.rclone_index_now
import nuvio.composeapp.generated.resources.rclone_index_partial
import nuvio.composeapp.generated.resources.rclone_index_running
import nuvio.composeapp.generated.resources.rclone_index_waiting
import nuvio.composeapp.generated.resources.rclone_import_action
import nuvio.composeapp.generated.resources.rclone_import_paste_hint
import nuvio.composeapp.generated.resources.rclone_import_pick_file
import nuvio.composeapp.generated.resources.rclone_import_read_failed
import nuvio.composeapp.generated.resources.rclone_import_title
import nuvio.composeapp.generated.resources.rclone_locked_action
import nuvio.composeapp.generated.resources.rclone_locked_message
import nuvio.composeapp.generated.resources.rclone_locked_title
import nuvio.composeapp.generated.resources.rclone_badge_crypt
import nuvio.composeapp.generated.resources.rclone_cache_cap
import nuvio.composeapp.generated.resources.rclone_cache_clear
import nuvio.composeapp.generated.resources.rclone_cache_hint
import nuvio.composeapp.generated.resources.rclone_cache_size
import nuvio.composeapp.generated.resources.rclone_cache_title
import nuvio.composeapp.generated.resources.rclone_password_hint
import nuvio.composeapp.generated.resources.rclone_password_remember
import nuvio.composeapp.generated.resources.rclone_password_title
import nuvio.composeapp.generated.resources.rclone_password_unlock
import nuvio.composeapp.generated.resources.rclone_problem_bad_config
import nuvio.composeapp.generated.resources.rclone_problem_no_remotes
import nuvio.composeapp.generated.resources.rclone_problem_start_failed
import nuvio.composeapp.generated.resources.rclone_problem_unsupported_encryption
import nuvio.composeapp.generated.resources.rclone_problem_unusable_password
import nuvio.composeapp.generated.resources.rclone_problem_wrong_password
import nuvio.composeapp.generated.resources.rclone_remote_unsupported
import nuvio.composeapp.generated.resources.rclone_remove_config
import nuvio.composeapp.generated.resources.rclone_remove_confirm
import nuvio.composeapp.generated.resources.rclone_settings
import nuvio.composeapp.generated.resources.rclone_show_in_streams
import nuvio.composeapp.generated.resources.rclone_starting
import nuvio.composeapp.generated.resources.rclone_tpslimit
import nuvio.composeapp.generated.resources.rclone_tpslimit_hint
import nuvio.composeapp.generated.resources.rclone_unavailable_message
import nuvio.composeapp.generated.resources.rclone_unavailable_title
import nuvio.composeapp.generated.resources.rclone_status_connected
import nuvio.composeapp.generated.resources.rclone_replace_config
import nuvio.composeapp.generated.resources.rclone_status_summary
import nuvio.composeapp.generated.resources.rclone_section_title
import androidx.compose.ui.platform.LocalUriHandler
import nuvio.composeapp.generated.resources.rclone_encrypt_action
import nuvio.composeapp.generated.resources.rclone_encrypt_confirm
import nuvio.composeapp.generated.resources.rclone_encrypt_copy
import nuvio.composeapp.generated.resources.rclone_encrypt_done_message
import nuvio.composeapp.generated.resources.rclone_encrypt_done_title
import nuvio.composeapp.generated.resources.rclone_encrypt_message
import nuvio.composeapp.generated.resources.rclone_encrypt_mismatch
import nuvio.composeapp.generated.resources.rclone_encrypt_password
import nuvio.composeapp.generated.resources.rclone_encrypt_paste_hint
import nuvio.composeapp.generated.resources.rclone_encrypt_run
import nuvio.composeapp.generated.resources.rclone_encrypt_share
import nuvio.composeapp.generated.resources.rclone_encrypt_title
import nuvio.composeapp.generated.resources.rclone_problem_key_lost
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/** The dialogs opened from the rclone sheet; kept as a name so it survives rotation. */
internal enum class RcloneDialog { Import, Password, Settings, Remove }

internal fun remoteIcon(type: String?): ImageVector = when (type) {
    "crypt" -> Icons.Rounded.Lock
    "sftp", "ftp", "webdav", "http" -> Icons.Rounded.Dns
    "alias", "union", "combine", "local" -> Icons.Rounded.Folder
    else -> Icons.Rounded.Public
}

@Composable
internal fun RcloneMessage(message: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (actionLabel != null && onAction != null) {
        TextButton(onClick = onAction) { Text(actionLabel) }
    }
}

/** First-run help: where the config file comes from, with a link to rclone's page for the command. */
@Composable
internal fun HowToConnect() {
    val uriHandler = LocalUriHandler.current
    Text(
        text = stringResource(Res.string.rclone_howto_title),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Text(
        text = stringResource(Res.string.rclone_howto_steps),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    TextButton(onClick = { runCatching { uriHandler.openUri(RCLONE_CONFIG_DOCS_URL) } }) {
        Text(stringResource(Res.string.rclone_howto_docs))
    }
}

private const val RCLONE_CONFIG_DOCS_URL = "https://rclone.org/commands/rclone_config_file/"

/**
 * What the last index run or playback start of [remote] said, with a short fix hint, plus the folders the indexer
 * skipped for size. Only cleaned excerpts of rclone's error text are shown (see [RcloneHealthLogic.clean]).
 */
@Composable
internal fun HealthLine(remote: String, index: RcloneIndexState, health: RemoteHealth?) {
    val warnings = RcloneIndexLink.warnings(index, remote)
    if (health == null && warnings.isEmpty()) return
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (health != null && health.kind != RemoteHealthKind.Unknown) {
            val whenText = ageText(health.atMs)
            val failed = health.kind != RemoteHealthKind.Ok
            Text(
                text = when (health.kind) {
                    RemoteHealthKind.Ok, RemoteHealthKind.Unknown -> stringResource(Res.string.rclone_health_ok, whenText)
                    RemoteHealthKind.AuthExpired -> stringResource(Res.string.rclone_health_auth, whenText)
                    RemoteHealthKind.Unreachable -> stringResource(Res.string.rclone_health_unreachable, whenText)
                    RemoteHealthKind.Error -> stringResource(Res.string.rclone_health_error, whenText, health.detail.orEmpty())
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (failed) MaterialTheme.colorScheme.error else color,
            )
            if (failed && health.kind != RemoteHealthKind.Error && !health.detail.isNullOrBlank()) {
                // The kind is a guess from rclone's wording; the excerpt is what rclone actually said.
                Text(text = health.detail, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (failed) {
                Text(
                    text = stringResource(
                        when (health.kind) {
                            RemoteHealthKind.AuthExpired -> Res.string.rclone_health_hint_auth
                            RemoteHealthKind.Unreachable -> Res.string.rclone_health_hint_unreachable
                            else -> Res.string.rclone_health_hint_error
                        },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = color,
                )
            }
        }
        val summary = WarningSummary.of(warnings)
        summary.tooBig?.let { group ->
            WarningText(stringResource(Res.string.rclone_health_huge_folders, group.count, group.firstPath), color, 2)
            WarningText(stringResource(Res.string.rclone_health_huge_hint), color, 3)
        }
        summary.unreadable?.let { group ->
            WarningText(stringResource(Res.string.rclone_health_unreadable_folders, group.count, group.firstPath), color, 2)
        }
        summary.retryLater?.let { group ->
            WarningText(stringResource(Res.string.rclone_health_retry_folders, group.count, group.firstPath), color, 2)
        }
    }
}

@Composable
private fun WarningText(text: String, color: androidx.compose.ui.graphics.Color, maxLines: Int) {
    Text(text = text, style = MaterialTheme.typography.labelSmall, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun LoadingLine(text: String?) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        if (text != null) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun problemText(problem: RcloneProblem): String = stringResource(
    when (problem) {
        RcloneProblem.WrongPassword -> Res.string.rclone_problem_wrong_password
        RcloneProblem.UnusablePassword -> Res.string.rclone_problem_unusable_password
        RcloneProblem.BadConfig -> Res.string.rclone_problem_bad_config
        RcloneProblem.UnsupportedEncryption -> Res.string.rclone_problem_unsupported_encryption
        RcloneProblem.NoRemotes -> Res.string.rclone_problem_no_remotes
        RcloneProblem.StartFailed -> Res.string.rclone_problem_start_failed
        RcloneProblem.KeyLost -> Res.string.rclone_problem_key_lost
    },
)

// ---- dialogs ---------------------------------------------------------------------------------------------------

@Composable
internal fun RcloneDialogHost(
    dialog: RcloneDialog?,
    state: RcloneUiState,
    onDismiss: () -> Unit,
) {
    when (dialog) {
        null -> Unit
        RcloneDialog.Import -> ImportDialog(state, onDismiss)
        RcloneDialog.Password -> PasswordDialog(state, onDismiss)
        RcloneDialog.Settings -> SettingsDialog(state, onDismiss)
        RcloneDialog.Remove -> RemoveDialog(onDismiss)
    }
}

@Composable
private fun ImportDialog(state: RcloneUiState, onDismiss: () -> Unit) {
    var pasted by rememberSaveable { mutableStateOf("") }
    var readFailed by rememberSaveable { mutableStateOf(false) }
    var encrypting by remember { mutableStateOf(false) }
    if (encrypting) EncryptDialog(onDismiss = { encrypting = false })
    val picker = rememberLiveTvPlaylistFilePicker(
        onPlaylistLoaded = { _, content ->
            RcloneLibrary.importConfig(content, remember = state.rememberPassword)
            onDismiss()
        },
        onError = { readFailed = true },
    )
    DialogSurface(onDismissRequest = onDismiss, title = stringResource(Res.string.rclone_import_title)) {
        if (picker.canPickFiles) {
            DialogButton(
                text = stringResource(Res.string.rclone_import_pick_file),
                onClick = { readFailed = false; picker.launch() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        OutlinedTextField(
            value = pasted,
            onValueChange = { pasted = it },
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
            maxLines = 6,
            placeholder = { Text(stringResource(Res.string.rclone_import_paste_hint)) },
        )
        DialogButton(
            text = stringResource(Res.string.rclone_encrypt_action),
            onClick = { encrypting = true },
            modifier = Modifier.fillMaxWidth(),
        )
        if (readFailed) {
            Text(
                text = stringResource(Res.string.rclone_import_read_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        state.problem?.let {
            if (it == RcloneProblem.BadConfig || it == RcloneProblem.KeyLost) {
                Text(
                    text = problemText(it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.rclone_import_action),
                onClick = {
                    RcloneLibrary.importConfig(pasted, remember = state.rememberPassword)
                    onDismiss()
                },
                enabled = pasted.isNotBlank(),
                style = DialogButtonStyle.Primary,
            )
        }
    }
}

@Composable
private fun PasswordDialog(state: RcloneUiState, onDismiss: () -> Unit) {
    // Not rememberSaveable: a password never goes into the saved instance state.
    var password by remember { mutableStateOf("") }
    DialogSurface(onDismissRequest = onDismiss, title = stringResource(Res.string.rclone_password_title)) {
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            placeholder = { Text(stringResource(Res.string.rclone_password_hint)) },
        )
        state.problem?.takeIf { it == RcloneProblem.WrongPassword || it == RcloneProblem.UnusablePassword }?.let {
            Text(
                text = problemText(it),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.rclone_password_unlock),
                // The dialog closes when the library leaves the locked state (see LibraryScreen), and stays open
                // with the error shown when the password is wrong.
                onClick = { RcloneLibrary.submitPassword(password, false) },
                enabled = password.isNotEmpty(),
                style = DialogButtonStyle.Primary,
            )
        }
    }
}

/**
 * "Encrypt a config": the text comes from the paste box or a picked file, never from the saved config. The result is one
 * `NUVIOENC1:` string with Copy and Share. The input and both passwords live in plain `remember` state (never the saved
 * instance state) and are emptied as soon as the work is done and again when the dialog closes; the text is never logged.
 */
@Composable
private fun EncryptDialog(onDismiss: () -> Unit) {
    var input by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    var badConfig by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var readFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val share = rememberShareText()
    val picker = rememberLiveTvPlaylistFilePicker(
        onPlaylistLoaded = { _, content -> input = content; readFailed = false },
        onError = { readFailed = true },
    )
    fun close() {
        input = ""
        password = ""
        confirm = ""
        onDismiss()
    }
    val finished = result
    if (finished != null) {
        DialogSurface(onDismissRequest = { result = null; close() }, title = stringResource(Res.string.rclone_encrypt_done_title)) {
            Text(
                text = stringResource(Res.string.rclone_encrypt_done_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = finished,
                onValueChange = {},
                readOnly = true,
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                maxLines = 6,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                DialogButton(
                    text = stringResource(Res.string.rclone_encrypt_copy),
                    onClick = { clipboard.setText(AnnotatedString(finished)) },
                    modifier = Modifier.weight(1f),
                )
                DialogButton(
                    text = stringResource(Res.string.rclone_encrypt_share),
                    onClick = { share(finished) },
                    modifier = Modifier.weight(1f),
                )
            }
            DialogButtons {
                DialogButton(
                    text = stringResource(Res.string.action_done),
                    onClick = { result = null; close() },
                    style = DialogButtonStyle.Primary,
                )
            }
        }
        return
    }
    val mismatch = confirm.isNotEmpty() && confirm != password
    DialogSurface(onDismissRequest = { close() }, title = stringResource(Res.string.rclone_encrypt_title)) {
        Text(
            text = stringResource(Res.string.rclone_encrypt_message),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (picker.canPickFiles) {
            DialogButton(
                text = stringResource(Res.string.rclone_import_pick_file),
                onClick = { readFailed = false; picker.launch() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        OutlinedTextField(
            value = input,
            onValueChange = { input = it; badConfig = false },
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
            maxLines = 6,
            placeholder = { Text(stringResource(Res.string.rclone_encrypt_paste_hint)) },
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            placeholder = { Text(stringResource(Res.string.rclone_encrypt_password)) },
        )
        OutlinedTextField(
            value = confirm,
            onValueChange = { confirm = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            isError = mismatch,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            placeholder = { Text(stringResource(Res.string.rclone_encrypt_confirm)) },
        )
        val error = when {
            mismatch -> stringResource(Res.string.rclone_encrypt_mismatch)
            badConfig -> stringResource(Res.string.rclone_problem_bad_config)
            readFailed -> stringResource(Res.string.rclone_import_read_failed)
            else -> null
        }
        if (error != null) {
            Text(text = error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (working) LoadingLine(text = null)
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = { close() })
            DialogButton(
                text = stringResource(Res.string.rclone_encrypt_run),
                onClick = {
                    working = true
                    val text = input
                    val first = password
                    val second = confirm
                    scope.launch {
                        val outcome = withContext(Dispatchers.Default) { RcloneConfigEncrypt.encrypt(text, first, second) }
                        working = false
                        when (outcome) {
                            is RcloneConfigEncrypt.Result.Ok -> {
                                // The plaintext and the passwords leave the UI state the moment the text exists.
                                input = ""
                                password = ""
                                confirm = ""
                                result = outcome.text
                            }
                            RcloneConfigEncrypt.Result.BadConfig -> badConfig = true
                            RcloneConfigEncrypt.Result.BadPassword -> Unit
                        }
                    }
                },
                enabled = !working && input.isNotBlank() && password.isNotEmpty() && confirm == password,
                style = DialogButtonStyle.Primary,
            )
        }
    }
}

@Composable
private fun RemoveDialog(onDismiss: () -> Unit) {
    DialogSurface(onDismissRequest = onDismiss, title = stringResource(Res.string.rclone_remove_config)) {
        Text(
            text = stringResource(Res.string.rclone_remove_confirm),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.rclone_disconnect),
                onClick = {
                    RcloneLibrary.disconnect()
                    onDismiss()
                },
                style = DialogButtonStyle.Destructive,
            )
        }
    }
}

@Composable
private fun SettingsDialog(state: RcloneUiState, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(formatLimit(state.tpsLimit)) }
    var showInStreams by rememberSaveable { mutableStateOf(state.showInStreams) }
    val parsed = text.trim().toDoubleOrNull()
    val valid = parsed != null && parsed in RcloneLibrary.MIN_TPS_LIMIT..RcloneLibrary.MAX_TPS_LIMIT
    var capText by rememberSaveable { mutableStateOf(state.cacheCapMb.toString()) }
    val capMb = capText.trim().toIntOrNull()?.takeIf { it in RcloneDiskCache.MIN_CAP_MB..RcloneDiskCache.MAX_CAP_MB }
    val savedNet by RcloneIndexLink.settings.collectAsStateWithLifecycle()
    var wifiOnly by rememberSaveable { mutableStateOf(savedNet.wifiOnly) }
    var onlyCharging by rememberSaveable { mutableStateOf(savedNet.onlyWhileCharging) }
    LaunchedEffect(Unit) { RcloneLibrary.refreshCacheSize() }
    var encrypting by remember { mutableStateOf(false) }
    if (encrypting) EncryptDialog(onDismiss = { encrypting = false })
    DialogSurface(onDismissRequest = onDismiss, title = stringResource(Res.string.rclone_settings)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            isError = !valid,
            label = { Text(stringResource(Res.string.rclone_tpslimit)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        Text(
            text = stringResource(Res.string.rclone_tpslimit_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth().clickable { showInStreams = !showInStreams },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = showInStreams, onCheckedChange = { showInStreams = it })
            Text(
                text = stringResource(Res.string.rclone_show_in_streams),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(
            text = stringResource(Res.string.rclone_index_on),
            style = MaterialTheme.typography.titleSmall,
        )
        Row(
            modifier = Modifier.fillMaxWidth().clickable { wifiOnly = false },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = !wifiOnly, onClick = { wifiOnly = false })
            Text(text = stringResource(Res.string.rclone_index_on_any), style = MaterialTheme.typography.bodyMedium)
        }
        Row(
            modifier = Modifier.fillMaxWidth().clickable { wifiOnly = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = wifiOnly, onClick = { wifiOnly = true })
            Text(text = stringResource(Res.string.rclone_index_on_wifi), style = MaterialTheme.typography.bodyMedium)
        }
        Row(
            modifier = Modifier.fillMaxWidth().clickable { onlyCharging = !onlyCharging },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = onlyCharging, onCheckedChange = { onlyCharging = it })
            Text(text = stringResource(Res.string.rclone_index_charging), style = MaterialTheme.typography.bodyMedium)
        }
        Text(
            text = stringResource(Res.string.rclone_index_net_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(Res.string.rclone_cache_title),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = stringResource(Res.string.rclone_cache_size, formatRcloneSize(state.cacheBytes).ifEmpty { "0 B" }, state.cacheCapMb),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = capText,
            onValueChange = { capText = it.filter(Char::isDigit).take(3) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            isError = capMb == null,
            label = { Text(stringResource(Res.string.rclone_cache_cap)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        Text(
            text = stringResource(Res.string.rclone_cache_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        DialogButton(
            text = stringResource(Res.string.rclone_cache_clear),
            onClick = { RcloneLibrary.clearCache() },
            modifier = Modifier.fillMaxWidth(),
        )
        DialogButton(
            text = stringResource(Res.string.rclone_encrypt_action),
            onClick = { encrypting = true },
            modifier = Modifier.fillMaxWidth(),
        )
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.action_done),
                onClick = {
                    parsed?.let { RcloneLibrary.setTpsLimit(it) }
                    capMb?.let { RcloneLibrary.setCacheCapMb(it) }
                    RcloneLibrary.setShowInStreams(showInStreams)
                    val choice = IndexNetworkChoice(wifiOnly, onlyCharging)
                    if (choice != savedNet) RcloneIndexLink.save(choice)
                    onDismiss()
                },
                enabled = valid && capMb != null,
                style = DialogButtonStyle.Primary,
            )
        }
    }
}

private fun formatLimit(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()



@Composable
internal fun ageText(sinceMs: Long): String {
    val age = remember(sinceMs) { RcloneIndexAge.of(LibraryClock.nowEpochMs() - sinceMs) }
    return when (age) {
        RcloneIndexAge.Now -> stringResource(Res.string.rclone_index_age_now)
        is RcloneIndexAge.Minutes -> stringResource(Res.string.rclone_index_age_minutes, age.value)
        is RcloneIndexAge.Hours -> stringResource(Res.string.rclone_index_age_hours, age.value)
        is RcloneIndexAge.Days -> stringResource(Res.string.rclone_index_age_days, age.value)
    }
}

/** 120345 -> "120,345". */
internal fun formatCount(value: Long): String {
    val digits = value.toString()
    val out = StringBuilder()
    digits.forEachIndexed { i, c ->
        if (i > 0 && (digits.length - i) % 3 == 0 && c != '-') out.append(',')
        out.append(c)
    }
    return out.toString()
}
