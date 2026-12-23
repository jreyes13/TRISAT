package com.example.myapplication

import com.example.myapplication.data.gnss.engine.TrustScoringEngine
import com.example.myapplication.data.gnss.mock.MockGnssGenerator
import com.example.myapplication.data.gnss.model.ClockDriftChange
import com.example.myapplication.data.gnss.model.ConstellationType
import com.example.myapplication.data.gnss.model.GeometryDop
import com.example.myapplication.data.gnss.model.GnssMeasurementDetail
import com.example.myapplication.data.gnss.model.GnssMeasurementsData
import com.example.myapplication.data.gnss.model.GnssStatusData
import com.example.myapplication.data.gnss.model.LocationData
import com.example.myapplication.data.gnss.model.OsnmaStatus
import com.example.myapplication.data.gnss.model.SatelliteDetail
import com.example.myapplication.data.gnss.model.ThreatFinding
import com.example.myapplication.data.gnss.model.ThreatFinding.Tone
import com.example.myapplication.data.gnss.model.ThreatScenario
import com.example.myapplication.data.gnss.model.ThreatType
import com.example.myapplication.data.gnss.model.TrustReport
import com.example.myapplication.data.rf.RfLevel
import kotlin.math.sqrt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrustScoringEngineTest {

    private val engine = TrustScoringEngine()

    private fun simulated(scenario: ThreatScenario, osnma: OsnmaStatus? = null): TrustReport = runBlocking {
        val generator = MockGnssGenerator().apply { setScenario(scenario) }
        engine.evaluateTrust(
            generator.createGnssStatusFlow().first(),
            generator.createGnssMeasurementsFlow().first(),
            generator.createLocationFlow().first(),
            osnma
        )
    }

    private fun sat(id: Int, cn0: Float, el: Float, az: Float, used: Boolean = true, type: ConstellationType = ConstellationType.GPS) =
        SatelliteDetail(svid = id, constellation = type, cn0DbHz = cn0, elevationDegrees = el, azimuthDegrees = az, usedInFix = used)

    /** A received sky with ordinary levels. */
    private val sky = listOf(
        sat(1, 45f, 75f, 45f), sat(2, 38f, 30f, 135f),
        sat(3, 42f, 40f, 225f, type = ConstellationType.GALILEO), sat(4, 35f, 50f, 315f, type = ConstellationType.BEIDOU)
    )

    private fun received(
        sats: List<SatelliteDetail> = sky, osnma: OsnmaStatus? = null, agc: Double? = null, drift: Double? = null, change: ClockDriftChange? = drift?.let { ClockDriftChange(0.0, false) }, location: LocationData = LocationData()
    ) = engine.evaluateTrust(
        GnssStatusData(satellites = sats),
        GnssMeasurementsData(
            driftNanosPerSecond = drift, driftChange = change,
            measurements = sats.map {
                GnssMeasurementDetail(
                    svid = it.svid, constellation = it.constellation, state = 0, receivedSvTimeNanos = 1L, cn0DbHz = it.cn0DbHz.toDouble(),
                    automaticGainControlLevelDb = agc ?: 0.0, hasAgc = agc != null
                )
            }
        ),
        location, osnma
    )

    private fun TrustReport.finding(title: String) = findings.single { it.title.startsWith(title) }

    @Test
    fun failedOsnmaIsAlwaysTheOverallAlert() {
        val report = received(osnma = OsnmaStatus.FAILED, agc = -1.0, drift = 10.0)
        assertEquals("OSNMA CHECK FAILED", report.overall.status)
        assertEquals(Tone.ALERT, report.overall.tone)
        assertTrue(ThreatType.UNAUTHENTICATED_SIGNAL in report.threatsDetected)
        assertEquals("ALERT", report.intelligenceLogs.single { it.tag == "ENGINE_EVAL" }.severity)
        // Neither unusual levels nor a mock location hide it
        assertEquals("OSNMA CHECK FAILED", received(sky.map { it.copy(cn0DbHz = 53f) }, OsnmaStatus.FAILED, location = LocationData(isMock = true)).overall.status)
    }

    @Test
    fun missingDataIsNotCheckedNeverGood() {
        val nothing = received(emptyList())
        assertTrue(nothing.findings.all { it.tone == Tone.NOT_CHECKED })
        assertEquals("NOT CHECKED", nothing.overall.status)
        assertNull(nothing.dop)

        // Good levels alone do not make the session safe
        val levelsOnly = received()
        assertEquals("NORMAL LEVELS", levelsOnly.finding("Jamming").status)
        assertTrue(levelsOnly.finding("Jamming").details.contains("does not report its gain"))
        assertEquals("NOT CHECKED", levelsOnly.finding("Spoofing").status)
        assertEquals("NOT CHECKED", levelsOnly.finding("Receiver Clock").status)
        assertEquals("NO ALERTS, NOT ALL CHECKED", levelsOnly.overall.status)
        for (status in listOf(OsnmaStatus.UNAUTHENTICATED, OsnmaStatus.NOT_AVAILABLE, OsnmaStatus.BITWISE_VERIFIED)) {
            assertEquals(Tone.NOT_CHECKED, received(osnma = status).finding("Spoofing").tone)
        }
    }

    @Test
    fun everyCheckMadeAndPassed() {
        val report = received(osnma = OsnmaStatus.VERIFIED, agc = -1.0, drift = 10.0)
        assertEquals("NO ALERTS", report.overall.status)
        assertEquals(Tone.CLEAR, report.overall.tone)
        assertTrue(report.finding("Spoofing").details.contains("not the ranges"))
        assertTrue(report.threatsDetected.isEmpty())
    }

    @Test
    fun checksThatHaveInnocentCausesAreCautions() {
        assertEquals("GAIN REDUCED", received(agc = -16.5).overall.status)
        assertEquals("WEAK SIGNALS", received(sky.map { it.copy(cn0DbHz = it.cn0DbHz - 20f) }).overall.status)
        assertEquals("UNUSUAL LEVELS", received(sky.map { it.copy(cn0DbHz = 44f) }).overall.status)
        val jump = ClockDriftChange(-380.0, jumped = true)
        assertEquals("SUDDEN CHANGE", received(drift = -380.0, change = jump).overall.status)
        // A large but constant drift is normal: the S22 has about -2900 ns/s
        assertTrue(received(drift = -2900.0).threatsDetected.isEmpty())
        for (report in listOf(received(agc = -16.5), received(sky.map { it.copy(cn0DbHz = 44f) }), received(drift = -380.0, change = jump))) {
            assertEquals(Tone.CAUTION, report.overall.tone)
            assertEquals(1, report.threatsDetected.size)
        }
    }

    @Test
    fun oneConstellationIsNoThreat() {
        val galileoOnly = (1..7).map { sat(it, 34f + it * 2, 10f * it, 50f * it, type = ConstellationType.GALILEO) }
        assertTrue(received(galileoOnly).threatsDetected.isEmpty())
    }

    @Test
    fun mockLocationIsAnAlert() {
        val report = received(location = LocationData(isMock = true))
        assertEquals("MOCK LOCATION", report.overall.status)
        assertEquals(Tone.ALERT, report.overall.tone)
    }

    @Test
    fun simulatedDataIsAlwaysLabelled() {
        val expected = mapOf(
            ThreatScenario.NOMINAL to "SIMULATED",
            ThreatScenario.SPOOFING_SIMULATOR to "SIMULATED SPOOFING",
            ThreatScenario.RF_JAMMING to "SIMULATED JAMMING",
            ThreatScenario.CLOCK_DRIFT_ATTACK to "SIMULATED CLOCK JUMP"
        )
        for ((scenario, status) in expected) {
            val report = simulated(scenario)
            assertTrue("$scenario", report.findings.all { it.tone == Tone.SIMULATED })
            assertTrue("$scenario", report.findings.any { it.status == status })
            assertTrue(report.isSimulated)
            assertEquals(OsnmaStatus.SIMULATED, report.osnmaStatus)
        }
        val failure = simulated(ThreatScenario.OSNMA_FAILURE, OsnmaStatus.SIMULATED_FAILURE)
        assertEquals("SIMULATED OSNMA FAILURE", failure.finding("Spoofing").status)
        assertFalse(ThreatType.UNAUTHENTICATED_SIGNAL in failure.threatsDetected)
        // A real result never reaches simulated data
        assertEquals(OsnmaStatus.SIMULATED, simulated(ThreatScenario.NOMINAL, OsnmaStatus.VERIFIED).osnmaStatus)
    }

    @Test
    fun rfMonitorCountsInAnyMode() {
        fun with(report: TrustReport, level: RfLevel) =
            ThreatFinding.overall(TrustScoringEngine.withRfMonitor(report.findings, level, "Wideband +7.0 dB"))
        assertEquals("INTERFERENCE DETECTED", with(received(), RfLevel.INTERFERENCE).status)
        assertEquals("INTERFERENCE DETECTED", with(simulated(ThreatScenario.RF_JAMMING), RfLevel.INTERFERENCE).status)
        assertEquals("ELEVATED NOISE", with(received(), RfLevel.ELEVATED).status)
        val report = received()
        assertEquals(report.findings, TrustScoringEngine.withRfMonitor(report.findings, RfLevel.LEARNING, ""))
        assertEquals("NORMAL LEVELS", TrustScoringEngine.withRfMonitor(report.findings, RfLevel.CLEAN, "").first().status)
    }

    /** One satellite overhead and three on the horizon, 120 degrees apart: HDOP = VDOP = sqrt(4/3) by hand. */
    @Test
    fun dopFollowsTheDefinition() {
        // Barely above the horizon: elevation 0 means an unknown direction
        val sats = listOf(sat(1, 40f, 90f, 0f), sat(2, 40f, 0.001f, 0f), sat(3, 40f, 0.001f, 120f), sat(4, 40f, 0.001f, 240f))
        val dop = GeometryDop.of(sats)
        assertNotNull(dop)
        assertEquals(sqrt(4.0 / 3), dop!!.hdop, 1e-3)
        assertEquals(sqrt(4.0 / 3), dop.vdop, 1e-3)
        assertEquals(sqrt(8.0 / 3), dop.pdop, 1e-3)

        assertNull(GeometryDop.of(sats.take(3)))
        assertNull("Same direction", GeometryDop.of((1..5).map { sat(it, 40f, 45f, 90f) }))

        val clustered = listOf(sat(1, 45f, 30f, 170f), sat(2, 38f, 40f, 180f), sat(3, 42f, 35f, 190f), sat(4, 35f, 50f, 175f), sat(5, 40f, 45f, 185f))
        val report = received(clustered)
        assertTrue("${report.dop}", report.dop!!.hdop > 5)
        assertTrue(ThreatType.POOR_GEOMETRY_WARNING in report.threatsDetected)
    }
}
