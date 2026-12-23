package com.example.myapplication.data.gnss.engine

import com.example.myapplication.data.gnss.model.ClockDriftChange
import com.example.myapplication.data.gnss.model.ConstellationType
import com.example.myapplication.data.gnss.model.GeometryDop
import com.example.myapplication.data.gnss.model.GnssMeasurementsData
import com.example.myapplication.data.gnss.model.GnssStatusData
import com.example.myapplication.data.gnss.model.IntelligenceLogEntry
import com.example.myapplication.data.gnss.model.LocationData
import com.example.myapplication.data.gnss.model.OsnmaStatus
import com.example.myapplication.data.gnss.model.ThreatFinding
import com.example.myapplication.data.gnss.model.ThreatFinding.Tone
import com.example.myapplication.data.gnss.model.ThreatType
import com.example.myapplication.data.gnss.model.TrustReport
import com.example.myapplication.data.rf.RfLevel
import java.util.Locale
import kotlin.math.sqrt

/**
 * Runs the checks that the received data allows and names the result of each one. There is no overall score: adding up
 * unrelated checks once gave a high mark to a session whose OSNMA verification had failed.
 */
class TrustScoringEngine {

    fun evaluateTrust(
        gnssStatus: GnssStatusData,
        gnssMeasurements: GnssMeasurementsData,
        location: LocationData,
        osnmaOverride: OsnmaStatus? = null
    ): TrustReport {
        val now = System.currentTimeMillis()
        val threats = mutableListOf<ThreatType>()
        val warnings = mutableListOf<String>()
        val logs = mutableListOf<IntelligenceLogEntry>()
        fun log(severity: String, tag: String, message: String) {
            logs.add(IntelligenceLogEntry(timestampMillis = now, severity = severity, tag = tag, message = message))
        }
        fun warn(threat: ThreatType, severity: String, tag: String, message: String) {
            threats.add(threat)
            warnings.add(message)
            log(severity, tag, message)
        }

        val simulated = gnssStatus.isMock
        val sats = gnssStatus.strongestSignals

        // Signal levels
        val levels = sats.map { it.cn0DbHz }.filter { it > 0f }
        val mean = if (levels.isEmpty()) 0.0 else levels.average()
        val highest = levels.maxOrNull() ?: 0f
        val spread = if (levels.isEmpty()) 0.0 else sqrt(levels.map { (it - mean) * (it - mean) }.average())
        val weak = levels.isNotEmpty() && mean < WEAK_SIGNAL_CN0
        val equalLevels = levels.size >= 4 && spread < 1.2
        val strongLevels = highest > 51f || mean > 48.0
        if (levels.isEmpty()) {
            log("WARNING", "C/N0_EVAL", "No satellite signals received.")
        } else {
            log("INFO", "C/N0_EVAL", "C/N0: mean ${n1(mean)} dB-Hz, highest ${n1(highest.toDouble())} dB-Hz, spread ${n2(spread)} dB over ${levels.size} satellites.")
        }
        val levelText = when {
            equalLevels -> "The levels of ${levels.size} satellites differ by only ${n2(spread)} dB."
            strongLevels -> "Signal levels are unusually high: highest ${n1(highest.toDouble())} dB-Hz, mean ${n1(mean)} dB-Hz."
            else -> null
        }
        if (levelText != null) warn(ThreatType.SPOOFING_SIMULATOR_DETECTED, "WARNING", "SIGNAL_LEVELS", levelText)
        if (weak) {
            warnings.add("Weak signals: mean C/N0 of ${n1(mean)} dB-Hz.")
            log("WARNING", "SIGNAL_LEVELS", "Mean C/N0 below ${n1(WEAK_SIGNAL_CN0)} dB-Hz. Jamming does this, but so does being indoors.")
        }

        // Receiver gain (AGC)
        val agc = gnssMeasurements.measurements.filter { it.hasAgc }.map { it.automaticGainControlLevelDb }
        val agcReduced = agc.isNotEmpty() && (agc.average() < -10.0 || agc.min() < -14.0)
        log("INFO", "AGC_EVAL", if (agc.isEmpty()) "AGC not reported by this receiver." else "AGC: mean ${n1(agc.average())} dB over ${agc.size} signals.")
        if (agcReduced) warn(ThreatType.RF_JAMMING_ELEVATED, "WARNING", "AGC_EVAL", "The receiver reduced its gain: mean AGC ${n1(agc.average())} dB, lowest ${n1(agc.min())} dB.")

        // Constellations: what is received depends on the receiver settings, so it is no sign of an attack
        val constellations = gnssStatus.constellationCounts.keys.filter { it != ConstellationType.UNKNOWN }
        log("INFO", "CONSTELLATIONS", "${constellations.size} received (${constellations.joinToString { it.codePrefix }}).")

        // Geometry
        val dop = GeometryDop.of(sats)
        if (dop == null) {
            log("INFO", "DOP_EVAL", "DOP cannot be computed: it needs four satellites with known directions.")
        } else {
            log("INFO", "DOP_EVAL", "HDOP ${n2(dop.hdop)}, VDOP ${n2(dop.vdop)}, PDOP ${n2(dop.pdop)}.")
            if (dop.hdop > 5.0) warn(ThreatType.POOR_GEOMETRY_WARNING, "WARNING", "DOP_EVAL", "Poor satellite geometry: HDOP ${n1(dop.hdop)}.")
        }

        // Receiver clock
        val drift = gnssMeasurements.driftNanosPerSecond
        val change = gnssMeasurements.driftChange
        log("INFO", "CLOCK_EVAL", if (drift == null) "Clock drift not reported by this receiver." else "Clock drift ${n1(drift)} ns/s, ${gnssMeasurements.clockHardwareClockDiscontinuityCount} clock discontinuities.")
        if (change?.jumped == true) warn(ThreatType.CLOCK_DRIFT_ANOMALY, "WARNING", "CLOCK_EVAL", "The clock drift changed by ${n1(change.nanosPerSecond)} ns/s at once.")

        // OSNMA: simulated data never carries a real status
        val osnma = when {
            !simulated -> osnmaOverride ?: OsnmaStatus.NOT_AVAILABLE
            osnmaOverride == OsnmaStatus.SIMULATED_FAILURE -> OsnmaStatus.SIMULATED_FAILURE
            else -> OsnmaStatus.SIMULATED
        }
        val galileo = sats.count { it.constellation == ConstellationType.GALILEO }
        log(if (osnma == OsnmaStatus.FAILED) "ALERT" else "INFO", "OSNMA_AUTH", "Galileo OSNMA: ${osnma.label} ($galileo Galileo satellites tracked).")
        if (osnma == OsnmaStatus.FAILED) warn(ThreatType.UNAUTHENTICATED_SIGNAL, "ALERT", "OSNMA_AUTH", "The OSNMA check of the received navigation data failed.")

        val mockLocation = location.isMock && !simulated
        if (mockLocation) warn(ThreatType.LOCATION_MOCK_DETECTED, "ALERT", "LOCATION_MOCK", "Android reports a mock location: another app supplies the position.")

        val findings = listOf(
            jamming(simulated, levels.size, mean, weak, agc, agcReduced),
            spoofing(simulated, osnma, mockLocation, levelText),
            clock(simulated, drift, change)
        )
        val overall = ThreatFinding.overall(findings)
        log(
            when (overall.tone) {
                Tone.ALERT -> "ALERT"
                Tone.CAUTION -> "WARNING"
                else -> "INFO"
            },
            "ENGINE_EVAL", "${overall.status}. ${overall.details}"
        )

        return TrustReport(
            findings = findings,
            threatsDetected = threats.distinct(),
            activeThreatWarnings = warnings.distinct(),
            dop = dop,
            isSimulated = simulated,
            osnmaStatus = osnma,
            intelligenceLogs = logs,
            timestampMillis = now
        )
    }

