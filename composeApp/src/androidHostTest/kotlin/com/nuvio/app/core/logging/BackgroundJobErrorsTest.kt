package com.nuvio.app.core.logging

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BackgroundJobErrorsTest {
    @Test
    fun aFailingJobIsReportedAndTheScopeKeepsWorking() = runBlocking {
        val reported = Collections.synchronizedList(mutableListOf<Pair<String, Throwable>>())
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Default + loggingExceptionHandler("P2p") { tag, error -> reported += tag to error },
        )
        scope.launch { throw OutOfMemoryError("heap exhausted") }.join()
        var later = false
        scope.launch { later = true }.join()

        assertEquals(1, reported.size)
        assertEquals("P2p", reported[0].first)
        assertTrue(reported[0].second is OutOfMemoryError)
        assertTrue(later)
    }

    @Test
    fun theDefaultReportGoesToTheInAppLog() = runBlocking {
        InAppLogger.clear()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + loggingExceptionHandler("Downloads"))
        scope.launch { throw IllegalStateException("notification failed") }.join()

        val entry = InAppLogger.entries.value.single { it.tag == "Downloads" }
        assertEquals(InAppLogLevel.Error, entry.level)
        assertEquals("Downloads", entry.tag)
        assertTrue("IllegalStateException: notification failed" in entry.message)
        InAppLogger.clear()
    }
}
