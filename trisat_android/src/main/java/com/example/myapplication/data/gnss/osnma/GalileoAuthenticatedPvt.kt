package com.example.myapplication.data.gnss.osnma

import com.example.myapplication.data.gnss.engine.GstTime
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// Galileo position from OSNMA-authenticated navigation data.
// Port of trisat_ios/TRISAT/GalileoAuthenticatedPvt.swift (itself a port of Trisat.Core).
// OSNMA authenticates the navigation data (orbits, clocks, health); the pseudoranges are receiver measurements
// and are not cryptographically protected.

/** One pseudorange. Signal IDs follow u-blox: Galileo 0/1 = E1, 5/6 = E5b. */
data class RawxMeasurement(
    val gnssId: Int,
    val svId: Int,
    val sigId: Int,
    val pseudorangeM: Double,
    val cnoDbHz: Double,
    val pseudorangeStdevM: Double,
    val pseudorangeValid: Boolean
)

/** One measurement epoch. Receiver time is in the GPS time scale (GST week = GPS week - 1024, same second). */
data class RawxEpoch(
    val rcvTowSeconds: Double,
    val week: Int,
    val measurements: List<RawxMeasurement>,
    val receivedAtMillis: Long
)

/** Galileo I/NAV broadcast ephemeris and clock (OS SIS ICD v2.1 words 1..5). Radians, GST seconds of week. */
data class GalileoEphemeris(
    val svid: Int,
    val iodNav: Int,
    val toe: Double,
    val m0: Double,
    val eccentricity: Double,
    val sqrtA: Double,
    val omega0: Double,
    val i0: Double,
    val omega: Double,
    val idot: Double,
    val omegaDot: Double,
    val deltaN: Double,
    val cuc: Double,
    val cus: Double,
    val crc: Double,
    val crs: Double,
    val cic: Double,
    val cis: Double,
    val toc: Double,
    val af0: Double,
    val af1: Double,
    val af2: Double,
    val bgdE1E5bSeconds: Double,
    val isHealthy: Boolean
)

/** Ephemeris whose words 1..5 were covered by a verified OSNMA ADKD=0 tag. */
data class AuthenticatedEphemeris(
    val ephemeris: GalileoEphemeris,
    val authenticatedSubframeGst: Long,
    val authenticatedAtMillis: Long
)

enum class PvtConsistency(val label: String) {
    NOT_TESTABLE("no redundancy to check residuals"),
    PASSED("residual check passed"),
    FAILED("residual check FAILED"),
    /** The residual check passed, but a different set of satellites also passes it with a position far away. */
    AMBIGUOUS("residual check AMBIGUOUS")
}

enum class AuthenticatedPvtMode(val label: String) {
    DUAL_FREQUENCY_IONO_FREE("E1+E5b iono-free"),
    SINGLE_FREQUENCY_E1("E1 single-frequency, no iono model")
}

/** A position used as a starting point and for comparison; height above the WGS-84 ellipsoid. */
data class ReferencePosition(val latitudeDeg: Double, val longitudeDeg: Double, val heightM: Double)

/** Galileo-only position computed exclusively from OSNMA-authenticated navigation data. */
data class AuthenticatedPositionFix(
    val receivedAtMillis: Long,
    val gst: GstTime,
    val latitudeDeg: Double,
    val longitudeDeg: Double,
    val heightM: Double,
    val receiverClockBiasM: Double,
    val usedSvids: List<Int>,
    val mode: AuthenticatedPvtMode,
    val pdop: Double,
    val hdop: Double,
    val vdop: Double,
    val residualRmsM: Double,
    val horizontalOffsetToReceiverM: Double?,
    val verticalOffsetToReceiverM: Double?,
    val excludedSvids: List<Int>,
    val consistency: PvtConsistency,
    /** Needed satellites with weak signals: authenticated data, but the position can be tens of metres off. */
    val approximate: Boolean = false,
    /** Satellites the residual test removed as faulty (a subset of [excludedSvids]). */
    val faultExcludedSvids: List<Int> = emptyList(),
    /**
     * Largest distance from this position to another solution that leaves out as many satellites and also passes the
     * residual test; null when there is none, or when the check could not run.
     */
    val alternativeSeparationM: Double? = null,
    /** C/N0 floor the solver applied to this fix (audit F11). */
    val minCnoDbHz: Int = 0,
    /** Used satellites whose E1 (or, iono-free, E5b) signal was below the strong-signal floor. */
    val weakSvids: List<Int> = emptyList()
)