    private fun jamming(simulated: Boolean, count: Int, mean: Double, weak: Boolean, agc: List<Double>, agcReduced: Boolean): ThreatFinding {
        val gain = if (agc.isEmpty()) "The receiver does not report its gain (AGC)." else "Mean AGC ${n1(agc.average())} dB."
        val measured = "Mean C/N0 of ${n1(mean)} dB-Hz over $count satellites. $gain"
        return when {
            simulated && (agcReduced || weak) -> ThreatFinding(JAMMING, "SIMULATED JAMMING", Tone.SIMULATED, "Simulation. $measured")
            simulated -> ThreatFinding(JAMMING, "SIMULATED", Tone.SIMULATED, SIMULATED_DATA)
            agcReduced -> ThreatFinding(JAMMING, "GAIN REDUCED", Tone.CAUTION, "$measured Strong interference makes the receiver lower its gain; other radio equipment nearby can do it too.")
            count == 0 -> ThreatFinding(JAMMING, "NOT CHECKED", Tone.NOT_CHECKED, "No satellite signals received.")
            weak -> ThreatFinding(JAMMING, "WEAK SIGNALS", Tone.CAUTION, "$measured Jamming does this, but so does being indoors or a covered antenna.")
            else -> ThreatFinding(JAMMING, "NORMAL LEVELS", Tone.CLEAR, measured)
        }
    }

