package com.example.myapplication

import com.example.myapplication.data.gnss.engine.GalileoINavBitParser
import com.example.myapplication.data.gnss.osnma.AuthenticatedEphemeris
import com.example.myapplication.data.gnss.osnma.AuthenticatedPvtMode
import com.example.myapplication.data.gnss.osnma.EuspaKeyFileStore
import com.example.myapplication.data.gnss.osnma.EuspaOsnmaXmlLoader
import com.example.myapplication.data.gnss.osnma.GalileoPvtSolver
import com.example.myapplication.data.gnss.osnma.Geodesy
import com.example.myapplication.data.gnss.osnma.LiveOsnmaSession
import com.example.myapplication.data.gnss.osnma.OsnmaHex
import com.example.myapplication.data.gnss.osnma.OsnmaLiveEventKind
import com.example.myapplication.data.gnss.osnma.OsnmaLiveVerifier
import com.example.myapplication.data.gnss.osnma.PositionTrust
import com.example.myapplication.data.gnss.osnma.PvtConsistency
import com.example.myapplication.data.gnss.osnma.PvtProfile
import com.example.myapplication.data.gnss.osnma.RawxEpoch
import com.example.myapplication.data.gnss.osnma.RawxMeasurement
import com.example.myapplication.data.gnss.osnma.SessionLog
import com.example.myapplication.data.gnss.osnma.WeakSignalPvtSolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shared cases of testdata/pvt/pvt_cases.csv, whose answers were calculated apart from the engines. The .NET and
 * iOS suites run the same file, so the same measurements get the same PDOP and the same decision everywhere
 * (audit F05: the 192 pushed ranges; F08: one PDOP definition; F10: both sides of 10 and 20).
 */
class PvtCasesTest {
    private fun testdata(name: String): File = listOf("../testdata", "testdata").map { File(it, name) }.first { it.isFile }

    private fun dataLines(name: String) = testdata(name).readLines().filter { it.isNotBlank() && it[0] != '#' }

    private val merkle get() = testdata("osnma/OSNMA_MerkleTree_20251210100000_newPKID_2.xml").readBytes()
    private val key get() = testdata("osnma/OSNMA_PublicKey_20251210100000_newPKID_2.xml").readBytes()
    private val pages by lazy {
        dataLines("osnma/s22_zedf9p_e1b_inav_slowmac.csv").map { line ->
            val f = line.split(',')
            Triple(f[0].toLong(), GalileoINavBitParser.parseAndroidNavMessage(f[1].toInt(), OsnmaHex.decode(f[2])!!)!!, f[2])
        }
    }

    private class Case(line: String) {
        private val f = line.split(',')
        val name = f[0]
        val receiver = Geodesy.llhToEcef(f[1].toDouble(), f[2].toDouble(), f[3].toDouble())
        val dual = f[6] == "dual"
        val used = f[8].split('+').map { it.toInt() }
        val pdop = f[9].toDouble()
        val state = f[10]
        val level = f[11]
        val errorM = f[12].toDouble()

        fun epoch(at: Long = 0L) = RawxEpoch(f[4].toDouble(), f[5].toInt(), f[7].split('+').flatMap { m ->
            val (sv, range) = m.split(':')
            (if (dual) listOf(0, 5) else listOf(0)).map { sig -> RawxMeasurement(2, sv.toInt(), sig, range.toDouble(), 40.0, 0.5, true) }
        }, at)
    }

    private val cases by lazy { dataLines("pvt/pvt_cases.csv").drop(1).map { Case(it) } }

