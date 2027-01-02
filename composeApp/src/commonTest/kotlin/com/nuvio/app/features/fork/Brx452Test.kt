package com.nuvio.app.features.fork

import com.nuvio.app.features.browser.MirrorProbeHttp
import com.nuvio.app.features.browser.MirrorReply
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Item 36: the play gate (one check on tap, soft warning in the dialog, Cancel, single flight, no list-wide probing). */
class Brx452Test {
    private fun stream(url: String?) = StreamItem(name = "S", url = url, addonName = "A", addonId = "A")

    private class Rig(status: Int, delayMs: Long = 0, warningMs: Long = 150) {
        var calls = 0
        var played = 0
        val seen = ArrayList<PlayGateState?>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = MirrorProbeHttp { _, _, _, _, _ ->
            calls++
            if (delayMs > 0) delay(delayMs)
            MirrorReply(status, "https://x.example/f", if (status == 206) mapOf("content-type" to "video/mp4") else emptyMap(), if (status == 206) ByteArray(64).also { "ftyp".encodeToByteArray().copyInto(it, 4) } else ByteArray(0))
        }
        val scheduler = StreamProbeScheduler(now = { 0L }, http = { http })
        val gate = StreamPlayGate(scope, scheduler, warningMs)
        val watcher: Job = scope.launch { gate.state.collect { seen += it } }
        fun close() = scope.cancel()
    }

    private suspend fun until(what: String, condition: () -> Boolean) {
        withTimeout(10_000) { while (!condition()) delay(10) }
        assertTrue(condition(), what)
    }

    @Test
    fun aLinkThatChecksOutPlaysWithNoWarning() = runBlocking {
        val rig = Rig(206)
        rig.gate.request(stream("https://cdn.example/a.mkv")) { rig.played++ }
        until("played") { rig.played == 1 }
        delay(100)
        assertEquals(1, rig.calls, "exactly one request")
        assertTrue(rig.seen.none { it is PlayGateState.Warning }, "no warning for a good link")
        assertNull(rig.gate.state.value)
        rig.close()
    }

    @Test
    fun aRefusedLinkWarnsInTheDialogThenPlaysByItself() = runBlocking {
        val rig = Rig(403, warningMs = 200)
        val started = System.nanoTime()
        rig.gate.request(stream("https://cdn.example/b.mkv")) { rig.played++ }
        until("played") { rig.played == 1 }
        assertTrue(rig.seen.any { it is PlayGateState.Warning && it.status == 403 }, "the soft warning showed: ${rig.seen}")
        assertTrue(rig.seen.first { it != null } == PlayGateState.Checking, "the loader comes first")
        assertTrue((System.nanoTime() - started) / 1_000_000 >= 200, "it waited for the warning time")
        assertNull(rig.gate.state.value, "the dialog is gone")
        rig.close()
    }

    @Test
    fun cancelDuringTheWarningDoesNotPlay() = runBlocking {
        val rig = Rig(403, warningMs = 5_000)
        rig.gate.request(stream("https://cdn.example/c.mkv")) { rig.played++ }
        until("warning") { rig.gate.state.value is PlayGateState.Warning }
        rig.gate.cancel()
        delay(300)
        assertEquals(0, rig.played)
        assertNull(rig.gate.state.value)
        // the gate is free again: the cached refusal warns straight away, no new request
        val before = rig.calls
        rig.gate.request(stream("https://cdn.example/c.mkv")) { rig.played++ }
        until("warning again") { rig.gate.state.value is PlayGateState.Warning }
        assertEquals(before, rig.calls, "the session remembers the failure")
        rig.gate.cancel()
        rig.close()
    }

    @Test
    fun cancelDuringTheCheckDoesNotPlay() = runBlocking {
        val rig = Rig(206, delayMs = 400)
        rig.gate.request(stream("https://cdn.example/d.mkv")) { rig.played++ }
        until("checking") { rig.gate.state.value == PlayGateState.Checking }
        rig.gate.cancel()
        delay(700)
        assertEquals(0, rig.played)
        rig.close()
    }

    @Test
    fun aDoubleTapIsOneCheckAndOnePlay() = runBlocking {
        val rig = Rig(206, delayMs = 150)
        val s = stream("https://cdn.example/e.mkv")
        rig.gate.request(s) { rig.played++ }
        rig.gate.request(s) { rig.played++ }
        rig.gate.request(s) { rig.played++ }
        until("played") { rig.played >= 1 }
        delay(300)
        assertEquals(1, rig.calls)
        assertEquals(1, rig.played)
        rig.close()
    }

    @Test
    fun aLinkThatCannotBeCheckedPlaysAtOnceWithoutADialog() = runBlocking {
        val rig = Rig(403)
        rig.gate.request(stream("https://addon.example/resolve/rd/KEY/hash/0/f.mkv")) { rig.played++ }
        rig.gate.request(stream(null)) { rig.played++ }
        assertEquals(2, rig.played, "played synchronously")
        assertEquals(0, rig.calls)
        assertTrue(rig.seen.none { it != null })
        rig.close()
    }

    @Test
    fun aCheckThatGivesNoAnswerPlays() = runBlocking {
        val http = MirrorProbeHttp { _, _, _, _, _ -> null }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var played = 0
        val gate = StreamPlayGate(scope, StreamProbeScheduler(now = { 0L }, http = { http }), 100)
        gate.request(stream("https://cdn.example/f.mkv")) { played++ }
        until("played") { played == 1 }
        assertNull(gate.state.value)
        scope.cancel()
    }

    @Test
    fun noLinkIsProbedUntilATap() = runBlocking {
        val rig = Rig(403)
        delay(100)
        assertEquals(0, rig.calls, "building the gate and the shared memory asks nothing")
        assertNull(rig.scheduler.cached("https://cdn.example/g.mkv"))
        rig.close()
    }

    @Test
    fun aFailedLinkShowsAChipOnlyAfterItsCheck() = runBlocking {
        val rig = Rig(403, warningMs = 50)
        val url = "https://cdn.example/h.mkv"
        assertEquals(emptyList(), streamTags(false, rig.scheduler.cached(url)))
        rig.gate.request(stream(url)) { rig.played++ }
        until("played") { rig.played == 1 }
        assertEquals(listOf<StreamTag>(StreamTag.Status(403)), streamTags(false, rig.scheduler.cached(url)))
        rig.close()
    }
}
