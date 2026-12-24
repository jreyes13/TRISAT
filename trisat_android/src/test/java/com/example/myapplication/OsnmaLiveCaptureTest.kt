package com.example.myapplication

import com.example.myapplication.data.gnss.engine.GalileoINavBitParser
import com.example.myapplication.data.gnss.engine.ParsedGalileoINavPage
import com.example.myapplication.data.gnss.osnma.AuthenticatedPvtMode
import com.example.myapplication.data.gnss.osnma.EuspaKeyDownloader
import com.example.myapplication.data.gnss.osnma.EuspaKeyException
import com.example.myapplication.data.gnss.osnma.EuspaKeyFileStore
import com.example.myapplication.data.gnss.osnma.EuspaOsnmaXmlLoader
import com.example.myapplication.data.gnss.osnma.GalileoPvtSolver
import com.example.myapplication.data.gnss.osnma.Geodesy
import com.example.myapplication.data.gnss.osnma.OsnmaHex
import com.example.myapplication.data.gnss.osnma.OsnmaLiveEvent
import com.example.myapplication.data.gnss.osnma.OsnmaLiveEventKind
import com.example.myapplication.data.gnss.osnma.OsnmaLiveStatus
import com.example.myapplication.data.gnss.osnma.OsnmaLiveSummary
import com.example.myapplication.data.gnss.osnma.OsnmaLiveVerifier
import com.example.myapplication.data.gnss.osnma.PositionTrust
import com.example.myapplication.data.gnss.osnma.PvtConsistency
import com.example.myapplication.data.gnss.osnma.PvtProfile
import com.example.myapplication.data.gnss.osnma.RawxEpoch
import com.example.myapplication.data.gnss.osnma.RawxMeasurement
import com.example.myapplication.data.gnss.osnma.SessionLog
import com.example.myapplication.data.gnss.osnma.UbxRawxParser
import com.example.myapplication.data.gnss.osnma.WeakSignalPvtSolver
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Replays the real ZED-F9P Galileo E1-B capture shared with the Windows tests (270 s, 6 satellites) with the
 * real EUSPA key files. The capture's PC clock ran about 7.7 s ahead of GNSS time.
 */
class OsnmaLiveCaptureTest {

    private fun fixture(name: String): File =
        // Shared captures, inventory in testdata/README.md (audit F38)
        listOf("../testdata/osnma", "testdata/osnma").map { File(it, name) }.first { it.isFile }

    private val merkleXml get() = fixture("OSNMA_MerkleTree_20251210100000_newPKID_2.xml").readBytes()
    private val publicKeyXml get() = fixture("OSNMA_PublicKey_20251210100000_newPKID_2.xml").readBytes()

    private val capture: List<Pair<Long, ParsedGalileoINavPage>> by lazy {
        fixture("zedf9p_e1b_sfrbx_live.csv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map {
            val f = it.split(',')
            f[0].toLong() to GalileoINavBitParser.parseUbxSfrbx228(f[1].toInt(), OsnmaHex.decode(f[2])!!)!!
        }
    }

    private class Replay(val verifier: OsnmaLiveVerifier, val summary: OsnmaLiveSummary, val events: List<OsnmaLiveEvent>, val last: Long)

    private fun replay(
        withKey: Boolean = true,
        clockOffsetSeconds: Double = -7.7,
        transform: (ParsedGalileoINavPage) -> ParsedGalileoINavPage = { it }
    ): Replay {
        val verifier = OsnmaLiveVerifier(clockOffsetSeconds)
        if (withKey) verifier.applyTrustAnchors(EuspaOsnmaXmlLoader.load(merkleXml, publicKeyXml))
        capture.forEach { (at, page) -> verifier.ingest(transform(page), at) }
        val last = capture.last().first
        return Replay(verifier, verifier.summary(true, last), verifier.drainEvents(), last)
    }

    // ---------- ADKD=12 (slow MAC) ----------

