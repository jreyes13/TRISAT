package com.example.myapplication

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

/** Audit F30 (one file per run) and F31 (a log that stops writing is visible and can be resumed). */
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
        val firstText = first.file.readText()
        assertNotEquals(first.file.name, second.file.name)
        assertTrue(second.file.name.endsWith("_2_TRISAT.log"))
        assertNotEquals(first.sessionId, second.sessionId)
        assertTrue(firstText.contains("· session ${first.sessionId}\n"))
        assertTrue(secondText.contains("· session ${second.sessionId}\n"))
        assertFalse("run one" in secondText)
        assertFalse("run two" in firstText)
        assertEquals(1, SessionLogParser.parse(secondText).sessionStarts)
        assertEquals(listOf(second.file.name, first.file.name), second.savedLogs().map { it.name })
        second.close()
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
}
