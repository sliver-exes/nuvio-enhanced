package com.nuvio.app.features.rclone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_action_off
import nuvio.composeapp.generated.resources.rclone_badge_crypt
import nuvio.composeapp.generated.resources.rclone_connect_action
import nuvio.composeapp.generated.resources.rclone_connect_message
import nuvio.composeapp.generated.resources.rclone_hidden_section
import nuvio.composeapp.generated.resources.rclone_hide
import nuvio.composeapp.generated.resources.rclone_row_hidden
import nuvio.composeapp.generated.resources.rclone_index_updated
import nuvio.composeapp.generated.resources.rclone_unhide
import nuvio.composeapp.generated.resources.rclone_index_active
import nuvio.composeapp.generated.resources.rclone_index_also_in
import nuvio.composeapp.generated.resources.rclone_index_age_days
import nuvio.composeapp.generated.resources.rclone_index_left_folders
import nuvio.composeapp.generated.resources.rclone_index_none
import nuvio.composeapp.generated.resources.rclone_index_now
import nuvio.composeapp.generated.resources.rclone_index_partial
import nuvio.composeapp.generated.resources.rclone_index_queued
import nuvio.composeapp.generated.resources.rclone_index_running
import nuvio.composeapp.generated.resources.rclone_index_stop
import nuvio.composeapp.generated.resources.rclone_index_stop_all
import nuvio.composeapp.generated.resources.rclone_index_wifi_wait
import nuvio.composeapp.generated.resources.rclone_locked_action
import nuvio.composeapp.generated.resources.rclone_locked_message
import nuvio.composeapp.generated.resources.rclone_notice_seal_pending
import nuvio.composeapp.generated.resources.rclone_notice_session_only
import nuvio.composeapp.generated.resources.rclone_locked_title
import nuvio.composeapp.generated.resources.rclone_remote_unsupported
import nuvio.composeapp.generated.resources.rclone_remove_config
import nuvio.composeapp.generated.resources.rclone_replace_config
import nuvio.composeapp.generated.resources.rclone_row_indexing
import nuvio.composeapp.generated.resources.rclone_row_not_connected
import nuvio.composeapp.generated.resources.rclone_row_summary
import nuvio.composeapp.generated.resources.rclone_row_title
import nuvio.composeapp.generated.resources.rclone_sheet_filter
import nuvio.composeapp.generated.resources.rclone_sheet_options
import nuvio.composeapp.generated.resources.rclone_sheet_use
import nuvio.composeapp.generated.resources.rclone_starting
import nuvio.composeapp.generated.resources.rclone_status_summary
import nuvio.composeapp.generated.resources.rclone_unavailable_message
import nuvio.composeapp.generated.resources.compose_search_clear
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** More remotes than this and the sheet offers a filter field. */
internal const val RCLONE_SHEET_FILTER_FROM = 9

