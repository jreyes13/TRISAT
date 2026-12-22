package com.example.myapplication.data.gnss.tle

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * SGP4 for GNSS orbits: the deep-space branch (SDP4) of Vallado's "Revisiting Spacetrack Report #3" (2006), with WGS-72
 * constants, ported from satellite.js 5.0.0 (MIT licence, (c) 2013 Shashwat Kandadai and UCSC).
 *
 * Every navigation satellite is far above the 225-minute limit of the near-Earth model, so only the deep-space model is
 * here: Sun and Moon, and the one-day resonance of geosynchronous BeiDou satellites. Element sets of other orbits (period
 * under 225 minutes, or eccentricity of 0.5 or more, where the half-day resonance applies) are refused, not approximated.
 *
 * The same code exists in Swift (`Sgp4OrbitPropagator.swift`) and C# (`Sgp4DeepSpace.cs`); `testdata/tle` checks the three.
 */
class Sgp4DeepSpace private constructor(
    val catalogNumber: Int, val epochMillis: Double, private val bstar: Double,
    i: Double, node: Double, ecc: Double, w: Double, m: Double, private val n0: Double, ao: Double
) {
    class Look(val azimuth: Double, val elevation: Double)

    /** Sun or Moon: long-period coefficients and secular rates (`dscom`, `dsinit`). */
    private class ThirdBody(
        cosG: Double, sinG: Double, cosI: Double, sinI: Double, cosH: Double, sinH: Double, strength: Double,
        private val ze: Double, private val zn: Double, private val meanAnomaly: Double,
        e: Double, inclination: Double, argPerigee: Double, meanMotion: Double
    ) {
        private val e2: Double
        private val e3: Double
        private val i2: Double
        private val i3: Double
        private val l2: Double
        private val l3: Double
        private val l4: Double
        private val gh2: Double
        private val gh3: Double
        private val gh4: Double
        private val h2: Double
        private val h3: Double
        val dedt: Double
        val didt: Double
        val dmdt: Double
        val dgh: Double
        val dh: Double

        init {
            val sinim = sin(inclination)
            val cosim = cos(inclination)
            val sinomm = sin(argPerigee)
            val cosomm = cos(argPerigee)
            val emsq = e * e
            val betasq = 1 - emsq
            val a1 = cosG * cosH + sinG * cosI * sinH
            val a3 = -sinG * cosH + cosG * cosI * sinH
            val a7 = -cosG * sinH + sinG * cosI * cosH
            val a8 = sinG * sinI
            val a9 = sinG * sinH + cosG * cosI * cosH
            val a10 = cosG * sinI
            val a2 = cosim * a7 + sinim * a8
            val a4 = cosim * a9 + sinim * a10
            val a5 = -sinim * a7 + cosim * a8
            val a6 = -sinim * a9 + cosim * a10
            val x1 = a1 * cosomm + a2 * sinomm
            val x2 = a3 * cosomm + a4 * sinomm
            val x3 = -a1 * sinomm + a2 * cosomm
            val x4 = -a3 * sinomm + a4 * cosomm
            val x5 = a5 * sinomm
            val x6 = a6 * sinomm
            val x7 = a5 * cosomm
            val x8 = a6 * cosomm
            val z31 = 12 * x1 * x1 - 3 * x3 * x3
            val z32 = 24 * x1 * x2 - 6 * x3 * x4
            val z33 = 12 * x2 * x2 - 3 * x4 * x4
            var z1 = 3 * (a1 * a1 + a2 * a2) + z31 * emsq
            var z2 = 6 * (a1 * a3 + a2 * a4) + z32 * emsq
            var z3 = 3 * (a3 * a3 + a4 * a4) + z33 * emsq
            val z11 = -6 * a1 * a5 + emsq * (-24 * x1 * x7 - 6 * x3 * x5)
            val z12a = -6 * (a1 * a6 + a3 * a5)
            val z12 = z12a + emsq * (-24 * (x2 * x7 + x1 * x8) - 6 * (x3 * x6 + x4 * x5))
            val z13 = -6 * a3 * a6 + emsq * (-24 * x2 * x8 - 6 * x4 * x6)
            val z21 = 6 * a2 * a5 + emsq * (24 * x1 * x5 - 6 * x3 * x7)
            val z22a = 6 * (a4 * a5 + a2 * a6)
            val z22 = z22a + emsq * (24 * (x2 * x5 + x1 * x6) - 6 * (x4 * x7 + x3 * x8))
            val z23 = 6 * a4 * a6 + emsq * (24 * x2 * x6 - 6 * x4 * x8)
            z1 = z1 + z1 + betasq * z31
            z2 = z2 + z2 + betasq * z32
            z3 = z3 + z3 + betasq * z33
            val s3 = strength / meanMotion
            val s2 = -0.5 * s3 / betasq.squareRoot()
            val s4 = s3 * betasq.squareRoot()
            val s1 = -15 * e * s4
            val s5 = x1 * x3 + x2 * x4
            val s6 = x2 * x3 + x1 * x4
            val s7 = x2 * x4 - x1 * x3

            e2 = 2 * s1 * s6
            e3 = 2 * s1 * s7
            i2 = 2 * s2 * z12
            i3 = 2 * s2 * (z13 - z11)
            l2 = -2 * s3 * z2
            l3 = -2 * s3 * (z3 - z1)
            l4 = -2 * s3 * (-21 - 9 * emsq) * ze
            gh2 = 2 * s4 * z32
            gh3 = 2 * s4 * (z33 - z31)
            gh4 = -18 * s4 * ze
            h2 = -2 * s2 * z22
            h3 = -2 * s2 * (z23 - z21)
            dedt = s1 * zn * s5
            didt = s2 * zn * (z11 + z13)
            dmdt = -zn * s3 * (z1 + z3 - 14 - 6 * emsq)
            dgh = s4 * zn * (z31 + z33 - 6)
            // The node rate has no meaning within 3 degrees of the equator
            val nearEquator = inclination < 5.2359877e-2 || inclination > Math.PI - 5.2359877e-2
            dh = if (nearEquator) 0.0 else -zn * s2 * (z21 + z23) / sinim
        }

        /** Long-period changes at `t` minutes: eccentricity, inclination, mean anomaly, perigee and node. */
        fun periodics(t: Double): DoubleArray {
            val zm = meanAnomaly + zn * t
            val zf = zm + 2 * ze * sin(zm)
            val sinzf = sin(zf)
            val f2 = 0.5 * sinzf * sinzf - 0.25
            val f3 = -0.5 * sinzf * cos(zf)
            return doubleArrayOf(
                e2 * f2 + e3 * f3, i2 * f2 + i3 * f3, l2 * f2 + l3 * f3 + l4 * sinzf,
                gh2 * f2 + gh3 * f3 + gh4 * sinzf, h2 * f2 + h3 * f3
            )
        }
    }

    /** One-day resonance of geosynchronous orbits. */
    private class Resonance(val del1: Double, val del2: Double, val del3: Double, val xlamo: Double, val xfact: Double)

    private val e0 = ecc
    private val i0 = i
    private val node0 = node
    private val argp0 = w
    private val m0 = m
    private val mdot: Double
    private val argpdot: Double
    private val nodedot: Double
    private val nodecf: Double
    private val cc1: Double
    private val cc4: Double
    private val t2cof: Double
    private val gsto: Double
    private val dedt: Double
    private val didt: Double
    private val dmdt: Double
    private val dnodt: Double
    private val domdt: Double
    private val sun: ThirdBody
    private val moon: ThirdBody
    private val resonance: Resonance?

    init {
        val n = n0
        val eccsq = ecc * ecc
        val omeosq = 1 - eccsq
        val rteosq = omeosq.squareRoot()
        val cosio = cos(i)
        val sinio = sin(i)
        val cosio2 = cosio * cosio
        val cosio4 = cosio2 * cosio2

        // Secular rates and drag (`sgp4init`)
        val con41 = 3 * cosio2 - 1
        val con42 = 1 - 5 * cosio2
        val x1mth2 = 1 - cosio2
        val po = ao * omeosq
        val pinvsq = 1 / (po * po)
        val q = (120.0 - 78.0) / EARTH_RADIUS
        val tsi = 1 / (ao - (78 / EARTH_RADIUS + 1))
        val eta = ao * ecc * tsi
        val etasq = eta * eta
        val eeta = ecc * eta
        val psisq = abs(1 - etasq)
        val coef = q * q * q * q * pow(tsi, 4)
        val coef1 = coef / pow(psisq, 3.5)
        val cc2a = ao * (1 + 1.5 * etasq + eeta * (4 + etasq))
        val cc2b = 0.375 * J2 * tsi / psisq * con41 * (8 + 3 * etasq * (8 + etasq))
        cc1 = bstar * coef1 * n * (cc2a + cc2b)
        val cc4a = eta * (2 + 0.5 * etasq) + ecc * (0.5 + 2 * etasq)
        val cc4b = -3 * con41 * (1 - 2 * eeta + etasq * (1.5 - 0.5 * eeta))
        val cc4c = 0.75 * x1mth2 * (2 * etasq - eeta * (1 + etasq)) * cos(2 * w)
        cc4 = 2 * n * coef1 * ao * omeosq * (cc4a - J2 * tsi / (ao * psisq) * (cc4b + cc4c))
        t2cof = 1.5 * cc1
        val temp1 = 1.5 * J2 * pinvsq * n
        val temp2 = 0.5 * temp1 * J2 * pinvsq
        val temp3 = -0.46875 * J4 * pinvsq * pinvsq * n
        mdot = n + 0.5 * temp1 * rteosq * con41 + 0.0625 * temp2 * rteosq * (13 - 78 * cosio2 + 137 * cosio4)
        val argpdotA = -0.5 * temp1 * con42 + 0.0625 * temp2 * (7 - 114 * cosio2 + 395 * cosio4)
        argpdot = argpdotA + temp3 * (3 - 36 * cosio2 + 49 * cosio4)
        val xhdot1 = -temp1 * cosio
        nodedot = xhdot1 + (0.5 * temp2 * (4 - 19 * cosio2) + 2 * temp3 * (3 - 7 * cosio2)) * cosio
        nodecf = 3.5 * omeosq * xhdot1 * cc1
        gsto = siderealTime(epochMillis)

        // Sun and Moon at the epoch (`dscom`)
        val days = epochMillis / 86400000.0 + 25567.5 // from 1900 January 0.5
        val cnod = cos(node)
        val snod = sin(node)
        val xnodce = (4.5236020 - 9.2422029e-4 * days) % TWO_PI
        val stem = sin(xnodce)
        val ctem = cos(xnodce)
        val zcosil = 0.91375164 - 0.03568096 * ctem
        val zsinil = (1 - zcosil * zcosil).squareRoot()
        val zsinhl = 0.089683511 * stem / zsinil
        val zcoshl = (1 - zsinhl * zsinhl).squareRoot()
        val gam = 5.8351514 + 0.0019443680 * days
        val zx = atan2(0.39785416 * stem / zsinil, zcoshl * ctem + 0.91744867 * zsinhl * stem) + gam - xnodce
        sun = ThirdBody(
            0.1945905, -0.98088458, 0.91744867, 0.39785416, cnod, snod, 2.9864797e-6, 0.01675, 1.19459e-5,
            (6.2565837 + 0.017201977 * days) % TWO_PI, ecc, i, w, n
        )
        moon = ThirdBody(
            cos(zx), sin(zx), zcosil, zsinil, zcoshl * cnod + zsinhl * snod, snod * zcoshl - cnod * zsinhl,
            4.7968065e-7, 0.05490, 1.5835218e-4, (4.7199672 + (0.22997150 * days - gam)) % TWO_PI, ecc, i, w, n
        )
        dedt = sun.dedt + moon.dedt
        didt = sun.didt + moon.didt
        dmdt = sun.dmdt + moon.dmdt
        dnodt = sun.dh + moon.dh
        domdt = sun.dgh - cosio * sun.dh + moon.dgh - cosio * moon.dh

        // One-day resonance (`dsinit`)
        resonance = if (n > 0.0034906585 && n < 0.0052359877) {
            val aonv = pow(n / XKE, X2O3)
            val c1 = 1 + cosio
            val g200 = 1 + eccsq * (-2.5 + 0.8125 * eccsq)
            val g310 = 1 + 2 * eccsq
            val g300 = 1 + eccsq * (-6 + 6.60937 * eccsq)
            val f220 = 0.75 * c1 * c1
            val f311 = 0.9375 * sinio * sinio * (1 + 3 * cosio) - 0.75 * c1
            val f330 = 1.875 * c1 * c1 * c1
            val base = 3 * n * n * aonv * aonv
            Resonance(
                base * f311 * g310 * 2.1460748e-6 * aonv, 2 * base * f220 * g200 * 1.7891679e-6,
                3 * base * f330 * g300 * 2.2123015e-7 * aonv, (m + node + w - gsto) % TWO_PI,
                mdot + argpdot + nodedot + dmdt + domdt + dnodt - (n + EARTH_RATE)
            )
        } else null
    }

    /** Position in kilometres in TEME (true equator, mean equinox), or null when the elements no longer describe an orbit. */
    fun position(utcMillis: Long): DoubleArray? {
        val t = (utcMillis - epochMillis) / 60000.0
        val t2 = t * t

        // Secular changes, then those of the Sun, the Moon and the resonance (`dspace`)
        var mm = m0 + mdot * t + dmdt * t
        var argpm = argp0 + argpdot * t + domdt * t
        var nodem = node0 + nodedot * t + nodecf * t2 + dnodt * t
        var em = e0 + dedt * t
        val inclm = i0 + didt * t
        var nm = n0
        if (resonance != null) {
            val r = resonance
            val step = if (t > 0) 720.0 else -720.0
            var atime = 0.0
            var xni = n0
            var xli = r.xlamo
            while (true) {
                val p1 = xli - 0.13130908
                val p2 = 2 * (xli - 2.8843198)
                val p3 = 3 * (xli - 0.37448087)
                val ldot = xni + r.xfact
                val ndot = r.del1 * sin(p1) + r.del2 * sin(p2) + r.del3 * sin(p3)
                val nddot = (r.del1 * cos(p1) + 2 * r.del2 * cos(p2) + 3 * r.del3 * cos(p3)) * ldot
                if (abs(t - atime) >= 720) {
                    xli += ldot * step + ndot * 259200
                    xni += ndot * step + nddot * 259200
                    atime += step
                    continue
                }
                val ft = t - atime
                nm = xni + ndot * ft + nddot * ft * ft * 0.5
                val xl = xli + ldot * ft + ndot * ft * ft * 0.5
                mm = xl - nodem - argpm + (gsto + t * EARTH_RATE) % TWO_PI
                break
            }
        }
        if (nm <= 0) return null
        val tempa = 1 - cc1 * t
        val am = (XKE / nm).pow(X2O3) * tempa * tempa
        em -= bstar * cc4 * t
        if (em >= 1 || em < -0.001) return null
        em = max(em, 1e-6)
        mm += n0 * t2cof * t2
        val xlm = (mm + argpm + nodem) % TWO_PI
        nodem %= TWO_PI
        argpm %= TWO_PI
        mm = (xlm - argpm - nodem) % TWO_PI

        // Long-period changes (`dpper`)
        val s = sun.periodics(t)
        val l = moon.periodics(t)
        val pinc = s[1] + l[1]
        val pl = s[2] + l[2]
        var pgh = s[3] + l[3]
        var ph = s[4] + l[4]
        var ep = em + s[0] + l[0]
        var xincp = inclm + pinc
        var nodep = nodem
        var argpp = argpm
        var mp = mm
        var sinip = sin(xincp)
        var cosip = cos(xincp)
        if (xincp >= 0.2) {
            ph /= sinip
            pgh -= cosip * ph
            argpp += pgh
            nodep += ph
            mp += pl
        } else {
            // Lyddane's form near the equator
            val sinop = sin(nodep)
            val cosop = cos(nodep)
            val alfdp = sinip * sinop + ph * cosop + pinc * cosip * sinop
            val betdp = sinip * cosop - ph * sinop + pinc * cosip * cosop
            nodep %= TWO_PI
            val xls = mp + argpp + cosip * nodep + pl + pgh - pinc * nodep * sinip
            val before = nodep
            nodep = atan2(alfdp, betdp)
            if (abs(before - nodep) > Math.PI) nodep += if (nodep < before) TWO_PI else -TWO_PI
            mp += pl
            argpp = xls - mp - cosip * nodep
        }
        if (xincp < 0) {
            xincp = -xincp
            nodep += Math.PI
            argpp -= Math.PI
        }
        if (ep < 0 || ep > 1) return null
        ep = min(ep, 0.999999)
        sinip = sin(xincp)
        cosip = cos(xincp)
        val onePlusCos = if (abs(cosip + 1) > 1.5e-12) 1 + cosip else 1.5e-12
        val aycof = -0.5 * J3OJ2 * sinip
        val xlcof = -0.25 * J3OJ2 * sinip * (3 + 5 * cosip) / onePlusCos

        // Kepler's equation
        val axnl = ep * cos(argpp)
        val k = 1 / (am * (1 - ep * ep))
        val aynl = ep * sin(argpp) + k * aycof
        val xl = mp + argpp + nodep + k * xlcof * axnl
        val u = wrap(xl - nodep)
        var eo1 = u
        var sineo1 = 0.0
        var coseo1 = 0.0
        for (iteration in 0 until 10) {
            sineo1 = sin(eo1)
            coseo1 = cos(eo1)
            val step = (u - aynl * coseo1 + axnl * sineo1 - eo1) / (1 - coseo1 * axnl - sineo1 * aynl)
            eo1 += step.coerceIn(-0.95, 0.95)
            if (abs(step) < 1e-12) break
        }

        // Short-period changes and orientation
        val ecose = axnl * coseo1 + aynl * sineo1
        val esine = axnl * sineo1 - aynl * coseo1
        val el2 = axnl * axnl + aynl * aynl
        val p = am * (1 - el2)
        if (p <= 0) return null
        val rl = am * (1 - ecose)
        val betal = (1 - el2).squareRoot()
        val g = esine / (1 + betal)
        val sinu = am / rl * (sineo1 - aynl - axnl * g)
        val cosu = am / rl * (coseo1 - axnl + aynl * g)
        val sin2u = 2 * cosu * sinu
        val cos2u = 1 - 2 * sinu * sinu
        val c1 = 0.5 * J2 / p
        val c2 = c1 / p
        val cosisq = cosip * cosip
        val mrt = rl * (1 - 1.5 * c2 * betal * (3 * cosisq - 1)) + 0.5 * c1 * (1 - cosisq) * cos2u
        if (mrt < 1) return null
        val su = atan2(sinu, cosu) - 0.25 * c2 * (7 * cosisq - 1) * sin2u
        val xnode = nodep + 1.5 * c2 * cosip * sin2u
        val xinc = xincp + 1.5 * c2 * cosip * sinip * cos2u
        val r = mrt * EARTH_RADIUS
        return doubleArrayOf(
            r * (cos(xnode) * cos(su) - sin(xnode) * cos(xinc) * sin(su)),
            r * (sin(xnode) * cos(su) + cos(xnode) * cos(xinc) * sin(su)),
            r * sin(xinc) * sin(su)
        )
    }

    /** Azimuth (from true north, clockwise) and elevation in degrees, seen from a point on the WGS-84 ellipsoid. */
    fun lookAngles(utcMillis: Long, latitude: Double, longitude: Double, heightM: Double = 0.0): Look? {
        val teme = position(utcMillis) ?: return null
        val g = siderealTime(utcMillis.toDouble())
        val rad = Math.PI / 180
        val x = teme[0] * cos(g) + teme[1] * sin(g)
        val y = -teme[0] * sin(g) + teme[1] * cos(g)
        val sinLat = sin(latitude * rad)
        val cosLat = cos(latitude * rad)
        val sinLon = sin(longitude * rad)
        val cosLon = cos(longitude * rad)
        val e2 = 0.00669437999014
        val normal = 6378.137 / (1 - e2 * sinLat * sinLat).squareRoot()
        val h = heightM / 1000
        val dx = x - (normal + h) * cosLat * cosLon
        val dy = y - (normal + h) * cosLat * sinLon
        val dz = teme[2] - (normal * (1 - e2) + h) * sinLat
        val east = -sinLon * dx + cosLon * dy
        val north = -sinLat * cosLon * dx - sinLat * sinLon * dy + cosLat * dz
        val up = cosLat * cosLon * dx + cosLat * sinLon * dy + sinLat * dz
        val azimuth = atan2(east, north) / rad
        return Look(if (azimuth < 0) azimuth + 360 else azimuth, atan2(up, sqrt(east * east + north * north)) / rad)
    }

    companion object {
        private const val TWO_PI = 2 * Math.PI
        private const val EARTH_RADIUS = 6378.135
        private val XKE = 60 / sqrt(EARTH_RADIUS * EARTH_RADIUS * EARTH_RADIUS / 398600.8)
        private const val J2 = 0.001082616
        private const val J3OJ2 = -0.00000253881 / 0.001082616
        private const val J4 = -0.00000165597
        private const val X2O3 = 2.0 / 3.0
        private const val EARTH_RATE = 4.37526908801129966e-3 // rad/min

        private fun Double.squareRoot() = sqrt(this)
        private fun pow(a: Double, b: Double) = a.pow(b)
        private fun pow(a: Double, b: Int) = a.pow(b)
        private fun wrap(v: Double) = v % TWO_PI

        /** Null when the two lines are damaged or describe another kind of orbit. */
        fun parse(line1: String, line2: String): Sgp4DeepSpace? {
            if (!checksumIsValid(line1) || !checksumIsValid(line2) || line1[0] != '1' || line2[0] != '2') return null
            if (line1.substring(2, 7) != line2.substring(2, 7)) return null
            fun number(l: String, from: Int, to: Int) = l.substring(from, to).trim().toDoubleOrNull()
            val catalog = line1.substring(2, 7).trim().toIntOrNull() ?: return null
            val yy = line1.substring(18, 20).trim().toIntOrNull() ?: return null
            val day = number(line1, 20, 32) ?: return null
            val mantissa = number(line1, 54, 59) ?: return null
            val exponent = number(line1, 59, 61) ?: return null
            val inc = number(line2, 8, 16) ?: return null
            val raan = number(line2, 17, 25) ?: return null
            val ecc = ("0." + line2.substring(26, 33).trim()).toDoubleOrNull() ?: return null
            val argp = number(line2, 34, 42) ?: return null
            val ma = number(line2, 43, 51) ?: return null
            val revs = number(line2, 52, 63) ?: return null
            if (revs <= 0 || ecc >= 0.5) return null
            val rad = Math.PI / 180
            val i = inc * rad
            val y = (if (yy < 57) 2000 + yy else 1900 + yy) - 1
            // Days from 1970-01-01 to 0 January of the epoch year
            val epochMillis = (365 * y + y / 4 - y / 100 + y / 400 - 719163 + day) * 86400000.0
            val bstar = (if (line1[53] == '-') -1 else 1) * mantissa * 1e-5 * 10.0.pow(exponent)

            // Mean motion of the Brouwer model from the Kozai one in the element set (`initl`)
            val kozai = revs * TWO_PI / 1440
            val eccsq = ecc * ecc
            val omeosq = 1 - eccsq
            val rteosq = omeosq.squareRoot()
            val cosio = cos(i)
            val cosio2 = cosio * cosio
            val ak = pow(XKE / kozai, X2O3)
            val d1 = 0.75 * J2 * (3 * cosio2 - 1) / (rteosq * omeosq)
            var del = d1 / (ak * ak)
            val adel = ak * (1 - del * del - del * (1.0 / 3.0 + 134 * del * del / 81))
            del = d1 / (adel * adel)
            val n = kozai / (1 + del)
            val ao = pow(XKE / n, X2O3)
            if (TWO_PI / n < 225 || ao * (1 - ecc) <= 1 + 220 / EARTH_RADIUS) return null
            return Sgp4DeepSpace(catalog, epochMillis, bstar, i, raan * rad, ecc, argp * rad, ma * rad, n, ao)
        }

        /** Greenwich mean sidereal time in radians (IAU 1982, UTC taken as UT1). */
        fun siderealTime(utcMillis: Double): Double {
            val c = (utcMillis / 86400000.0 - 10957.5) / 36525 // from J2000
            val seconds = -6.2e-6 * c * c * c + 0.093104 * c * c + (876600.0 * 3600 + 8640184.812866) * c + 67310.54841
            val g = seconds * Math.PI / 43200 % TWO_PI
            return if (g < 0) g + TWO_PI else g
        }

        /** Column 69: sum of the digits, with 1 for every minus sign, modulo 10. */
        private fun checksumIsValid(line: String): Boolean {
            if (line.length != 69 || line.any { it !in ' '..'~' }) return false
            val sum = line.take(68).sumOf { if (it in '0'..'9') it - '0' else if (it == '-') 1 else 0 }
            return sum % 10 == line[68] - '0'
        }
    }
}
