package com.nuvio.app.core.logging

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppDiagnosticsTest {
    private fun entry(level: InAppLogLevel, tag: String) = InAppLogEntry(
        timestamp = "10:00:00",
        level = level,
        tag = tag,
        category = "App",
        message = "m",
        line = "10:00:00 [${level.label}] [$tag] m",
    )

    @Test
    fun rotateKeepsTheLastSessionsLinesAndStartsAFreshFile() {
        val dir = Files.createTempDirectory("nuvio-log").toFile()
        val first = PersistentLog(dir)
        assertEquals(emptyList(), first.rotate())
        first.append("line one")
        first.append("line two")

        val second = PersistentLog(dir)
        assertEquals(listOf("line one", "line two"), second.rotate())
        second.append("new session")

        val third = PersistentLog(dir)
        assertEquals(listOf("new session"), third.rotate())
    }

    @Test
    fun anEmptySessionDoesNotReplaceThePreviousLog() {
        val dir = Files.createTempDirectory("nuvio-log").toFile()
        PersistentLog(dir).apply { rotate(); append("kept") }
        PersistentLog(dir).rotate()
        assertEquals(listOf("kept"), PersistentLog(dir).rotate())
    }

    @Test
    fun theFileStaysBoundedAndKeepsTheNewestLines() {
        val dir = Files.createTempDirectory("nuvio-log").toFile()
        val log = PersistentLog(dir, maxBytes = 200L)
        log.rotate()
        repeat(100) { log.append("line-$it") }
        val kept = PersistentLog(dir).rotate()
        assertTrue(kept.size < 100)
        assertEquals("line-99", kept.last())
    }

    @Test
    fun onlyWarningsErrorsAndMemoryLinesAreKept() {
        assertTrue(shouldPersistLogEntry(entry(InAppLogLevel.Warn, "App/Exit")))
        assertTrue(shouldPersistLogEntry(entry(InAppLogLevel.Error, "P2p")))
        assertTrue(shouldPersistLogEntry(entry(InAppLogLevel.Info, "Player/Memory")))
        assertFalse(shouldPersistLogEntry(entry(InAppLogLevel.Info, "ExoPlayer/Android")))
        assertFalse(shouldPersistLogEntry(entry(InAppLogLevel.Debug, "Streams")))
    }

    @Test
    fun crashTextNamesTheThreadAndCarriesTheStackTrace() {
        val text = crashLogText("10:00:00", "DefaultDispatcher-worker-3", IllegalStateException("engine closed"))
        assertTrue(text.startsWith("10:00:00 [Error] [App/Crash] uncaught exception on thread DefaultDispatcher-worker-3"))
        assertTrue("java.lang.IllegalStateException: engine closed" in text)
        assertTrue("AppDiagnosticsTest" in text)
    }

    @Test
    fun exitLineCarriesEveryField() {
        val line = describeProcessExit(
            time = "2026-12-26 06:50:18",
            reason = 3,
            status = 0,
            importance = 100,
            pssKb = 80_000L,
            rssKb = 93_184L,
            description = "kill by lmkd",
        )
        assertEquals(
            "previous exit at 2026-12-26 06:50:18: reason=LOW_MEMORY status=0 importance=FOREGROUND " +
                "pss=78MB rss=91MB description=kill by lmkd",
            line,
        )
    }

    @Test
    fun unknownCodesAreShownAsNumbers() {
        assertEquals("UNKNOWN(99)", exitReasonName(99))
        assertEquals("DEPENDENCY_DIED", exitReasonName(12))
        assertEquals("CRASH_NATIVE", exitReasonName(5))
        assertEquals("UNKNOWN(7)", importanceName(7))
        assertTrue("description=none" in describeProcessExit("t", 1, 0, 400, 0L, 0L, " "))
    }

    @Test
    fun nativeTraceKeepsOnlyReadableText() {
        assertEquals("Fatal signal 11 libnuvio_engine.so", printableTrace("Fatal\u0000\u0001 signal 11\u0002  libnuvio_engine.so"))
    }

    @Test
    fun processMemoryLineShowsUnknownFiguresAsQuestionMarks() {
        assertEquals(
            "java=96MB native=300MB graphics=? pss=512MB",
            formatProcessMemory(javaKb = 98_304L, nativeKb = 307_200L, graphicsKb = null, totalPssKb = 524_288L),
        )
    }

    @Test
    fun trimLevelsHaveNames() {
        assertEquals("RUNNING_LOW", trimLevelName(10))
        assertEquals("RUNNING_CRITICAL", trimLevelName(15))
        assertEquals("UI_HIDDEN", trimLevelName(20))
        assertEquals("UNKNOWN(3)", trimLevelName(3))
    }

    @Test
    fun restoredLinesAppearAtTheTopOfTheLogAndKeepTheirText() {
        InAppLogger.clear()
        InAppLogger.info("Network", "current line")
        InAppLogger.restore(listOf("09:00:00 [Warn] [App/Exit] earlier", "", "09:00:01 [Info] [Player/Memory] earlier 2"))
        val lines = InAppLogger.lines.value
        assertEquals("09:00:00 [Warn] [App/Exit] earlier", lines[0])
        assertEquals("09:00:01 [Info] [Player/Memory] earlier 2", lines[1])
        assertTrue(lines[2].endsWith("current line"))
        InAppLogger.clear()
    }

    @Test
    fun theSinkSeesEveryNewEntry() {
        InAppLogger.clear()
        val seen = mutableListOf<String>()
        InAppLogger.sink = { seen += it.message }
        try {
            InAppLogger.warn("App", "one")
            InAppLogger.sink = { error("sink failed") }
            InAppLogger.warn("App", "two")
        } finally {
            InAppLogger.sink = null
        }
        assertEquals(listOf("one"), seen)
        assertEquals(2, InAppLogger.entries.value.size)
        InAppLogger.clear()
    }
}
