package com.example.myapplication

import com.example.myapplication.data.gnss.osnma.ClockEvidence
import com.example.myapplication.data.gnss.osnma.SessionLog
import com.example.myapplication.data.gnss.osnma.SessionLogParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/** Audit F30 (one file per run), F31 (a log that stops writing is visible and can be resumed) and F32 (memory). */
class SessionLogTest {
    private val dir = File(System.getProperty("java.io.tmpdir"), "trisat-log-${System.nanoTime()}")

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun text(log: SessionLog): String = ByteArrayOutputStream().also { log.copyTo(log.file, it) }.toString("UTF-8")

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < deadline && !condition()) Thread.sleep(20)
        assertTrue(condition())
    }

    @Test
    fun anImmediateRestartGetsItsOwnFileAndHeader() {
        val start = 1_797_000_000_000L
        val first = SessionLog(File(dir, "Logs"), start)
        first.write("SYS", "run one")
        first.close()
        val second = SessionLog(File(dir, "Logs"), start)
        second.write("SYS", "run two")

        val secondText = text(second)
        waitFor { "# session closed" in first.file.readText() } // close() finishes on the writer thread
        val firstText = first.file.readText()
        assertNotEquals(first.file.name, second.file.name)
        assertTrue(second.file.name.endsWith("_2_TRISAT.log"))
        assertNotEquals(first.sessionId, second.sessionId)
        assertTrue(firstText.contains("· session ${first.sessionId} · format 2\n"))
        assertTrue(secondText.contains("· session ${second.sessionId} · format 2\n"))
        assertFalse("run one" in secondText)
        assertFalse("run two" in firstText)
        assertEquals(1, SessionLogParser.parse(secondText).sessionStarts)
        assertEquals(listOf(second.file.name, first.file.name), second.savedLogs().map { it.name })
        second.close()
    }

    @Test
    fun aFullFileContinuesInTheNextPartWithTheSameSession() {
        // Audit F32: no single file outgrows what a replay reads
        val log = SessionLog(File(dir, "Logs"), 1_797_000_000_000L, maxFileBytes = 2_000)
        repeat(60) { log.write("SYS", "line $it " + "x".repeat(40)) }
        log.close()
        waitFor { log.savedLogs().any { it.readText().contains("[SYS] line 59 ") } }
        val parts = log.savedLogs()
        assertTrue(parts.size >= 2)
        parts.forEach { part ->
            val body = part.readText()
            assertTrue(body.contains("session ${log.sessionId}"))
            assertEquals(1, SessionLogParser.parse(body).sessionStarts)
        }
        val all = parts.joinToString("") { it.readText() }
        (0 until 60).forEach { assertTrue("line $it missing", all.contains("[SYS] line $it ")) }
        assertTrue(parts.any { it.readText().contains("# continued in the next file (part 2)") })
    }

    @Test
    fun aWriterThatFallsBehindDropsAndReportsLines() {
        // Audit F32: the queue is bounded, and the gap is written to the log and shown on screen
        val log = SessionLog(File(dir, "Logs"), 1_797_000_000_000L, maxPendingLines = 5)
        val release = java.util.concurrent.CountDownLatch(1)
        log.holdWriterForTest(release)
        repeat(12) { log.write("SYS", "queued $it") }
        assertEquals(7, log.droppedLineCount)
        assertTrue(log.statusText().contains("7 lines dropped"))
        release.countDown()
        waitFor { text(log).contains("[SYS] queued 4") }
        log.write("SYS", "after the backlog")
        val body = text(log)
        assertTrue(body, body.contains("[LOG-DROPPED] 7 lines dropped"))
        (0 until 5).forEach { assertTrue(body.contains("[SYS] queued $it\n")) }
        assertFalse(body.contains("[SYS] queued 5\n"))
        assertTrue(body.contains("after the backlog"))
        log.close()
    }

    @Test
    fun aReplayRefusesAFileOverItsBudgetBeforeFillingTheMemory() {
        val small = "a".repeat(1_000)
        assertEquals(small, SessionLog.readForReplay(small.byteInputStream(), maxBytes = 1_000))
        val error = runCatching { SessionLog.readForReplay("a".repeat(1_001).byteInputStream(), maxBytes = 1_000) }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error!!.message!!.contains("web Log Analyzer"))
    }

    @Test
    fun aFileWithSeveralSessionHeadersIsFlagged() {
        val mixed = """
            |# TRISAT Android session log · started 2026-12-18 18:42:11 local (+01:00) · timestamps below are UTC
            |2026-12-18T17:42:12.000Z [SYS] run one
            |# TRISAT Android session log · started 2026-12-18 18:42:11 local (+01:00) · timestamps below are UTC
            |2026-12-18T17:42:13.000Z [SYS] run two
        """.trimMargin()
        val parsed = SessionLogParser.parse(mixed)
        assertEquals(2, parsed.sessionStarts)
        assertTrue(parsed.mixesSessions)
    }

    @Test
    fun aWriteFailureIsShownAndANewFileResumesLogging() {
        val blocked = File(dir, "Logs")
        dir.mkdirs()
        blocked.writeText("not a folder") // the log folder cannot be created
        val log = SessionLog(blocked)
        waitFor { !log.isRecording }
        assertNotNull(log.lastError)
        assertTrue(log.statusText(), log.statusText().startsWith("STOPPED"))
        assertTrue(log.statusText().contains("incomplete"))

        blocked.delete()
        assertTrue(log.startNewFile())
        waitFor { log.isRecording && log.lastSavedMillis != null }
        log.write("SYS", "after the error")
        val text = text(log)
        assertTrue(text.contains("(new file after a write error)"))
        assertTrue(text.contains("[SYS] after the error"))
        assertTrue(log.statusText().startsWith("Recording to "))
        log.close()
    }

    /** Audit F18: one line at the start, one a minute, one at once when the clock is moved. The same text as on iOS. */
    @Test
    fun clockLines_sayWhatIsKnownAboutTheClock() {
        var wall = 1_800_000_000_000L
        var monotonic = 100_000L
        var reference: ClockEvidence.Reference? = null
        val clock = ClockEvidence({ wall }, { monotonic }, { reference })
        fun step(wallMillis: Long, monotonicMillis: Long = wallMillis): String? {
            wall += wallMillis
            monotonic += monotonicMillis
            return clock.next()?.second
        }
        assertEquals("source device clock · offset unknown · uncertainty unknown · monotonic 100.000 s · keys checked against the device clock", step(0))
        assertEquals(null, step(59_000))
        reference = ClockEvidence.Reference("Android network time", 12, null)
        assertEquals("source Android network time · offset +0.012 s · uncertainty unknown · monotonic 160.000 s · keys checked against the device clock", step(1_000))
        assertTrue(step(4_000, 1_000)!!.endsWith(" · JUMP +3.000 s"))
        assertEquals(null, step(1_000))
    }

    /** Audit F28: a file from a later TRISAT says so; F18: the replay does not vouch for the log's clock. */
    @Test
    fun replay_readsTheFormatVersionAndTheClock() {
        val old = SessionLogParser.parse("2026-12-18T17:42:25.000Z [SYS] old")
        assertEquals(1, old.formatVersion)
        assertTrue(old.clockNote.endsWith("The log does not say how good that clock was."))
        val newer = SessionLogParser.parse(
            "# TRISAT Test session log · started 2026-12-18 18:42:11 local (+01:00) · timestamps below are UTC · session 0123abcd · format 3\n" +
                "2026-12-18T17:42:24.000Z [CLOCK] source SNTP (time.example) · offset +0.012 s · uncertainty 0.020 s · monotonic 5.000 s · JUMP +3.000 s"
        )
        assertTrue(newer.isNewerFormat)
        assertEquals(
            "The replay runs on the log's own clock, which it cannot check. Recorded: source SNTP (time.example) · offset +0.012 s · " +
                "uncertainty 0.020 s. The clock was moved 1 time(s) during the session.",
            newer.clockNote
        )
    }
}
