package com.nuvio.app.features.archive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.downloads.formatBytes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.archive_extract_crc_failed
import nuvio.composeapp.generated.resources.archive_extract_failed
import nuvio.composeapp.generated.resources.archive_prompt_cancel
import nuvio.composeapp.generated.resources.archive_prompt_extract
import nuvio.composeapp.generated.resources.archive_prompt_message
import nuvio.composeapp.generated.resources.archive_prompt_no_space
import nuvio.composeapp.generated.resources.archive_prompt_no_space_direct
import nuvio.composeapp.generated.resources.archive_prompt_play_direct
import nuvio.composeapp.generated.resources.archive_prompt_play_while_extracting
import nuvio.composeapp.generated.resources.archive_prompt_title
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** The sheet shown when the user plays a download that is a zip. */
internal class ArchivePrompt(
    val info: ArchiveGateInfo,
    /** Plays [url] (the loopback address of the video inside the zip). */
    val onPlayDirect: (url: String) -> Unit,
    /** Plays the extracted download once the job is done. */
    val onExtracted: (DownloadItem) -> Unit,
)

internal object ArchivePrompts {
    private val _current = MutableStateFlow<ArchivePrompt?>(null)
    val current: StateFlow<ArchivePrompt?> = _current.asStateFlow()

    fun show(prompt: ArchivePrompt) {
        _current.value = prompt
    }

    fun dismiss() {
        _current.value = null
    }

    /** Starts the job for [info]'s download; [onDone] runs after a successful extraction with the updated record. */
    fun startExtraction(info: ArchiveGateInfo, onDone: (DownloadItem) -> Unit): Boolean {
        val owner = ProfileRepository.activeProfileId
        return ArchiveJobs.start(
            ArchiveExtractRequest(
                downloadId = info.item.id,
                title = info.item.title,
                archiveUri = info.uri,
                profileId = owner,
                onExtracted = { video -> DownloadsRepository.repointToExtractedVideo(info.item.id, video, owner) },
                onFinished = { state ->
                    when {
                        state.phase == ArchiveJobPhase.Done ->
                            DownloadsRepository.downloadById(info.item.id)?.let(onDone)
                        state.phase == ArchiveJobPhase.Failed -> NuvioToastController.show(
                            runBlocking {
                                if (state.crcFailed) {
                                    getString(Res.string.archive_extract_crc_failed)
                                } else {
                                    getString(Res.string.archive_extract_failed, state.error.orEmpty())
                                }
                            },
                        )
                    }
                },
            ),
        )
    }
}

@Composable
internal fun ArchivePromptHost() {
    val prompt by ArchivePrompts.current.collectAsState()
    val current = prompt ?: return
    val info = current.info
    val space = info.space
    val direct = info.canPlayDirect
    val scope = rememberCoroutineScope()
    val message = if (space is SpaceVerdict.Short) {
        stringResource(
            if (direct) Res.string.archive_prompt_no_space_direct else Res.string.archive_prompt_no_space,
            formatBytes(space.needBytes),
            formatBytes(space.freeBytes),
        )
    } else {
        stringResource(
            Res.string.archive_prompt_message,
            info.item.title,
            "zip",
            formatBytes(info.plan.videoSize),
        )
    }
    DialogSurface(
        onDismissRequest = ArchivePrompts::dismiss,
        title = stringResource(Res.string.archive_prompt_title),
        message = message,
    ) {
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.archive_prompt_cancel),
                onClick = ArchivePrompts::dismiss,
            )
            if (direct || space is SpaceVerdict.Enough) {
                DialogButton(
                    text = stringResource(
                        if (direct) Res.string.archive_prompt_play_direct else Res.string.archive_prompt_play_while_extracting,
                    ),
                    onClick = {
                        ArchivePrompts.dismiss()
                        scope.launch { ArchivePlayGate.play(info)?.let(current.onPlayDirect) }
                    },
                )
            }
            if (space is SpaceVerdict.Enough) {
                DialogButton(
                    text = stringResource(Res.string.archive_prompt_extract),
                    onClick = {
                        ArchivePrompts.dismiss()
                        ArchivePrompts.startExtraction(info, current.onExtracted)
                    },
                    style = DialogButtonStyle.Primary,
                )
            }
        }
    }
}