object UbxRawxParser {
    fun parsePayload(p: ByteArray, receivedAtMillis: Long): RawxEpoch? {
        if (p.size < 16) return null
        val count = u8(p, 11)
        if (p.size < 16 + 32 * count) return null
        val measurements = (0 until count).map { i ->
            val o = 16 + 32 * i
            RawxMeasurement(
                gnssId = u8(p, o + 20),
                svId = u8(p, o + 21),
                sigId = u8(p, o + 22),
                pseudorangeM = readDouble(p, o),
                cnoDbHz = u8(p, o + 26).toDouble(),
                pseudorangeStdevM = 0.01 * 2.0.pow(u8(p, o + 27) and 0x0F),
                pseudorangeValid = u8(p, o + 30) and 0x01 != 0
            )
        }
        return RawxEpoch(readDouble(p, 0), u8(p, 8) or (u8(p, 9) shl 8), measurements, receivedAtMillis)
    }

    private fun u8(p: ByteArray, i: Int) = p[i].toInt() and 0xFF

    private fun readDouble(p: ByteArray, offset: Int): Double {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or u8(p, offset + i).toLong()
        return Double.fromBits(v)
    }
}

object GalileoEphemerisDecoder {
    private const val PI_GAL = 3.1415926535898 // value prescribed by the Galileo OS SIS ICD

    /** [words] are I/NAV words 1..5. Returns null on a wrong word type or when the IODnav of words 1..4 differ. */
    fun decode(svid: Int, words: List<ByteArray>): GalileoEphemeris? {
        if (words.size != 5) return null
        words.forEachIndexed { i, w -> if (w.size < 16 || u(w, 0, 6) != i + 1L) return null }
        val (w1, w2, w3, w4, w5) = words
        val iod = u(w1, 6, 10)
        if (u(w2, 6, 10) != iod || u(w3, 6, 10) != iod || u(w4, 6, 10) != iod) return null
        // Word 4 carries the satellite's own SVID
        val wordSvid = u(w4, 16, 6).toInt()
        if (wordSvid != 0 && wordSvid != svid) return null

        // Word 5: ai0(11) ai1(11) ai2(14) flags(5) BGD E1/E5a(10) BGD E1/E5b(10) E5bHS(2) E1bHS(2) E5bDVS(1) E1bDVS(1)
        val healthy = u(w5, 67, 6) == 0L
        return GalileoEphemeris(
            svid = svid,
            iodNav = iod.toInt(),
            toe = u(w1, 16, 14) * 60.0,
            m0 = s(w1, 30, 32, -31) * PI_GAL,
            eccentricity = u(w1, 62, 32) * 2.0.pow(-33),
            sqrtA = u(w1, 94, 32) * 2.0.pow(-19),
            omega0 = s(w2, 16, 32, -31) * PI_GAL,
            i0 = s(w2, 48, 32, -31) * PI_GAL,
            omega = s(w2, 80, 32, -31) * PI_GAL,
            idot = s(w2, 112, 14, -43) * PI_GAL,
            omegaDot = s(w3, 16, 24, -43) * PI_GAL,
            deltaN = s(w3, 40, 16, -43) * PI_GAL,
            cuc = s(w3, 56, 16, -29),
            cus = s(w3, 72, 16, -29),
            crc = s(w3, 88, 16, -5),
            crs = s(w3, 104, 16, -5),
            cic = s(w4, 22, 16, -29),
            cis = s(w4, 38, 16, -29),
            toc = u(w4, 54, 14) * 60.0,
            af0 = s(w4, 68, 31, -34),
            af1 = s(w4, 99, 21, -46),
            af2 = s(w4, 120, 6, -59),
            bgdE1E5bSeconds = s(w5, 57, 10, -32),
            isHealthy = healthy
        )
    }

    private fun u(data: ByteArray, offset: Int, len: Int): Long = OsnmaBits.read(data, offset, len)

    private fun s(data: ByteArray, offset: Int, len: Int, exponent: Int): Double =
        OsnmaBits.readSigned(data, offset, len) * 2.0.pow(exponent)
}

