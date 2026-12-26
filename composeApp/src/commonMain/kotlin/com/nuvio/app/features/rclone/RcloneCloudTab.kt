package com.nuvio.app.features.rclone

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import com.nuvio.app.core.ui.background.appBackgroundCover
import com.nuvio.app.core.ui.nuvioConsumePointerEvents
import com.nuvio.app.features.home.components.HomeEmptyStateCard
import com.nuvio.app.features.library.LibraryChip
import com.nuvio.app.features.livetv.rememberLiveTvPlaylistFilePicker
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_back
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_done
import nuvio.composeapp.generated.resources.action_play
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.compose_search_clear
import nuvio.composeapp.generated.resources.rclone_all_selected
import nuvio.composeapp.generated.resources.rclone_choose_remotes
import nuvio.composeapp.generated.resources.rclone_choose_remotes_hint
import nuvio.composeapp.generated.resources.rclone_connect_action
import nuvio.composeapp.generated.resources.rclone_connect_message
import nuvio.composeapp.generated.resources.rclone_connect_title
import nuvio.composeapp.generated.resources.rclone_disconnect
import nuvio.composeapp.generated.resources.rclone_filter_hint
import nuvio.composeapp.generated.resources.rclone_index_age_days
import nuvio.composeapp.generated.resources.rclone_index_age_hours
import nuvio.composeapp.generated.resources.rclone_index_age_minutes
import nuvio.composeapp.generated.resources.rclone_index_age_now
import nuvio.composeapp.generated.resources.rclone_index_failed
import nuvio.composeapp.generated.resources.rclone_index_none
import nuvio.composeapp.generated.resources.rclone_index_now
import nuvio.composeapp.generated.resources.rclone_index_partial
import nuvio.composeapp.generated.resources.rclone_index_running
import nuvio.composeapp.generated.resources.rclone_index_updated
import nuvio.composeapp.generated.resources.rclone_folder_empty
import nuvio.composeapp.generated.resources.rclone_import_action
import nuvio.composeapp.generated.resources.rclone_import_paste_hint
import nuvio.composeapp.generated.resources.rclone_import_pick_file
import nuvio.composeapp.generated.resources.rclone_import_read_failed
import nuvio.composeapp.generated.resources.rclone_import_title
import nuvio.composeapp.generated.resources.rclone_load_failed
import nuvio.composeapp.generated.resources.rclone_locked_action
import nuvio.composeapp.generated.resources.rclone_locked_message
import nuvio.composeapp.generated.resources.rclone_locked_title
import nuvio.composeapp.generated.resources.rclone_no_remotes_selected
import nuvio.composeapp.generated.resources.rclone_open_remote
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
import nuvio.composeapp.generated.resources.rclone_refresh
import nuvio.composeapp.generated.resources.rclone_remote_unsupported
import nuvio.composeapp.generated.resources.rclone_search_empty
import nuvio.composeapp.generated.resources.rclone_search_everywhere
import nuvio.composeapp.generated.resources.rclone_search_folder
import nuvio.composeapp.generated.resources.rclone_search_hint
import nuvio.composeapp.generated.resources.rclone_search_type
import nuvio.composeapp.generated.resources.rclone_settings
import nuvio.composeapp.generated.resources.rclone_show_in_streams
import nuvio.composeapp.generated.resources.rclone_starting
import nuvio.composeapp.generated.resources.rclone_summary
import nuvio.composeapp.generated.resources.rclone_tpslimit
import nuvio.composeapp.generated.resources.rclone_tpslimit_hint
import nuvio.composeapp.generated.resources.rclone_unavailable_message
import nuvio.composeapp.generated.resources.rclone_unavailable_title
import org.jetbrains.compose.resources.stringResource

/** The dialogs the rclone side of the Cloud tab can show; kept as a name so it survives rotation. */
internal enum class RcloneDialog { Import, Password, Remotes, Settings }