    @Test
    fun slowMacTags_verifyWithTheKeyTenSubframesLater() {
        val verifier = OsnmaLiveVerifier()
        verifier.applyTrustAnchors(EuspaOsnmaXmlLoader.load(merkleXml, publicKeyXml))
        val events = ArrayList<OsnmaLiveEvent>()
        var last = 0L
        fixture("s22_zedf9p_e1b_inav_slowmac.csv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach {
            val f = it.split(',')
            last = f[0].toLong()
            verifier.ingest(GalileoINavBitParser.parseAndroidNavMessage(f[1].toInt(), OsnmaHex.decode(f[2])!!)!!, last)
            events += verifier.drainEvents()
        }
        val slow = events.filter { "ADKD=12" in it.message }
        assertTrue(slow.count { it.kind == OsnmaLiveEventKind.TAG_AUTHENTICATED } >= 5)
        assertTrue(slow.none { it.kind == OsnmaLiveEventKind.TAG_FAILED })
        assertTrue(events.none { it.kind == OsnmaLiveEventKind.TESLA_KEY_REJECTED || it.kind == OsnmaLiveEventKind.TAG_FAILED })
        val summary = verifier.summary(true, last)
        assertEquals(slow.count { it.kind == OsnmaLiveEventKind.TAG_AUTHENTICATED }, summary.verifiedSlowMacTags)
        assertTrue(summary.slowMacSvids.isNotEmpty())
        assertEquals(OsnmaLiveStatus.AUTHENTICATED, summary.status)
    }

    // ---------- Trust anchors ----------

    @Test
    fun realEuspaFiles_publicKeyIsVerifiedLeafOfTheMerkleTree() {
        val anchors = EuspaOsnmaXmlLoader.load(merkleXml, publicKeyXml)
        assertTrue(anchors.merkleVerified)
        assertEquals(2, anchors.publicKeyId)
        assertEquals(EuspaKeyDownloader.PINNED_MERKLE_ROOT_HEX, anchors.merkleRootHex)
        assertEquals("02219204B5CA6C46B623EEED6CDD2CDDB1F7D6A7532767E5B8DA0DE1EBD695FC99", anchors.publicKeyCompressedHex)
        EuspaKeyDownloader.checkAgainstPinnedRoot(anchors)
        assertTrue(EuspaOsnmaXmlLoader.isMerkleTreeFile(merkleXml))
        assertFalse(EuspaOsnmaXmlLoader.isMerkleTreeFile(publicKeyXml))
    }

    @Test
    fun forgedKeysAndHostileXmlAreRejected() {
        val tree = EuspaOsnmaXmlLoader.parseMerkleTree(merkleXml)
        val key = EuspaOsnmaXmlLoader.parsePublicKeyFile(publicKeyXml)
        assertTrue(EuspaOsnmaXmlLoader.verifyPublicKeyInMerkleTree(tree, key))
        // Same x coordinate, opposite parity: a valid P-256 key that is not in the tree
        assertFalse(EuspaOsnmaXmlLoader.verifyPublicKeyInMerkleTree(tree, key.copy(compressedHex = "03" + key.compressedHex.drop(2))))
        assertThrows(EuspaKeyException::class.java) {
            EuspaKeyDownloader.checkAgainstPinnedRoot(EuspaOsnmaXmlLoader.load(null, publicKeyXml))
        }
        assertThrows(EuspaKeyException::class.java) { EuspaOsnmaXmlLoader.load(null, "not xml".toByteArray()) }
        assertThrows(EuspaKeyException::class.java) {
            EuspaOsnmaXmlLoader.load(null, "<!DOCTYPE a [<!ENTITY x SYSTEM \"file:///etc/hosts\">]><PublicKey>&x;</PublicKey>".toByteArray())
        }
    }