/**
 * The rclone sheet: every remote with its "Use" switch, what its index holds, and the queue controls. It opens from the
 * compact rclone row in Connected Services and in Library > Cloud. Switching a remote on queues it by itself, off
 * cancels and dequeues it; every remote is off after an import. Browsing and playback are in Discover and read the index.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RcloneSheet(onDismiss: () -> Unit) {
    val state by RcloneLibrary.state.collectAsStateWithLifecycle()
    val index by RcloneIndexing.state.collectAsStateWithLifecycle()
    val health by RcloneHealth.state.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var dialogName by rememberSaveable { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { RcloneLibrary.ensureLoaded() }
    LaunchedEffect(state.phase) {
        if (state.phase == RclonePhase.NeedsPassword) {
            dialogName = RcloneDialog.Password.name
        } else if (dialogName == RcloneDialog.Password.name) {
            dialogName = null
        }
    }
    NuvioModalBottomSheet(
        onDismissRequest = { scope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) } },
        sheetState = sheetState,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = nuvioSafeBottomPadding(12.dp))) {
            SheetHeader(
                state = state,
                menuOpen = menuOpen,
                onMenu = { menuOpen = it },
                onDialog = { dialogName = it.name },
            )
            NuvioBottomSheetDivider()
            when (state.phase) {
                RclonePhase.Loading, RclonePhase.Starting -> LoadingLine(stringResource(Res.string.rclone_starting))
                RclonePhase.NotConnected -> SheetMessage {
                    RcloneMessage(
                        message = stringResource(Res.string.rclone_connect_message),
                        actionLabel = stringResource(Res.string.rclone_connect_action),
                        onAction = { dialogName = RcloneDialog.Import.name },
                    )
                    HowToConnect()
                }
                RclonePhase.NeedsPassword -> SheetMessage {
                    RcloneMessage(
                        message = listOfNotNull(
                            stringResource(Res.string.rclone_locked_message),
                            state.problem?.let { problemText(it) },
                        ).joinToString("\n"),
                        actionLabel = stringResource(Res.string.rclone_locked_action),
                        onAction = { dialogName = RcloneDialog.Password.name },
                    )
                }
                RclonePhase.Unavailable -> SheetMessage { RcloneMessage(stringResource(Res.string.rclone_unavailable_message)) }
                RclonePhase.Failed -> SheetMessage {
                    RcloneMessage(
                        message = state.problem?.let { problemText(it) }.orEmpty(),
                        actionLabel = stringResource(Res.string.rclone_connect_action),
                        onAction = { dialogName = RcloneDialog.Import.name },
                    )
                }
                RclonePhase.Ready -> {
                    state.notice?.let { notice ->
                        Text(
                            text = stringResource(
                                when (notice) {
                                    RcloneNotice.SealPending -> Res.string.rclone_notice_seal_pending
                                    RcloneNotice.SessionOnly -> Res.string.rclone_notice_session_only
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                    if (state.remotes.size >= RCLONE_SHEET_FILTER_FROM) {
                        FilterField(filter) { filter = it }
                    }
                    var hiddenOpen by rememberSaveable { mutableStateOf(false) }
                    // The filter searches every name, hidden ones included.
                    // The field only exists from RCLONE_SHEET_FILTER_FROM remotes up: below that a left-over filter must not apply.
                    val activeFilter = if (state.remotes.size >= RCLONE_SHEET_FILTER_FROM) filter else ""
                    val (shown, hiddenShown) = remember(state.remotes, state.selected, state.hidden, activeFilter) {
                        val (on, hid) = orderRemotesForSheet(state.remotes, state.selected, state.hidden)
                        val keep = { r: RcloneRemote -> activeFilter.isBlank() || r.name.contains(activeFilter.trim(), ignoreCase = true) }
                        on.filter(keep) to hid.filter(keep)
                    }
                    LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                        items(shown, key = { it.name }) { remote ->
                            RemoteRow(
                                remote = remote,
                                active = remote.name in state.selected,
                                alsoIn = RcloneRemotes.alsoIn(remote.name, state.remotes, state.selected),
                                index = index,
                                health = health[remote.name],
                                hidden = false,
                            )
                        }
                        if (hiddenShown.isNotEmpty()) {
                            item(key = "hidden-header") {
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable { hiddenOpen = !hiddenOpen }.padding(horizontal = 20.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = stringResource(Res.string.rclone_hidden_section, hiddenShown.size),
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Icon(
                                        if (hiddenOpen || filter.isNotBlank()) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (hiddenOpen || filter.isNotBlank()) {
                                items(hiddenShown, key = { "h-" + it.name }) { remote ->
                                    RemoteRow(remote = remote, active = false, alsoIn = emptyList(), index = index, health = null, hidden = true)
                                }
                            }
                        }
                    }
                    NuvioBottomSheetDivider()
                    BottomAction(state, index)
                }
            }
        }
    }
    RcloneDialogHost(
        dialog = dialogName?.let { name -> RcloneDialog.entries.firstOrNull { it.name == name } },
        state = state,
        onDismiss = { dialogName = null },
    )
}

@Composable
private fun SheetMessage(content: @Composable () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        content()
    }
}

@Composable
private fun SheetHeader(
    state: RcloneUiState,
    menuOpen: Boolean,
    onMenu: (Boolean) -> Unit,
    onDialog: (RcloneDialog) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(Res.string.rclone_row_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (state.phase == RclonePhase.Ready) {
                Text(
                    text = stringResource(Res.string.rclone_status_summary, state.shownSupportedCount, state.selectedRemotes.size) +
                        hiddenSuffix(state.hidden.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (state.phase == RclonePhase.Ready || state.phase == RclonePhase.Failed) {
            Box {
                IconButton(onClick = { onMenu(true) }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { onMenu(false) }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.rclone_replace_config)) },
                        onClick = { onMenu(false); onDialog(RcloneDialog.Import) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.rclone_sheet_options)) },
                        onClick = { onMenu(false); onDialog(RcloneDialog.Settings) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.rclone_remove_config), color = MaterialTheme.colorScheme.error) },
                        onClick = { onMenu(false); onDialog(RcloneDialog.Remove) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterField(value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        singleLine = true,
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(20.dp)) },
        trailingIcon = {
            if (value.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(Res.string.compose_search_clear), modifier = Modifier.size(18.dp))
                }
            }
        },
        placeholder = { Text(stringResource(Res.string.rclone_sheet_filter)) },
    )
}

/** One remote: icon, name, type, crypt badge and the Use switch; under a switched-on one, its index line and button. */
@Composable
private fun RemoteRow(
    remote: RcloneRemote,
    active: Boolean,
    alsoIn: List<String>,
    index: RcloneIndexState,
    health: RemoteHealth?,
    hidden: Boolean,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val alpha = if (remote.supported) 1f else 0.38f
    val on = active && remote.supported
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(
                imageVector = remoteIcon(remote.type),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = remote.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val note = if (remote.supported) remote.type else stringResource(Res.string.rclone_remote_unsupported)
                if (note != null) {
                    Text(
                        text = note,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                        maxLines = 1,
                    )
                }
            }
            if (remote.type == "crypt") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.primary.copy(alpha = alpha))
                    Text(
                        text = stringResource(Res.string.rclone_badge_crypt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = alpha),
                    )
                }
            }
            if (hidden) {
                TextButton(onClick = { RcloneLibrary.setHidden(remote.name, false) }) { Text(stringResource(Res.string.rclone_unhide)) }
            } else {
                Switch(
                    checked = on,
                    enabled = remote.supported,
                    onCheckedChange = { checked ->
                        val current = RcloneLibrary.state.value.selected
                        RcloneLibrary.setSelected(if (checked) current + remote.name else current - remote.name)
                    },
                )
                Box {
                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.rclone_hide)) },
                            onClick = { menuOpen = false; RcloneLibrary.setHidden(remote.name, true) },
                        )
                    }
                }
            }
        }
        if (!on) {
            Text(
                text = stringResource(Res.string.compose_action_off),
                modifier = Modifier.padding(start = 34.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            val line = RcloneSheetLogic.remoteLine(remote.name, index)
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 34.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (line.busy) CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
                Text(
                    text = lineText(remote.name, line),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (RcloneSheetLogic.showsStop(line)) {
                    IconButton(onClick = { RcloneIndexing.stopRemote(remote.name) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.StopCircle, contentDescription = stringResource(Res.string.rclone_index_stop), modifier = Modifier.size(20.dp))
                    }
                } else {
                    IconButton(onClick = { RcloneIndexing.indexNow(remote.name) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(Res.string.rclone_index_now), modifier = Modifier.size(20.dp))
                    }
                }
            }
            if (alsoIn.isNotEmpty()) {
                Text(
                    text = stringResource(Res.string.rclone_index_also_in, alsoIn.joinToString(", ")),
                    modifier = Modifier.padding(start = 34.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Box(modifier = Modifier.padding(start = 34.dp)) { HealthLine(remote.name, index, health) }
        }
    }
}

@Composable
private fun hiddenSuffix(count: Int): String = if (count > 0) " · " + stringResource(Res.string.rclone_row_hidden, count) else ""

@Composable
private fun lineText(remote: String, line: RemoteLine): String = when (line) {
    is RemoteLine.Running -> stringResource(Res.string.rclone_index_running, remote, formatCount(line.files))
    is RemoteLine.Queued -> stringResource(Res.string.rclone_index_queued, line.position)
    RemoteLine.WaitingForWifi -> stringResource(Res.string.rclone_index_wifi_wait)
    RemoteLine.NotIndexed -> stringResource(Res.string.rclone_index_none)
    RemoteLine.Off -> stringResource(Res.string.compose_action_off)
    is RemoteLine.Indexed -> pluralStringResource(Res.plurals.rclone_index_updated, line.files.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), ageText(line.lastCompleteMs), formatCount(line.files))
    is RemoteLine.Partial ->
        if (line.leftFolders > 0) stringResource(Res.string.rclone_index_left_folders, line.leftFolders.toInt())
        else stringResource(Res.string.rclone_index_partial, formatCount(line.files))
}

@Composable
private fun BottomAction(state: RcloneUiState, index: RcloneIndexState) {
    val stopping = RcloneSheetLogic.showsStopAll(index)
    val active = state.selectedRemotes.map { it.name }
    TextButton(
        onClick = { if (stopping) RcloneIndexing.stopAll() else RcloneIndexing.start(active) },
        enabled = stopping || active.isNotEmpty(),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
    ) {
        Text(stringResource(if (stopping) Res.string.rclone_index_stop_all else Res.string.rclone_index_active))
    }
}

// ---- the compact rows -------------------------------------------------------------------------------------------

/**
 * The one line of status the rows show: "1 of 15 remotes active · Indexing Nuvio · 1,234 files", or "Not connected".
 * Indexing progress is part of the line only where [showIndexing] is set (the Connected Services row, the rclone
 * config section); the Library > Cloud row never shows it.
 */
@Composable
private fun rcloneRowStatus(state: RcloneUiState, index: RcloneIndexState, showIndexing: Boolean): String {
    if (state.phase != RclonePhase.Ready) {
        return when (state.phase) {
            RclonePhase.Loading, RclonePhase.Starting -> stringResource(Res.string.rclone_starting)
            RclonePhase.NeedsPassword -> stringResource(Res.string.rclone_locked_title)
            else -> stringResource(Res.string.rclone_row_not_connected)
        }
    }
    val summary = stringResource(Res.string.rclone_row_summary, state.selectedRemotes.size, state.shownSupportedCount) + hiddenSuffix(state.hidden.size)
    val running = index.running.takeIf { showIndexing } ?: return summary
    return summary + " · " + stringResource(Res.string.rclone_row_indexing, running, formatCount(index.runningFiles))
}

/** Opens the sheet from a row, and when a request to show it is pending (search, Discover's Connect button). */
@Composable
private fun rememberRcloneSheetOpener(): Pair<Boolean, (Boolean) -> Unit> {
    var open by rememberSaveable { mutableStateOf(false) }
    val pending by RcloneSettingsFocus.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pending) {
        if (pending) {
            open = true
            RcloneSettingsFocus.consume()
        }
    }
    return open to { open = it }
}

/** The rclone row of Connected Services: sits in the providers list. */
@Composable
internal fun RcloneProviderRow(isTablet: Boolean) {
    val state by RcloneLibrary.state.collectAsStateWithLifecycle()
    val index by RcloneIndexing.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { RcloneLibrary.ensureLoaded() }
    val (open, setOpen) = rememberRcloneSheetOpener()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { setOpen(true) }
            .padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = if (isTablet) 16.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(remoteIcon(null), contentDescription = null, modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(Res.string.rclone_row_title),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = rcloneRowStatus(state, index, showIndexing = true),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (open) RcloneSheet(onDismiss = { setOpen(false) })
}

/** The rclone row at the top of Library > Cloud when a config exists: the same status, the same sheet. */
@Composable
internal fun RcloneLibraryRow(modifier: Modifier = Modifier) {
    val state by RcloneLibrary.state.collectAsStateWithLifecycle()
    // The index state is not read here: nothing about indexing shows in Library > Cloud, so no recomposition per page either.
    val index = RcloneIndexState()
    LaunchedEffect(Unit) { RcloneLibrary.ensureLoaded() }
    var open by rememberSaveable { mutableStateOf(false) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { open = true }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(remoteIcon(null), contentDescription = null, modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(Res.string.rclone_row_title),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = rcloneRowStatus(state, index, showIndexing = false),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (open) RcloneSheet(onDismiss = { open = false })
}