    @Test
    fun sharedCases_getTheIndependentAnswer() {
        val verifier = OsnmaLiveVerifier().also { it.applyTrustAnchors(EuspaOsnmaXmlLoader.load(merkle, key)) }
        // The cases were calculated with these issues of data (IODNAV in make_pvt_cases.py). This verifier also uses
        // incomplete subframes, so it goes on to authenticate a newer one of E15.
        val issues = mapOf(5 to 56, 13 to 56, 15 to 50, 21 to 56, 27 to 56, 34 to 56)
        val ephemerides = HashMap<Int, AuthenticatedEphemeris>()
        pages.forEach { (at, page, _) ->
            verifier.ingest(page, at)
            verifier.authenticatedEphemerides().filter { (sv, a) -> a.ephemeris.iodNav == issues[sv] }.let { ephemerides.putAll(it) }
        }
        assertEquals(issues.keys, ephemerides.keys)
        assertEquals(56, verifier.authenticatedEphemerides().getValue(15).ephemeris.iodNav)
        val solver = WeakSignalPvtSolver(PvtProfile.EXTERNAL_RECEIVER, 35)
        var greenFarOff = 0
        for (c in cases) {
            val fix = (solver.solve(c.epoch(), ephemerides, null) as? GalileoPvtSolver.Result.Fix)?.fix
            if (c.level == "none") {
                assertNull("${c.name}: PDOP ${fix?.pdop}", fix)
                continue
            }
            checkNotNull(fix) { "${c.name}: no fix" }
            assertEquals(c.name, c.used, fix.usedSvids)
            assertEquals(c.name, c.pdop, fix.pdop, 0.002)
            assertEquals(c.name, c.dual, fix.mode == AuthenticatedPvtMode.DUAL_FREQUENCY_IONO_FREE)
            val state = when (fix.consistency) {
                PvtConsistency.NOT_TESTABLE -> "unchecked"
                PvtConsistency.PASSED -> "passed"
                PvtConsistency.FAILED -> "failed"
                PvtConsistency.AMBIGUOUS -> "ambiguous"
            }
            assertEquals(c.name, c.state, state)
            assertEquals(c.name, c.level == "green", PositionTrust.isAdmissible(fix))
            val error = GalileoPvtSolver.distance(Geodesy.llhToEcef(fix.latitudeDeg, fix.longitudeDeg, fix.heightM), c.receiver)
            assertEquals(c.name, c.errorM, error, 0.05 + c.errorM * 1e-3)
            if (PositionTrust.isAdmissible(fix) && error > 100.0) {
                greenFarOff++
                // Never presented as cross-checked: the text says that such an error can go unnoticed
                val text = PositionTrust.redundancyText(fix)
                assertTrue("${c.name}: $text", text == PositionTrust.NO_REDUNDANCY || text == PositionTrust.LIMITED_CHECK)
            }
        }
        assertEquals(192, cases.count { it.name.startsWith("push") })
        assertEquals(cases.count { it.level == "green" && it.errorM > 100.0 }, greenFarOff)
        println("${cases.size} shared cases, $greenFarOff green and more than 100 m off, all with a limited or no check notice")
    }

    /**
     * Audit F19: when Galileo's status turns to "Don't use", nothing authenticated earlier counts any longer. The
     * capture's NMA header is changed from 0x92 to 0xD2 for its last 220 seconds (the phone lost many pages: none of those subframes is complete).
     */
    @Test
    fun dontUseStatus_discardsEverythingAuthenticatedBefore() {
        val verifier = OsnmaLiveVerifier().also { it.applyTrustAnchors(EuspaOsnmaXmlLoader.load(merkle, key)) }
        val from = pages.last().first - 220_000
        pages.filter { it.first < from }.forEach { (at, page, _) -> verifier.ingest(page, at) }
        assertTrue(verifier.authenticatedEphemerides().size >= 4)
        verifier.drainEvents()
        pages.filter { it.first >= from }.forEach { (at, page, _) ->
            verifier.ingest(if (page.osnma40Hex.startsWith("92")) page.copy(osnma40Hex = "D2" + page.osnma40Hex.drop(2)) else page, at)
        }
        assertTrue(verifier.authenticatedEphemerides().isEmpty())
        assertTrue(verifier.summary(true, pages.last().first).authenticatedSvids.isEmpty())
        assertEquals(1, verifier.drainEvents().count { it.kind == OsnmaLiveEventKind.OSNMA_DONT_USE })
    }

    /** Audit F12: an amber epoch first and a green one later: two different "first" times, in the state and in the log. */
    @Test
    fun anAmberFixIsNotTheFirstAuthenticatedPosition() {
        val dir = File(System.getProperty("java.io.tmpdir"), "trisat-first-${System.nanoTime()}")
        try {
            val session = LiveOsnmaSession(EuspaKeyFileStore(File(dir, "euspa")), SessionLog(File(dir, "Logs")), verifier = OsnmaLiveVerifier())
            session.onReceiverChanged(PvtProfile.EXTERNAL_RECEIVER, "test")
            assertTrue(session.loadKeys(merkle, key))
            pages.forEach { (at, page, hex) -> session.onInavPage(page, hex, at) }
            val last = pages.last().first
            val byName = cases.associateBy { it.name }
            val order = listOf("limit10_above" to 1_000L, "push5_120" to 2_000L, "limit10_below" to 3_000L, "control_e1" to 4_000L)
            val amber = order.map { byName.getValue(it.first) }.takeWhile { it.level != "green" }.size
            assertTrue(amber >= 1)
            order.forEachIndexed { i, (name, offset) ->
                session.onRawxEpoch(byName.getValue(name).epoch(last + offset), null, "test")
                val state = session.state.value
                assertEquals(name, last + 1_000L, state.firstFixAtMillis)
                assertEquals(name, if (i < amber) null else last + order[amber].second, state.firstAuthenticatedFixAtMillis)
            }
            session.log.close()
            // The writer thread finishes on its own after close()
            val deadline = System.nanoTime() + 10_000_000_000L
            while (session.log.file!!.readLines().none { it.startsWith("# session closed") } && System.nanoTime() < deadline) Thread.sleep(5)
            val log = session.log.file!!.readLines()
            val first = log.indexOfFirst { "FIRST fix from authenticated navigation data" in it }
            val green = log.indexOfFirst { "FIRST authenticated Galileo fix of the session" in it }
            assertTrue("$first $green", first in 0 until green)
            assertEquals(1, log.count { "FIRST authenticated Galileo fix of the session" in it })
        } finally {
            dir.deleteRecursively()
        }
    }
}
