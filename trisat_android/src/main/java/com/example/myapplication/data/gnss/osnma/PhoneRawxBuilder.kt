package com.example.myapplication.data.gnss.osnma

import kotlin.math.abs

/** The fields of android.location.GnssClock and GnssMeasurement that a pseudorange needs. */
data class PhoneClock(val timeNanos: Long, val fullBiasNanos: Long, val biasNanos: Double)

data class PhoneGalileoMeasurement(
    val svid: Int,
    val state: Int,
    val receivedSvTimeNanos: Long,
    val receivedSvTimeUncertaintyNanos: Long,
    val timeOffsetNanos: Double,
    val cn0DbHz: Double,
    /** Null when the phone does not report it; such measurements are E1. */
    val carrierFrequencyHz: Double?
)

/**
 * Builds Galileo pseudoranges from the phone's raw GNSS measurements, in the form the external receiver delivers
 * them with UBX-RXM-RAWX. Only measurements whose time of week was decoded are used: without it the transmission
 * time is ambiguous.
 */
object PhoneRawxBuilder {
    private const val STATE_TOW_DECODED = 8 // GnssMeasurement.STATE_TOW_DECODED
    private const val STATE_TOW_KNOWN = 16384 // GnssMeasurement.STATE_TOW_KNOWN (API 26)
    private const val WEEK_NANOS = 604_800_000_000_000L
    private const val METRES_PER_NANO = GalileoPvtSolver.SPEED_OF_LIGHT * 1e-9

    fun build(clock: PhoneClock, measurements: List<PhoneGalileoMeasurement>, receivedAtMillis: Long): RawxEpoch {
        // fullBiasNanos is (local clock - GPS time), so this is GPS time since 1980-01-06
        val gpsNanos = clock.timeNanos - clock.fullBiasNanos
        val towNanos = Math.floorMod(gpsNanos, WEEK_NANOS)
        val week = Math.floorDiv(gpsNanos, WEEK_NANOS).toInt()
        val rawx = measurements.mapNotNull { m ->
            val sigId = signalId(m.carrierFrequencyHz) ?: return@mapNotNull null
            if (m.state and (STATE_TOW_DECODED or STATE_TOW_KNOWN) == 0) return@mapNotNull null
            var travelNanos = towNanos - m.receivedSvTimeNanos
            if (travelNanos > WEEK_NANOS / 2) travelNanos -= WEEK_NANOS
            if (travelNanos < -WEEK_NANOS / 2) travelNanos += WEEK_NANOS
            RawxMeasurement(
                gnssId = GalileoPvtSolver.GNSS_ID_GALILEO,
                svId = m.svid,
                sigId = sigId,
                pseudorangeM = (travelNanos - clock.biasNanos + m.timeOffsetNanos) * METRES_PER_NANO,
                cnoDbHz = m.cn0DbHz,
                pseudorangeStdevM = m.receivedSvTimeUncertaintyNanos * METRES_PER_NANO,
                pseudorangeValid = true
            )
        }
        return RawxEpoch((towNanos - clock.biasNanos) * 1e-9, week, rawx, receivedAtMillis)
    }

    /** u-blox signal ID for E1 and E5b; null for E5a, which the solver does not use. */
    private fun signalId(frequencyHz: Double?): Int? = when {
        frequencyHz == null || abs(frequencyHz - 1575.42e6) < 5e6 -> 0
        abs(frequencyHz - 1207.14e6) < 5e6 -> 5
        else -> null
    }
}
