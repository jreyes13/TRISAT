package com.example.myapplication

import com.example.myapplication.data.gnss.osnma.AuthenticatedPositionFix
import com.example.myapplication.data.gnss.osnma.AuthenticatedPvtMode
import com.example.myapplication.data.gnss.osnma.AuthenticationLights
import com.example.myapplication.data.gnss.engine.GstTime
import com.example.myapplication.data.gnss.osnma.LightsPhase
import com.example.myapplication.data.gnss.osnma.LiveOsnmaUiState
import com.example.myapplication.data.gnss.osnma.OsnmaLiveSummary
import com.example.myapplication.data.gnss.osnma.PositionTrust
import com.example.myapplication.data.gnss.osnma.PositionTrustLevel
import com.example.myapplication.data.gnss.osnma.PvtConsistency
import org.junit.Assert.assertEquals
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

    private fun lights(state: LiveOsnmaUiState, now: Long = 0L, simulated: Boolean = false) =
        AuthenticationLights.evaluate(state, PositionTrust.evaluate(state, simulated, now), simulated, now)

    private fun check(phase: LightsPhase, lit: Int, lights: AuthenticationLights?) {
        assertEquals(phase, lights!!.phase)
        assertEquals(lit, lights.lit)
    }

    @Test
    fun startLightsCountAuthenticatedSatellites() {
        check(LightsPhase.NO_SIGNAL, 5, lights(LiveOsnmaUiState()))
        val keys = LiveOsnmaUiState(summary = OsnmaLiveSummary(hasTrustedPublicKey = true))
        check(LightsPhase.NO_SIGNAL, 5, lights(keys))
        val signal = keys.copy(
            summary = keys.summary.copy(activeOsnmaSatellites = 3, krootPercent = 62), firstPageAtMillis = 0L, lastPageAtMillis = 90_000L
        )
        val root = lights(signal, 95_000L)!!
        check(LightsPhase.COUNTING, 0, root)
        assertTrue(root.hint.endsWith("62 %"))
        assertEquals(95L, root.waitedSeconds)
        for (count in 0..5) {
            val svids = listOf(5, 12, 16, 25, 33).take(count)
            val state = signal.copy(summary = signal.summary.copy(hasVerifiedKroot = true, authenticatedSvids = svids))
            check(LightsPhase.COUNTING, minOf(count, 4), lights(state, 95_000L))
            // No pages for more than one subframe
            check(LightsPhase.NO_SIGNAL, 5, lights(state, 120_001L))
        }
    }

    @Test
    fun greenLightsNeedAnAuthenticatedPosition() {
        val state = LiveOsnmaUiState(summary = authenticated.copy(activeOsnmaSatellites = 4), firstPageAtMillis = 0L, lastPageAtMillis = 0L)
        check(LightsPhase.COUNTING, 4, lights(state))
        check(LightsPhase.AUTHENTICATED, 5, lights(state.copy(fix = fix(0L))))
        check(LightsPhase.COUNTING, 4, lights(state.copy(fix = fix(0L, pdop = 20.0))))
        check(LightsPhase.COUNTING, 4, lights(state.copy(fix = fix(0L, consistency = PvtConsistency.FAILED))))
        assertNull(lights(state.copy(fix = fix(0L)), simulated = true))
        assertNull(lights(state.copy(summary = state.summary.copy(failedTags = 1), fix = fix(0L))))
    }
}
