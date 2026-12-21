package com.example.myapplication

import com.example.myapplication.data.gnss.engine.AssistedOsnmaUiState
import com.example.myapplication.data.gnss.engine.GalileoINavBitParser
import com.example.myapplication.data.gnss.engine.ParsedGalileoINavPage
import com.example.myapplication.data.gnss.engine.OsnmaVerificationEngine
import com.example.myapplication.data.gnss.model.OsnmaStatus
import com.example.myapplication.data.gnss.osnma.EuspaKeyFileStore
import com.example.myapplication.data.gnss.osnma.EuspaOsnmaXmlLoader
import com.example.myapplication.data.gnss.osnma.GalileoPvtSolver
import com.example.myapplication.data.gnss.osnma.LiveOsnmaSession
import com.example.myapplication.data.gnss.osnma.OsnmaHex
import com.example.myapplication.data.gnss.osnma.OsnmaLiveEvent
import com.example.myapplication.data.gnss.osnma.OsnmaLiveEventKind
import com.example.myapplication.data.gnss.osnma.OsnmaLiveStatus
import com.example.myapplication.data.gnss.osnma.OsnmaLiveSummary
import com.example.myapplication.data.gnss.osnma.OsnmaLiveVerifier
import com.example.myapplication.data.gnss.osnma.PhoneClock
import com.example.myapplication.data.gnss.osnma.PhoneGalileoMeasurement
import com.example.myapplication.data.gnss.osnma.PhoneRawxBuilder
import com.example.myapplication.data.gnss.osnma.PvtProfile
import com.example.myapplication.data.gnss.osnma.RawxEpoch
import com.example.myapplication.data.gnss.osnma.SessionLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class LiveOsnmaSessionTest {

    private val dir = File(System.getProperty("java.io.tmpdir"), "trisat-session-${System.nanoTime()}")

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun fixture(name: String): File =
        // Shared captures, inventory in testdata/README.md (audit F38)
        listOf("../testdata/osnma", "testdata/osnma").map { File(it, name) }.first { it.isFile }

    private fun session() = LiveOsnmaSession(
        EuspaKeyFileStore(File(dir, "euspa")), SessionLog(File(dir, "Logs")), verifier = OsnmaLiveVerifier(-7.7)
    )

    private fun loadRealKeys(s: LiveOsnmaSession) = s.loadKeys(
        fixture("OSNMA_MerkleTree_20251210100000_newPKID_2.xml").readBytes(),
        fixture("OSNMA_PublicKey_20251210100000_newPKID_2.xml").readBytes()
    )

    private fun replay(s: LiveOsnmaSession) =
        fixture("zedf9p_e1b_sfrbx_live.csv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach {
            val f = it.split(',')
            val page = GalileoINavBitParser.sfrbxWordsToAndroid228(OsnmaHex.decode(f[2])!!)!!
            s.onInavPage(GalileoINavBitParser.parseAndroidNavMessage(f[1].toInt(), page)!!, OsnmaHex.encode(page), f[0].toLong())
        }

    @Test
    fun session_authenticatesLogsAndForgets() {
        val s = session()
        assertFalse(s.loadKeys(null, "<PublicKey/>".toByteArray()))
        assertTrue(s.state.value.keyStatusText.startsWith("Rejected"))
        assertNull(s.state.value.anchors)

        assertTrue(loadRealKeys(s))
        replay(s)
        assertEquals(23, s.state.value.summary.verifiedTags)
        assertTrue(s.state.value.events.isNotEmpty())

        val copy = ByteArrayOutputStream()
        s.log.copyTo(s.log.file, copy)
        val text = copy.toString("UTF-8")
        assertTrue(text.startsWith("\uFEFF# TRISAT Android session log · started "))
        assertTrue(text.contains(Regex("""\n\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}Z \[INAV] E13 GAL_E1 WT\d+ CRC OK [0-9A-F]{58}\n""")))
        assertEquals(23, Regex("""\[OSNMA] TagAuthenticated: """).findAll(text).count())
        assertEquals(1, Regex("""\[OSNMA] KrootVerified: """).findAll(text).count())

        // A change of receiver drops the signal, not the keys
        s.onReceiverChanged(PvtProfile.EXTERNAL_RECEIVER, "test")
        assertNotNull(s.state.value.anchors)
        assertEquals(0, s.state.value.summary.verifiedTags)
        assertEquals(LiveOsnmaSession.DEFAULT_MIN_CNO, s.state.value.minCnoDbHz)
        assertEquals(35, s.state.value.strongCnoDbHz)
        s.setMinCno(30)
        assertEquals(30, s.state.value.minCnoDbHz)

        s.forgetKeys()
        assertNull(s.state.value.anchors)
        assertFalse(s.state.value.summary.hasTrustedPublicKey)
        s.log.close()
    }

    @Test
    fun savedKeysAreRestored_andWithoutAuthenticatedEphemeridesThereIsNoFix() {
        session().also { loadRealKeys(it) }.log.close()
        val s = session()
        s.restoreKeys()
        assertEquals(2, s.state.value.anchors?.publicKeyId)
        assertTrue(s.state.value.keyStatusText.startsWith("Restored"))
        s.onRawxEpoch(RawxEpoch(1000.0, 2448, emptyList(), 0L), null, "test")
        assertNull(s.state.value.fix)
        assertEquals(1, s.state.value.rawxEpochs)
        s.log.close()
    }

    private fun replayPhoneSession(edit: (ParsedGalileoINavPage) -> ParsedGalileoINavPage = { it }): Pair<OsnmaLiveSummary, List<OsnmaLiveEvent>> {
        val verifier = OsnmaLiveVerifier()
        verifier.applyTrustAnchors(
            EuspaOsnmaXmlLoader.load(
                fixture("OSNMA_MerkleTree_20251210100000_newPKID_2.xml").readBytes(),
                fixture("OSNMA_PublicKey_20251210100000_newPKID_2.xml").readBytes()
            )
        )
        val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        var last = 0L
        javaClass.getResource("/s22_zedf9p_inav_e18_dummy_tags.csv")!!.readText().lines().filter { it.isNotBlank() && it[0] != '#' }.forEach {
            val f = it.split(',')
            last = utc.parse(f[0])!!.time
            verifier.ingest(edit(GalileoINavBitParser.parseAndroidNavMessage(f[1].toInt(), OsnmaHex.decode(f[2])!!)!!), last)
        }
        return verifier.summary(true, last) to verifier.drainEvents()
    }

    @Test
    fun savedDsmKroot_isVerifiedAgainAndExpires() {
        val anchors = EuspaOsnmaXmlLoader.load(
            fixture("OSNMA_MerkleTree_20251210100000_newPKID_2.xml").readBytes(),
            fixture("OSNMA_PublicKey_20251210100000_newPKID_2.xml").readBytes()
        )
        val first = OsnmaLiveVerifier(-7.7).also { it.applyTrustAnchors(anchors) }
        var last = 0L
        fixture("zedf9p_e1b_sfrbx_live.csv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach {
            val f = it.split(',')
            last = f[0].toLong()
            val page = GalileoINavBitParser.sfrbxWordsToAndroid228(OsnmaHex.decode(f[2])!!)!!
            first.ingest(GalileoINavBitParser.parseAndroidNavMessage(f[1].toInt(), page)!!, last)
        }
        val dsm = first.verifiedDsmKroot()!!
        val hour = 3_600_000L
        fun restore(bytes: ByteArray, at: Long, keys: Boolean = true) =
            OsnmaLiveVerifier().also { if (keys) it.applyTrustAnchors(anchors) }.restoreDsmKroot(bytes, at)
        assertTrue(restore(dsm, last))
        assertFalse(restore(dsm, last, keys = false))
        assertFalse(restore(dsm, last + 48 * hour))
        assertFalse(restore(dsm, last - 48 * hour))
        for (i in listOf(1, 7, 13, dsm.size - 1)) {
            assertFalse("byte $i", restore(dsm.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }, last))
        }
    }

    @Test
    fun dummyTagsOfAnOutOfServiceSatellite_areNotTampering() {
        val (summary, events) = replayPhoneSession()
        assertEquals(OsnmaLiveStatus.AUTHENTICATED, summary.status)
        assertEquals(0, summary.failedTags)
        assertTrue(summary.verifiedTags > 20)
        val dummies = events.filter { it.kind == OsnmaLiveEventKind.TAG_DUMMY }.map { it.message }
        assertTrue(dummies.any { "E18 ADKD=0 Tag0 from E18" in it })
        assertTrue(dummies.any { "E18 ADKD=4 Tag2 from E18" in it })
        assertTrue(dummies.all { "· E18 " in it })
        // E18's own navigation data is never authenticated
        assertFalse(18 in summary.authenticatedSvids)
        assertFalse(events.any { it.kind == OsnmaLiveEventKind.TAG_AUTHENTICATED && "· E18 " in it.message })
    }

    @Test
    fun krootIsVerifiedWithoutAnyCompleteSubframe() {
        // One page of every subframe is lost, a different one per satellite (not word type 4, which identifies the block)
        val (summary, events) = replayPhoneSession { p ->
            if (p.wordType == listOf(1, 2, 3, 5, 6)[p.svid % 5]) p.copy(crcValid = false) else p
        }
        assertEquals(0, summary.assembledSubframes)
        assertTrue(summary.hasVerifiedKroot)
        assertFalse(events.any { it.kind == OsnmaLiveEventKind.KROOT_REJECTED })
    }

    @Test
    fun realTagDisguisedAsDummy_stillFails() {
        // COP of Tag0 is the low nibble of the fourth OSNMA byte of the second page (word type 4)
        val (summary, events) = replayPhoneSession { p ->
            if (p.svid != 12 || p.wordType != 4 || p.osnma40Hex.length != 10) p
            else p.copy(osnma40Hex = p.osnma40Hex.replaceRange(7, 8, "0"))
        }
        assertEquals(OsnmaLiveStatus.TAMPER_DETECTED, summary.status)
        assertTrue(events.any { it.kind == OsnmaLiveEventKind.TAG_FAILED && "E12 ADKD=0 Tag0 from E12" in it.message })
    }

    @Test
    fun log_reachesTheDiskWithoutFurtherWritesAndOnClose() {
        val log = SessionLog(File(dir, "Logs"))
        log.write("SYS", "first")
        log.write("SYS", "second")
        val deadline = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < deadline && !(log.file.isFile && "second" in log.file.readText())) Thread.sleep(50)
        assertTrue("second" in log.file.readText())
        log.write("SYS", "third")
        log.close()
        while (System.currentTimeMillis() < deadline && "# session closed" !in log.file.readText()) Thread.sleep(50)
        assertTrue(Regex("third\n# session closed ").containsMatchIn(log.file.readText()))
    }

    @Test
    fun liveStatus_setsTheOverallStatus() {
        val engine = OsnmaVerificationEngine()
        fun status(live: OsnmaLiveStatus, assisted: AssistedOsnmaUiState? = null) =
            engine.verifyOsnma(emptyList(), assisted, liveStatus = live)
        assertEquals(OsnmaStatus.VERIFIED, status(OsnmaLiveStatus.AUTHENTICATED))
        assertEquals(OsnmaStatus.FAILED, status(OsnmaLiveStatus.TAMPER_DETECTED))
        assertEquals(OsnmaStatus.NOT_AVAILABLE, status(OsnmaLiveStatus.UNVERIFIED))
        // A disagreement with the reference station outranks the live verification
        assertEquals(OsnmaStatus.FAILED, status(OsnmaLiveStatus.AUTHENTICATED, AssistedOsnmaUiState(isConnected = true, mismatchCount = 1)))
    }

    @Test
    fun phoneMeasurements_becomePseudoranges() {
        val weekNanos = 604_800_000_000_000L
        val week = 2448L
        val towNanos = 100L // just after the week rollover, so the signal left in the previous week
        val timeNanos = 5_000_000_000L
        val clock = PhoneClock(timeNanos, timeNanos - (week * weekNanos + towNanos), 0.25)
        val travelNanos = 80_000_000L
        fun m(svid: Int, state: Int, freq: Double?) = PhoneGalileoMeasurement(
            svid, state, weekNanos + towNanos - travelNanos, 10L, 0.0, 33.0, freq
        )
        val epoch = PhoneRawxBuilder.build(
            clock, listOf(m(1, 8, 1575.42e6), m(2, 16384, 1207.14e6), m(3, 8, null), m(4, 1, null), m(5, 8, 1176.45e6)), 7L
        )
        assertEquals(2448, epoch.week)
        assertEquals(99.75e-9, epoch.rcvTowSeconds, 1e-15)
        // E04 has no decoded time of week and E05 is on E5a: neither is used
        assertEquals(listOf(1 to 0, 2 to 5, 3 to 0), epoch.measurements.map { it.svId to it.sigId })
        val expected = (travelNanos - 0.25) * 1e-9 * GalileoPvtSolver.SPEED_OF_LIGHT
        epoch.measurements.forEach { assertEquals(expected, it.pseudorangeM, 1e-6) }
        assertEquals(2.998, epoch.measurements[0].pseudorangeStdevM, 0.001)
    }
}