/** Measurement quality limits. Phones have small antennas and report a coarse time uncertainty. */
enum class PvtProfile(
    /** Signals from this C/N0 are strong: only a position from strong signals is shown as authenticated (green). */
    val strongCnoDbHz: Int,
    val maxPseudorangeSigmaM: Double,
    /** Noise floor (m at zenith) added to the receiver's own pseudorange sigma, scaled with elevation. */
    val elevationNoiseFloorM: Double
) {
    EXTERNAL_RECEIVER(35, 2.0, 0.5),
    PHONE(30, 10.0, 3.0)
}

/**
 * Galileo-only weighted least-squares position that uses ONLY satellites whose ephemeris and clock were
 * authenticated by OSNMA. E1+E5b iono-free with four or more dual-frequency satellites, otherwise E1 with BGD
 * and no ionospheric model.
 */
class GalileoPvtSolver(
    private val profile: PvtProfile = PvtProfile.EXTERNAL_RECEIVER,
    private val minCnoDbHz: Int = profile.strongCnoDbHz,
    /** Used signals below this make the fix approximate: reported per fix as [AuthenticatedPositionFix.weakSvids]. */
    private val strongCnoDbHz: Int = profile.strongCnoDbHz
) {
    sealed interface Result {
        class Fix(val fix: AuthenticatedPositionFix) : Result
        class NoFix(val reason: String) : Result
    }

    private class Observation(val eph: GalileoEphemeris, val range: Double, val sigma: Double)
    private class Sat(val svid: Int, val pos: DoubleArray, val clockM: Double, val range: Double, val sigmaM: Double)
    private class Row(val h: DoubleArray, val v: Double, val sigma: Double, val sat: Sat)

    private class Solution(
        val position: DoubleArray,
        val clockBiasM: Double,
        val used: List<Sat>,
        val covariance: Array<DoubleArray>,
        val normalisedResiduals: List<Double>,
        val residualRmsM: Double
    ) {
        val chiSquare = normalisedResiduals.sumOf { it * it }
        val dof = used.size - 4
    }

    private class NoSolution(val reason: String) : Exception(reason)

    fun solve(
        epoch: RawxEpoch,
        authenticated: Map<Int, AuthenticatedEphemeris>,
        reference: ReferencePosition?
    ): Result = try {
        Result.Fix(solveOrThrow(epoch, authenticated, reference))
    } catch (e: NoSolution) {
        Result.NoFix(e.reason)
    }

    private fun solveOrThrow(
        epoch: RawxEpoch,
        authenticated: Map<Int, AuthenticatedEphemeris>,
        reference: ReferencePosition?
    ): AuthenticatedPositionFix {
        val tRx = epoch.rcvTowSeconds
        val excluded = ArrayList<Int>()

        // 1. E1 / E5b pseudoranges of authenticated, healthy satellites with a current ephemeris
        class Candidate(val eph: GalileoEphemeris, val e1: RawxMeasurement, val e5b: RawxMeasurement?)
        val candidates = ArrayList<Candidate>()
        val bySatellite = epoch.measurements
            .filter { it.gnssId == GNSS_ID_GALILEO && it.pseudorangeValid && it.pseudorangeM > 1e7 && it.pseudorangeM < 4e7 }
            .groupBy { it.svId }
        for ((svid, group) in bySatellite.toSortedMap()) {
            val eph = authenticated[svid]?.ephemeris ?: continue
            if (!eph.isHealthy || abs(wrapWeek(tRx - eph.toe)) > MAX_EPHEMERIS_AGE_SECONDS) continue
            val e1 = group.firstOrNull { (it.sigId == 0 || it.sigId == 1) && it.cnoDbHz >= minCnoDbHz }
            val e5b = group.firstOrNull { (it.sigId == 5 || it.sigId == 6) && it.cnoDbHz >= minCnoDbHz }
            if (e1 == null) excluded.add(svid) // authenticated, but too weak to trust its range
            else candidates.add(Candidate(eph, e1, e5b))
        }

        var mode = if (candidates.count { it.e5b != null } >= 4) {
            AuthenticatedPvtMode.DUAL_FREQUENCY_IONO_FREE
        } else {
            AuthenticatedPvtMode.SINGLE_FREQUENCY_E1
        }
        var obs = if (mode == AuthenticatedPvtMode.DUAL_FREQUENCY_IONO_FREE) {
            val g1 = FREQ_E1 * FREQ_E1
            val g2 = FREQ_E5B * FREQ_E5B
            val k1 = g1 / (g1 - g2)
            val k2 = g2 / (g1 - g2)
            candidates.mapNotNull { c ->
                c.e5b?.let { e5b ->
                    Observation(
                        c.eph,
                        k1 * c.e1.pseudorangeM - k2 * e5b.pseudorangeM,
                        sqrt((k1 * c.e1.pseudorangeStdevM).pow(2) + (k2 * e5b.pseudorangeStdevM).pow(2))
                    )
                }
            }
        } else {
            candidates.map { Observation(it.eph, it.e1.pseudorangeM, it.e1.pseudorangeStdevM) }
        }
        // Audit F27: when too few iono-free combinations are good enough but E1 alone has four, use E1 (the fix's mode
        // then says it has no ionospheric correction) instead of returning no fix.
        if (mode == AuthenticatedPvtMode.DUAL_FREQUENCY_IONO_FREE && obs.count { it.sigma <= profile.maxPseudorangeSigmaM } < 4) {
            val e1Only = candidates.map { Observation(it.eph, it.e1.pseudorangeM, it.e1.pseudorangeStdevM) }
            if (e1Only.count { it.sigma <= profile.maxPseudorangeSigmaM } >= 4) {
                mode = AuthenticatedPvtMode.SINGLE_FREQUENCY_E1
                obs = e1Only
            }
        }
        if (obs.size < 4) {
            throw NoSolution(
                if (excluded.isEmpty()) {
                    "${obs.size} authenticated Galileo satellite(s) with pseudoranges (4 needed)"
                } else {
                    "${obs.size} authenticated Galileo satellite(s) with strong enough signals " +
                        "(4 needed; weak, below $minCnoDbHz dB-Hz: ${formatSvids(excluded)})"
                }
            )
        }

        // 2. Drop measurements the receiver itself rates as poor
        val (good, poor) = obs.partition { it.sigma <= profile.maxPseudorangeSigmaM }
        excluded.addAll(poor.map { it.eph.svid })
        obs = good
        if (obs.size < 4) {
            throw NoSolution("only ${obs.size} authenticated satellite(s) with good-quality pseudoranges (weak: ${formatSvids(excluded)})")
        }

        // 3. Satellite positions at transmission time
        var sats = obs.map { o ->
            var tTx = tRx - o.range / SPEED_OF_LIGHT
            tTx -= satelliteClock(o.eph, tTx, mode)
            val (pos, relativistic) = satellitePosition(o.eph, tTx)
            Sat(o.eph.svid, pos, (satelliteClock(o.eph, tTx, mode) + relativistic) * SPEED_OF_LIGHT, o.range, o.sigma)
        }

        // 4. Weighted least squares with fault detection and exclusion
        val start = reference?.let { Geodesy.llhToEcef(it.latitudeDeg, it.longitudeDeg, it.heightM) } ?: DoubleArray(3)
        val allSats = sats
        val faultExcluded = ArrayList<Int>()
        var sol = solveWls(sats, start)
        while (sol.dof >= 2 && sol.chiSquare > chiSquareThreshold(sol.dof)) {
            // Exclude the satellite with the largest normalised residual and solve again
            val worst = sol.used[sol.normalisedResiduals.indices.maxByOrNull { sol.normalisedResiduals[it] } ?: 0].svid
            excluded.add(worst)
            faultExcluded.add(worst)
            sats = sats.filter { it.svid != worst }
            sol = solveWls(sats, start)
        }

        var consistency = when {
            sol.dof < 1 -> PvtConsistency.NOT_TESTABLE
            sol.chiSquare <= chiSquareThreshold(sol.dof) -> PvtConsistency.PASSED
            else -> PvtConsistency.FAILED
        }

        // 5. Exclusion ambiguity. Removing the satellite with the largest residual can remove a healthy one and keep
        //    the faulty one. If another set that leaves out as many satellites also passes the test with a position
        //    far from this one, the data cannot tell which satellite was wrong.
        var separation: Double? = null
        if (consistency == PvtConsistency.PASSED && faultExcluded.isNotEmpty()) {
            if (faultExcluded.size > MAX_CHECKED_EXCLUSIONS) {
                consistency = PvtConsistency.AMBIGUOUS
            } else {
                separation = alternativeSeparationM(allSats, faultExcluded.toSet(), sol.position, start)
                if (separation != null && separation > AMBIGUITY_SEPARATION_M) consistency = PvtConsistency.AMBIGUOUS
            }
        }
        val llh = Geodesy.ecefToLlh(sol.position)
        val (pdop, hdop, vdop) = dops(sol.used, sol.position, llh)
        val offset = reference?.let {
            Geodesy.ecefToEnu(Geodesy.llhToEcef(it.latitudeDeg, it.longitudeDeg, it.heightM), sol.position, llh[0], llh[1])
        }
        // A used signal below the strong floor makes the fix approximate, whatever floor was selected (audit F11)
        val weakSvids = sol.used.map { it.svid }.filter { svid ->
            candidates.firstOrNull { it.eph.svid == svid }?.let { c ->
                val e5bCno = if (mode == AuthenticatedPvtMode.DUAL_FREQUENCY_IONO_FREE) c.e5b?.cnoDbHz else null
                minOf(c.e1.cnoDbHz, e5bCno ?: c.e1.cnoDbHz) < strongCnoDbHz
            } ?: false
        }.sorted()
        return AuthenticatedPositionFix(
            receivedAtMillis = epoch.receivedAtMillis,
            gst = GstTime(epoch.week - GPS_TO_GST_WEEKS, floor(tRx).toInt()),
            latitudeDeg = Math.toDegrees(llh[0]),
            longitudeDeg = Math.toDegrees(llh[1]),
            heightM = llh[2],
            receiverClockBiasM = sol.clockBiasM,
            usedSvids = sol.used.map { it.svid }.sorted(),
            mode = mode,
            minCnoDbHz = minCnoDbHz,
            weakSvids = weakSvids,
            approximate = weakSvids.isNotEmpty(),
            pdop = pdop,
            hdop = hdop,
            vdop = vdop,
            residualRmsM = sol.residualRmsM,
            horizontalOffsetToReceiverM = offset?.let { sqrt(it[0] * it[0] + it[1] * it[1]) },
            verticalOffsetToReceiverM = offset?.get(2),
            excludedSvids = excluded.sorted(),
            consistency = consistency,
            faultExcludedSvids = faultExcluded.sorted(),
            alternativeSeparationM = separation
        )
    }

    /**
     * Largest distance from [chosen] to a solution that leaves out the same number of satellites as [dropped], but
     * not the same ones, and passes the residual test; null when no such solution exists.
     */
    private fun alternativeSeparationM(all: List<Sat>, dropped: Set<Int>, chosen: DoubleArray, start: DoubleArray): Double? {
        var largest: Double? = null
        for (drop in combinations(all.map { it.svid }, dropped.size)) {
            if (drop.toSet() == dropped) continue
            val alt = try {
                solveWls(all.filter { it.svid !in drop }, start)
            } catch (e: NoSolution) {
                continue
            }
            if (alt.dof < 1 || alt.chiSquare > chiSquareThreshold(alt.dof)) continue
            val d = distance(alt.position, chosen)
            if (largest == null || d > largest) largest = d
        }
        return largest
    }

    private fun solveWls(sats: List<Sat>, start: DoubleArray): Solution {
        val x = start.copyOf()
        var clock = 0.0
        var rows = emptyList<Row>()
        var covariance = emptyArray<DoubleArray>()
        for (iteration in 0 until 15) {
            val llh = if (norm(x) > 6.0e6) Geodesy.ecefToLlh(x) else null
            rows = sats.mapNotNull { s ->
                val p = rotateEarth(s.pos, distance(s.pos, x))
                val rho = distance(p, x)
                var tropo = 0.0
                var sinEl = 1.0
                if (llh != null) {
                    val el = Geodesy.elevation(x, p, llh[0], llh[1])
                    if (iteration >= 2 && el < Math.toRadians(ELEVATION_MASK_DEG)) return@mapNotNull null
                    tropo = troposphere(el, llh[2])
                    sinEl = max(sin(el), 0.1)
                }
                Row(
                    h = doubleArrayOf((x[0] - p[0]) / rho, (x[1] - p[1]) / rho, (x[2] - p[2]) / rho, 1.0),
                    v = s.range - (rho + clock - s.clockM + tropo),
                    sigma = sqrt(s.sigmaM * s.sigmaM + (profile.elevationNoiseFloorM / sinEl).pow(2)),
                    sat = s
                )
            }
            if (rows.size < 4) {
                throw NoSolution("${rows.size} usable authenticated satellite(s) above the ${ELEVATION_MASK_DEG.toInt()}° mask (4 needed)")
            }
            covariance = inverseNormal(rows) { 1.0 / (it.sigma * it.sigma) } ?: throw NoSolution("singular geometry")
            val y = DoubleArray(4) { i -> rows.sumOf { it.h[i] * it.v / (it.sigma * it.sigma) } }
            val dx = DoubleArray(4) { i -> (0 until 4).sumOf { j -> covariance[i][j] * y[j] } }
            for (i in 0 until 3) x[i] += dx[i]
            clock += dx[3]
            if (iteration >= 3 && sqrt(dx[0] * dx[0] + dx[1] * dx[1] + dx[2] * dx[2]) < 1e-3) break
        }

        val llh = Geodesy.ecefToLlh(x)
        val residuals = rows.map { row ->
            val p = rotateEarth(row.sat.pos, distance(row.sat.pos, x))
            val el = Geodesy.elevation(x, p, llh[0], llh[1])
            row.sat.range - (distance(p, x) + clock - row.sat.clockM + troposphere(el, llh[2]))
        }
        if (residuals.any { !it.isFinite() }) throw NoSolution("the solution did not converge")
        return Solution(
            position = x,
            clockBiasM = clock,
            used = rows.map { it.sat },
            covariance = covariance,
            normalisedResiduals = residuals.mapIndexed { i, r -> abs(r) / rows[i].sigma },
            residualRmsM = sqrt(residuals.sumOf { it * it } / residuals.size)
        )
    }

    /** Geometric PDOP, HDOP and VDOP (unit weights). */
    private fun dops(used: List<Sat>, x: DoubleArray, llh: DoubleArray): Triple<Double, Double, Double> {
        val rows = used.map { s ->
            val p = rotateEarth(s.pos, distance(s.pos, x))
            val rho = distance(p, x)
            Row(doubleArrayOf((x[0] - p[0]) / rho, (x[1] - p[1]) / rho, (x[2] - p[2]) / rho, 1.0), 0.0, 1.0, s)
        }
        val q = inverseNormal(rows) { 1.0 } ?: return Triple(0.0, 0.0, 0.0)
        val r = Geodesy.enuRotation(llh[0], llh[1])
        fun variance(axis: Int): Double {
            var sum = 0.0
            for (k in 0 until 3) for (l in 0 until 3) sum += r[axis][k] * q[k][l] * r[axis][l]
            return max(0.0, sum)
        }
        val horizontal = variance(0) + variance(1)
        val vertical = variance(2)
        return Triple(sqrt(horizontal + vertical), sqrt(horizontal), sqrt(vertical))
    }

    companion object {
        const val SPEED_OF_LIGHT = 299_792_458.0
        const val GNSS_ID_GALILEO = 2
        private const val MU = 3.986004418e14
        private const val OMEGA_EARTH = 7.2921151467e-5
        private const val RELATIVISTIC_F = -4.442807309e-10
        private const val FREQ_E1 = 1575.42e6
        private const val FREQ_E5B = 1207.14e6
        internal const val MAX_EPHEMERIS_AGE_SECONDS = 4.0 * 3600
        private const val GPS_TO_GST_WEEKS = 1024
        private const val ELEVATION_MASK_DEG = 10.0

        /**
         * Two solutions that both pass the residual test but lie further apart than this (3D) make the exclusion
         * ambiguous. A screening value, not a validated error bound.
         */
        const val AMBIGUITY_SEPARATION_M = 50.0

        /** Above this many excluded satellites the alternatives are not searched and the fix is marked ambiguous. */
        const val MAX_CHECKED_EXCLUSIONS = 2

        private fun <T> combinations(items: List<T>, k: Int): List<List<T>> =
            if (k == 0) listOf(emptyList())
            else items.indices.flatMap { i -> combinations(items.drop(i + 1), k - 1).map { listOf(items[i]) + it } }

        /** Chi-square threshold for a false-alarm probability of 0.1 %. */
        private fun chiSquareThreshold(dof: Int): Double =
            doubleArrayOf(0.0, 10.83, 13.82, 16.27, 18.47, 20.52, 22.46, 24.32, 26.12)
                .getOrElse(dof) { dof + 3.09 * sqrt(2.0 * dof) + 3 }

        fun formatSvids(svids: List<Int>): String =
            if (svids.isEmpty()) "none" else svids.sorted().joinToString(",") { String.format(Locale.US, "E%02d", it) }

        /** Satellite clock offset (s) without the relativistic term; E1-only users subtract BGD(E1,E5b). */
        internal fun satelliteClock(eph: GalileoEphemeris, t: Double, mode: AuthenticatedPvtMode): Double {
            val dt = wrapWeek(t - eph.toc)
            val clock = eph.af0 + eph.af1 * dt + eph.af2 * dt * dt
            return if (mode == AuthenticatedPvtMode.SINGLE_FREQUENCY_E1) clock - eph.bgdE1E5bSeconds else clock
        }

        /** ECEF position (m) at GST time of week [t], and the relativistic clock term (s). */
        internal fun satellitePosition(eph: GalileoEphemeris, t: Double): Pair<DoubleArray, Double> {
            val a = eph.sqrtA * eph.sqrtA
            val tk = wrapWeek(t - eph.toe)
            val m = eph.m0 + (sqrt(MU / (a * a * a)) + eph.deltaN) * tk
            val e = eph.eccentricity
            var ek = m
            for (i in 0 until 30) {
                val next = m + e * sin(ek)
                val done = abs(next - ek) < 1e-14
                ek = next
                if (done) break
            }
            val sinE = sin(ek)
            val cosE = cos(ek)
            val phi = atan2(sqrt(1 - e * e) * sinE, cosE - e) + eph.omega
            val sin2 = sin(2 * phi)
            val cos2 = cos(2 * phi)
            val u = phi + eph.cus * sin2 + eph.cuc * cos2
            val r = a * (1 - e * cosE) + eph.crs * sin2 + eph.crc * cos2
            val inc = eph.i0 + eph.cis * sin2 + eph.cic * cos2 + eph.idot * tk
            val xp = r * cos(u)
            val yp = r * sin(u)
            val omega = eph.omega0 + (eph.omegaDot - OMEGA_EARTH) * tk - OMEGA_EARTH * eph.toe
            return doubleArrayOf(
                xp * cos(omega) - yp * cos(inc) * sin(omega),
                xp * sin(omega) + yp * cos(inc) * cos(omega),
                yp * sin(inc)
            ) to RELATIVISTIC_F * e * eph.sqrtA * sinE
        }

        internal fun wrapWeek(dt: Double): Double = when {
            dt > 302_400 -> dt - 604_800
            dt < -302_400 -> dt + 604_800
            else -> dt
        }

        /** Standard-atmosphere zenith delay with a simple elevation mapping (metres). */
        internal fun troposphere(elevationRad: Double, heightM: Double): Double {
            val s = sin(if (elevationRad <= 0) 0.05 else elevationRad)
            return 2.3 * exp(-0.116e-3 * heightM.coerceIn(-500.0, 9000.0)) * 1.001 / sqrt(0.002001 + s * s)
        }

        /** Rotates a satellite position by the Earth's rotation during the signal's travel over [rangeM]. */
        internal fun rotateEarth(p: DoubleArray, rangeM: Double): DoubleArray {
            val angle = OMEGA_EARTH * rangeM / SPEED_OF_LIGHT
            return doubleArrayOf(cos(angle) * p[0] + sin(angle) * p[1], -sin(angle) * p[0] + cos(angle) * p[1], p[2])
        }

        internal fun distance(a: DoubleArray, b: DoubleArray): Double =
            sqrt((a[0] - b[0]).pow(2) + (a[1] - b[1]).pow(2) + (a[2] - b[2]).pow(2))

        private fun norm(a: DoubleArray): Double = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])

        /** (H' W H)^-1, or null when the geometry is singular. */
        private fun inverseNormal(rows: List<Row>, weight: (Row) -> Double): Array<DoubleArray>? {
            val m = Array(4) { i ->
                DoubleArray(8) { j ->
                    if (j < 4) rows.sumOf { it.h[i] * weight(it) * it.h[j] } else if (j - 4 == i) 1.0 else 0.0
                }
            }
            for (col in 0 until 4) {
                val pivot = (col until 4).maxByOrNull { abs(m[it][col]) } ?: col
                if (!(abs(m[pivot][col]) >= 1e-12)) return null
                val tmp = m[col]
                m[col] = m[pivot]
                m[pivot] = tmp
                val d = m[col][col]
                for (j in 0 until 8) m[col][j] /= d
                for (r in 0 until 4) {
                    if (r == col) continue
                    val f = m[r][col]
                    for (j in 0 until 8) m[r][j] -= f * m[col][j]
                }
            }
            return Array(4) { m[it].copyOfRange(4, 8) }
        }
    }
}

