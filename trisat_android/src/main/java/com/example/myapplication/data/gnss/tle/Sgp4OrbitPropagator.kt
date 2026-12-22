package com.example.myapplication.data.gnss.tle

import com.example.myapplication.data.gnss.model.ConstellationType
import com.example.myapplication.data.gnss.model.SatelliteDetail

/** Predicted sky: which satellites are above the horizon, from their element sets. It is a prediction, not reception. */
object Sgp4OrbitPropagator {
    const val ELEVATION_MASK = 10.0

    /** Satellites above the mask at [utcMillis]. Those without a number (spares) are left out: no receiver tracks them. */
    fun propagateToSkyplot(
        tles: List<TleData>,
        utcMillis: Long,
        observerLat: Double,
        observerLon: Double
    ): List<SatelliteDetail> = tles.mapNotNull { tle ->
        val number = tle.number ?: return@mapNotNull null
        val (constellation, carrierHz) = when (tle.constellation) {
            "GALILEO" -> ConstellationType.GALILEO to 1575.42e6
            "GPS" -> ConstellationType.GPS to 1575.42e6
            "GLONASS" -> ConstellationType.GLONASS to 1602.00e6
            "BEIDOU" -> ConstellationType.BEIDOU to 1561.098e6
            else -> return@mapNotNull null
        }
        val look = tle.orbit?.lookAngles(utcMillis, observerLat, observerLon) ?: return@mapNotNull null
        if (look.elevation < ELEVATION_MASK) return@mapNotNull null
        val inService = constellation != ConstellationType.GALILEO || number !in GnssSatelliteNumbers.galileoOutOfService
        SatelliteDetail(
            svid = number,
            constellation = constellation,
            // Estimate from the elevation alone, for the charts and the threat scenarios: nothing was received
            cn0DbHz = (31.0 + look.elevation / 90.0 * 17.5).toFloat(),
            elevationDegrees = look.elevation.toFloat(),
            azimuthDegrees = look.azimuth.toFloat(),
            carrierFrequencyHz = carrierHz,
            hasCarrierFrequency = true,
            usedInFix = inService && look.elevation > 18.0,
            hasAlmanacData = true,
            hasEphemerisData = true
        )
    }
}
