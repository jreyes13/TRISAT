package com.example.myapplication

import com.example.myapplication.data.gnss.osnma.SessionLog
import com.example.myapplication.data.gnss.osnma.SessionLog.CopyStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

class SessionRecordingTest {
    @get:Rule val dir = TemporaryFolder()

    private fun failure(log: SessionLog) = runBlocking {
        withTimeout(8_000) { log.recording.first { it.error != null } }
    }

    @Test
    fun openFailureIsVisibleWithoutAnExportAndDoesNotAffectPriorLogs() {
        val old = dir.newFile().also { it.writeText("# session closed 2026-12-21 10:00:00 local\n") }
        val log = SessionLog(dir.newFile())
        try {
            val state = failure(log)
            assertTrue(state.error!!.isNotBlank())
            assertNull(state.lastFlushMillis)
            assertEquals(CopyStatus.CLOSED, log.copyTo(old, ByteArrayOutputStream()))
            assertThrows(IOException::class.java) { log.copyTo(log.file, ByteArrayOutputStream()) }
        } finally {
            log.close()
        }
    }

    private fun logWithLimitedSpace(full: AtomicBoolean): SessionLog =
        SessionLog(dir.root, startMillis = 1_700_000_000_000L, openOutput = { file ->
            object : FileOutputStream(file) {
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    if (full.get()) throw IOException("ENOSPC")
                    super.write(bytes, offset, length)
                }
            }.buffered()
        })

    @Test
    fun periodicFlushFailureKeepsTheLastSaveAndRestartDoesNotHideTheGap() {
        val full = AtomicBoolean()
        val log = logWithLimitedSpace(full)
        try {
            log.write("SYS", "first")
            assertEquals(CopyStatus.SNAPSHOT, log.copyTo(log.file, ByteArrayOutputStream()))
            val saved = log.recording.value.lastFlushMillis
            assertNotNull(saved)
            full.set(true)
            log.write("SYS", "lost")
            val state = failure(log)
            assertEquals("ENOSPC", state.error)
            assertEquals(saved, state.lastFlushMillis)
            log.write("SYS", "ignored")
            val partial = ByteArrayOutputStream()
            assertEquals(CopyStatus.INCOMPLETE, log.copyTo(log.file, partial))
            assertTrue(partial.toString("UTF-8").endsWith("[SYS] first\n"))
        } finally {
            log.close()
        }

        val next = SessionLog(dir.root, startMillis = 1_700_000_060_000L)
        try {
            next.write("SYS", "new session")
            assertEquals(CopyStatus.SNAPSHOT, next.copyTo(next.file, ByteArrayOutputStream()))
            assertNull(next.recording.value.error)
            assertEquals(CopyStatus.INCOMPLETE, next.copyTo(log.file, ByteArrayOutputStream()))
        } finally {
            next.close()
        }
        assertEquals(CopyStatus.CLOSED, next.copyTo(next.file, ByteArrayOutputStream()))
    }

    @Test
    fun exportFlushFailureIsReportedByTheWriter() {
        val full = AtomicBoolean()
        val log = logWithLimitedSpace(full)
        try {
            log.write("SYS", "saved")
            log.copyTo(log.file, ByteArrayOutputStream())
            full.set(true)
            log.write("SYS", "not saved")
            assertEquals(CopyStatus.INCOMPLETE, log.copyTo(log.file, ByteArrayOutputStream()))
            assertEquals("ENOSPC", log.lastError)
        } finally {
            log.close()
        }
    }

    @Test
    fun destinationFailureDoesNotStopRecording() {
        val log = SessionLog(dir.root)
        try {
            log.write("SYS", "before")
            val target = object : OutputStream() {
                override fun write(b: Int) = throw IOException("Destination unavailable")
            }
            assertThrows(IOException::class.java) { log.copyTo(log.file, target) }
            log.write("SYS", "after")
            val copy = ByteArrayOutputStream()
            assertEquals(CopyStatus.SNAPSHOT, log.copyTo(log.file, copy))
            assertTrue(copy.toString("UTF-8").endsWith("[SYS] after\n"))
            assertNull(log.lastError)
        } finally {
            log.close()
        }
    }
}