    @Test
    fun keyStore_roundTripsAndClears() {
        val dir = File(System.getProperty("java.io.tmpdir"), "trisat-keys-${System.nanoTime()}")
        try {
            val store = EuspaKeyFileStore(dir)
            store.save(merkleXml, publicKeyXml)
            assertArrayEquals(merkleXml, store.load().first)
            assertArrayEquals(publicKeyXml, store.load().second)
            store.clear()
            assertNull(store.load().first)
            assertNull(store.load().second)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------- OSNMA ----------

    @Test
    fun liveCapture_realEuspaKey_authenticates() {
        val r = replay()
        println("${r.summary.detailText} failed=${r.summary.failedTags} inconclusive=${r.summary.inconclusiveTags}")
        assertTrue(r.summary.hasVerifiedKroot)
        assertEquals(OsnmaLiveStatus.AUTHENTICATED, r.summary.status)
        // The iPad verifier gets 23 tags: it does not use incomplete subframes, which give the other 8 here
        assertEquals(8, r.summary.verifiedTeslaKeys)
        assertEquals(0, r.summary.rejectedTeslaKeys)
        assertEquals(31, r.summary.verifiedTags)
        assertEquals(0, r.summary.failedTags)
        assertEquals(setOf(3, 5, 13, 23, 27), r.verifier.authenticatedEphemerides().keys)

        assertEquals(1, r.events.count { it.kind == OsnmaLiveEventKind.KROOT_VERIFIED })
        assertEquals(31, r.events.count { it.kind == OsnmaLiveEventKind.TAG_AUTHENTICATED })
        assertTrue(r.verifier.drainEvents().isEmpty())
        // Authentication expires when no fresh tag arrives for 5 minutes
        assertTrue(r.verifier.summary(true, r.last + 600_000).authenticatedSvids.isEmpty())
        // ...but the authenticated ephemerides stay usable for the position, and the lights follow them, up to 4 h from toe
        val later = r.verifier.summary(true, r.last + 600_000)
        assertEquals(listOf(3, 5, 13, 23, 27), later.ephemerisSvids)
        assertEquals(setOf(3, 5, 13, 23, 27), later.usableSvids.toSet())
        assertTrue(r.verifier.summary(true, r.last + 5 * 3_600_000L).usableSvids.isEmpty())

        // A change of receiver forgets the signal but keeps the verified KROOT
        r.verifier.reset()
        val afterReset = r.verifier.summary(false, r.last)
        assertTrue(afterReset.hasVerifiedKroot)
        assertEquals(0, afterReset.verifiedTags)
        assertEquals(OsnmaLiveStatus.NOT_AVAILABLE, afterReset.status)
        assertTrue(r.verifier.authenticatedEphemerides().isEmpty())
    }

    @Test
    fun latePagesInUsbBurst_doNotDropTheCollectedDsmKroot() {
        // USB burst, as seen on the iPad on 2026-12-11: two pages without a time word arrive 5 s late and are placed by
        // their arrival time in a later slot. The DSM-KROOT bytes collected so far must survive it: before 2026-12-18
        // one wrong byte dropped them all, and this capture then ended without a verified KROOT.
        val start = capture.first().first
        val moved = HashSet<Int>()
        capture.map { it.second.svid }.distinct().forEach { svid ->
            val idx = capture.indices.filter { capture[it].second.svid == svid && capture[it].first - start >= 120_000 }.take(2)
            if (idx.size == 2 && idx.all { capture[it].second.decodedGst == null && capture[it].second.decodedTowOnly == null }) {
                moved += idx
            }
        }
        assertTrue("${moved.size} pages moved", moved.size >= 4)
        val delivered = capture.mapIndexed { i, (at, page) -> (if (i in moved) at + 5_100 else at) to page }.sortedBy { it.first }

        val verifier = OsnmaLiveVerifier(-7.7)
        verifier.applyTrustAnchors(EuspaOsnmaXmlLoader.load(merkleXml, publicKeyXml))
        delivered.forEach { (at, page) -> verifier.ingest(page, at) }
        val summary = verifier.summary(true, delivered.last().first)
        assertTrue(summary.detailText, summary.hasVerifiedKroot)
    }

    @Test
    fun liveCapture_withoutKey_isNeverReportedAsAuthenticated() {
        val r = replay(withKey = false)
        assertTrue(r.summary.consistentUnauthenticatedTags >= 20)
        assertEquals(0, r.summary.inconsistentUnauthenticatedTags)
        assertEquals(0, r.summary.verifiedTags)
        assertFalse(r.summary.hasVerifiedKroot)
        assertEquals(OsnmaLiveStatus.UNVERIFIED, r.summary.status)
        assertTrue(r.verifier.authenticatedEphemerides().isEmpty())
    }

    @Test
    fun replayedSignal_outsideTheTimeWindow_isNotAuthenticated() {
        // A recording replayed ten minutes late: the TESLA keys are already public
        val r = replay(clockOffsetSeconds = 600.0)
        assertEquals(0, r.summary.verifiedTags)
        assertTrue(r.verifier.authenticatedEphemerides().isEmpty())
    }

    @Test
    fun tamperedEphemeris_isDetected() {
        var seen = 0
        val r = replay(transform = { p ->
            if (p.svid != 3 || p.wordType != 1 || ++seen <= 2) p
            else p.copy(data128 = p.data128.copyOf().also { it[6] = (it[6].toInt() xor 1).toByte() })
        })
        assertTrue(r.summary.failedTags > 0)
        assertEquals(OsnmaLiveStatus.TAMPER_DETECTED, r.summary.status)
        assertTrue(r.events.any { it.kind == OsnmaLiveEventKind.TAG_FAILED && it.message.contains("E03") })
    }

    // ---------- Incomplete subframes ----------

    /** The capture without some pages. [lost] gets the satellite, the page slot (0 to 14) and the subframe number. */
    private fun replayLosing(tamper: Boolean = false, clockOffsetSeconds: Double = -7.7, lost: (Int, Int, Int) -> Boolean): Replay {
        // The page slots come from a verifier that sees every page
        val slots = OsnmaLiveVerifier(clockOffsetSeconds).let { full -> capture.map { (at, page) -> full.ingest(page, at) } }
        val first = slots.filterNotNull().min() / 30
        val verifier = OsnmaLiveVerifier(clockOffsetSeconds)
        verifier.applyTrustAnchors(EuspaOsnmaXmlLoader.load(merkleXml, publicKeyXml))
        // The KROOT is loaded first, as at a warm start
        val dsm = replay().verifier.verifiedDsmKroot()!!
        assertTrue(verifier.restoreDsmKroot(dsm, capture.first().first))
        capture.forEachIndexed { i, (at, page) ->
            val start = slots[i]
            if (start != null && lost(page.svid, (start % 30 / 2).toInt(), (start / 30 - first).toInt())) return@forEachIndexed
            val sent = if (!tamper || page.svid != 3 || page.wordType != 1) page
                else page.copy(data128 = page.data128.copyOf().also { it[6] = (it[6].toInt() xor 1).toByte() })
            verifier.ingest(sent, at)
        }
        val last = capture.last().first
        return Replay(verifier, verifier.summary(true, last), verifier.drainEvents(), last)
    }

    /** Slot 13 or 14: both carry part of the key and no ephemeris word. Half of the satellites lose each one. */
    private fun lostSlot(svid: Int) = 13 + capture.map { it.second.svid }.distinct().sorted().indexOf(svid) % 2

    private fun Replay.authenticated() = events.filter { it.kind == OsnmaLiveEventKind.TAG_AUTHENTICATED }.map { it.message }

    @Test
    fun everySubframeIncomplete_stillAuthenticatesWithKeyPiecesOfSeveralSatellites() {
        // Each satellite loses one page of every subframe, not the same one: no subframe is complete
        val all = replayLosing { _, _, _ -> false }
        val r = replayLosing { svid, slot, _ -> slot == lostSlot(svid) }
        println("whole capture: ${all.summary.verifiedTeslaKeys} keys, ${all.summary.verifiedTags} tags; every subframe " +
            "incomplete: ${r.summary.verifiedTeslaKeys} keys, ${r.summary.verifiedTags} tags")
        assertEquals(0, r.summary.assembledSubframes)
        assertTrue("${r.summary.verifiedTeslaKeys} keys", r.summary.verifiedTeslaKeys in 5..all.summary.verifiedTeslaKeys)
        assertEquals(OsnmaLiveStatus.AUTHENTICATED, r.summary.status)
        assertEquals(0, r.summary.rejectedTeslaKeys)
        assertEquals(0, r.summary.failedTags)
        // Nothing authenticated that the whole capture does not authenticate, and nothing counted twice
        assertTrue(all.authenticated().containsAll(r.authenticated()))
        assertEquals(r.authenticated().size, r.authenticated().distinct().size)
        assertEquals(all.verifier.authenticatedEphemerides().keys, r.verifier.authenticatedEphemerides().keys)
    }

    @Test
    fun missingKeyPageOnEverySatellite_verifiesNoKey() {
        val r = replayLosing { _, slot, _ -> slot == 12 }
        assertEquals(0, r.summary.verifiedTeslaKeys)
        assertEquals(0, r.summary.rejectedTeslaKeys)
        assertEquals(0, r.summary.verifiedTags)
        assertTrue(r.verifier.authenticatedEphemerides().isEmpty())
    }

    @Test
    fun incompleteSubframes_neverAuthenticateTamperedData_norRaiseTheAlarm() {
        val r = replayLosing(tamper = true) { svid, slot, _ -> slot == lostSlot(svid) }
        assertTrue(r.summary.verifiedTags > 0)
        assertFalse(3 in r.verifier.authenticatedEphemerides())
        assertFalse(3 in r.summary.usableSvids)
        assertTrue(r.authenticated().none { "E03 ADKD=0" in it || "E03 ADKD=12" in it })
        assertTrue(r.events.any { it.kind == OsnmaLiveEventKind.TAG_INCONCLUSIVE && "E03" in it.message })
        assertEquals(0, r.summary.failedTags)
        // With complete subframes the same change is an alarm
        assertTrue(replayLosing(tamper = true) { _, _, _ -> false }.summary.failedTags > 0)
    }

    @Test
    fun incompleteSubframes_replayedLate_areNotAuthenticated() {
        val r = replayLosing(clockOffsetSeconds = 600.0) { svid, slot, _ -> slot == lostSlot(svid) }
        assertEquals(0, r.summary.verifiedTags)
        assertEquals(0, r.summary.verifiedTeslaKeys)
    }

    @Test
    fun pageOfAnIncompleteSubframeInTheWrongSlot_isNoAlarm() {
        // Pages without a time word delivered 5 s late, in a stream where each satellite also loses pages
        var n = 0
        val delivered = capture.filterIndexed { i, _ -> i % 7 != 0 }.map { (at, page) ->
            val late = page.decodedGst == null && page.decodedTowOnly == null && ++n % 9 == 0
            (if (late) at + 5_100 else at) to page
        }.sortedBy { it.first }
        val verifier = OsnmaLiveVerifier(-7.7)
        verifier.applyTrustAnchors(EuspaOsnmaXmlLoader.load(merkleXml, publicKeyXml))
        assertTrue(verifier.restoreDsmKroot(replay().verifier.verifiedDsmKroot()!!, capture.first().first))
        delivered.forEach { (at, page) -> verifier.ingest(page, at) }
        val summary = verifier.summary(true, delivered.last().first)
        assertEquals(summary.detailText, 0, summary.failedTags)
        assertEquals(0, summary.rejectedTeslaKeys)
        assertTrue(summary.verifiedTags > 0)
    }

    // ---------- Position ----------

    private val truth = doubleArrayOf(50.110100, 14.446428, 262.4)
    private val clockBiasM = 12_345.6

    /** Ranges generated with the model the solver inverts (light time, Sagnac, satellite clock, troposphere). */
    private fun syntheticEpoch(
        verifier: OsnmaLiveVerifier, cno: Double = 40.0, e5b: Boolean = true, at: DoubleArray = truth
    ): RawxEpoch {
        val ephemerides = verifier.authenticatedEphemerides().values.map { it.ephemeris }
        val receiver = Geodesy.llhToEcef(at[0], at[1], at[2])
        val mode = if (e5b) AuthenticatedPvtMode.DUAL_FREQUENCY_IONO_FREE else AuthenticatedPvtMode.SINGLE_FREQUENCY_E1
        val tRx = ephemerides.maxOf { it.toe } + 600
        val measurements = ephemerides.flatMap { eph ->
            var range = 2.3e7
            var el = 0.0
            repeat(10) {
                var tTx = tRx - range / GalileoPvtSolver.SPEED_OF_LIGHT
                tTx -= GalileoPvtSolver.satelliteClock(eph, tTx, mode)
                val (p, rel) = GalileoPvtSolver.satellitePosition(eph, tTx)
                val clock = (GalileoPvtSolver.satelliteClock(eph, tTx, mode) + rel) * GalileoPvtSolver.SPEED_OF_LIGHT
                val pr = GalileoPvtSolver.rotateEarth(p, GalileoPvtSolver.distance(p, receiver))
                el = Geodesy.elevation(receiver, pr, Math.toRadians(at[0]), Math.toRadians(at[1]))
                range = GalileoPvtSolver.distance(pr, receiver) + clockBiasM - clock + GalileoPvtSolver.troposphere(el, at[2])
            }
            if (el < Math.toRadians(10.0)) emptyList()
            else (if (e5b) listOf(0, 5) else listOf(0)).map { sig -> RawxMeasurement(2, eph.svid, sig, range, cno, 0.5, true) }
        }
        return RawxEpoch(tRx, 1424 + 1024, measurements, 0L)
    }

    private fun solve(epoch: RawxEpoch, verifier: OsnmaLiveVerifier) =
        GalileoPvtSolver().solve(epoch, verifier.authenticatedEphemerides(), null)

    @Test
    fun syntheticRanges_recoverTheKnownPosition() {
        val verifier = replay().verifier
        for (e5b in listOf(true, false)) {
            val result = solve(syntheticEpoch(verifier, e5b = e5b), verifier)
            assertTrue((result as? GalileoPvtSolver.Result.NoFix)?.reason, result is GalileoPvtSolver.Result.Fix)
            val fix = (result as GalileoPvtSolver.Result.Fix).fix
            val enu = Geodesy.ecefToEnu(
                Geodesy.llhToEcef(truth[0], truth[1], truth[2]),
                Geodesy.llhToEcef(fix.latitudeDeg, fix.longitudeDeg, fix.heightM),
                Math.toRadians(truth[0]), Math.toRadians(truth[1])
            )
            val error = sqrt(enu.sumOf { it * it })
            println("${fix.mode.label}: error $error m, ${fix.usedSvids}, PDOP ${fix.pdop}, ${fix.consistency}")
            assertTrue("error $error m", error < 0.05)
            assertEquals(clockBiasM, fix.receiverClockBiasM, 0.05)
            assertEquals(1424, fix.gst.weekNumber)
            assertTrue(fix.consistency != PvtConsistency.FAILED)
        }
    }

    /**
     * Audit F27 (B4-05): four satellites also give E5b, but one of those E5b ranges is poor, so only three iono-free
     * combinations are usable. The E1 ranges alone still give a fix: it is returned, labelled E1 without iono model.
     */
    @Test
    fun poorE5b_fallsBackToAnE1FixInsteadOfNoFix() {
        val verifier = OsnmaLiveVerifier()
        verifier.applyTrustAnchors(EuspaOsnmaXmlLoader.load(merkleXml, publicKeyXml))
        fixture("s22_zedf9p_e1b_inav_slowmac.csv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach {
            val f = it.split(',')
            verifier.ingest(GalileoINavBitParser.parseAndroidNavMessage(f[1].toInt(), OsnmaHex.decode(f[2])!!)!!, f[0].toLong())
        }
        val place = doubleArrayOf(30.0, 40.0, 250.0)
        val e1 = syntheticEpoch(verifier, e5b = false, at = place)
        val svids = e1.measurements.map { it.svId }.distinct().sorted()
        assertEquals("satellites in view", 6, svids.size)
        val withE5b = svids.take(4)
        val e5b = e1.measurements.filter { it.svId in withE5b }.mapIndexed { i, m ->
            m.copy(sigId = 5, pseudorangeStdevM = if (i == 0) 100.0 else 0.5)
        }
        val result = solve(e1.copy(measurements = e1.measurements + e5b), verifier)
        assertTrue((result as? GalileoPvtSolver.Result.NoFix)?.reason, result is GalileoPvtSolver.Result.Fix)
        val fix = (result as GalileoPvtSolver.Result.Fix).fix
        assertEquals(AuthenticatedPvtMode.SINGLE_FREQUENCY_E1, fix.mode)
        assertEquals(svids, fix.usedSvids.sorted())
        val error = GalileoPvtSolver.distance(
            Geodesy.llhToEcef(fix.latitudeDeg, fix.longitudeDeg, fix.heightM), Geodesy.llhToEcef(place[0], place[1], place[2])
        )
        assertTrue("error $error m", error < 0.05)

        // With four good E5b ranges the iono-free solution is still chosen
        val good = e5b.map { it.copy(pseudorangeStdevM = 0.5) }
        val dual = (solve(e1.copy(measurements = e1.measurements + good), verifier) as GalileoPvtSolver.Result.Fix).fix
        assertEquals(AuthenticatedPvtMode.DUAL_FREQUENCY_IONO_FREE, dual.mode)
    }

    /**
     * Audit B4-01/B4-02 sweep: the six ephemerides of the slow-MAC capture, seen from a synthetic place where all six
     * are up (30 N, 40 E, 250 m, as in the audit); every set of 5 and 6 satellites, one range pushed by +-100 m. A fix that
     * would be shown green must not be more than 100 m off when a redundant satellite let the solver remove one; with
     * no removal (5 satellites, one degree of freedom) a fault can still go unnoticed, which is printed, not asserted.
     */
    @Test
    fun oneFaultyRange_neverGivesAGreenFixFarOffAfterAnExclusion() {
        val verifier = OsnmaLiveVerifier()
        verifier.applyTrustAnchors(EuspaOsnmaXmlLoader.load(merkleXml, publicKeyXml))
        fixture("s22_zedf9p_e1b_inav_slowmac.csv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach {
            val f = it.split(',')
            verifier.ingest(GalileoINavBitParser.parseAndroidNavMessage(f[1].toInt(), OsnmaHex.decode(f[2])!!)!!, f[0].toLong())
        }
        val place = doubleArrayOf(30.0, 40.0, 250.0)
        val clean = syntheticEpoch(verifier, e5b = false, at = place)
        val svids = clean.measurements.map { it.svId }.distinct().sorted()
        assertEquals("satellites in view", 6, svids.size)
        val receiver = Geodesy.llhToEcef(place[0], place[1], place[2])
        var greenFarAfterExclusion = 0
        var greenFarWithoutExclusion = 0
        var ambiguous = 0
        var cases = 0
        for (size in listOf(5, 6)) {
            for (subset in subsets(svids, size)) {
                for ((i, faulty) in subset.withIndex()) {
                    val shift = if (i % 2 == 0) 100.0 else -100.0
                    val epoch = clean.copy(measurements = clean.measurements
                        .filter { it.svId in subset }
                        .map { if (it.svId == faulty) it.copy(pseudorangeM = it.pseudorangeM + shift) else it })
                    val fix = (solve(epoch, verifier) as? GalileoPvtSolver.Result.Fix)?.fix ?: continue
                    cases++
                    val error = GalileoPvtSolver.distance(Geodesy.llhToEcef(fix.latitudeDeg, fix.longitudeDeg, fix.heightM), receiver)
                    if (fix.consistency == PvtConsistency.AMBIGUOUS) ambiguous++
                    val green = fix.consistency == PvtConsistency.PASSED && fix.pdop <= 10.0
                    if (green && error > 100.0) {
                        if (fix.faultExcludedSvids.isEmpty()) greenFarWithoutExclusion++ else greenFarAfterExclusion++
                    }
                }
            }
        }
        println("fault sweep: $cases fixes, $ambiguous ambiguous, green >100 m: $greenFarAfterExclusion after an exclusion, $greenFarWithoutExclusion with none")
        assertTrue(cases > 0)
        assertEquals(0, greenFarAfterExclusion)
    }

    private fun subsets(items: List<Int>, k: Int): List<List<Int>> =
        if (k == 0) listOf(emptyList())
        else items.indices.flatMap { i -> subsets(items.drop(i + 1), k - 1).map { listOf(items[i]) + it } }

    @Test
    fun unauthenticatedOrWeakSatellitesAreNeverUsed() {
        val verifier = replay().verifier
        val authenticated = verifier.authenticatedEphemerides().keys
        val others = RawxEpoch(
            rcvTowSeconds = verifier.authenticatedEphemerides().values.maxOf { it.ephemeris.toe },
            week = 2448,
            measurements = (1..36).filter { it !in authenticated }.map { RawxMeasurement(2, it, 0, 2.3e7, 40.0, 0.5, true) },
            receivedAtMillis = 0L
        )
        assertTrue((solve(others, verifier) as GalileoPvtSolver.Result.NoFix).reason.contains("0 authenticated"))
        assertTrue((solve(syntheticEpoch(verifier, cno = 28.0), verifier) as GalileoPvtSolver.Result.NoFix).reason.contains("weak"))
        // Without any authenticated ephemeris there is no position, whatever the ranges say
        assertTrue(GalileoPvtSolver().solve(syntheticEpoch(verifier), emptyMap(), null) is GalileoPvtSolver.Result.NoFix)
    }

    /** Audit F11: a fix is approximate when it used a signal below the strong floor, not because a lower floor was selected. */
    @Test
    fun weakSignalsUsed_makeTheFixApproximate_andTheLogSaysSo() {
        val verifier = replay().verifier
        val auth = verifier.authenticatedEphemerides()
        val weak = GalileoPvtSolver(PvtProfile.EXTERNAL_RECEIVER, 30).solve(syntheticEpoch(verifier, cno = 32.0), auth, null)
        val weakFix = (weak as GalileoPvtSolver.Result.Fix).fix
        assertTrue(weakFix.approximate)
        assertEquals(weakFix.usedSvids, weakFix.weakSvids)
        assertEquals(30, weakFix.minCnoDbHz)
        assertTrue(SessionLog.fixLine(weakFix).endsWith(
            " · min C/N0 30 dB-Hz · weak signals used: ${GalileoPvtSolver.formatSvids(weakFix.usedSvids)} · approximate (weak signals)"
        ))
        assertFalse(PositionTrust.isAdmissible(weakFix))

        val strong = GalileoPvtSolver(PvtProfile.EXTERNAL_RECEIVER, 30).solve(syntheticEpoch(verifier, cno = 40.0), auth, null)
        val strongFix = (strong as GalileoPvtSolver.Result.Fix).fix
        assertFalse(strongFix.approximate)
        assertTrue(strongFix.weakSvids.isEmpty())
        assertTrue(SessionLog.fixLine(strongFix).endsWith(" · min C/N0 30 dB-Hz"))

        val combined = WeakSignalPvtSolver(PvtProfile.EXTERNAL_RECEIVER, 30).solve(syntheticEpoch(verifier, cno = 32.0), auth, null)
        assertTrue((combined as GalileoPvtSolver.Result.Fix).fix.weakSvids.isNotEmpty())
    }

    @Test
    fun rawxPayload_isParsed() {
        val p = ByteBuffer.allocate(16 + 32).order(ByteOrder.LITTLE_ENDIAN)
        p.putDouble(0, 123_456.5).putShort(8, 2448).put(11, 1)
        p.putDouble(16, 2.4e7).put(36, 2).put(37, 13).put(38, 5).put(42, 41).put(43, 5).put(46, 1)
        val epoch = UbxRawxParser.parsePayload(p.array(), 7L)
        assertNotNull(epoch)
        assertEquals(123_456.5, epoch!!.rcvTowSeconds, 0.0)
        assertEquals(2448, epoch.week)
        val m = epoch.measurements.single()
        assertEquals(RawxMeasurement(2, 13, 5, 2.4e7, 41.0, 0.32, true), m)
        assertNull(UbxRawxParser.parsePayload(p.array().copyOf(40), 7L))
    }
}
