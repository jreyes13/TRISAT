package com.example.myapplication

import com.example.myapplication.data.gnss.osnma.EuspaKeyFileStore
import com.example.myapplication.data.gnss.osnma.LiveOsnmaSession
import com.example.myapplication.data.gnss.osnma.SessionLog
import com.example.myapplication.data.gnss.osnma.SessionLogParser
import com.example.myapplication.data.gnss.osnma.ReceiptTiming
import com.example.myapplication.data.gnss.osnma.RawxEpoch
import com.example.myapplication.data.gnss.osnma.ReplayUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream

class SessionTimingTest {
    @get:Rule val dir = TemporaryFolder()

    private fun snapshot(log: SessionLog) = ByteArrayOutputStream().also {
        log.copyTo(log.file, it)
    }.toString("UTF-8")

    @Test
    fun liveLogDeclaresClockWithoutClaimingUtcAccuracy() {
        val log = SessionLog(dir.newFolder(), 1_700_000_000_000L)
        try {
            val header = SessionLogParser.parse(snapshot(log)).header!!
            assertTrue(header.contains("source=android_wall"))
            assertTrue(header.contains("utcUncertaintyMs=unknown"))
        } finally {
            log.close()
        }
    }

    @Test
    fun callbackTimesStaySeparateFromTheReplayClock() {
        val at = 1_700_000_000_000L
        val log = SessionLog(dir.newFolder(), at)
        val live = LiveOsnmaSession(EuspaKeyFileStore(dir.newFolder()), log, clock = { at + 99_000 })
        try {
            val hex = "0095555555555555555555555645E90955480B43F35AAAAA957716EFD0"
            val page = SessionLogParser.parseInav(at, "E11 GAL_E1 WT0 CRC OK $hex")!!
            live.onInavPage(page.page, hex, at, ReceiptTiming(ReceiptTiming.Input.UDP, at - 5, 800))
            val epoch = RawxEpoch(495763.0, 2449, emptyList(), at + 100)
            live.onRawxEpoch(epoch, null, "PHONE WN 2449 TOW 495763.0",
                ReceiptTiming(ReceiptTiming.Input.PHONE, at - 500, 900, 2.5))

            val text = snapshot(log)
            val lines = text.lines()
            val timing = lines.filter { "[TIMING]" in it }
            assertEquals(2, timing.size)
            assertTrue(timing[0].endsWith("INAV input=UDP callbackUnixMs=${at - 5} elapsedRealtimeNs=800 gnssClockUncertaintyNs=unknown"))
            assertTrue(timing[1].endsWith("RAWX input=PHONE callbackUnixMs=${at - 500} elapsedRealtimeNs=900 gnssClockUncertaintyNs=2.5"))
            for (line in timing) {
                val previous = lines[lines.indexOf(line) - 1]
                assertEquals(previous.substringBefore(' '), line.substringBefore(' '))
            }
            val parsed = SessionLogParser.parse(text)
            assertEquals(listOf(at, at + 100), parsed.entries.map { it.atMillis })
            assertTrue(ReplayUiState(log = parsed).clockDescription.contains("Android wall clock"))
            val replay = live.forReplay { at + 100 }
            replay.tick()
            assertEquals(at + 100, replay.state.value.replayClockMillis)
            assertNull(live.state.value.replayClockMillis)
            assertEquals(text, snapshot(log))
        } finally {
            log.close()
        }
    }

    @Test
    fun unknownIsDistinctFromZeroAndLegacyLogsRemainPlayable() {
        val log = SessionLog(dir.newFolder())
        try {
            for (value in listOf(null, -1.0, Double.NaN, Double.POSITIVE_INFINITY, 0.0)) {
                log.writeMeasurement("RAWX", "PHONE WN 2449 TOW 1", 100,
                    ReceiptTiming(ReceiptTiming.Input.PHONE, 100, 200, value))
            }
            log.writeMeasurement("RAWX", "external", 200, ReceiptTiming(ReceiptTiming.Input.USB, 200, 300))
            val fields = snapshot(log).lines().filter { "[TIMING]" in it }.map { it.substringAfterLast('=') }
            assertEquals(listOf("unknown", "unknown", "unknown", "unknown", "0.0", "unknown"), fields)
        } finally {
            log.close()
        }
        val legacy = SessionLogParser.parse("# old log\n2026-12-18T17:00:00Z [RAWX] PHONE WN 2449 TOW 1")
        assertEquals(1, legacy.entries.size)
        assertTrue(ReplayUiState(log = legacy).clockDescription.contains("Original clock and UTC uncertainty unknown"))
    }
}
