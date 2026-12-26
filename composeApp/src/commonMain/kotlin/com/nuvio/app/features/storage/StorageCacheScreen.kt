package com.nuvio.app.features.storage

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.LocalPlatformContext
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.features.rclone.formatRcloneSize
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_clear
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.storage_cache_approximate
import nuvio.composeapp.generated.resources.storage_cache_cap
import nuvio.composeapp.generated.resources.storage_cache_system_default
import nuvio.composeapp.generated.resources.storage_cache_clear_all
import nuvio.composeapp.generated.resources.storage_cache_clear_all_confirm_message
import nuvio.composeapp.generated.resources.storage_cache_clear_all_confirm_title
import nuvio.composeapp.generated.resources.storage_cache_downloads_hint
import nuvio.composeapp.generated.resources.storage_cache_in_force
import nuvio.composeapp.generated.resources.storage_cache_include_downloads
import nuvio.composeapp.generated.resources.storage_cache_include_index
import nuvio.composeapp.generated.resources.storage_cache_kind_art
import nuvio.composeapp.generated.resources.storage_cache_kind_downloads
import nuvio.composeapp.generated.resources.storage_cache_kind_index
import nuvio.composeapp.generated.resources.storage_cache_kind_listings
import nuvio.composeapp.generated.resources.storage_cache_kind_metadata
import nuvio.composeapp.generated.resources.storage_cache_summary
import nuvio.composeapp.generated.resources.storage_cache_title
import nuvio.composeapp.generated.resources.storage_cache_trim_hint
import org.jetbrains.compose.resources.stringResource

/** The image loader's disk cache, when the platform has one. */
@OptIn(ExperimentalCoilApi::class)
@Composable
private fun rememberArtAccess(): ArtDiskAccess? {
    val context = LocalPlatformContext.current
    return remember(context) {
        SingletonImageLoader.get(context).diskCache?.let { cache ->
            ArtDiskAccess(size = { cache.size }, maxSize = { cache.maxSize }, clear = { cache.clear() })
        }
    }
}

