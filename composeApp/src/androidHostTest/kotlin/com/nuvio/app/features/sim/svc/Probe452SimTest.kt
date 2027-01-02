package com.nuvio.app.features.sim.svc

import com.nuvio.app.features.fork.PlayGateState
import com.nuvio.app.features.fork.StreamLinkKind
import com.nuvio.app.features.fork.StreamPlayGate
import com.nuvio.app.features.fork.StreamProbeScheduler
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * Item 36 against a real local server and the real probe client: a tap runs ONE check of the link, then plays (or warns and plays).
 * 127.0.0.2 stands for a remote host (127.0.0.1 is loopback and never probed).
 */
class Probe452SimTest {
    private lateinit var remote: SimServer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mp4 = fakeMp4(4096)

    @Before
    fun setUp() {
        remote = SimServer("127.0.0.2")
        remote.on("GET", "/v/ok.mkv", simFile(mp4))
        remote.on("GET", "/v/blocked.mkv") { SimReply(403, "hotlink") }
        remote.on("GET", "/v/gone.mkv") { SimReply(404, "gone") }
    }

    @After
    fun tearDown() {
        scope.cancel()
        remote.close()
    }

    private fun stream(path: String) = StreamItem(name = "S", url = "${remote.base}$path", addonName = "A", addonId = "A")

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline && !condition()) Thread.sleep(20)
        assertTrue(condition(), "timed out waiting for $what")
    }

    private fun rig(warningMs: Long = 300): Triple<StreamPlayGate, StreamProbeScheduler, MutableList<PlayGateState?>> {
        val scheduler = StreamProbeScheduler(now = { System.currentTimeMillis() })
        val gate = StreamPlayGate(scope, scheduler, warningMs)
        val seen = java.util.Collections.synchronizedList(ArrayList<PlayGateState?>())
        scope.launch { gate.state.collect { seen += it } }
        return Triple(gate, scheduler, seen)
    }

    @Test
    fun an_ok_link_plays_after_one_request_and_no_warning() {
        val (gate, _, seen) = rig()
        val played = AtomicInteger()
        gate.request(stream("/v/ok.mkv")) { played.incrementAndGet() }
        waitFor("play") { played.get() == 1 }
        assertEquals(1, remote.requestsTo("GET", "/v/ok.mkv").size)
        assertTrue(seen.none { it is PlayGateState.Warning })
    }

    @Test
    fun a_403_link_warns_in_the_dialog_then_plays_after_the_warning_time() {
        val (gate, scheduler, seen) = rig(warningMs = 500)
        val played = AtomicInteger()
        val started = System.currentTimeMillis()
        gate.request(stream("/v/blocked.mkv")) { played.incrementAndGet() }
        waitFor("play") { played.get() == 1 }
        assertTrue(seen.any { it is PlayGateState.Warning && it.status == 403 }, "warning shown: $seen")
        assertEquals(3, remote.requestsTo("GET", "/v/blocked.mkv").size, "the item 33 ladder: browser agent, player agent, backoff ask")
        assertTrue(System.currentTimeMillis() - started >= 500)
        assertEquals(StreamLinkKind.Dead, scheduler.cached("${remote.base}/v/blocked.mkv")?.kind, "remembered for the session, chip source")
        assertNull(gate.state.value)
    }

    @Test
    fun cancel_in_the_warning_never_plays() {
        val (gate, _, _) = rig(warningMs = 5_000)
        val played = AtomicInteger()
        gate.request(stream("/v/gone.mkv")) { played.incrementAndGet() }
        waitFor("warning") { gate.state.value is PlayGateState.Warning }
        gate.cancel()
        Thread.sleep(600)
        assertEquals(0, played.get())
        assertNull(gate.state.value)
    }

    @Test
    fun a_double_tap_is_one_check_and_one_play() {
        val (gate, _, _) = rig()
        val played = AtomicInteger()
        repeat(3) { gate.request(stream("/v/ok.mkv")) { played.incrementAndGet() } }
        waitFor("play") { played.get() >= 1 }
        Thread.sleep(400)
        assertEquals(1, played.get())
        assertEquals(1, remote.requestsTo("GET", "/v/ok.mkv").size)
    }

    @Test
    fun loading_a_list_asks_no_link() {
        val (_, scheduler, _) = rig()
        Thread.sleep(300)
        assertEquals(0, remote.requests.size, "nothing is requested until a tap")
        assertNull(scheduler.cached("${remote.base}/v/ok.mkv"))
    }
}
