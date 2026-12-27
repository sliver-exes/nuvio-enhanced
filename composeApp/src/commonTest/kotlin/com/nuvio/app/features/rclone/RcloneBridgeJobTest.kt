package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A library that runs operations/list as a job when `_async` is set, with a scripted job/status. */
private class JobEngine(private val statuses: List<String>) : RcloneEngine {
    val calls = ArrayList<Pair<String, String>>()
    private var polls = 0
    var onPoll: (Int) -> Unit = {}

    override fun initialize(configPath: String, tpsLimit: Double): String? = null

    override fun call(method: String, input: String): RcloneEngineResult {
        calls += method to input
        return when (method) {
            "options/get" -> RcloneEngineResult(200, """{"main":{"TPSLimit":12.0}}""")
            "operations/list" -> RcloneEngineResult(200, if ("\"_async\":true" in input) """{"jobid":7,"executeId":"x"}""" else """{"list":[]}""")
            // The last scripted answer repeats: a job that never finishes keeps answering "running".
            "job/status" -> RcloneEngineResult(200, statuses[minOf(polls, statuses.size - 1)]).also { onPoll(++polls) }
            else -> RcloneEngineResult(200, "{}")
        }
    }

    fun count(method: String) = calls.count { it.first == method }
}

private const val RUNNING = """{"id":7,"finished":false,"success":false,"error":"","output":{}}"""
private const val LIST_REQUEST = """{"fs":"d:","remote":"A","opt":{"recurse":false},"_config":{"ConnectTimeout":"15s"}}"""

// Real time on purpose: the bridge hops to Dispatchers.IO, which the test scheduler's virtual clock does not wait for.
class RcloneBridgeJobTest {
    private suspend fun ready(engine: JobEngine) = RcloneBridge(engine).also { it.initialize("/private/rclone.conf") }

    @Test
    fun aListRunsAsAnAsyncJobAndReturnsItsOutput() = runTest {
        val engine = JobEngine(listOf(RUNNING, """{"id":7,"finished":true,"success":true,"error":"","output":{"list":[{"Name":"a"}]}}"""))
        val bridge = ready(engine)
        val output = withContext(Dispatchers.Default) { bridge.jobWithin("operations/list", LIST_REQUEST, 5_000) }
        assertEquals("""{"list":[{"Name":"a"}]}""", output)
        val started = engine.calls.first { it.first == "operations/list" }.second
        assertTrue("\"_async\":true" in started)
        assertEquals(2, engine.count("job/status"))
        assertEquals("7", Json.parseToJsonElement(engine.calls.first { it.first == "job/status" }.second).jsonObject.getValue("jobid").jsonPrimitive.content)
        assertEquals(0, engine.count("job/stop"))
    }

    @Test
    fun aFailedJobThrowsItsErrorAndRcloneDirNotFoundIsA404() = runTest {
        val missing = JobEngine(listOf("""{"id":7,"finished":true,"success":false,"error":"directory not found","output":{}}"""))
        val error = assertFailsWith<RcloneRpcException> {
            withContext(Dispatchers.Default) { ready(missing).jobWithin("operations/list", LIST_REQUEST, 5_000) }
        }
        assertEquals(404, error.status)
        val other = JobEngine(listOf("""{"id":7,"finished":true,"success":false,"error":"couldn't login password=hunter2","output":{}}"""))
        val denied = assertFailsWith<RcloneRpcException> {
            withContext(Dispatchers.Default) { ready(other).jobWithin("operations/list", LIST_REQUEST, 5_000) }
        }
        assertEquals(500, denied.status)
        assertFalse("hunter2" in denied.message!!)
    }

    @Test
    fun aDeadlineStopsTheJobInRcloneAndThrowsATimeout() = runTest {
        val engine = JobEngine(listOf(RUNNING))
        val bridge = ready(engine)
        assertFailsWith<RcloneTimeoutException> {
            withContext(Dispatchers.Default) { bridge.jobWithin("operations/list", LIST_REQUEST, 300) }
        }
        assertEquals(1, engine.count("job/stop"))
        assertEquals("7", Json.parseToJsonElement(engine.calls.first { it.first == "job/stop" }.second).jsonObject.getValue("jobid").jsonPrimitive.content)
    }

    @Test
    fun cancellingTheCallerStopsTheJobToo() = runTest {
        val engine = JobEngine(listOf(RUNNING))
        val bridge = ready(engine)
        withContext(Dispatchers.Default) {
            val polled = CompletableDeferred<Unit>()
            engine.onPoll = { if (it >= 2) polled.complete(Unit) }
            val call = async { bridge.jobWithin("operations/list", LIST_REQUEST, 60_000) }
            polled.await()
            call.cancel()
            call.join()
        }
        assertEquals(1, engine.count("job/stop"))
    }

    @Test
    fun anAnswerOverTheLimitIsReturnedUnparsed() = runTest {
        val big = """{"id":7,"finished":true,"success":true,"error":"","output":{"list":[${"1,".repeat(100)}1]}}"""
        val engine = JobEngine(listOf(big))
        val output = withContext(Dispatchers.Default) { ready(engine).jobWithin("operations/list", LIST_REQUEST, 5_000, maxChars = 50) }
        assertEquals(big, output)
    }

    @Test
    fun asyncAndJobCallsCannotBeSentThroughRpcAndOnlyListsRunAsJobs() = runTest {
        val engine = JobEngine(listOf(RUNNING))
        val bridge = ready(engine)
        engine.calls.clear()
        assertFailsWith<RcloneRejectedException> { bridge.rpc("operations/list", """{"fs":"d:","remote":"","_async":true}""") }
        assertFailsWith<RcloneRejectedException> { bridge.rpc("job/stop", """{"jobid":7}""") }
        assertFailsWith<RcloneRejectedException> { bridge.rpc("job/status", """{"jobid":7}""") }
        assertFailsWith<RcloneRejectedException> { bridge.jobWithin("serve/start", """{"fs":"d:"}""", 1_000) }
        assertFailsWith<RcloneRejectedException> { bridge.jobWithin("operations/list", """{"fs":"/sdcard","remote":""}""", 1_000) }
        assertTrue(engine.calls.isEmpty())
    }
}