/**
 * Position from strong signals when there is a good one. Otherwise it also uses weak signals down to [minCnoDbHz],
 * with the quality limits of a phone antenna, and marks the position as approximate.
 */
class WeakSignalPvtSolver(profile: PvtProfile, minCnoDbHz: Int) {
    private val strong = GalileoPvtSolver(profile, maxOf(minCnoDbHz, profile.strongCnoDbHz))
    private val weak = if (minCnoDbHz < profile.strongCnoDbHz) {
        GalileoPvtSolver(PvtProfile.PHONE, minCnoDbHz, strongCnoDbHz = profile.strongCnoDbHz)
    } else null

    fun solve(
        epoch: RawxEpoch, authenticated: Map<Int, AuthenticatedEphemeris>, reference: ReferencePosition?
    ): GalileoPvtSolver.Result {
        val first = strong.solve(epoch, authenticated, reference)
        if (first is GalileoPvtSolver.Result.Fix && first.fix.pdop <= PositionTrust.MAX_PDOP &&
            first.fix.consistency != PvtConsistency.FAILED && first.fix.consistency != PvtConsistency.AMBIGUOUS
        ) return first
        val second = weak?.solve(epoch, authenticated, reference)
        val fixes = listOfNotNull(
            (first as? GalileoPvtSolver.Result.Fix)?.fix,
            (second as? GalileoPvtSolver.Result.Fix)?.fix?.copy(approximate = true)
        )
        if (fixes.isEmpty()) return second ?: first
        val best = fixes.filter { it.pdop <= MAX_USABLE_PDOP }
            .minWithOrNull(compareBy({ it.consistency == PvtConsistency.FAILED }, { it.consistency == PvtConsistency.AMBIGUOUS }, { it.pdop }))
            ?: return GalileoPvtSolver.Result.NoFix("the satellites are too close together in the sky (PDOP above ${MAX_USABLE_PDOP.toInt()})")
        return GalileoPvtSolver.Result.Fix(best)
    }

