package com.example.myapplication.data.nav

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Great-circle navigation on a sphere of the mean Earth radius: errors well below 0.5 % at these ranges. */
object NavMath {
    const val EARTH_RADIUS_M = 6_371_008.8

    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = rad(lat2 - lat1)
        val dLon = rad(lon2 - lon1)
        val a = sin(dLat / 2).let { it * it } + cos(rad(lat1)) * cos(rad(lat2)) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_RADIUS_M * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /** Initial true course from point 1 to point 2, 0..360°. */
    fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val y = sin(rad(lon2 - lon1)) * cos(rad(lat2))
        val x = cos(rad(lat1)) * sin(rad(lat2)) - sin(rad(lat1)) * cos(rad(lat2)) * cos(rad(lon2 - lon1))
        return normalize360(deg(atan2(y, x)))
    }

    /**
     * Cross-track distance of the current point from the great circle start → end.
     * Positive: right of the course; negative: left.
     */
    fun crossTrackM(startLat: Double, startLon: Double, endLat: Double, endLon: Double, lat: Double, lon: Double): Double {
        val d13 = distanceM(startLat, startLon, lat, lon) / EARTH_RADIUS_M
        val t13 = rad(bearingDeg(startLat, startLon, lat, lon))
        val t12 = rad(bearingDeg(startLat, startLon, endLat, endLon))
        return asin((sin(d13) * sin(t13 - t12)).coerceIn(-1.0, 1.0)) * EARTH_RADIUS_M
    }

    /** Angle above (+) or below (−) the horizontal to a point [heightDiffM] higher, [distanceM] away. */
    fun verticalAngleDeg(distanceM: Double, heightDiffM: Double): Double = deg(atan2(heightDiffM, distanceM))

    fun slantRangeM(distanceM: Double, heightDiffM: Double): Double = hypot(distanceM, heightDiffM)

    fun normalize360(d: Double): Double = ((d % 360.0) + 360.0) % 360.0

    /** −180..180: where the target is relative to where we are going (positive: to the right). */
    fun relativeDeg(targetDeg: Double, referenceDeg: Double): Double {
        val r = normalize360(targetDeg - referenceDeg)
        return if (r > 180.0) r - 360.0 else r
    }

    /** Seconds to cover [distanceM] at [speedMps], null when not moving. */
    fun etaSeconds(distanceM: Double, speedMps: Double): Double? =
        if (speedMps < MIN_MOVING_SPEED_MPS) null else distanceM / speedMps

    /** Below this ground speed the GNSS course is noise. */
    const val MIN_MOVING_SPEED_MPS = 1.0

    fun isMoving(speedMps: Double) = abs(speedMps) >= MIN_MOVING_SPEED_MPS
}

enum class SpeedUnit(val label: String, val perMps: Double) {
    KMH("km/h", 3.6), KT("kt", 1.0 / 0.514444), MPH("mph", 2.236936), MS("m/s", 1.0);

    fun next() = entries[(ordinal + 1) % entries.size]
}

enum class AltitudeUnit(val label: String, val perMeter: Double) {
    M("m", 1.0), FT("ft", 3.280840);

    fun next() = entries[(ordinal + 1) % entries.size]
}

/** Distances follow the speed unit: knots → nautical miles, mph → statute miles, else km. */
object DistanceFormat {
    fun format(meters: Double, speedUnit: SpeedUnit): String = when (speedUnit) {
        SpeedUnit.KT -> if (meters < 1852 * 0.5) "${meters.toInt()} m" else String.format(java.util.Locale.US, "%.1f NM", meters / 1852.0)
        SpeedUnit.MPH -> if (meters < 400) "${(meters * 3.28084).toInt()} ft" else String.format(java.util.Locale.US, "%.1f mi", meters / 1609.344)
        else -> if (meters < 1000) "${meters.toInt()} m" else String.format(java.util.Locale.US, "%.${if (meters < 10_000) 2 else 1}f km", meters / 1000.0)
    }

    fun eta(seconds: Double?): String {
        if (seconds == null || seconds.isNaN() || seconds > 99 * 3600) return "--:--"
        val s = seconds.toLong()
        return if (s >= 3600) String.format(java.util.Locale.US, "%d h %02d min", s / 3600, (s % 3600) / 60)
        else String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60)
    }
}
