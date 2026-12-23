package com.example.myapplication.data.gnss.model

data class GnssMeasurementsData(
    val clockTimeNanos: Long = 0L,
    val clockHardwareClockDiscontinuityCount: Int = 0,
    val fullBiasNanos: Long? = null,
    val biasNanos: Double? = null,
    val biasUncertaintyNanos: Double? = null,
    val driftNanosPerSecond: Double? = null,
    val driftUncertaintyNanosPerSecond: Double? = null,
    /** How the drift compares with the seconds before; null while there is nothing to compare. */
    val driftChange: ClockDriftChange? = null,
    val measurements: List<GnssMeasurementDetail> = emptyList(),
    val isMock: Boolean = false,
    val timestampMillis: Long = System.currentTimeMillis()
) {
    val hardwareClockDiscontinuityCount: Int
        get() = clockHardwareClockDiscontinuityCount

    /** Null when the receiver does not report its gain. */
    val averageAgcDb: Double?
        get() {
            val agcMeasurements = measurements.filter { it.hasAgc }
            return if (agcMeasurements.isNotEmpty()) {
                agcMeasurements.map { it.automaticGainControlLevelDb }.average()
            } else null
        }
}

/** Change of the receiver clock drift against the seconds before; [jumped] when it passed the limit in the last minute. */
data class ClockDriftChange(val nanosPerSecond: Double, val jumped: Boolean)