internal class RcloneTabActions(
    val onDialog: (RcloneDialog) -> Unit,
    val onSelectRemote: (String?) -> Unit,
    val onOpenFolder: (remote: String, name: String) -> Unit,
    val onOpenFromAll: (remote: String, name: String) -> Unit,
    val onGoTo: (remote: String, path: String) -> Unit,
    val onRefresh: () -> Unit,
    val onPlay: (remote: String, path: String) -> Unit,
    val onFilterChange: (String) -> Unit,
)

/** The rows that pass the local filter, for the folder on screen. */
internal class RcloneVisible(val folders: List<String>, val videos: List<RcloneVideo>)

@Composable
internal fun rememberRcloneVisible(state: RcloneUiState, filter: String): RcloneVisible? {
    val ready = state.active?.let { state.browsers[it]?.list } as? RcloneListState.Ready
    val folder = ready?.folder
    val query = filter.trim()
    return remember(folder, query) {
        folder?.let {
            if (query.isEmpty()) {
                RcloneVisible(it.folders, it.videos)
            } else {
                RcloneVisible(
                    it.folders.filter { name -> name.contains(query, ignoreCase = true) },
                    it.videos.filter { video -> video.name.contains(query, ignoreCase = true) },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
internal fun LazyListScope.rcloneCloudContent(
    state: RcloneUiState,
    visible: RcloneVisible?,
    filter: String,
    filterVisible: Boolean,
    search: RcloneSearchUi,
    actions: RcloneTabActions,
) {
    when (state.phase) {
        RclonePhase.Loading, RclonePhase.Starting -> item(key = "rclone-loading") {
            LoadingLine(stringResource(Res.string.rclone_starting))
        }

        RclonePhase.NotConnected -> item(key = "rclone-connect") {
            HomeEmptyStateCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(Res.string.rclone_connect_title),
                message = stringResource(Res.string.rclone_connect_message),
                actionLabel = stringResource(Res.string.rclone_connect_action),
                onActionClick = { actions.onDialog(RcloneDialog.Import) },
            )
        }

        RclonePhase.NeedsPassword -> item(key = "rclone-locked") {
            val problem = state.problem?.let { problemText(it) }
            HomeEmptyStateCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(Res.string.rclone_locked_title),
                message = listOfNotNull(stringResource(Res.string.rclone_locked_message), problem).joinToString("\n"),
                actionLabel = stringResource(Res.string.rclone_locked_action),
                onActionClick = { actions.onDialog(RcloneDialog.Password) },
            )
        }

        RclonePhase.Unavailable -> item(key = "rclone-unavailable") {
            HomeEmptyStateCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(Res.string.rclone_unavailable_title),
                message = stringResource(Res.string.rclone_unavailable_message),
            )
        }

        RclonePhase.Failed -> item(key = "rclone-failed") {
            HomeEmptyStateCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(Res.string.rclone_connect_title),
                message = state.problem?.let { problemText(it) }.orEmpty(),
                actionLabel = stringResource(Res.string.rclone_connect_action),
                onActionClick = { actions.onDialog(RcloneDialog.Import) },
            )
        }

        RclonePhase.Ready -> readyContent(state, visible, filter, filterVisible, search, actions)
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun LazyListScope.readyContent(
    state: RcloneUiState,
    visible: RcloneVisible?,
    filter: String,
    filterVisible: Boolean,
    search: RcloneSearchUi,
    actions: RcloneTabActions,
) {
    val remotes = state.selectedRemotes
    stickyHeader(key = "rclone-toolbar") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .appBackgroundCover(MaterialTheme.colorScheme.background)
                .nuvioConsumePointerEvents(),
        ) {
            Toolbar(state, actions)
            val active = state.active
            val path = active?.let { state.browsers[it]?.path }.orEmpty()
            if (active != null && path.isNotEmpty()) {
                Breadcrumb(active, path, actions)
            }
            if (filterVisible) {
                FilterField(
                    query = filter,
                    hint = stringResource(if (search.everywhere) Res.string.rclone_search_hint else Res.string.rclone_filter_hint),
                    onChange = actions.onFilterChange,
                )
                SearchScope(search)
            }
        }
    }
    if (remotes.isEmpty()) {
        item(key = "rclone-none-selected") {
            HomeEmptyStateCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(Res.string.rclone_choose_remotes),
                message = stringResource(Res.string.rclone_no_remotes_selected),
                actionLabel = stringResource(Res.string.rclone_choose_remotes),
                onActionClick = { actions.onDialog(RcloneDialog.Remotes) },
            )
        }
        return
    }
    if (filterVisible && search.everywhere) {
        searchContent(filter, search, actions)
        return
    }
    val active = state.active
    if (active == null) {
        allView(state, remotes, filter, actions)
        return
    }
    when (val list = state.browsers[active]?.list ?: RcloneListState.Loading) {
        RcloneListState.Loading -> item(key = "rclone-list-loading") { LoadingLine(null) }

        is RcloneListState.Failed -> item(key = "rclone-list-failed") {
            HomeEmptyStateCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(Res.string.rclone_load_failed),
                message = list.detail,
                actionLabel = stringResource(Res.string.action_retry),
                onActionClick = actions.onRefresh,
            )
        }

        is RcloneListState.Ready -> {
            val shown = visible ?: RcloneVisible(list.folder.folders, list.folder.videos)
            val path = state.browsers[active]?.path.orEmpty()
            if (shown.folders.isEmpty() && shown.videos.isEmpty()) {
                item(key = "rclone-list-empty") {
                    HomeEmptyStateCard(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        title = stringResource(Res.string.rclone_folder_empty),
                        message = "",
                    )
                }
            } else {
                item(key = "rclone-summary") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(Res.string.rclone_summary, shown.folders.size, shown.videos.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (list.refreshing) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        }
                    }
                }
                items(count = shown.folders.size, key = { "d:" + shown.folders[it] }) { index ->
                    val name = shown.folders[index]
                    EntryRow(
                        icon = Icons.Rounded.Folder,
                        title = name,
                        subtitle = null,
                        trailing = Icons.Rounded.ChevronRight,
                        trailingDescription = null,
                        onClick = { actions.onOpenFolder(active, name) },
                    )
                }
                items(count = shown.videos.size, key = { "v:" + shown.videos[it].name }) { index ->
                    val video = shown.videos[index]
                    RcloneVideoRow(
                        remote = active,
                        folder = path,
                        video = video,
                        listing = list.folder,
                        onPlay = { actions.onPlay(active, RclonePaths.join(path, video.name)) },
                    )
                }
            }
        }
    }
}