    companion object {
        /** Beyond this geometric PDOP the position can be kilometres off, so it is not shown. Same value on iOS/macOS and Windows/Linux. */
        const val MAX_USABLE_PDOP = 20.0
    }
}

/** WGS-84 conversions. */
object Geodesy {
    private const val A = 6_378_137.0
    private const val F = 1 / 298.257223563
    private const val E2 = F * (2 - F)

    fun llhToEcef(latDeg: Double, lonDeg: Double, h: Double): DoubleArray {
        val lat = Math.toRadians(latDeg)
        val lon = Math.toRadians(lonDeg)
        val n = A / sqrt(1 - E2 * sin(lat) * sin(lat))
        return doubleArrayOf((n + h) * cos(lat) * cos(lon), (n + h) * cos(lat) * sin(lon), (n * (1 - E2) + h) * sin(lat))
    }

    /** Latitude and longitude in radians, ellipsoidal height in metres. */
    fun ecefToLlh(x: DoubleArray): DoubleArray {
        val p = sqrt(x[0] * x[0] + x[1] * x[1])
        var lat = atan2(x[2], p * (1 - E2))
        var h = 0.0
        repeat(10) {
            val n = A / sqrt(1 - E2 * sin(lat) * sin(lat))
            h = p / cos(lat) - n
            lat = atan2(x[2], p * (1 - E2 * n / (n + h)))
        }
        return doubleArrayOf(lat, atan2(x[1], x[0]), h)
    }

    fun enuRotation(lat: Double, lon: Double): Array<DoubleArray> {
        val sl = sin(lat)
        val cl = cos(lat)
        val so = sin(lon)
        val co = cos(lon)
        return arrayOf(
            doubleArrayOf(-so, co, 0.0),
            doubleArrayOf(-sl * co, -sl * so, cl),
            doubleArrayOf(cl * co, cl * so, sl)
        )
    }

    /** East-North-Up vector (m) from [origin] to [target]; latitude and longitude in radians. */
    fun ecefToEnu(origin: DoubleArray, target: DoubleArray, lat: Double, lon: Double): DoubleArray {
        val r = enuRotation(lat, lon)
        return DoubleArray(3) { i -> (0 until 3).sumOf { r[i][it] * (target[it] - origin[it]) } }
    }

    fun elevation(receiver: DoubleArray, satellite: DoubleArray, lat: Double, lon: Double): Double {
        val enu = ecefToEnu(receiver, satellite, lat, lon)
        return atan2(enu[2], sqrt(enu[0] * enu[0] + enu[1] * enu[1]))
    }
}
