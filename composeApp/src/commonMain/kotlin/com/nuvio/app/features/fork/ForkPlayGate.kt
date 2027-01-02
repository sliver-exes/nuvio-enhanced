package com.nuvio.app.features.fork

import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.fillMaxWidth
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.streams.StreamItem
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.browser_dialog_working_play
import nuvio.composeapp.generated.resources.browser_find_cancel
import nuvio.composeapp.generated.resources.streams_check_working
import nuvio.composeapp.generated.resources.streams_probe_warn_blocked
import nuvio.composeapp.generated.resources.streams_probe_warn_gone
import nuvio.composeapp.generated.resources.streams_probe_warn_other
import org.jetbrains.compose.resources.stringResource

/** How long the soft warning stays before the link plays anyway. */
internal const val PLAY_WARNING_MS = 3_000L

/** What the centered play dialog shows. */
internal sealed interface PlayGateState {
    /** One background check of the tapped link is running. */
    data object Checking : PlayGateState

    /** The check failed with [status]: the warning shows, then the link plays by itself. */
    data class Warning(val status: Int) : PlayGateState
}

/**
 * Every play tap of a stream link goes through here. A link worth a look is checked once in the background (the request
 * and retries playback itself makes, see [probeStreamLink]) while the centered dialog shows its loader. An answer that is
 * fine, or no answer, plays at once. A refusal shows a soft warning in the same dialog, then plays after [warningMs]
 * unless cancelled. A second tap meanwhile is ignored (single flight), and a finished check is remembered by [scheduler].
 */
internal class StreamPlayGate(
    private val scope: CoroutineScope,
    private val scheduler: StreamProbeScheduler,
    private val warningMs: Long = PLAY_WARNING_MS,
) {
    private val stateFlow = MutableStateFlow<PlayGateState?>(null)
    val state: StateFlow<PlayGateState?> get() = stateFlow
    private val lock = SynchronizedObject()
    private var busy = false
    private var job: Job? = null

    fun request(stream: StreamItem, play: () -> Unit) {
        val free = synchronized(lock) { if (busy) false else { busy = true; true } }
        if (!free) return
        val url = stream.url?.trim()
        val known = url?.let(scheduler::cached)
        if (url == null || !isProbeableStreamLink(stream) || (known != null && known.kind != StreamLinkKind.Dead)) {
            release()
            play()
            return
        }
        job = scope.launch {
            try {
                val verdict = known ?: run {
                    stateFlow.value = PlayGateState.Checking
                    scheduler.probe(stream)
                }
                val status = verdict?.takeIf { it.kind == StreamLinkKind.Dead }?.httpStatus
                if (status != null) {
                    stateFlow.value = PlayGateState.Warning(status)
                    delay(warningMs)
                }
            } catch (cancelled: CancellationException) {
                // cancel() already closed the dialog and opened the gate again.
                throw cancelled
            } catch (error: Throwable) {
                // A check that broke says nothing about the link: play.
            }
            stateFlow.value = null
            release()
            play()
        }
    }

    /** Cancel: nothing plays. */
    fun cancel() {
        job?.cancel()
        job = null
        stateFlow.value = null
        release()
    }

    private fun release() = synchronized(lock) { busy = false }
}

internal object ForkPlayGateHooks {
    /** A gate with the shared session memory, living as long as the screen. */
    @Composable
    fun rememberGate(): StreamPlayGate {
        val scope = rememberCoroutineScope()
        val gate = remember(scope) { StreamPlayGate(scope, ForkStreamProbeHooks.sharedScheduler()) }
        DisposableEffect(gate) { onDispose { gate.cancel() } }
        return gate
    }

    /** Wraps a "play this stream" action so it passes the check and the dialog first. */
    @Composable
    fun gated(gate: StreamPlayGate, play: (StreamItem) -> Unit): (StreamItem) -> Unit =
        remember(gate, play) { { stream -> gate.request(stream) { play(stream) } } }

    /** The centered dialog: same surface and loader as the browser's Play dialog. */
    @Composable
    fun Dialog(gate: StreamPlayGate) {
        val state by gate.state.collectAsState()
        val current = state ?: return
        val tokens = MaterialTheme.nuvio
        DialogSurface(
            onDismissRequest = gate::cancel,
            title = stringResource(Res.string.browser_dialog_working_play),
            properties = DialogProperties(dismissOnClickOutside = false),
        ) {
            when (current) {
                is PlayGateState.Checking -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = tokens.colors.accent)
                    Text(
                        text = stringResource(Res.string.streams_check_working),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textSecondary,
                    )
                }
                is PlayGateState.Warning -> {
                    var started by remember { mutableStateOf(false) }
                    LaunchedEffect(Unit) { started = true }
                    val progress by animateFloatAsState(
                        targetValue = if (started) 1f else 0f,
                        animationSpec = tween(durationMillis = PLAY_WARNING_MS.toInt(), easing = LinearEasing),
                        label = "playWarning",
                    )
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = tokens.colors.accent)
                    Text(
                        text = stringResource(
                            when (streamTagWord(current.status)) {
                                StreamTagWord.Blocked -> Res.string.streams_probe_warn_blocked
                                StreamTagWord.Gone -> Res.string.streams_probe_warn_gone
                                StreamTagWord.Unplayable -> Res.string.streams_probe_warn_other
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.colors.textSecondary,
                    )
                }
            }
            DialogButtons {
                DialogButton(text = stringResource(Res.string.browser_find_cancel), onClick = gate::cancel)
            }
        }
    }
}
