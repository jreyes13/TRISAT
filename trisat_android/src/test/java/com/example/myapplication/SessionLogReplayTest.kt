package com.example.myapplication

import com.example.myapplication.data.gnss.engine.GalileoINavBitParser
import com.example.myapplication.data.gnss.osnma.EuspaKeyFileStore
import com.example.myapplication.data.gnss.osnma.LiveOsnmaSession
import com.example.myapplication.data.gnss.osnma.OsnmaHex
import com.example.myapplication.data.gnss.osnma.OsnmaLiveStatus
import com.example.myapplication.data.gnss.osnma.RawxLineKind
import com.example.myapplication.data.gnss.osnma.ReplayEntry
import com.example.myapplication.data.gnss.osnma.ReplayUiState
import com.example.myapplication.data.gnss.osnma.SessionLog
import com.example.myapplication.data.gnss.osnma.SessionLogParser
import com.example.myapplication.data.gnss.osnma.SessionLogReplayer
import com.example.myapplication.data.gnss.usb.UbxProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class SessionLogReplayTest {

    private val dir = File(System.getProperty("java.io.tmpdir"), "trisat-replay-${System.nanoTime()}")
    private val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun fixture(name: String): File =
        // Shared captures, inventory in testdata/README.md (audit F38)
        listOf("../testdata/osnma", "testdata/osnma").map { File(it, name) }.first { it.isFile }

    private fun liveSession(): LiveOsnmaSession = LiveOsnmaSession(EuspaKeyFileStore(File(dir, "euspa")), SessionLog(File(dir, "Logs"))).also {
        assertTrue(
            it.loadKeys(
                fixture("OSNMA_MerkleTree_20251210100000_newPKID_2.xml").readBytes(),
                fixture("OSNMA_PublicKey_20251210100000_newPKID_2.xml").readBytes()
            )
        )
    }

    /** The u-blox capture written as an iPad/Mac session log (32-byte SFRBX pages), its PC clock corrected by 7.7 s. */
    private fun captureAsLog(): String = buildString {
        append("\uFEFF# TRISAT session log · test capture\n")
        fixture("zedf9p_e1b_sfrbx_live.csv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach {
            val f = it.split(',')
            val at = f[0].toLong() - 7_700
            val page = GalileoINavBitParser.parseAndroidNavMessage(
                f[1].toInt(), GalileoINavBitParser.sfrbxWordsToAndroid228(OsnmaHex.decode(f[2])!!)!!
            )!!
            append("${utc.format(Date(at))} [INAV] E%02d GAL_E1 WT${page.wordType} CRC OK ${f[2]}\n".format(f[1].toInt()))
        }
    }

    @Test
    fun parser_readsEveryLayoutAndSkipsSimulatedData() {
        val rawxFrame = OsnmaHex.encode(UbxProtocol.build(0x02, 0x15, rawxPayload()))
        val text = """
            |${'\uFEFF'}# TRISAT Android session log · started 2026-12-18 18:42:11 local (+01:00) · timestamps below are UTC
            |2026-12-18T17:42:28.535Z [INAV] E11 GAL_E1 WT0 CRC OK 0095555555555555555555555645E90955480B43F35AAAAA957716EFD0
            |2026-12-18T17:42:25.175Z [RAWX] PHONE WN 2449 TOW 495763.999999893 · E36 sig 0 24449938.460 m 36.2 dB-Hz sigma 3.9 m · E30 sig 5 28413824.019 m 31.7 dB-Hz sigma 5.1 m
            |2026-12-18T17:42:29.000Z [INAV-SIMULATED] E05 GAL_E1 WT2 CRC OK 0095555555555555555555555645E90955480B43F35AAAAA957716EFD0
            |2026-12-18T17:42:30Z [RAWX] $rawxFrame
            |2026-12-18T17:42:31.000Z [RX] ${'$'}GNGGA,174231.00,4807.03800,N,01131.00000,E,1,08,0.9,545.4,M,46.9,M,,*4F
            |2026-12-18T17:42:32.000Z [AUTH-PVT] FIX 1.0,2.0,3.0 · not replayed
            |2026-12-18T17:42:33.000Z [INAV] E11 GAL_E1 WT0 CRC OK 00FF
            |not a log line
        """.trimMargin()
        val log = SessionLogParser.parse(text)

        assertEquals("TRISAT Android session log · started 2026-12-18 18:42:11 local (+01:00) · timestamps below are UTC", log.header)
        assertEquals(1, log.galileoPages)
        assertEquals(2, log.rawxEpochs)
        assertEquals(1, log.nmeaLines)
        assertEquals(1, log.skippedSimulated)
        assertEquals(1, log.unreadable)
        // Time order, whatever the order of the lines
        assertEquals(log.entries.map { it.atMillis }.sorted(), log.entries.map { it.atMillis })

        val phone = log.entries[0] as ReplayEntry.Rawx
        assertEquals(false, phone.external)
        assertEquals(2449, phone.epoch.week)
        assertEquals(495763.999999893, phone.epoch.rcvTowSeconds, 1e-9)
        assertEquals(listOf(36, 30), phone.epoch.measurements.map { it.svId })
        assertEquals(listOf(0, 5), phone.epoch.measurements.map { it.sigId })
        assertEquals(24449938.460, phone.epoch.measurements[0].pseudorangeM, 1e-6)
        assertEquals(31.7, phone.epoch.measurements[1].cnoDbHz, 1e-9)

        val page = log.entries[1] as ReplayEntry.Inav
        assertEquals(11, page.page.svid)
        assertTrue(page.page.crcValid)

        val ublox = log.entries.filterIsInstance<ReplayEntry.Rawx>().single { it.external }
        assertEquals(1, ublox.epoch.measurements.size)
        assertEquals(12, ublox.epoch.measurements[0].svId)
    }

    /** The signed DSM-KROOT the u-blox capture carries, saved by a live session that received it. */
    private fun captureDsmKroot(): Pair<ByteArray, Long> {
        val log = SessionLogParser.parse(captureAsLog())
        val live = liveSession()
        log.entries.filterIsInstance<ReplayEntry.Inav>().forEach { live.onInavPage(it.page, it.hex, it.atMillis) }
        live.log.close()
        return EuspaKeyFileStore(File(dir, "euspa")).dsmKroot!! to log.endMillis!!
    }

    @Test
    fun warmStart_writesTheSignedDsmKroot_andAReplayVerifiesIt() {
        val (dsm, end) = captureDsmKroot()
        val keyStore = EuspaKeyFileStore(File(dir, "euspa"))
        keyStore.dsmKroot = dsm
        // A warm start an hour after the capture writes the signed message in its log
        val logDir = File(dir, "WarmLogs")
        val warmLog = SessionLog(logDir, end + 3_600_000)
        val warm = LiveOsnmaSession(keyStore, warmLog, clock = { end + 3_600_000 })
        warm.restoreKeys()
        assertTrue(warm.state.value.summary.hasVerifiedKroot)
        warmLog.close()
        var text = ""
        repeat(160) { if (!text.contains("[OSNMA-DSM]")) { Thread.sleep(50); text = warmLog.file.takeIf { it.isFile }?.readText().orEmpty() } }
        val line = text.lines().single { it.contains("[OSNMA-DSM]") }
        assertTrue(line.contains("DSM-KROOT ${OsnmaHex.encode(dsm)} · "))

        // A replay of a log with only that line and no pages verifies the KROOT again on the log clock
        val replayLog = SessionLogParser.parse("${utc.format(Date(end + 3_600_000))} [OSNMA-DSM] DSM-KROOT ${OsnmaHex.encode(dsm)} · saved\n")
        assertEquals(0, replayLog.unreadable)
        val replayer = SessionLogReplayer(liveSession(), CoroutineScope(Dispatchers.Unconfined))
        replayer.loadParsed("warm.log", replayLog)
        assertTrue(replayer.begin())
        @Suppress("ControlFlowWithEmptyBody") while (replayer.advance(1_000)) {}
        assertTrue(replayer.session.value!!.state.value.summary.hasVerifiedKroot)
        replayer.stop()

        // A modified message fails the ECDSA check and is ignored
        val forged = dsm.copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() }
        val forgedLog = SessionLogParser.parse("${utc.format(Date(end + 3_600_000))} [OSNMA-DSM] DSM-KROOT ${OsnmaHex.encode(forged)} · saved\n")
        val again = SessionLogReplayer(liveSession(), CoroutineScope(Dispatchers.Unconfined))
        again.loadParsed("forged.log", forgedLog)
        assertTrue(again.begin())
        @Suppress("ControlFlowWithEmptyBody") while (again.advance(1_000)) {}
        assertFalse(again.session.value!!.state.value.summary.hasVerifiedKroot)
    }

    @Test
    fun replay_authenticatesOnTheLogClock_andLeavesTheLiveSessionAlone() {
        val live = liveSession()
        val keyStore = EuspaKeyFileStore(File(dir, "euspa"))
        assertNull(keyStore.dsmKroot)
        val log = SessionLogParser.parse(captureAsLog())
        assertEquals(530, log.galileoPages)

        val replayer = SessionLogReplayer(live, CoroutineScope(Dispatchers.Unconfined))
        replayer.loadParsed("capture.log", log)
        assertTrue(replayer.begin())
        val session = replayer.session.value!!
        @Suppress("ControlFlowWithEmptyBody") while (replayer.advance(1_000)) {}

        assertEquals(ReplayUiState.Status.FINISHED, replayer.state.value.status)
        val replayed = session.state.value
        assertEquals(log.endMillis, replayed.replayClockMillis)
        assertTrue("tags verified in the replay", replayed.summary.verifiedTags > 0)
        assertEquals(0, replayed.summary.failedTags)
        // The replay starts cold and saves nothing; the live session saw nothing of it
        assertNull(keyStore.dsmKroot)
        assertEquals(0, live.state.value.summary.verifiedTags)
        assertNull(live.state.value.replayClockMillis)
        assertTrue(live.state.value.events.isEmpty())

        replayer.stop()
        assertNull(replayer.session.value)
        assertEquals(ReplayUiState.Status.READY, replayer.state.value.status)
    }

    @Test
    fun parser_tellsEveryRawxFormApart() {
        // Audit F28: frame, bare payload and phone text are replayed; an iPad/Mac summary has no ranges
        val payload = OsnmaHex.encode(rawxPayload())
        val frame = OsnmaHex.encode(UbxProtocol.build(0x02, 0x15, rawxPayload()))
        val text = """
            |2026-12-18T17:42:25.000Z [RAWX] $frame
            |2026-12-18T17:42:26.000Z [RAWX] $payload
            |2026-12-18T17:42:27.000Z [RAWX] PHONE WN 2449 TOW 495763.0 · E36 sig 0 24449938.460 m 36.2 dB-Hz sigma 3.9 m
            |2026-12-18T17:42:28.000Z [RAWX] WN 2449 TOW 495765.000 · 7 measurements
            |2026-12-18T17:42:29.000Z [RAWX] SUMMARY WN 2449 TOW 495766.000 · 7 measurements
            |2026-12-18T17:42:30.000Z [RAWX] B562FFFF
        """.trimMargin()
        val log = SessionLogParser.parse(text)
        assertEquals(3, log.rawxEpochs)
        assertEquals(
            mapOf(RawxLineKind.FRAME to 1, RawxLineKind.PAYLOAD to 1, RawxLineKind.PHONE to 1, RawxLineKind.SUMMARY to 2, RawxLineKind.UNREADABLE to 1),
            log.rawxKinds
        )
        assertEquals(1, log.unreadable)
        val fromPayload = log.entries[1] as ReplayEntry.Rawx
        assertEquals(12, fromPayload.epoch.measurements.single().svId)
        assertTrue(fromPayload.external)
        assertEquals(
            "1 UBX frames · 1 RAWX payloads · 1 phone epochs · 2 summaries without ranges (not replayable) · 1 unreadable (not replayable)",
            log.rawxKindsText
        )
    }

    /** Plays [text] to its end and returns the replay session's final state. */
    private fun playToEnd(text: String): Pair<com.example.myapplication.data.gnss.osnma.ParsedSessionLog, com.example.myapplication.data.gnss.osnma.LiveOsnmaUiState> {
        val log = SessionLogParser.parse(text)
        val replayer = SessionLogReplayer(liveSession(), CoroutineScope(Dispatchers.Unconfined))
        replayer.loadParsed("capture.log", log)
        assertTrue(replayer.begin())
        val session = replayer.session.value!!
        @Suppress("ControlFlowWithEmptyBody") while (replayer.advance(1_000)) {}
        assertEquals(ReplayUiState.Status.FINISHED, replayer.state.value.status)
        return log to session.state.value
    }

    @Test
    fun replayEnd_withoutSilence_endsAtTheLastMeasurement() {
        val (log, end) = playToEnd(captureAsLog())
        assertEquals(log.lastMeasurementMillis, log.endMillis)
        assertEquals(0L, log.trailingSilenceMillis)
        assertEquals(log.endMillis, end.replayClockMillis)
        assertEquals(OsnmaLiveStatus.AUTHENTICATED, end.summary.status)
    }

    @Test
    fun replayEnd_runsThroughATrailingSilence() {
        // Audit F33: a [SYS] line 301 s after the last page; the final state is the state when the log ended
        val capture = captureAsLog()
        val lastPage = SessionLogParser.parse(capture).lastMeasurementMillis!!
        val (log, end) = playToEnd(capture + "${utc.format(Date(lastPage + 301_000))} [SYS] receiver disconnected\n")
        assertEquals(lastPage, log.lastMeasurementMillis)
        assertEquals(301_000L, log.trailingSilenceMillis)
        assertEquals(lastPage + 301_000, end.replayClockMillis)
        assertTrue("stale data must not stay authenticated", end.summary.status != OsnmaLiveStatus.AUTHENTICATED)
    }

    @Test
    fun replayEnd_ignoresAFinalLineWithoutAValidDate() {
        val capture = captureAsLog()
        val (log, end) = playToEnd(capture + "not-a-date [SYS] truncated line\n# session closed\n")
        assertEquals(log.lastMeasurementMillis, log.endMillis)
        assertEquals(log.endMillis, end.replayClockMillis)
    }

    /** Local only: replays a field log of the S22 when it is in field_logs/ (git-ignored, real positions). */
    @Test
    fun fieldLog_replaysToAnAuthenticatedFix() {
        val file = listOf("../field_logs", "field_logs").map { File(it, "S22/20261218_184211_TRISAT.log") }.firstOrNull { it.isFile }
        assumeTrue("field log not present", file != null)
        val log = SessionLogParser.parse(file!!.readText())
        val replayer = SessionLogReplayer(liveSession(), CoroutineScope(Dispatchers.Unconfined))
        replayer.loadParsed(file.name, log)
        assertTrue(replayer.begin())
        val session = replayer.session.value!!
        var firstFix: Long? = null
        var fixes = 0
        var lastFix: Long? = null
        while (replayer.advance(1_000)) {
            val fix = session.state.value.fix
            if (fix != null && fix.receivedAtMillis != lastFix) {
                lastFix = fix.receivedAtMillis
                fixes++
                if (firstFix == null) firstFix = fix.receivedAtMillis
            }
        }
        val summary = session.state.value.summary
        println(
            "Replay of ${file.name}: ${log.galileoPages} pages, ${log.rawxEpochs} epochs, first authenticated fix " +
                "${firstFix?.let { utc.format(Date(it)) }}, $fixes fixes, ${summary.verifiedTags} tags, ${summary.failedTags} failed"
        )
        assertNotNull(firstFix)
        assertEquals(0, summary.failedTags)
    }

    /** UBX-RXM-RAWX payload with one Galileo E1 measurement of E12. */
    private fun rawxPayload(): ByteArray {
        val p = ByteArray(16 + 32)
        java.nio.ByteBuffer.wrap(p).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            putDouble(0, 495766.0)
            putShort(8, 2449.toShort())
            p[11] = 1
            putDouble(16, 23921486.799)
            p[16 + 20] = 2 // gnssId Galileo
            p[16 + 21] = 12
            p[16 + 22] = 0
            p[16 + 26] = 40
            p[16 + 27] = 5 // pseudorange stdev index
            p[16 + 30] = 1 // trkStat: pseudorange valid
        }
        return p
    }
}
