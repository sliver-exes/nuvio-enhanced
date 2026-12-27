package com.nuvio.app.features.archive.pick

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.nuvio.app.features.archive.ArchivePlatform
import com.nuvio.app.features.archive.ArchiveStreamGate
import com.nuvio.app.features.archive.zip.ZipDirectory
import com.nuvio.app.features.archive.zip.ZipEntryRecord
import com.nuvio.app.features.archive.zip.toEntry
import com.nuvio.app.features.downloads.DownloadsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PendingPeek(
    val url: String,
    val state: ArchivePickerState,
    val enqueue: () -> Unit,
)

/**
 * Before an add-on ".zip" link is downloaded, peeks at its directory (a few Range reads). An archive with two or
 * more videos opens the picker; everything else goes straight to [enqueue]. Links that do not end in .zip cost
 * one string check.
 */
internal object ArchivePeekFlow {
    private val _pending = MutableStateFlow<PendingPeek?>(null)
    val pending: StateFlow<PendingPeek?> = _pending.asStateFlow()

    fun intercept(url: String?, headers: Map<String, String>, scope: CoroutineScope, enqueue: () -> Unit) {
        if (url == null || !ArchiveStreamGate.worthProbing(url)) {
            enqueue()
            return
        }
        scope.launch {
            val state = withContext(Dispatchers.IO) { peekState(url, headers) }
            if (state == null) enqueue() else _pending.value = PendingPeek(url, state, enqueue)
        }
    }

    private fun peekState(url: String, headers: Map<String, String>): ArchivePickerState? {
        val source = ArchivePlatform.openRemoteSource(url, headers) ?: return null
        return try {
            val directory = runCatching { ZipDirectory.read(source) }.getOrNull() ?: return null
            val state = ArchivePickerState.from(directory.entries.map(ZipEntryRecord::toEntry))
            state.takeIf { s -> s.rows.count { it.kind == ArchiveEntryKind.Video } >= 2 }
        } finally {
            source.close()
        }
    }

    internal fun confirm(pending: PendingPeek, state: ArchivePickerState) {
        _pending.value = null
        val before = DownloadsRepository.uiState.value.items.map { it.id }.toSet()
        pending.enqueue()
        val created = DownloadsRepository.uiState.value.items.firstOrNull { it.id !in before && it.sourceUrl == pending.url }
        if (created != null) ArchivePackFiler.remember(created.id, state.selectedEntries.map { it.index })
    }

    internal fun dismiss() {
        _pending.value = null
    }
}

@Composable
internal fun ArchivePeekHost() {
    val pending by ArchivePeekFlow.pending.collectAsState()
    val current = pending ?: return
    ArchivePeekSheet(
        initial = current.state,
        onDismiss = ArchivePeekFlow::dismiss,
        onConfirm = { _, state -> ArchivePeekFlow.confirm(current, state) },
    )
}