    private fun spoofing(simulated: Boolean, osnma: OsnmaStatus, mockLocation: Boolean, levelText: String?): ThreatFinding {
        val limits = "Doppler and satellite directions are not compared with the orbits."
        return when {
            osnma == OsnmaStatus.FAILED -> ThreatFinding(SPOOFING, "OSNMA CHECK FAILED", Tone.ALERT, "The navigation data received did not pass the OSNMA check: do not trust the position.")
            mockLocation -> ThreatFinding(SPOOFING, "MOCK LOCATION", Tone.ALERT, "Another app supplies the position: it does not come from the receiver.")
            osnma == OsnmaStatus.SIMULATED_FAILURE -> ThreatFinding(SPOOFING, "SIMULATED OSNMA FAILURE", Tone.SIMULATED, "Simulation: the selected scenario makes the OSNMA check fail.")
            simulated && levelText != null -> ThreatFinding(SPOOFING, "SIMULATED SPOOFING", Tone.SIMULATED, "Simulation. $levelText")
            simulated -> ThreatFinding(SPOOFING, "SIMULATED", Tone.SIMULATED, SIMULATED_DATA)
            levelText != null -> ThreatFinding(SPOOFING, "UNUSUAL LEVELS", Tone.CAUTION, "$levelText A transmitter of false signals does this; so can chance with few satellites, or a high-gain antenna.")
            osnma == OsnmaStatus.VERIFIED || osnma == OsnmaStatus.ASSISTED_AUTHENTICATED ->
                ThreatFinding(SPOOFING, "NO SIGN FOUND", Tone.CLEAR, "OSNMA verifies Galileo navigation data now. This protects those data, not the ranges or the other constellations. $limits")
            else -> ThreatFinding(SPOOFING, "NOT CHECKED", Tone.NOT_CHECKED, "No satellite is authenticated with OSNMA now, so false signals could go unnoticed. $limits")
        }
    }

    private fun clock(simulated: Boolean, drift: Double?, change: ClockDriftChange?): ThreatFinding = when {
        simulated && change?.jumped == true -> ThreatFinding(CLOCK, "SIMULATED CLOCK JUMP", Tone.SIMULATED, "Simulation: the drift changed by ${n1(change.nanosPerSecond)} ns/s at once.")
        simulated -> ThreatFinding(CLOCK, "SIMULATED", Tone.SIMULATED, SIMULATED_DATA)
        change?.jumped == true -> ThreatFinding(CLOCK, "SUDDEN CHANGE", Tone.CAUTION, "In the last minute the drift changed by ${n1(change.nanosPerSecond)} ns/s at once; the limit is ${n1(ClockJumpDetector.LIMIT_NS_PER_S)} ns/s. False signals can cause it; so can a sudden change of temperature or a poor signal.")
        drift == null -> ThreatFinding(CLOCK, "NOT CHECKED", Tone.NOT_CHECKED, "The receiver does not report its clock drift.")
        change == null -> ThreatFinding(CLOCK, "NOT CHECKED", Tone.NOT_CHECKED, "Drift of ${n1(drift)} ns/s. It takes some seconds of data to notice changes.")
        else -> ThreatFinding(CLOCK, "NO JUMPS", Tone.CLEAR, "Drift of ${n1(drift)} ns/s, without sudden changes. Each phone has its own drift. Slow changes, and signals repeated with a constant delay, would not be noticed.")
    }

    companion object {
        /** Mean C/N0 (dB-Hz) below which the signals are called weak. */
        const val WEAK_SIGNAL_CN0 = 24.0
        private const val JAMMING = "Jamming & RF Interference"
        private const val SPOOFING = "Spoofing"
        private const val CLOCK = "Receiver Clock"
        private const val SIMULATED_DATA = "The data comes from the simulator or from the predicted orbits: no signal is being received."

        /** Adds the RTL-SDR verdict to the jamming result. It measures the radio band, so it counts in any mode. */
        fun withRfMonitor(findings: List<ThreatFinding>, level: RfLevel, detail: String): List<ThreatFinding> {
            if (level == RfLevel.OFF || level == RfLevel.LEARNING) return findings
            // Figures only when the band is not clean, so a clean verdict never carries stale ones
            val monitor = "RTL-SDR monitor: ${level.label}" + if (level == RfLevel.CLEAN || detail.isEmpty()) "." else " ($detail)."
            return findings.map {
                when {
                    it.title != JAMMING -> it
                    level == RfLevel.INTERFERENCE -> it.copy(status = "INTERFERENCE DETECTED", tone = Tone.ALERT, details = "$monitor ${it.details}")
                    level == RfLevel.ELEVATED && (it.tone == Tone.CLEAR || it.tone == Tone.NOT_CHECKED) ->
                        it.copy(status = "ELEVATED NOISE", tone = Tone.CAUTION, details = "$monitor ${it.details}")
                    else -> it.copy(details = "${it.details} $monitor")
                }
            }
        }

        private fun n1(value: Double) = String.format(Locale.US, "%.1f", value)
        private fun n2(value: Double) = String.format(Locale.US, "%.2f", value)
    }
}
