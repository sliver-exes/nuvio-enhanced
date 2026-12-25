package com.nuvio.app.core.memory

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

object PlaybackActivity {
    private val activePlayers = MutableStateFlow(0)

    val isActive: Boolean
        get() = activePlayers.value > 0

    fun enter() {
        activePlayers.update { it + 1 }
    }

    fun exit() {
        activePlayers.update { (it - 1).coerceAtLeast(0) }
    }

    suspend fun awaitIdle() {
        if (activePlayers.value == 0) return
        activePlayers.first { it == 0 }
    }
}

/**
 * Runs background refreshes right away when no player is open. While one is open the request is
 * parked and the latest one runs once playback ends, so a flapping network or a stale addon does
 * not trigger catalog/meta/sync traffic under a playing file.
 */
class IdleCatchUp(scope: CoroutineScope) {
    private val queued = Channel<() -> Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (first in queued) {
                PlaybackActivity.awaitIdle()
                // Requests that piled up while waiting collapse into the latest one.
                val latest = queued.tryReceive().getOrNull() ?: first
                latest()
            }
        }
    }

    fun run(action: () -> Unit) {
        if (PlaybackActivity.isActive) queued.trySend(action) else action()
    }
}
