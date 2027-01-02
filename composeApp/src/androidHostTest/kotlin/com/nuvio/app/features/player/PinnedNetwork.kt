package com.nuvio.app.features.player

import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.core.network.NetworkStatusUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking

/**
 * Holds the app-wide network state at Online for one test.
 *
 * [NetworkStatusRepository] is a JVM-wide singleton that probes gstatic.com, cloudflare.com and the server. Any test
 * that renders AppGate or MainAppContent starts that probe, and it writes NoInternet or ServersUnreachable when it
 * ends, at any time later, in whichever test class is running. The auto-play search is skipped while the state is
 * offline (launchPlayerNextEpisodeAutoPlay), so a test that expects a search failed with "Expected value to be true"
 * when the probe had ended offline (a build box with an empty local.properties ends at ServersUnreachable).
 *
 * [pin] stops a probe that is still running, waits for it to finish, then sets Online; [release] puts the old state
 * back. The repository has no seam for tests, so this reaches its private fields and fails loudly if they change.
 */
internal object PinnedNetwork {
    private var before: NetworkStatusUiState? = null

    fun pin() {
        val job = field<CoroutineScope>("scope").coroutineContext[Job]!!
        runBlocking {
            job.children.toList().forEach { it.cancel() }
            job.children.toList().forEach { it.join() }
        }
        val state = field<MutableStateFlow<NetworkStatusUiState>>("_uiState")
        if (before == null) before = state.value
        setField("probeInFlight", false)
        setField("pendingProbeAfterCurrent", false)
        setField("pendingProbeConfirmFailures", false)
        state.value = NetworkStatusUiState(condition = NetworkCondition.Online)
    }

    fun release() {
        val old = before ?: return
        before = null
        field<MutableStateFlow<NetworkStatusUiState>>("_uiState").value = old
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(name: String): T = NetworkStatusRepository::class.java.getDeclaredField(name)
        .apply { isAccessible = true }
        .get(NetworkStatusRepository) as T

    private fun setField(name: String, value: Boolean) {
        NetworkStatusRepository::class.java.getDeclaredField(name).apply { isAccessible = true }.setBoolean(NetworkStatusRepository, value)
    }
}
