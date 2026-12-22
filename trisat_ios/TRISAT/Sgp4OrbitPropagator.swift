import Foundation
import CoreLocation

/// Predicted sky: which satellites are above the horizon, from their element sets. It is a prediction, not reception.
class Sgp4OrbitPropagator {
    static let elevationMask = 10.0

    /// Satellites above the mask at `date`. Those without a number (spares) are left out, since no receiver tracks them.
    static func propagateToSkyplot(tles: [TleData], at date: Date, observerLocation: CLLocationCoordinate2D) -> [SatelliteInfo] {
        tles.compactMap { tle in
            guard let number = tle.number, let constellation = kind(tle.constellation),
                  let look = tle.orbit?.lookAngles(at: date, latitude: observerLocation.latitude, longitude: observerLocation.longitude),
                  look.elevation >= elevationMask else { return nil }
            let isGalileo = constellation == .galileo
            let inService = !(isGalileo && GnssSatelliteNumbers.galileoOutOfService.contains(number))

            // Estimates from the elevation alone, for the charts and the threat scenarios: nothing was received
            let cno = Int(31.0 + look.elevation / 90.0 * 17.5)
            let hasDual = look.elevation > 22.0
            let bands: [String]
            switch constellation {
            case .galileo: bands = ["E1", "E5b"]
            case .gps: bands = ["L1", "L2"]
            case .glonass: bands = ["G1", "G2"]
            case .beidou: bands = ["B1", "B2"]
            }
            return SatelliteInfo(
                id: "\(constellation.rawValue)_\(number)",
                svid: number,
                elevation: look.elevation,
                azimuth: look.azimuth,
                cno: cno,
                cnoSecondary: hasDual ? max(22, cno - 2) : 0,
                isGalileo: isGalileo,
                constellation: constellation,
                usedInFix: inService && look.elevation > 18.0,
                hasInav: isGalileo && inService,
                trackedBands: hasDual ? bands : [bands[0]]
            )
        }
    }

    /// Dilution of precision from the directions of the satellites alone (unit weights, one receiver clock), with the
    /// definition of `GalileoPvtSolver`. nil with fewer than four satellites or directions that cannot fix a position.
    static func dop(_ satellites: [SatelliteInfo]) -> (pdop: Double, hdop: Double, vdop: Double)? {
        guard satellites.count >= 4 else { return nil }
        var n = Array(repeating: Array(repeating: 0.0, count: 4), count: 4)
        for sat in satellites {
            let el = sat.elevation * .pi / 180, az = sat.azimuth * .pi / 180
            let row = [cos(el) * sin(az), cos(el) * cos(az), sin(el), 1.0]
            for r in 0..<4 { for c in 0..<4 { n[r][c] += row[r] * row[c] } }
        }
        guard let q = GalileoPvtSolver.invert4(n) else { return nil }
        let horizontal = q[0][0] + q[1][1], vertical = q[2][2]
        guard horizontal > 0, vertical > 0, horizontal + vertical < 1e4 else { return nil }
        return (sqrt(horizontal + vertical), sqrt(horizontal), sqrt(vertical))
    }

    private static func kind(_ name: String) -> GnssConstellation? {
        switch name.uppercased() {
        case "GALILEO": return .galileo
        case "GPS": return .gps
        case "GLONASS": return .glonass
        case "BEIDOU": return .beidou
        default: return nil
        }
    }
}

