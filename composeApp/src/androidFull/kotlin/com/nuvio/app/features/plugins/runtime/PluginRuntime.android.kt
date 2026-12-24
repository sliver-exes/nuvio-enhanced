package com.nuvio.app.features.plugins.runtime

import android.os.Process
import com.dokar.quickjs.QuickJs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

internal val pluginDispatcher: CoroutineDispatcher =
    Executors.newFixedThreadPool(MAX_CONCURRENT_PLUGINS) { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, "plugin-worker").apply {
            isDaemon = true
        }
    }.asCoroutineDispatcher()

internal // Blocking host calls (the fetch bridge uses runBlocking) must not occupy Dispatchers.Default,
// so the JS runtime and its callbacks run on the dedicated low-priority plugin pool.
internal suspend fun <T> withPluginThread(block: suspend () -> T): T =
    withContext(pluginDispatcher) { block() }

internal fun QuickJs.configurePluginRuntime() {
    evaluationTimeoutMillis = PLUGIN_TIMEOUT_MS
}