private fun LazyListScope.allView(
    state: RcloneUiState,
    remotes: List<RcloneRemote>,
    filter: String,
    actions: RcloneTabActions,
) {
    val query = filter.trim()
    for (remote in remotes) {
        val name = remote.name
        item(key = "all-h:$name") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { actions.onSelectRemote(name) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = stringResource(Res.string.rclone_open_remote, name),
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        when (val list = state.allView[name] ?: RcloneListState.Loading) {
            RcloneListState.Loading -> item(key = "all-l:$name") { LoadingLine(null) }

            is RcloneListState.Failed -> item(key = "all-e:$name") {
                Text(
                    text = stringResource(Res.string.rclone_load_failed) + ": " + list.detail,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            is RcloneListState.Ready -> {
                val folders = if (query.isEmpty()) {
                    list.folder.folders
                } else {
                    list.folder.folders.filter { it.contains(query, ignoreCase = true) }
                }
                if (folders.isEmpty()) {
                    item(key = "all-n:$name") {
                        Text(
                            text = stringResource(Res.string.rclone_folder_empty),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    items(count = folders.size, key = { "all-d:$name:" + folders[it] }) { index ->
                        EntryRow(
                            icon = Icons.Rounded.Folder,
                            title = folders[index],
                            subtitle = null,
                            trailing = Icons.Rounded.ChevronRight,
                            trailingDescription = null,
                            onClick = { actions.onOpenFromAll(name, folders[index]) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Toolbar(state: RcloneUiState, actions: RcloneTabActions) {
    val remotes = state.selectedRemotes
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (remotes.size > 1) {
                LibraryChip(
                    label = stringResource(Res.string.rclone_all_selected),
                    selected = state.active == null,
                    onClick = { actions.onSelectRemote(null) },
                )
            }
            remotes.forEach { remote ->
                LibraryChip(
                    label = remote.name,
                    selected = state.active == remote.name,
                    onClick = { actions.onSelectRemote(remote.name) },
                )
            }
        }
        ToolbarIcon(Icons.Rounded.Refresh, stringResource(Res.string.rclone_refresh), actions.onRefresh)
        ToolbarIcon(Icons.Rounded.Checklist, stringResource(Res.string.rclone_choose_remotes)) {
            actions.onDialog(RcloneDialog.Remotes)
        }
        ToolbarIcon(Icons.Rounded.Tune, stringResource(Res.string.rclone_settings)) {
            actions.onDialog(RcloneDialog.Settings)
        }
    }
}

@Composable
private fun ToolbarIcon(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Breadcrumb(remote: String, path: String, actions: RcloneTabActions) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { actions.onGoTo(remote, RclonePaths.parent(path)) }, modifier = Modifier.size(36.dp)) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = stringResource(Res.string.action_back),
                modifier = Modifier.size(20.dp),
            )
        }
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Crumb(remote) { actions.onGoTo(remote, "") }
            RclonePaths.crumbs(path).forEach { (label, target) ->
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Crumb(label) { actions.onGoTo(remote, target) }
            }
        }
    }
}

@Composable
private fun Crumb(label: String, onClick: () -> Unit) {
    Text(
        text = label,
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

@Composable
private fun FilterField(query: String, hint: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        placeholder = { Text(hint) },
        leadingIcon = { Icon(imageVector = Icons.Rounded.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(Res.string.compose_search_clear),
                    )
                }
            }
        },
    )
}

@Composable
private fun EntryRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    trailing: ImageVector,
    trailingDescription: String?,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            Icon(
                imageVector = trailing,
                contentDescription = trailingDescription,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LoadingLine(text: String?) {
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
private fun problemText(problem: RcloneProblem): String = stringResource(
    when (problem) {
        RcloneProblem.WrongPassword -> Res.string.rclone_problem_wrong_password
        RcloneProblem.UnusablePassword -> Res.string.rclone_problem_unusable_password
        RcloneProblem.BadConfig -> Res.string.rclone_problem_bad_config
        RcloneProblem.UnsupportedEncryption -> Res.string.rclone_problem_unsupported_encryption
        RcloneProblem.NoRemotes -> Res.string.rclone_problem_no_remotes
        RcloneProblem.StartFailed -> Res.string.rclone_problem_start_failed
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
        RcloneDialog.Remotes -> RemotesDialog(state, onDismiss)
        RcloneDialog.Settings -> SettingsDialog(state, onDismiss)
    }
    RcloneFixDialogHost()
}

@Composable
private fun ImportDialog(state: RcloneUiState, onDismiss: () -> Unit) {
    var pasted by rememberSaveable { mutableStateOf("") }
    var readFailed by rememberSaveable { mutableStateOf(false) }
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
        if (readFailed) {
            Text(
                text = stringResource(Res.string.rclone_import_read_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        state.problem?.let {
            if (it == RcloneProblem.BadConfig) {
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
    var password by rememberSaveable { mutableStateOf("") }
    var keep by rememberSaveable { mutableStateOf(state.rememberPassword) }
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
        Row(
            modifier = Modifier.fillMaxWidth().clickable { keep = !keep },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = keep, onCheckedChange = { keep = it })
            Text(
                text = stringResource(Res.string.rclone_password_remember),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.rclone_password_unlock),
                // The dialog closes when the library leaves the locked state (see LibraryScreen), and stays open
                // with the error shown when the password is wrong.
                onClick = { RcloneLibrary.submitPassword(password, keep) },
                enabled = password.isNotEmpty(),
                style = DialogButtonStyle.Primary,
            )
        }
    }
}

@Composable
private fun RemotesDialog(state: RcloneUiState, onDismiss: () -> Unit) {
    var picked by remember { mutableStateOf(state.selected) }
    DialogSurface(onDismissRequest = onDismiss, title = stringResource(Res.string.rclone_choose_remotes)) {
        Text(
            text = stringResource(Res.string.rclone_choose_remotes_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(modifier = Modifier.fillMaxWidth()) {
            state.remotes.forEach { remote ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = remote.supported) {
                            picked = if (remote.name in picked) picked - remote.name else picked + remote.name
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = remote.name in picked,
                        onCheckedChange = {
                            picked = if (it) picked + remote.name else picked - remote.name
                        },
                        enabled = remote.supported,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = remote.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (remote.supported) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val note = if (!remote.supported) {
                            stringResource(Res.string.rclone_remote_unsupported)
                        } else {
                            remote.type
                        }
                        if (note != null) {
                            Text(
                                text = note,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                    alpha = if (remote.supported) 1f else 0.6f,
                                ),
                            )
                        }
                    }
                }
            }
        }
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.action_done),
                onClick = {
                    RcloneLibrary.setSelected(picked)
                    onDismiss()
                },
                style = DialogButtonStyle.Primary,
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
    var autoLookup by remember { mutableStateOf(state.autoLookup) }
    var thumbnails by remember { mutableStateOf(state.thumbnails) }
    var thumbsOnMobileData by remember { mutableStateOf(state.thumbsOnMobileData) }
    DialogSurface(onDismissRequest = onDismiss, title = stringResource(Res.string.rclone_settings)) {
        ArtSettingsRows(autoLookup, thumbnails, thumbsOnMobileData) { lookup, thumbs, mobile ->
            autoLookup = lookup
            thumbnails = thumbs
            thumbsOnMobileData = mobile
        }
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
        DialogButton(
            text = stringResource(Res.string.rclone_disconnect),
            onClick = {
                RcloneLibrary.disconnect()
                onDismiss()
            },
            modifier = Modifier.fillMaxWidth(),
            style = DialogButtonStyle.Destructive,
        )
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.action_done),
                onClick = {
                    parsed?.let { RcloneLibrary.setTpsLimit(it) }
                    RcloneLibrary.setArtSettings(autoLookup, thumbnails, thumbsOnMobileData)
                    RcloneLibrary.setShowInStreams(showInStreams)
                    onDismiss()
                },
                enabled = valid,
                style = DialogButtonStyle.Primary,
            )
        }
    }
}

private fun formatLimit(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()


// ---- search across the selected remotes (local index) ------------------------------------------------------------

/** Everything the search part of the tab needs: the scope switch, the index state and the current hits. */
internal class RcloneSearchUi(
    val everywhere: Boolean,
    val hits: List<IndexHit>,
    val index: RcloneIndexState,
    val scopeRemotes: List<String>,
    val onEverywhere: (Boolean) -> Unit,
    val onIndexNow: () -> Unit,
)

/**
 * Queries the local index (never rclone) for [query] over the browsed remote, or over every selected remote in the
 * "All" view. The first time a remote is searched without an index, its build starts by itself.
 */
@Composable
internal fun rememberRcloneSearch(
    state: RcloneUiState,
    query: String,
    everywhere: Boolean,
    enabled: Boolean,
    onEverywhere: (Boolean) -> Unit,
): RcloneSearchUi {
    val index by RcloneIndexing.state.collectAsStateWithLifecycle()
    val scopeRemotes = remember(state.active, state.selected, state.remotes) {
        state.active?.let { listOf(it) } ?: state.selectedRemotes.map { it.name }
    }
    val active = enabled && everywhere
    LaunchedEffect(active, scopeRemotes) {
        if (active) {
            RcloneIndexing.refresh(scopeRemotes)
            RcloneIndexing.start(scopeRemotes.filter { RcloneIndexing.isUnindexed(it) })
        }
    }
    var hits by remember { mutableStateOf(emptyList<IndexHit>()) }
    // Again whenever a remote finishes and every couple of thousand files while one builds.
    LaunchedEffect(active, query, scopeRemotes, index.running, index.status, index.runningFiles / 2000) {
        if (!active || query.isBlank()) {
            hits = emptyList()
        } else {
            delay(200)
            hits = RcloneIndexing.search(query, scopeRemotes)
        }
    }
    return RcloneSearchUi(
        everywhere = active,
        hits = hits,
        index = index,
        scopeRemotes = scopeRemotes,
        onEverywhere = onEverywhere,
        onIndexNow = { RcloneIndexing.start(scopeRemotes) },
    )
}

@Composable
private fun SearchScope(search: RcloneSearchUi) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LibraryChip(
            label = stringResource(Res.string.rclone_search_folder),
            selected = !search.everywhere,
            onClick = { search.onEverywhere(false) },
        )
        LibraryChip(
            label = stringResource(Res.string.rclone_search_everywhere),
            selected = search.everywhere,
            onClick = { search.onEverywhere(true) },
        )
    }
    if (search.everywhere) IndexStatusLine(search)
}

@Composable
private fun IndexStatusLine(search: RcloneSearchUi) {
    val index = search.index
    val statuses = search.scopeRemotes.mapNotNull { index.status[it] }
    val files = statuses.sumOf { it.files }
    val finished = statuses.filter { it.lastCompleteMs > 0 }
    val oldest = if (finished.size == statuses.size) finished.minOfOrNull { it.lastCompleteMs } else null
    val text = when {
        index.running != null -> stringResource(Res.string.rclone_index_running, index.running, formatCount(index.runningFiles))
        index.error != null -> stringResource(Res.string.rclone_index_failed, index.error)
        statuses.none { it.state != IndexRunState.None } -> stringResource(Res.string.rclone_index_none)
        oldest == null -> stringResource(Res.string.rclone_index_partial, formatCount(files))
        else -> stringResource(Res.string.rclone_index_updated, ageText(oldest), formatCount(files))
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (index.busy) CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
        Text(
            text = text,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            color = if (index.error != null && !index.busy) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        TextButton(onClick = search.onIndexNow, enabled = !index.busy) {
            Text(stringResource(Res.string.rclone_index_now))
        }
    }
}

@Composable
private fun ageText(sinceMs: Long): String {
    val age = remember(sinceMs) { RcloneIndexAge.of(LibraryClock.nowEpochMs() - sinceMs) }
    return when (age) {
        RcloneIndexAge.Now -> stringResource(Res.string.rclone_index_age_now)
        is RcloneIndexAge.Minutes -> stringResource(Res.string.rclone_index_age_minutes, age.value)
        is RcloneIndexAge.Hours -> stringResource(Res.string.rclone_index_age_hours, age.value)
        is RcloneIndexAge.Days -> stringResource(Res.string.rclone_index_age_days, age.value)
    }
}

private fun LazyListScope.searchContent(query: String, search: RcloneSearchUi, actions: RcloneTabActions) {
    when {
        query.isBlank() -> item(key = "rclone-search-type") {
            Text(
                text = stringResource(Res.string.rclone_search_type),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        search.hits.isEmpty() -> item(key = "rclone-search-empty") {
            if (search.index.busy) {
                LoadingLine(null)
            } else {
                Text(
                    text = stringResource(Res.string.rclone_search_empty),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        else -> items(count = search.hits.size, key = { "s:" + search.hits[it].remote + ":" + search.hits[it].path }) { position ->
            val hit = search.hits[position]
            val folder = RclonePaths.parent(hit.path)
            EntryRow(
                icon = Icons.Rounded.Movie,
                title = hit.name,
                subtitle = listOfNotNull(
                    hit.remote + if (folder.isEmpty()) "" else ":$folder",
                    formatRcloneSize(hit.size).ifEmpty { null },
                ).joinToString(" · "),
                trailing = Icons.Rounded.PlayArrow,
                trailingDescription = stringResource(Res.string.action_play),
                onClick = { actions.onPlay(hit.remote, hit.path) },
            )
        }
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
