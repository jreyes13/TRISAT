package com.example.myapplication

import com.example.myapplication.data.gnss.osnma.SessionLog
import com.example.myapplication.data.gnss.osnma.SessionLogParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SessionFileTest {
    @get:Rule val dir = TemporaryFolder()
    private val start = 1_700_000_000_000L

    private fun finish(log: SessionLog, marker: String): File {
        log.write("SYS", marker)
        log.close()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            val text = if (log.file.isFile) log.file.readText() else ""
            if ("[SYS] $marker" in text && "# session closed" in text.substringAfter("[SYS] $marker")) break
            Thread.sleep(20)
        }
        assertNull(log.lastError)
        assertTrue("# session closed" in log.file.readText())
        return log.file
    }

    @Test
    fun twoStartsWithinOneSecondKeepSeparateHeadersAndData() {
        val first = finish(SessionLog(dir.root, start), "first")
        val second = finish(SessionLog(dir.root, start + 500), "second")
        assertNotEquals(first, second)
        assertTrue(first.name.contains("_000_"))
        assertTrue(second.name.contains("_500_"))
        for ((file, marker) in listOf(first to "first", second to "second")) {
            assertEquals(1, file.readLines().count { "session log · started" in it })
            assertEquals(listOf(marker), file.readLines().filter { "[SYS]" in it }.map { it.substringAfter("[SYS] ") })
        }
    }

    @Test
    fun identicalStartsPreserveLegacyFilesAndListTheCurrentFileFirst() {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(start))
        val old = dir.newFile("${stamp}_TRISAT.log").apply { writeText("earlier session") }
        val a = SessionLog(dir.root, start)
        val b = SessionLog(dir.root, start)
        try {
            a.copyTo(a.file, ByteArrayOutputStream())
            b.copyTo(b.file, ByteArrayOutputStream())
            assertNotEquals(a.file, b.file)
            assertEquals(setOf(old, a.file, b.file), b.savedLogs().toSet())
            assertEquals(b.file, b.savedLogs().first())
            assertEquals("earlier session", old.readText())
        } finally {
            a.close()
            b.close()
        }
    }

    @Test
    fun replayRejectsCombinedSessionsButAllowsComments() {
        val header = "\uFEFF# TRISAT Android session log · started 2026-12-21 01:23:45 local (+01:00)"
        val single = "$header\n2026-12-21T00:23:45Z [RX] \$GNGGA\n# session closed\n"
        assertEquals(1, SessionLogParser.parse(single).entries.size)
        assertThrows(IllegalArgumentException::class.java) { SessionLogParser.parse(single + single) }
    }
}