/// SGP4 for GNSS orbits: the deep-space branch (SDP4) of Vallado's "Revisiting Spacetrack Report #3" (2006), with WGS-72
/// constants, ported from satellite.js 5.0.0 (MIT licence, (c) 2013 Shashwat Kandadai and UCSC).
///
/// Every navigation satellite is far above the 225-minute limit of the near-Earth model, so only the deep-space model is
/// here: Sun and Moon, and the one-day resonance of geosynchronous BeiDou satellites. Element sets of other orbits (period
/// under 225 minutes, or eccentricity of 0.5 or more, where the half-day resonance applies) are refused, not approximated.
///
/// The same code exists in Kotlin (`Sgp4DeepSpace.kt`) and C# (`Sgp4DeepSpace.cs`); `testdata/tle` checks the three.
nonisolated struct Sgp4DeepSpace {
    let epoch: Date
    let catalogNumber: Int

    private static let twoPi = 2 * Double.pi
    private static let earthRadius = 6378.135
    private static let xke = 60 / (earthRadius * earthRadius * earthRadius / 398600.8).squareRoot()
    private static let j2 = 0.001082616
    private static let j3oj2 = -0.00000253881 / 0.001082616
    private static let j4 = -0.00000165597
    private static let x2o3 = 2.0 / 3.0
    private static let earthRate = 4.37526908801129966e-3 // rad/min

    /// Sun or Moon: long-period coefficients and secular rates (`dscom`, `dsinit`).
    private struct ThirdBody {
        let e2, e3, i2, i3, l2, l3, l4, gh2, gh3, gh4, h2, h3: Double
        let meanAnomaly, rate, eccentricity: Double
        let dedt, didt, dmdt, dgh, dh: Double

        init(cosG: Double, sinG: Double, cosI: Double, sinI: Double, cosH: Double, sinH: Double, strength: Double,
             eccentricity ze: Double, rate zn: Double, meanAnomaly: Double,
             e: Double, inclination: Double, argPerigee: Double, meanMotion: Double) {
            let sinim = sin(inclination), cosim = cos(inclination), sinomm = sin(argPerigee), cosomm = cos(argPerigee)
            let emsq = e * e, betasq = 1 - emsq
            let a1 = cosG * cosH + sinG * cosI * sinH
            let a3 = -sinG * cosH + cosG * cosI * sinH
            let a7 = -cosG * sinH + sinG * cosI * cosH
            let a8 = sinG * sinI
            let a9 = sinG * sinH + cosG * cosI * cosH
            let a10 = cosG * sinI
            let a2 = cosim * a7 + sinim * a8
            let a4 = cosim * a9 + sinim * a10
            let a5 = -sinim * a7 + cosim * a8
            let a6 = -sinim * a9 + cosim * a10
            let x1 = a1 * cosomm + a2 * sinomm
            let x2 = a3 * cosomm + a4 * sinomm
            let x3 = -a1 * sinomm + a2 * cosomm
            let x4 = -a3 * sinomm + a4 * cosomm
            let x5 = a5 * sinomm, x6 = a6 * sinomm, x7 = a5 * cosomm, x8 = a6 * cosomm
            let z31 = 12 * x1 * x1 - 3 * x3 * x3
            let z32 = 24 * x1 * x2 - 6 * x3 * x4
            let z33 = 12 * x2 * x2 - 3 * x4 * x4
            var z1 = 3 * (a1 * a1 + a2 * a2) + z31 * emsq
            var z2 = 6 * (a1 * a3 + a2 * a4) + z32 * emsq
            var z3 = 3 * (a3 * a3 + a4 * a4) + z33 * emsq
            let z11 = -6 * a1 * a5 + emsq * (-24 * x1 * x7 - 6 * x3 * x5)
            let z12a = -6 * (a1 * a6 + a3 * a5)
            let z12 = z12a + emsq * (-24 * (x2 * x7 + x1 * x8) - 6 * (x3 * x6 + x4 * x5))
            let z13 = -6 * a3 * a6 + emsq * (-24 * x2 * x8 - 6 * x4 * x6)
            let z21 = 6 * a2 * a5 + emsq * (24 * x1 * x5 - 6 * x3 * x7)
            let z22a = 6 * (a4 * a5 + a2 * a6)
            let z22 = z22a + emsq * (24 * (x2 * x5 + x1 * x6) - 6 * (x4 * x7 + x3 * x8))
            let z23 = 6 * a4 * a6 + emsq * (24 * x2 * x6 - 6 * x4 * x8)
            z1 = z1 + z1 + betasq * z31
            z2 = z2 + z2 + betasq * z32
            z3 = z3 + z3 + betasq * z33
            let s3 = strength / meanMotion
            let s2 = -0.5 * s3 / betasq.squareRoot()
            let s4 = s3 * betasq.squareRoot()
            let s1 = -15 * e * s4
            let s5 = x1 * x3 + x2 * x4
            let s6 = x2 * x3 + x1 * x4
            let s7 = x2 * x4 - x1 * x3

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
            self.meanAnomaly = meanAnomaly
            rate = zn
            eccentricity = ze
            dedt = s1 * zn * s5
            didt = s2 * zn * (z11 + z13)
            dmdt = -zn * s3 * (z1 + z3 - 14 - 6 * emsq)
            dgh = s4 * zn * (z31 + z33 - 6)
            // The node rate has no meaning within 3 degrees of the equator
            let nearEquator = inclination < 5.2359877e-2 || inclination > Double.pi - 5.2359877e-2
            dh = nearEquator ? 0 : -zn * s2 * (z21 + z23) / sinim
        }

        /// Long-period changes at `t` minutes: eccentricity, inclination, mean anomaly, perigee and node.
        func periodics(_ t: Double) -> (e: Double, i: Double, l: Double, gh: Double, h: Double) {
            let zm = meanAnomaly + rate * t
            let zf = zm + 2 * eccentricity * sin(zm)
            let sinzf = sin(zf)
            let f2 = 0.5 * sinzf * sinzf - 0.25
            let f3 = -0.5 * sinzf * cos(zf)
            return (e2 * f2 + e3 * f3, i2 * f2 + i3 * f3, l2 * f2 + l3 * f3 + l4 * sinzf,
                    gh2 * f2 + gh3 * f3 + gh4 * sinzf, h2 * f2 + h3 * f3)
        }
    }

    /// One-day resonance of geosynchronous orbits.
    private struct Resonance { let del1, del2, del3, xlamo, xfact: Double }

    private let bstar, e0, i0, node0, argp0, m0, n0: Double
    private let mdot, argpdot, nodedot, nodecf, cc1, cc4, t2cof: Double
    private let gsto, dedt, didt, dmdt, dnodt, domdt: Double
    private let bodies: [ThirdBody]
    private let resonance: Resonance?

    init?(line1: String, line2: String) {
        let a = Array(line1.utf8), b = Array(line2.utf8)
        guard Self.checksumIsValid(a), Self.checksumIsValid(b), a[0] == 0x31, b[0] == 0x32, a[2..<7] == b[2..<7] else { return nil }
        func text(_ l: [UInt8], _ r: Range<Int>) -> String { String(decoding: l[r], as: UTF8.self).trimmingCharacters(in: .whitespaces) }
        guard let number = Int(text(a, 2..<7)), let yy = Int(text(a, 18..<20)), let day = Double(text(a, 20..<32)),
              let bMantissa = Double(text(a, 54..<59)), let bExponent = Double(text(a, 59..<61)),
              let inc = Double(text(b, 8..<16)), let raan = Double(text(b, 17..<25)), let ecc = Double("0." + text(b, 26..<33)),
              let argp = Double(text(b, 34..<42)), let ma = Double(text(b, 43..<51)), let revs = Double(text(b, 52..<63)),
              revs > 0, ecc < 0.5 else { return nil }
        let rad = Double.pi / 180
        let year = yy < 57 ? 2000 + yy : 1900 + yy
        let y = year - 1
        // Days from 1970-01-01 to 0 January of the epoch year
        let epochSeconds = (Double(365 * y + y / 4 - y / 100 + y / 400 - 719163) + day) * 86400
        catalogNumber = number
        epoch = Date(timeIntervalSince1970: epochSeconds)
        let i = inc * rad, node = raan * rad, w = argp * rad, m = ma * rad
        bstar = (a[53] == 0x2D ? -1 : 1) * bMantissa * 1e-5 * pow(10, bExponent)
        e0 = ecc; i0 = i; node0 = node; argp0 = w; m0 = m

        // Mean motion of the Brouwer model from the Kozai one in the element set (`initl`)
        let kozai = revs * Self.twoPi / 1440
        let eccsq = ecc * ecc, omeosq = 1 - eccsq, rteosq = omeosq.squareRoot()
        let cosio = cos(i), sinio = sin(i), cosio2 = cosio * cosio, cosio4 = cosio2 * cosio2
        let ak = pow(Self.xke / kozai, Self.x2o3)
        let d1 = 0.75 * Self.j2 * (3 * cosio2 - 1) / (rteosq * omeosq)
        var del = d1 / (ak * ak)
        let adel = ak * (1 - del * del - del * (1.0 / 3.0 + 134 * del * del / 81))
        del = d1 / (adel * adel)
        let n = kozai / (1 + del)
        let ao = pow(Self.xke / n, Self.x2o3)
        guard Self.twoPi / n >= 225, ao * (1 - ecc) > 1 + 220 / Self.earthRadius else { return nil }
        n0 = n

        // Secular rates and drag (`sgp4init`)
        let con41 = 3 * cosio2 - 1, con42 = 1 - 5 * cosio2, x1mth2 = 1 - cosio2
        let po = ao * omeosq, pinvsq = 1 / (po * po)
        let q = (120.0 - 78.0) / Self.earthRadius
        let tsi = 1 / (ao - (78 / Self.earthRadius + 1))
        let eta = ao * ecc * tsi, etasq = eta * eta, eeta = ecc * eta, psisq = abs(1 - etasq)
        let coef = q * q * q * q * pow(tsi, 4), coef1 = coef / pow(psisq, 3.5)
        let cc2a = ao * (1 + 1.5 * etasq + eeta * (4 + etasq))
        let cc2b = 0.375 * Self.j2 * tsi / psisq * con41 * (8 + 3 * etasq * (8 + etasq))
        cc1 = bstar * coef1 * n * (cc2a + cc2b)
        let cc4a = eta * (2 + 0.5 * etasq) + ecc * (0.5 + 2 * etasq)
        let cc4b = -3 * con41 * (1 - 2 * eeta + etasq * (1.5 - 0.5 * eeta))
        let cc4c = 0.75 * x1mth2 * (2 * etasq - eeta * (1 + etasq)) * cos(2 * w)
        cc4 = 2 * n * coef1 * ao * omeosq * (cc4a - Self.j2 * tsi / (ao * psisq) * (cc4b + cc4c))
        t2cof = 1.5 * cc1
        let temp1 = 1.5 * Self.j2 * pinvsq * n
        let temp2 = 0.5 * temp1 * Self.j2 * pinvsq
        let temp3 = -0.46875 * Self.j4 * pinvsq * pinvsq * n
        mdot = n + 0.5 * temp1 * rteosq * con41 + 0.0625 * temp2 * rteosq * (13 - 78 * cosio2 + 137 * cosio4)
        let argpdotA = -0.5 * temp1 * con42 + 0.0625 * temp2 * (7 - 114 * cosio2 + 395 * cosio4)
        argpdot = argpdotA + temp3 * (3 - 36 * cosio2 + 49 * cosio4)
        let xhdot1 = -temp1 * cosio
        nodedot = xhdot1 + (0.5 * temp2 * (4 - 19 * cosio2) + 2 * temp3 * (3 - 7 * cosio2)) * cosio
        nodecf = 3.5 * omeosq * xhdot1 * cc1
        gsto = Self.siderealTime(epoch)

        // Sun and Moon at the epoch (`dscom`)
        let days = epochSeconds / 86400 + 25567.5 // from 1900 January 0.5
        let cnod = cos(node), snod = sin(node)
        let xnodce = (4.5236020 - 9.2422029e-4 * days).truncatingRemainder(dividingBy: Self.twoPi)
        let stem = sin(xnodce), ctem = cos(xnodce)
        let zcosil = 0.91375164 - 0.03568096 * ctem, zsinil = (1 - zcosil * zcosil).squareRoot()
        let zsinhl = 0.089683511 * stem / zsinil, zcoshl = (1 - zsinhl * zsinhl).squareRoot()
        let gam = 5.8351514 + 0.0019443680 * days
        let zx = atan2(0.39785416 * stem / zsinil, zcoshl * ctem + 0.91744867 * zsinhl * stem) + gam - xnodce
        let sun = ThirdBody(cosG: 0.1945905, sinG: -0.98088458, cosI: 0.91744867, sinI: 0.39785416, cosH: cnod, sinH: snod,
                            strength: 2.9864797e-6, eccentricity: 0.01675, rate: 1.19459e-5,
                            meanAnomaly: (6.2565837 + 0.017201977 * days).truncatingRemainder(dividingBy: Self.twoPi),
                            e: ecc, inclination: i, argPerigee: w, meanMotion: n)
        let moon = ThirdBody(cosG: cos(zx), sinG: sin(zx), cosI: zcosil, sinI: zsinil,
                             cosH: zcoshl * cnod + zsinhl * snod, sinH: snod * zcoshl - cnod * zsinhl,
                             strength: 4.7968065e-7, eccentricity: 0.05490, rate: 1.5835218e-4,
                             meanAnomaly: (4.7199672 + (0.22997150 * days - gam)).truncatingRemainder(dividingBy: Self.twoPi),
                             e: ecc, inclination: i, argPerigee: w, meanMotion: n)
        bodies = [sun, moon]
        dedt = sun.dedt + moon.dedt
        didt = sun.didt + moon.didt
        dmdt = sun.dmdt + moon.dmdt
        dnodt = sun.dh + moon.dh
        domdt = sun.dgh - cosio * sun.dh + moon.dgh - cosio * moon.dh

        // One-day resonance (`dsinit`)
        if n > 0.0034906585 && n < 0.0052359877 {
            let aonv = pow(n / Self.xke, Self.x2o3), c1 = 1 + cosio
            let g200 = 1 + eccsq * (-2.5 + 0.8125 * eccsq)
            let g310 = 1 + 2 * eccsq
            let g300 = 1 + eccsq * (-6 + 6.60937 * eccsq)
            let f220 = 0.75 * c1 * c1
            let f311 = 0.9375 * sinio * sinio * (1 + 3 * cosio) - 0.75 * c1
            let f330 = 1.875 * c1 * c1 * c1
            let base = 3 * n * n * aonv * aonv
            resonance = Resonance(del1: base * f311 * g310 * 2.1460748e-6 * aonv,
                                  del2: 2 * base * f220 * g200 * 1.7891679e-6,
                                  del3: 3 * base * f330 * g300 * 2.2123015e-7 * aonv,
                                  xlamo: (m + node + w - gsto).truncatingRemainder(dividingBy: Self.twoPi),
                                  xfact: mdot + argpdot + nodedot + dmdt + domdt + dnodt - (n + Self.earthRate))
        } else {
            resonance = nil
        }
    }

    /// Position in kilometres in TEME (true equator, mean equinox), or nil when the elements no longer describe an orbit.
    func position(at date: Date) -> (x: Double, y: Double, z: Double)? {
        let t = date.timeIntervalSince(epoch) / 60, t2 = t * t
        func wrap(_ v: Double) -> Double { v.truncatingRemainder(dividingBy: Self.twoPi) }

        // Secular changes, then those of the Sun, the Moon and the resonance (`dspace`)
        var mm = m0 + mdot * t + dmdt * t
        var argpm = argp0 + argpdot * t + domdt * t
        var nodem = node0 + nodedot * t + nodecf * t2 + dnodt * t
        var em = e0 + dedt * t
        let inclm = i0 + didt * t
        var nm = n0
        if let r = resonance {
            let step = t > 0 ? 720.0 : -720.0
            var atime = 0.0, xni = n0, xli = r.xlamo
            func rates() -> (ndot: Double, ldot: Double, nddot: Double) {
                let p1 = xli - 0.13130908, p2 = 2 * (xli - 2.8843198), p3 = 3 * (xli - 0.37448087)
                let ldot = xni + r.xfact
                return (r.del1 * sin(p1) + r.del2 * sin(p2) + r.del3 * sin(p3), ldot,
                        (r.del1 * cos(p1) + 2 * r.del2 * cos(p2) + 3 * r.del3 * cos(p3)) * ldot)
            }
            var d = rates()
            while abs(t - atime) >= 720 {
                xli += d.ldot * step + d.ndot * 259200
                xni += d.ndot * step + d.nddot * 259200
                atime += step
                d = rates()
            }
            let ft = t - atime
            nm = xni + d.ndot * ft + d.nddot * ft * ft * 0.5
            let xl = xli + d.ldot * ft + d.ndot * ft * ft * 0.5
            mm = xl - nodem - argpm + wrap(gsto + t * Self.earthRate)
        }
        guard nm > 0 else { return nil }
        let tempa = 1 - cc1 * t
        let am = pow(Self.xke / nm, Self.x2o3) * tempa * tempa
        em -= bstar * cc4 * t
        guard em < 1, em >= -0.001 else { return nil }
        em = max(em, 1e-6)
        mm += n0 * t2cof * t2
        let xlm = wrap(mm + argpm + nodem)
        nodem = wrap(nodem)
        argpm = wrap(argpm)
        mm = wrap(xlm - argpm - nodem)

        // Long-period changes (`dpper`)
        let s = bodies[0].periodics(t), l = bodies[1].periodics(t)
        let pinc = s.i + l.i, pl = s.l + l.l
        var pgh = s.gh + l.gh, ph = s.h + l.h
        var ep = em + s.e + l.e, xincp = inclm + pinc, nodep = nodem, argpp = argpm, mp = mm
        var sinip = sin(xincp), cosip = cos(xincp)
        if xincp >= 0.2 {
            ph /= sinip
            pgh -= cosip * ph
            argpp += pgh
            nodep += ph
            mp += pl
        } else {
            // Lyddane's form near the equator
            let sinop = sin(nodep), cosop = cos(nodep)
            let alfdp = sinip * sinop + ph * cosop + pinc * cosip * sinop
            let betdp = sinip * cosop - ph * sinop + pinc * cosip * cosop
            nodep = wrap(nodep)
            let xls = mp + argpp + cosip * nodep + pl + pgh - pinc * nodep * sinip
            let before = nodep
            nodep = atan2(alfdp, betdp)
            if abs(before - nodep) > Double.pi { nodep += nodep < before ? Self.twoPi : -Self.twoPi }
            mp += pl
            argpp = xls - mp - cosip * nodep
        }
        if xincp < 0 {
            xincp = -xincp
            nodep += Double.pi
            argpp -= Double.pi
        }
        guard ep >= 0, ep <= 1 else { return nil }
        ep = min(ep, 0.999999)
        sinip = sin(xincp)
        cosip = cos(xincp)
        let onePlusCos = abs(cosip + 1) > 1.5e-12 ? 1 + cosip : 1.5e-12
        let aycof = -0.5 * Self.j3oj2 * sinip
        let xlcof = -0.25 * Self.j3oj2 * sinip * (3 + 5 * cosip) / onePlusCos

        // Kepler's equation
        let axnl = ep * cos(argpp)
        let k = 1 / (am * (1 - ep * ep))
        let aynl = ep * sin(argpp) + k * aycof
        let xl = mp + argpp + nodep + k * xlcof * axnl
        let u = wrap(xl - nodep)
        var eo1 = u, sineo1 = 0.0, coseo1 = 0.0
        for _ in 0..<10 {
            sineo1 = sin(eo1)
            coseo1 = cos(eo1)
            let step = (u - aynl * coseo1 + axnl * sineo1 - eo1) / (1 - coseo1 * axnl - sineo1 * aynl)
            eo1 += min(max(step, -0.95), 0.95)
            if abs(step) < 1e-12 { break }
        }

        // Short-period changes and orientation
        let ecose = axnl * coseo1 + aynl * sineo1, esine = axnl * sineo1 - aynl * coseo1
        let el2 = axnl * axnl + aynl * aynl, p = am * (1 - el2)
        guard p > 0 else { return nil }
        let rl = am * (1 - ecose), betal = (1 - el2).squareRoot(), g = esine / (1 + betal)
        let sinu = am / rl * (sineo1 - aynl - axnl * g), cosu = am / rl * (coseo1 - axnl + aynl * g)
        let sin2u = 2 * cosu * sinu, cos2u = 1 - 2 * sinu * sinu
        let c1 = 0.5 * Self.j2 / p, c2 = c1 / p, cosisq = cosip * cosip
        let mrt = rl * (1 - 1.5 * c2 * betal * (3 * cosisq - 1)) + 0.5 * c1 * (1 - cosisq) * cos2u
        guard mrt >= 1 else { return nil }
        let su = atan2(sinu, cosu) - 0.25 * c2 * (7 * cosisq - 1) * sin2u
        let xnode = nodep + 1.5 * c2 * cosip * sin2u
        let xinc = xincp + 1.5 * c2 * cosip * sinip * cos2u
        let r = mrt * Self.earthRadius
        return (r * (cos(xnode) * cos(su) - sin(xnode) * cos(xinc) * sin(su)),
                r * (sin(xnode) * cos(su) + cos(xnode) * cos(xinc) * sin(su)),
                r * sin(xinc) * sin(su))
    }

    /// Azimuth (from true north, clockwise) and elevation in degrees, seen from a point on the WGS-84 ellipsoid.
    func lookAngles(at date: Date, latitude: Double, longitude: Double, heightM: Double = 0) -> (azimuth: Double, elevation: Double)? {
        guard let teme = position(at: date) else { return nil }
        let g = Self.siderealTime(date), rad = Double.pi / 180
        let x = teme.x * cos(g) + teme.y * sin(g), y = -teme.x * sin(g) + teme.y * cos(g)
        let sinLat = sin(latitude * rad), cosLat = cos(latitude * rad), sinLon = sin(longitude * rad), cosLon = cos(longitude * rad)
        let e2 = 0.00669437999014, normal = 6378.137 / (1 - e2 * sinLat * sinLat).squareRoot(), h = heightM / 1000
        let dx = x - (normal + h) * cosLat * cosLon
        let dy = y - (normal + h) * cosLat * sinLon
        let dz = teme.z - (normal * (1 - e2) + h) * sinLat
        let east = -sinLon * dx + cosLon * dy
        let north = -sinLat * cosLon * dx - sinLat * sinLon * dy + cosLat * dz
        let up = cosLat * cosLon * dx + cosLat * sinLon * dy + sinLat * dz
        let azimuth = atan2(east, north) / rad
        return (azimuth < 0 ? azimuth + 360 : azimuth, atan2(up, (east * east + north * north).squareRoot()) / rad)
    }

    /// Greenwich mean sidereal time in radians (IAU 1982, UTC taken as UT1).
    static func siderealTime(_ date: Date) -> Double {
        let days = date.timeIntervalSince1970 / 86400 - 10957.5 // from J2000
        let c = days / 36525
        let seconds = -6.2e-6 * c * c * c + 0.093104 * c * c + (876600.0 * 3600 + 8640184.812866) * c + 67310.54841
        let g = (seconds * Double.pi / 43200).truncatingRemainder(dividingBy: twoPi)
        return g < 0 ? g + twoPi : g
    }

    /// Column 69: sum of the digits, with 1 for every minus sign, modulo 10.
    private static func checksumIsValid(_ line: [UInt8]) -> Bool {
        guard line.count == 69, line.allSatisfy({ $0 >= 0x20 && $0 < 0x7F }) else { return false }
        let sum = line[0..<68].reduce(0) { $0 + ($1 >= 0x30 && $1 <= 0x39 ? Int($1) - 0x30 : $1 == 0x2D ? 1 : 0) }
        return sum % 10 == Int(line[68]) - 0x30
    }
}