/** The "Storage & cache" row in Account settings; it opens the screen as a dialog. */
@Composable
internal fun StorageCacheEntry() {
    val art = rememberArtAccess()
    val state by StorageCache.state.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        StorageCache.applyCaps()
        StorageCache.refresh(art)
    }
    NuvioSurfaceCard(modifier = Modifier.clickable { open = true }) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Rounded.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(Res.string.storage_cache_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (state.loaded) {
                    Text(
                        text = stringResource(Res.string.storage_cache_summary, sizeText(state.totalBytes)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (open) StorageCacheDialog(art = art, onDismiss = { open = false })
}

@Composable
private fun StorageCacheDialog(art: ArtDiskAccess?, onDismiss: () -> Unit) {
    val state by StorageCache.state.collectAsStateWithLifecycle()
    var includeIndex by rememberSaveable { mutableStateOf(false) }
    var includeDownloads by rememberSaveable { mutableStateOf(false) }
    var confirmDownloads by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { StorageCache.refresh(art) }

    DialogSurface(onDismissRequest = onDismiss, title = stringResource(Res.string.storage_cache_title)) {
        Column(
            modifier = Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            for (row in state.rows) {
                key(row.kind, row.remote) { StorageRowView(row, state.busy, art) }
            }
            Text(
                text = stringResource(Res.string.storage_cache_trim_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            CheckLine(stringResource(Res.string.storage_cache_include_index), includeIndex) { includeIndex = it }
            CheckLine(stringResource(Res.string.storage_cache_include_downloads), includeDownloads) { includeDownloads = it }
        }
        DialogButton(
            text = stringResource(Res.string.storage_cache_clear_all),
            onClick = {
                if (includeDownloads) confirmDownloads = true else StorageCache.clearAll(includeIndex, false, art)
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy,
            style = DialogButtonStyle.Destructive,
        )
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_close), onClick = onDismiss)
        }
    }

    NuvioStatusModal(
        title = stringResource(Res.string.storage_cache_clear_all_confirm_title),
        message = stringResource(Res.string.storage_cache_clear_all_confirm_message),
        isVisible = confirmDownloads,
        destructive = true,
        confirmText = stringResource(Res.string.action_clear),
        dismissText = stringResource(Res.string.action_cancel),
        onConfirm = {
            confirmDownloads = false
            includeDownloads = false
            StorageCache.clearAll(includeIndex, true, art)
        },
        onDismiss = { confirmDownloads = false },
    )
}

@Composable
private fun CheckLine(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(text = text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun StorageRowView(row: StorageRow, busy: Boolean, art: ArtDiskAccess?) {
    val perRemote = row.remote != null
    val title = when (row.kind) {
        CacheKind.Metadata -> stringResource(Res.string.storage_cache_kind_metadata)
        CacheKind.Art -> stringResource(Res.string.storage_cache_kind_art)
        CacheKind.Listings -> stringResource(Res.string.storage_cache_kind_listings)
        CacheKind.Index -> row.remote ?: stringResource(Res.string.storage_cache_kind_index)
        CacheKind.Downloads -> stringResource(Res.string.storage_cache_kind_downloads)
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = if (perRemote) 16.dp else 0.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = if (perRemote) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleSmall,
                    fontWeight = if (perRemote) FontWeight.Normal else FontWeight.SemiBold,
                )
                val size = sizeText(row.bytes)
                Text(
                    text = if (row.approximate) stringResource(Res.string.storage_cache_approximate, size) else size,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // The index total and downloads have no Clear of their own here: the index clears per remote, and
            // downloads are the user's files, managed in Downloads.
            val clearable = when (row.kind) {
                CacheKind.Metadata, CacheKind.Listings -> true
                CacheKind.Art -> art != null
                CacheKind.Index -> perRemote
                CacheKind.Downloads -> false
            }
            if (clearable) {
                TextButton(
                    onClick = { StorageCache.clear(row.kind, art, row.remote) },
                    enabled = !busy && row.bytes > 0,
                ) {
                    Text(stringResource(Res.string.action_clear))
                }
            }
        }
        if (row.kind == CacheKind.Downloads) {
            Text(
                text = stringResource(Res.string.storage_cache_downloads_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (row.capMb != null || row.kind == CacheKind.Art) CapField(row, row.capMb, art)
    }
}

@Composable
private fun CapField(row: StorageRow, capMb: Int?, art: ArtDiskAccess?) {
    var text by rememberSaveable(row.kind) { mutableStateOf(capMb?.toString().orEmpty()) }
    val parsed = StorageCachePlan.parseCapMb(text)
    val fill = StorageCachePlan.fill(row.bytes, capMb)
    // Applied once typing stops: a limit that passes through "5" on the way to "50" would trim the cache for nothing.
    LaunchedEffect(parsed) {
        if (parsed != null && parsed != capMb) {
            delay(900)
            StorageCache.setCapMb(row.kind, parsed, art)
        }
    }
    if (fill != null) {
        LinearProgressIndicator(progress = { fill }, modifier = Modifier.fillMaxWidth())
    }
    OutlinedTextField(
        value = text,
        onValueChange = { value -> text = value.filter(Char::isDigit).take(3) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        isError = parsed == null && !(capMb == null && text.isEmpty()),
        label = { Text(stringResource(Res.string.storage_cache_cap)) },
        placeholder = if (capMb == null) ({ Text(stringResource(Res.string.storage_cache_system_default)) }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    row.inForceMb?.let { inForce ->
        if (capMb != null && inForce != capMb) {
            Text(
                text = stringResource(Res.string.storage_cache_in_force, inForce),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun sizeText(bytes: Long): String = formatRcloneSize(bytes).ifEmpty { "0 B" }
