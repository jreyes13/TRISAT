package com.example.myapplication

import com.example.myapplication.data.gnss.osnma.AuthenticatedPositionFix
import com.example.myapplication.data.gnss.osnma.AuthenticatedPvtMode
import com.example.myapplication.data.gnss.osnma.AuthenticationLights
import com.example.myapplication.data.gnss.engine.GstTime
import com.example.myapplication.data.gnss.osnma.LiveOsnmaUiState
import com.example.myapplication.data.gnss.osnma.OsnmaLiveSummary
import com.example.myapplication.data.gnss.osnma.PositionTrust
import com.example.myapplication.data.gnss.osnma.PositionTrustLevel
import com.example.myapplication.data.gnss.osnma.PvtConsistency
import com.example.myapplication.data.gnss.osnma.ReceiverFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PositionTrustTest {
    private val authenticated = OsnmaLiveSummary(
        hasTrustedPublicKey = true, hasVerifiedKroot = true, verifiedTags = 20, authenticatedSvids = listOf(5, 12, 16, 25)
    )

    private fun fix(at: Long, pdop: Double = 3.2, consistency: PvtConsistency = PvtConsistency.PASSED) = AuthenticatedPositionFix(
        at, GstTime(1425, 228210), 0.0, 0.0, 0.0, 0.0, listOf(5, 12, 16, 25), AuthenticatedPvtMode.entries.first(),
        pdop, 1.0, 1.0, 1.0, 4.7, 1.0, emptyList(), consistency
    )

    private fun level(state: LiveOsnmaUiState, now: Long = 0L, simulated: Boolean = false) =
        PositionTrust.evaluate(state, simulated, now).level

    @Test
    fun authenticatedSatellitesAloneAreNotAnAuthenticatedPosition() {
        val trust = PositionTrust.evaluate(LiveOsnmaUiState(summary = authenticated), false, 0L)
        assertEquals(PositionTrustLevel.NOT_AUTHENTICATED, trust.level)
        assertTrue(trust.detail.startsWith("4 satellites authenticated, no position"))
    }

    @Test
    fun onlyARecentFixIsAuthenticated() {
        val state = LiveOsnmaUiState(summary = authenticated, fix = fix(1_000L), firstFixAtMillis = 1_000L)
        assertEquals(PositionTrustLevel.AUTHENTICATED, level(state, 11_000L))
        assertEquals(PositionTrustLevel.CAUTION, level(state, 11_001L))
        assertEquals("POSITION AUTHENTICATION LOST", PositionTrust.evaluate(state, false, 60_000L).title)
        assertEquals(PositionTrustLevel.NOT_AUTHENTICATED, level(state, 1_000L, simulated = true))
    }

    @Test
    fun failedChecksAreNeverGreen() {
        assertEquals(PositionTrustLevel.CAUTION, level(LiveOsnmaUiState(summary = authenticated, fix = fix(0L, consistency = PvtConsistency.FAILED))))
        assertEquals(PositionTrustLevel.CAUTION, level(LiveOsnmaUiState(summary = authenticated, fix = fix(0L, pdop = 20.0))))
        assertEquals(PositionTrustLevel.ALERT, level(LiveOsnmaUiState(summary = authenticated.copy(failedTags = 1), fix = fix(0L))))
    }

    @Test
    fun fourSatellitesStayGreenButSayTheRangesWereNotCrossChecked() {
        val unchecked = PositionTrust.evaluate(LiveOsnmaUiState(summary = authenticated, fix = fix(0L, consistency = PvtConsistency.NOT_TESTABLE)), false, 0L)
        assertEquals(PositionTrustLevel.AUTHENTICATED, unchecked.level)
        assertTrue(unchecked.detail, unchecked.detail.startsWith("No redundancy check (4 satellites) · "))
        // Audit F05: green with five satellites, with a notice that the check is limited; six or more are cross-checked
        val five = fix(0L).copy(usedSvids = listOf(5, 12, 16, 25, 31))
        val limited = PositionTrust.evaluate(LiveOsnmaUiState(summary = authenticated, fix = five), false, 0L)
        assertEquals(PositionTrustLevel.AUTHENTICATED, limited.level)
        assertTrue(limited.detail, limited.detail.startsWith("Limited range check (5 satellites): an error of 100 m can go unnoticed · "))
        val six = fix(0L).copy(usedSvids = listOf(5, 12, 16, 25, 31, 33))
        val checked = PositionTrust.evaluate(LiveOsnmaUiState(summary = authenticated, fix = six), false, 0L)
        assertTrue(checked.detail, checked.detail.startsWith("Ranges cross-checked · "))
    }

    @Test
    fun pdopAtTheLimitKeepsItsCategoryInTheLog() {
        // Audit F09: the logged value must land on the same side of PDOP 10 as the computed one
        for ((pdop, green) in listOf(9.995 to true, 10.0 to true, 10.004 to false, 10.01 to false, 10.04 to false, 10.06 to false)) {
            val logged = PositionTrust.logPdop(pdop)
            assertEquals("PDOP $pdop logged as $logged", green, logged.toDouble() <= PositionTrust.MAX_PDOP)
            assertEquals("PDOP $pdop", green, PositionTrust.isAdmissible(fix(0L, pdop = pdop)))
            val expected = if (green) PositionTrustLevel.AUTHENTICATED else PositionTrustLevel.CAUTION
            assertEquals("PDOP $pdop", expected, level(LiveOsnmaUiState(summary = authenticated, fix = fix(0L, pdop = pdop))))
        }
        assertEquals("10.00", PositionTrust.logPdop(10.0))
        assertEquals("10.01", PositionTrust.logPdop(10.004))
        assertEquals("3.21", PositionTrust.logPdop(3.2049))
    }

    @Test
    fun onlyAGreenFixCountsAsTheFirstAuthenticatedPosition() {
        // Audit F12: a computed fix with a warning is not the session's first authenticated position
        assertTrue(PositionTrust.isAdmissible(fix(0L)))
        assertTrue(PositionTrust.isAdmissible(fix(0L, consistency = PvtConsistency.NOT_TESTABLE)))
        assertFalse(PositionTrust.isAdmissible(fix(0L, consistency = PvtConsistency.FAILED)))
        assertFalse(PositionTrust.isAdmissible(fix(0L, consistency = PvtConsistency.AMBIGUOUS)))
        assertFalse(PositionTrust.isAdmissible(fix(0L).copy(approximate = true)))
    }

    @Test
    fun anAmbiguousExclusionIsAmber() {
        val ambiguous = fix(0L, consistency = PvtConsistency.AMBIGUOUS).copy(faultExcludedSvids = listOf(12), alternativeSeparationM = 224.8)
        val trust = PositionTrust.evaluate(LiveOsnmaUiState(summary = authenticated, fix = ambiguous), false, 0L)
        assertEquals(PositionTrustLevel.CAUTION, trust.level)
        assertEquals("OSNMA-AUTHENTICATED POSITION · AMBIGUOUS", trust.title)
        assertTrue(trust.detail, trust.detail.startsWith("Another set of satellites also fits, 225 m away · "))
        val state = LiveOsnmaUiState(summary = authenticated, fix = ambiguous)
        assertEquals('O', colors(state).last())
    }

    private fun lights(
        state: LiveOsnmaUiState, now: Long = 0L, simulated: Boolean = false, receiver: ReceiverFix = ReceiverFix()
    ) = AuthenticationLights.evaluate(state, PositionTrust.evaluate(state, simulated, now), receiver, simulated, now)

    /** R, O, G or B for the key, the four satellites and the position. */
    private fun colors(state: LiveOsnmaUiState, now: Long = 0L, receiver: ReceiverFix = ReceiverFix()) =
        lights(state, now, receiver = receiver)!!.all.joinToString("") { it.color.name.take(1) }

    @Test
    fun startLightsFollowKeySatellitesAndPosition() {
        assertEquals("RRRRRR", colors(LiveOsnmaUiState()))
        val keys = LiveOsnmaUiState(summary = OsnmaLiveSummary(hasTrustedPublicKey = true))
        assertEquals("RRRRRR", colors(keys))
        val signal = keys.copy(
            summary = keys.summary.copy(activeOsnmaSatellites = 2, receivingSvids = listOf(5, 12), krootPercent = 62),
            firstPageAtMillis = 0L, lastPageAtMillis = 90_000L
        )
        assertEquals("OOORRR", colors(signal, 95_000L))
        assertEquals("Key 62%", lights(signal, 95_000L)!!.key.label)
        assertEquals(95L, lights(signal, 95_000L)!!.waitedSeconds)
        val verified = signal.copy(summary = signal.summary.copy(hasVerifiedKroot = true, authenticatedSvids = listOf(12)))
        assertEquals("GGORRR", colors(verified, 95_000L))
        assertEquals(listOf("E12", "E05", "Sat 3", "Sat 4"), lights(verified, 95_000L)!!.satellites.map { it.label })
        // No pages for more than one subframe: the key is kept
        assertEquals("GRRRRR", colors(verified, 120_001L))
        // The receiver's own position: blue, or orange when it uses an authenticated satellite
        assertEquals("GGORRB", colors(verified, 95_000L, ReceiverFix(true, setOf(5))))
        assertEquals("GGORRO", colors(verified, 95_000L, ReceiverFix(true, setOf(5, 12))))
    }

    @Test
    fun greenPositionLightNeedsAnAuthenticatedPosition() {
        val state = LiveOsnmaUiState(summary = authenticated.copy(activeOsnmaSatellites = 4), firstPageAtMillis = 0L, lastPageAtMillis = 0L)
        assertEquals("GGGGGR", colors(state))
        assertEquals("GGGGGG", colors(state.copy(fix = fix(0L))))
        assertEquals("GGGGGO", colors(state.copy(fix = fix(0L, pdop = 15.0))))
        assertEquals("GGGGGO", colors(state.copy(fix = fix(0L).copy(approximate = true))))
        assertEquals("GGGGGR", colors(state.copy(fix = fix(0L, consistency = PvtConsistency.FAILED))))
        assertEquals(PositionTrustLevel.CAUTION, level(state.copy(fix = fix(0L).copy(approximate = true))))
        assertNull(lights(state.copy(fix = fix(0L)), simulated = true))
        assertNull(lights(state.copy(summary = state.summary.copy(failedTags = 1), fix = fix(0L))))
    }
}
