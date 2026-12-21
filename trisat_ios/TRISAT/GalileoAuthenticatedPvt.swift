import Foundation

// Galileo position from OSNMA-authenticated navigation data.
// Swift port of trisat_win/Trisat.Core: UbxRawxParser, GalileoEphemerisDecoder, GalileoPvtSolver and Geodesy.
// OSNMA authenticates the navigation data (orbits, clocks, health); the pseudoranges are receiver measurements
// and are not cryptographically protected.

// MARK: - Models

/// One UBX-RXM-RAWX measurement (pseudorange in metres).
struct RawxMeasurement: Equatable {
    let gnssId: Int
    let svId: Int
    let sigId: Int
    let pseudorangeM: Double
    let cnoDbHz: Int
    let pseudorangeStdevM: Double
    let pseudorangeValid: Bool
}

/// One UBX-RXM-RAWX epoch. Receiver time is in the GPS time scale (GST week = GPS week - 1024, same second).
struct RawxEpoch {
    let rcvTowSeconds: Double
    let week: Int
    let leapSeconds: Int
    let measurements: [RawxMeasurement]
    let receivedAt: Date
}

/// Galileo I/NAV broadcast ephemeris and clock (OS SIS ICD v2.1 words 1..5). Angles in radians, times in GST s of week.
struct GalileoEphemeris: Equatable {
    let svid: Int
    let iodNav: Int
    let toe: Double
    let m0: Double
    let eccentricity: Double
    let sqrtA: Double
    let omega0: Double
    let i0: Double
    let omega: Double
    let idot: Double
    let omegaDot: Double
    let deltaN: Double
    let cuc: Double
    let cus: Double
    let crc: Double
    let crs: Double
    let cic: Double
    let cis: Double
    let toc: Double
    let af0: Double
    let af1: Double
    let af2: Double
    let sisaIndex: Int
    let bgdE1E5aSeconds: Double
    let bgdE1E5bSeconds: Double
    let e1bHealth: Int
    let e5bHealth: Int
    let e1bDataValid: Bool
    let e5bDataValid: Bool

    var isHealthy: Bool { e1bHealth == 0 && e5bHealth == 0 && e1bDataValid && e5bDataValid }
}

/// Ephemeris whose words 1..5 were covered by a verified OSNMA ADKD=0 tag.
struct AuthenticatedEphemeris: Equatable {
    let ephemeris: GalileoEphemeris
    let authenticatedSubframeGst: Int64
    let authenticatedAt: Date
}

/// `ambiguous`: the residual check passed, but a different set of satellites also passes it with a position far away.
enum PvtConsistency {
    case notTestable, passed, failed, ambiguous
}

enum AuthenticatedPvtMode {
    case dualFrequencyIonoFree, singleFrequencyE1NoIono
}

/// Galileo-only position computed exclusively from OSNMA-authenticated navigation data.
struct AuthenticatedPositionFix {
    let receivedAt: Date
    let gst: GstTime
    let latitudeDeg: Double
    let longitudeDeg: Double
    let heightM: Double
    let receiverClockBiasM: Double
    let usedSvids: [Int]
    let mode: AuthenticatedPvtMode
    let pdop: Double
    let hdop: Double
    let vdop: Double
    let residualRmsM: Double
    let horizontalOffsetToReceiverM: Double?
    let verticalOffsetToReceiverM: Double?
    let excludedSvids: [Int]
    let consistency: PvtConsistency
    /// Satellites the residual test removed as faulty (a subset of `excludedSvids`).
    var faultExcludedSvids: [Int] = []
    /// Largest distance from this position to another solution that leaves out as many satellites and also passes
    /// the residual test; nil when there is none, or when the check could not run.
    var alternativeSeparationM: Double? = nil
    /// C/N0 floor the solver applied to this fix (audit F11).
    var minCnoDbHz: Int = 0
    /// Used satellites whose E1 (or, iono-free, E5b) signal was below the 35 dB-Hz strong-signal floor.
    var weakSvids: [Int] = []
    /// Authenticated navigation data, but weak signals were used: the position can be tens of metres off.
    var approximate: Bool { !weakSvids.isEmpty }

    var consistencyLabel: String {
        switch consistency {
        case .passed: return "residual check passed"
        case .failed: return "residual check FAILED"
        case .ambiguous: return "residual check AMBIGUOUS"
        case .notTestable: return "no redundancy to check residuals"
        }
    }

    var modeLabel: String {
        mode == .dualFrequencyIonoFree ? "E1+E5b iono-free" : "E1 single-frequency, no iono model"
    }
}

// MARK: - UBX frames received as bytes (f9p_bridge.py "RAW:" UDP datagrams)

enum UbxFrameDecoder {
    /// Datagram prefix used by trisat_hw/zed_f9p/f9p_bridge.py for binary UBX frames.
    static let bridgeRawPrefix: [UInt8] = Array("RAW:".utf8)

    /// Returns (class, id, payload) of one complete UBX frame, or nil if the sync bytes, length or
    /// Fletcher checksum do not match.
    static func parse(_ frame: [UInt8]) -> (msgClass: UInt8, msgId: UInt8, payload: [UInt8])? {
        guard frame.count >= 8, frame[0] == 0xB5, frame[1] == 0x62 else { return nil }
        let length = Int(frame[4]) | (Int(frame[5]) << 8)
        guard frame.count >= 8 + length else { return nil }
        var ckA: UInt8 = 0, ckB: UInt8 = 0
        for byte in frame[2..<(6 + length)] {
            ckA = ckA &+ byte
            ckB = ckB &+ ckA
        }
        guard frame[6 + length] == ckA, frame[7 + length] == ckB else { return nil }
        return (frame[2], frame[3], Array(frame[6..<(6 + length)]))
    }
}

enum UbxGalileoSfrbx {
    static let msgClass: UInt8 = 0x02
    static let msgId: UInt8 = 0x13

    /// Galileo I/NAV page from a UBX-RXM-SFRBX payload: gnssId 2, 8 words, sigId 0/1 (E1-B, OSNMA) or 5 (E5b-I).
    /// Other Galileo signals (E5a F/NAV, E5b-Q) and other constellations return nil.
    static func message(from payload: [UInt8], receivedAt: Date = Date()) -> GalileoINavMessage? {
        guard payload.count >= 8 else { return nil }
        let svId = Int(payload[1])
        let sigId = payload[2]
        let numWords = Int(payload[4])
        guard payload[0] == 2, (1...36).contains(svId), numWords == 8, payload.count >= 8 + numWords * 4 else { return nil }
        let isE5b = (sigId == 5)
        guard sigId == 0 || sigId == 1 || isE5b else { return nil }

        let words = Data(payload[8..<(8 + numWords * 4)])
        let parsed = GalileoINavBitParser.parseUbxSfrbx228(svid: svId, data: words)
        return GalileoINavMessage(
            svid: svId,
            submessageId: parsed?.wordType ?? 0,
            data: words,
            status: 0,
            timestamp: receivedAt,
            band: isE5b ? "E5b-I" : "E1-B"
        )
    }
}

// MARK: - UBX-RXM-RAWX

enum UbxRawxParser {
    static let msgClass: UInt8 = 0x02
    static let msgId: UInt8 = 0x15
    /// Relay sentence written by TRISAT for Windows: $PTRSRAWX,<hex RAWX payload, Galileo only>*CS
    static let relaySentencePrefix = "$PTRSRAWX,"

    static func parsePayload(_ p: [UInt8], receivedAt: Date) -> RawxEpoch? {
        guard p.count >= 16 else { return nil }
        let rcvTow = Double(bitPattern: readU64(p, 0))
        let week = Int(p[8]) | (Int(p[9]) << 8)
        let leapS = Int(Int8(bitPattern: p[10]))
        let numMeas = Int(p[11])
        guard p.count >= 16 + 32 * numMeas else { return nil }

        var list: [RawxMeasurement] = []
        list.reserveCapacity(numMeas)
        for i in 0..<numMeas {
            let o = 16 + 32 * i
            let pr = Double(bitPattern: readU64(p, o))
            let prStdevExp = Int(p[o + 27] & 0x0F)
            list.append(RawxMeasurement(
                gnssId: Int(p[o + 20]),
                svId: Int(p[o + 21]),
                sigId: Int(p[o + 22]),
                pseudorangeM: pr,
                cnoDbHz: Int(p[o + 26]),
                pseudorangeStdevM: 0.01 * pow(2.0, Double(prStdevExp)),
                pseudorangeValid: (p[o + 30] & 0x01) != 0))
        }
        return RawxEpoch(rcvTowSeconds: rcvTow, week: week, leapSeconds: leapS, measurements: list, receivedAt: receivedAt)
    }

    /// A `[RAWX]` log line in hex: a complete UBX-RXM-RAWX frame, or the bare payload with exactly the measurements its
    /// header announces. Nil for anything else (audit F28).
    nonisolated static func parseLogHex(_ hex: String, at time: Date) -> RawxEpoch? {
        guard let bytes = OsnmaHex.decode(hex) else { return nil }
        if bytes.starts(with: [0xB5, 0x62]) {
            guard let frame = UbxFrameDecoder.parse(bytes), frame.msgClass == msgClass, frame.msgId == msgId else { return nil }
            return parsePayload(frame.payload, receivedAt: time)
        }
        guard bytes.count >= 16, bytes.count == 16 + 32 * Int(bytes[11]) else { return nil }
        return parsePayload(bytes, receivedAt: time)
    }

    /// Parses a $PTRSRAWX relay sentence (checksum verified when present).
    static func parseRelaySentence(_ line: String, receivedAt: Date) -> RawxEpoch? {
        guard line.hasPrefix(relaySentencePrefix) else { return nil }
        let body = line.dropFirst(1)
        let parts = body.split(separator: "*", maxSplits: 1, omittingEmptySubsequences: false)
        // Audit F25: every relay writes a checksum, so one is required, and the payload must hold every
        // measurement its header announces (a datagram cut short is dropped, not half-read)
        guard parts.count == 2 else { return nil }
        var sum: UInt8 = 0
        for byte in parts[0].utf8 { sum ^= byte }
        guard parts[1].count == 2, let expected = UInt8(parts[1], radix: 16), expected == sum else { return nil }
        let hex = String(parts[0].dropFirst(relaySentencePrefix.count - 1))
        guard let payload = OsnmaHex.decode(hex), payload.count >= 16,
              payload.count == 16 + 32 * Int(payload[11]) else { return nil }
        return parsePayload(payload, receivedAt: receivedAt)
    }

    private static func readU64(_ p: [UInt8], _ offset: Int) -> UInt64 {
        var v: UInt64 = 0
        for i in (0..<8).reversed() {
            v = (v << 8) | UInt64(p[offset + i])
        }
        return v
    }
}

// MARK: - I/NAV ephemeris decoder

enum GalileoEphemerisDecoder {
    private static let pi = 3.1415926535898 // value prescribed by the Galileo OS SIS ICD

    /// Returns nil when a word is missing or has the wrong type, or when the IODnav of words 1..4 differ.
    static func decode(svid: Int, wt1: [UInt8]?, wt2: [UInt8]?, wt3: [UInt8]?, wt4: [UInt8]?, wt5: [UInt8]?) -> GalileoEphemeris? {
        guard let w1 = wt1, isWord(w1, 1), let w2 = wt2, isWord(w2, 2), let w3 = wt3, isWord(w3, 3),
              let w4 = wt4, isWord(w4, 4), let w5 = wt5, isWord(w5, 5) else { return nil }

        let iod1 = Int(u(w1, 6, 10))
        guard Int(u(w2, 6, 10)) == iod1, Int(u(w3, 6, 10)) == iod1, Int(u(w4, 6, 10)) == iod1 else { return nil }

        // Word 1: IODnav(10) toe(14) M0(32) e(32) sqrtA(32)
        let toe = Double(u(w1, 16, 14)) * 60.0
        let m0 = Double(s(w1, 30, 32)) * pow(2.0, -31) * pi
        let e = Double(u(w1, 62, 32)) * pow(2.0, -33)
        let sqrtA = Double(u(w1, 94, 32)) * pow(2.0, -19)

        // Word 2: IODnav(10) OMEGA0(32) i0(32) omega(32) IDOT(14)
        let omega0 = Double(s(w2, 16, 32)) * pow(2.0, -31) * pi
        let i0 = Double(s(w2, 48, 32)) * pow(2.0, -31) * pi
        let omega = Double(s(w2, 80, 32)) * pow(2.0, -31) * pi
        let idot = Double(s(w2, 112, 14)) * pow(2.0, -43) * pi

        // Word 3: IODnav(10) OMEGADOT(24) dn(16) Cuc(16) Cus(16) Crc(16) Crs(16) SISA(8)
        let omegaDot = Double(s(w3, 16, 24)) * pow(2.0, -43) * pi
        let deltaN = Double(s(w3, 40, 16)) * pow(2.0, -43) * pi
        let cuc = Double(s(w3, 56, 16)) * pow(2.0, -29)
        let cus = Double(s(w3, 72, 16)) * pow(2.0, -29)
        let crc = Double(s(w3, 88, 16)) * pow(2.0, -5)
        let crs = Double(s(w3, 104, 16)) * pow(2.0, -5)
        let sisa = Int(u(w3, 120, 8))

        // Word 4: IODnav(10) SVID(6) Cic(16) Cis(16) toc(14) af0(31) af1(21) af2(6)
        let wordSvid = Int(u(w4, 16, 6))
        if wordSvid != 0 && wordSvid != svid { return nil }
        let cic = Double(s(w4, 22, 16)) * pow(2.0, -29)
        let cis = Double(s(w4, 38, 16)) * pow(2.0, -29)
        let toc = Double(u(w4, 54, 14)) * 60.0
        let af0 = Double(s(w4, 68, 31)) * pow(2.0, -34)
        let af1 = Double(s(w4, 99, 21)) * pow(2.0, -46)
        let af2 = Double(s(w4, 120, 6)) * pow(2.0, -59)

        // Word 5: ai0(11) ai1(11) ai2(14) flags(5) BGD E1/E5a(10) BGD E1/E5b(10) E5bHS(2) E1bHS(2) E5bDVS(1) E1bDVS(1)
        let bgdE5a = Double(s(w5, 47, 10)) * pow(2.0, -32)
        let bgdE5b = Double(s(w5, 57, 10)) * pow(2.0, -32)
        let e5bHs = Int(u(w5, 67, 2))
        let e1bHs = Int(u(w5, 69, 2))
        let e5bDvsOk = u(w5, 71, 1) == 0
        let e1bDvsOk = u(w5, 72, 1) == 0

        return GalileoEphemeris(
            svid: svid, iodNav: iod1, toe: toe, m0: m0, eccentricity: e, sqrtA: sqrtA,
            omega0: omega0, i0: i0, omega: omega, idot: idot, omegaDot: omegaDot, deltaN: deltaN,
            cuc: cuc, cus: cus, crc: crc, crs: crs, cic: cic, cis: cis,
            toc: toc, af0: af0, af1: af1, af2: af2, sisaIndex: sisa,
            bgdE1E5aSeconds: bgdE5a, bgdE1E5bSeconds: bgdE5b,
            e1bHealth: e1bHs, e5bHealth: e5bHs, e1bDataValid: e1bDvsOk, e5bDataValid: e5bDvsOk)
    }

    private static func isWord(_ data: [UInt8], _ type: UInt64) -> Bool {
        data.count >= 16 && u(data, 0, 6) == type
    }

    private static func u(_ data: [UInt8], _ offset: Int, _ len: Int) -> UInt64 {
        OsnmaBits.read(data, offset, len)
    }

    private static func s(_ data: [UInt8], _ offset: Int, _ len: Int) -> Int64 {
        let raw = OsnmaBits.read(data, offset, len)
        var value = Int64(bitPattern: raw)
        if (raw & (UInt64(1) << UInt64(len - 1))) != 0 {
            value -= Int64(1) << Int64(len)
        }
        return value
    }
}

// MARK: - Solver

/// Galileo-only weighted least-squares position that uses ONLY satellites whose ephemeris and clock were authenticated
/// by OSNMA. E1+E5b iono-free with four or more dual-frequency satellites, otherwise E1 with BGD and no iono model.
final class GalileoPvtSolver {
    static let speedOfLight = 299_792_458.0
    private static let mu = 3.986004418e14
    private static let omegaEarth = 7.2921151467e-5
    private static let relativisticF = -4.442807309e-10
    private static let freqE1 = 1575.42e6
    private static let freqE5b = 1207.14e6
    static let maxEphemerisAgeSeconds = 4.0 * 3600
    private static let gpsToGstWeekOffset = 1024

    var elevationMaskDeg = 10.0
    /// Weaker signals are not used (35 dB-Hz removed the weak, reflected signals on a live capture).
    var minCnoDbHz = GalileoPvtSolver.defaultMinCnoDbHz

    /// Default C/N0 floor, and the lower floor of the optional weak-signal mode (partly obstructed sky).
    static let defaultMinCnoDbHz = 35
    static let weakSignalMinCnoDbHz = 30
    /// Measurements whose receiver-reported sigma exceeds this are excluded.
    var maxPseudorangeSigmaM = 2.0
    /// Elevation-dependent noise floor (m at zenith) added to the receiver's own pseudorange sigma.
    var elevationNoiseFloorM = 0.5

    private struct Sat {
        let svid: Int
        let pos: [Double]
        let clockM: Double
        let range: Double
        let sigmaRawx: Double
    }

    private struct Row {
        let h: [Double]
        let v: Double
        let sigma: Double
        let sat: Sat
    }

    private struct Solution {
        let position: [Double]
        let clockBiasM: Double
        let used: [Sat]
        let covariance: [[Double]]
        let normalisedResiduals: [Double]
        let chiSquare: Double
        let residualRmsM: Double
    }

    /// Returns a fix, or nil and a reason when fewer than four usable authenticated satellites are available.
    func solve(epoch: RawxEpoch,
               authenticated: [Int: AuthenticatedEphemeris],
               receiverReference: (latDeg: Double, lonDeg: Double, heightM: Double)?) -> (fix: AuthenticatedPositionFix?, reason: String) {
        let tRx = epoch.rcvTowSeconds
        let gstWeek = epoch.week - Self.gpsToGstWeekOffset

        // 1. E1 / E5b pseudoranges of authenticated, healthy satellites with a current ephemeris
        var candidates: [(eph: GalileoEphemeris, e1: RawxMeasurement, e5b: RawxMeasurement?)] = []
        var excluded: [Int] = []
        let galileo = epoch.measurements.filter {
            $0.gnssId == 2 && $0.pseudorangeValid && $0.pseudorangeM > 1e7 && $0.pseudorangeM < 4e7
        }
        let groups = Dictionary(grouping: galileo, by: { $0.svId })
        for svid in groups.keys.sorted() {
            guard let group = groups[svid], let auth = authenticated[svid] else { continue }
            let eph = auth.ephemeris
            if !eph.isHealthy || abs(Self.wrapWeek(tRx - eph.toe)) > Self.maxEphemerisAgeSeconds { continue }
            let e1 = group.first { ($0.sigId == 0 || $0.sigId == 1) && $0.cnoDbHz >= minCnoDbHz }
            let e5b = group.first { ($0.sigId == 5 || $0.sigId == 6) && $0.cnoDbHz >= minCnoDbHz }
            guard let e1m = e1 else {
                excluded.append(svid) // authenticated, but too weak to trust its range
                continue
            }
            candidates.append((eph, e1m, e5b))
        }

        let dual = candidates.filter { $0.e5b != nil }.count
        var mode: AuthenticatedPvtMode
        var obs: [(eph: GalileoEphemeris, range: Double, sigma: Double)]
        if dual >= 4 {
            mode = .dualFrequencyIonoFree
            let g1 = Self.freqE1 * Self.freqE1, g2 = Self.freqE5b * Self.freqE5b
            let k1 = g1 / (g1 - g2), k2 = g2 / (g1 - g2)
            obs = candidates.compactMap { c -> (eph: GalileoEphemeris, range: Double, sigma: Double)? in
                guard let e5b = c.e5b else { return nil }
                let range = k1 * c.e1.pseudorangeM - k2 * e5b.pseudorangeM
                let sigma = sqrt(pow(k1 * c.e1.pseudorangeStdevM, 2) + pow(k2 * e5b.pseudorangeStdevM, 2))
                return (c.eph, range, sigma)
            }
        } else {
            mode = .singleFrequencyE1NoIono
            obs = candidates.map { c -> (eph: GalileoEphemeris, range: Double, sigma: Double) in
                (c.eph, c.e1.pseudorangeM, c.e1.pseudorangeStdevM)
            }
        }
        // Audit F27: when too few iono-free combinations are good enough but E1 alone has four, use E1 (the fix's mode
        // then says it has no ionospheric correction) instead of returning no fix.
        if mode == .dualFrequencyIonoFree && obs.filter({ $0.sigma <= maxPseudorangeSigmaM }).count < 4 {
            let e1Only = candidates.map { c -> (eph: GalileoEphemeris, range: Double, sigma: Double) in
                (c.eph, c.e1.pseudorangeM, c.e1.pseudorangeStdevM)
            }
            if e1Only.filter({ $0.sigma <= maxPseudorangeSigmaM }).count >= 4 {
                mode = .singleFrequencyE1NoIono
                obs = e1Only
            }
        }

        if obs.count < 4 {
            let reason = excluded.isEmpty
                ? "\(obs.count) authenticated Galileo satellite(s) with pseudoranges (4 needed)"
                : "\(obs.count) authenticated Galileo satellite(s) with strong enough signals (4 needed; weak, below \(minCnoDbHz) dB-Hz: \(Self.formatSvids(excluded)))"
            return (nil, reason)
        }

        // 2. Drop measurements the receiver itself rates as poor
        excluded.append(contentsOf: obs.filter { $0.sigma > maxPseudorangeSigmaM }.map { $0.eph.svid })
        obs = obs.filter { $0.sigma <= maxPseudorangeSigmaM }
        if obs.count < 4 {
            return (nil, "only \(obs.count) authenticated satellite(s) with good-quality pseudoranges (weak: \(Self.formatSvids(excluded)))")
        }

        // 3. Satellite positions at transmission time
        var sats: [Sat] = []
        for o in obs {
            var tTx = tRx - o.range / Self.speedOfLight
            var dt = Self.satelliteClock(o.eph, tTx, mode)
            tTx -= dt
            let (pos, rel) = Self.satellitePosition(o.eph, tTx)
            dt = Self.satelliteClock(o.eph, tTx, mode) + rel
            sats.append(Sat(svid: o.eph.svid, pos: pos, clockM: dt * Self.speedOfLight, range: o.range, sigmaRawx: o.sigma))
        }

        // 4. Weighted least squares with fault detection and exclusion
        let start: [Double] = receiverReference.map { Geodesy.llhToEcef($0.latDeg, $0.lonDeg, $0.heightM) } ?? [0, 0, 0]
        let allSats = sats
        var faultExcluded: [Int] = []
        var accepted: Solution? = nil
        while accepted == nil {
            let attempt = solveWls(sats, start)
            guard let solved = attempt.0 else { return (nil, attempt.1) }
            let dof = solved.used.count - 4
            if dof < 2 || solved.chiSquare <= Self.chiSquareThreshold(dof) {
                accepted = solved
            } else {
                // Exclude the satellite with the largest normalised residual and solve again
                let residuals = solved.normalisedResiduals
                let worstIdx = residuals.indices.max { residuals[$0] < residuals[$1] } ?? 0
                let worst = solved.used[worstIdx].svid
                excluded.append(worst)
                faultExcluded.append(worst)
                sats = sats.filter { $0.svid != worst }
            }
        }
        guard let sol = accepted else { return (nil, "no solution") }

        let finalDof = sol.used.count - 4
        let consistent = finalDof < 1 || sol.chiSquare <= Self.chiSquareThreshold(finalDof)
        var consistency: PvtConsistency = consistent ? (finalDof >= 1 ? .passed : .notTestable) : .failed

        // 5. Exclusion ambiguity. Removing the satellite with the largest residual can remove a healthy one and keep
        //    the faulty one. If another set that leaves out as many satellites also passes the test with a position
        //    far from this one, the data cannot tell which satellite was wrong.
        var separation: Double? = nil
        if consistency == .passed && !faultExcluded.isEmpty {
            if faultExcluded.count > Self.maxCheckedExclusions {
                consistency = .ambiguous
            } else {
                separation = alternativeSeparation(allSats, Set(faultExcluded), sol.position, start)
                if let separation, separation > Self.ambiguitySeparationM { consistency = .ambiguous }
            }
        }
        let x = sol.position
        let llh = Geodesy.ecefToLlh(x)
        let dops = Self.dops(sol.used, x, llh.lat, llh.lon)
        if dops.pdop > Self.maxUsablePdop {
            // Same cut-off as Android's WeakSignalPvtSolver (audit F10): no coordinates rather than amber ones
            return (nil, "the satellites are too close together in the sky (PDOP above \(Int(Self.maxUsablePdop)))")
        }

        var hOff: Double? = nil
        var vOff: Double? = nil
        if let rf = receiverReference {
            let enu = Geodesy.ecefToEnu(Geodesy.llhToEcef(rf.latDeg, rf.lonDeg, rf.heightM), x, llh.lat, llh.lon)
            hOff = sqrt(enu[0] * enu[0] + enu[1] * enu[1])
            vOff = enu[2]
        }

        // A used signal below the strong floor makes the fix approximate, whatever floor was selected (audit F11)
        let weakSvids = sol.used.map { $0.svid }.filter { svid in
            guard let c = candidates.first(where: { $0.eph.svid == svid }) else { return false }
            let e5bCno = mode == .dualFrequencyIonoFree ? c.e5b?.cnoDbHz : nil
            return min(c.e1.cnoDbHz, e5bCno ?? c.e1.cnoDbHz) < Self.defaultMinCnoDbHz
        }.sorted()

        let fix = AuthenticatedPositionFix(
            receivedAt: epoch.receivedAt,
            gst: GstTime(weekNumber: gstWeek, towSeconds: Int(floor(tRx))),
            latitudeDeg: llh.lat * 180 / .pi,
            longitudeDeg: llh.lon * 180 / .pi,
            heightM: llh.h,
            receiverClockBiasM: sol.clockBiasM,
            usedSvids: sol.used.map { $0.svid }.sorted(),
            mode: mode,
            pdop: dops.pdop, hdop: dops.hdop, vdop: dops.vdop,
            residualRmsM: sol.residualRmsM,
            horizontalOffsetToReceiverM: hOff,
            verticalOffsetToReceiverM: vOff,
            excludedSvids: excluded.sorted(),
            consistency: consistency,
            faultExcludedSvids: faultExcluded.sorted(),
            alternativeSeparationM: separation,
            minCnoDbHz: minCnoDbHz,
            weakSvids: weakSvids)
        return (fix, "")
    }

    /// Beyond this geometric PDOP the position can be kilometres off, so no fix is returned. Same value on Android
    /// (WeakSignalPvtSolver.MAX_USABLE_PDOP) and Windows/Linux. Between PositionTrust.maxPdop (10) and this the fix is amber.
    static let maxUsablePdop = 20.0

    /// Two solutions that both pass the residual test but lie further apart than this (3D) make the exclusion
    /// ambiguous. A screening value, not a validated error bound. Same values on Android and Windows/Linux.
    static let ambiguitySeparationM = 50.0
    /// Above this many excluded satellites the alternatives are not searched and the fix is marked ambiguous.
    static let maxCheckedExclusions = 2

    /// Largest distance from `chosen` to a solution that leaves out as many satellites as `dropped`, but not the same
    /// ones, and passes the residual test; nil when no such solution exists.
    private func alternativeSeparation(_ all: [Sat], _ dropped: Set<Int>, _ chosen: [Double], _ start: [Double]) -> Double? {
        var largest: Double? = nil
        for drop in Self.combinations(all.map { $0.svid }, dropped.count) where Set(drop) != dropped {
            guard let alt = solveWls(all.filter { !drop.contains($0.svid) }, start).0 else { continue }
            let dof = alt.used.count - 4
            if dof < 1 || alt.chiSquare > Self.chiSquareThreshold(dof) { continue }
            let d = Self.distance(alt.position, chosen)
            if largest == nil || d > largest! { largest = d }
        }
        return largest
    }

    private static func combinations(_ items: [Int], _ k: Int) -> [[Int]] {
        if k == 0 { return [[]] }
        var out: [[Int]] = []
        for (i, item) in items.enumerated() {
            for rest in combinations(Array(items[(i + 1)...]), k - 1) { out.append([item] + rest) }
        }
        return out
    }

    private func solveWls(_ sats: [Sat], _ start: [Double]) -> (Solution?, String) {
        var x = start
        var b = 0.0
        var rows: [Row] = []
        var cov: [[Double]]? = nil
        for iter in 0..<15 {
            let positionKnown = Self.norm(x) > 6.0e6
            let llh = positionKnown ? Geodesy.ecefToLlh(x) : (lat: 0.0, lon: 0.0, h: 0.0)
            rows = []
            for s in sats {
                let p = Self.rotateEarth(s.pos, Self.omegaEarth * Self.distance(s.pos, x) / Self.speedOfLight)
                let rho = Self.distance(p, x)
                var tropo = 0.0
                var sinEl = 1.0
                if positionKnown {
                    let el = Geodesy.elevation(x, p, llh.lat, llh.lon)
                    if iter >= 2 && el < elevationMaskDeg * .pi / 180 { continue }
                    tropo = Self.troposphere(el, llh.h)
                    sinEl = max(sin(el), 0.1)
                }
                let sigma = sqrt(s.sigmaRawx * s.sigmaRawx + pow(elevationNoiseFloorM / sinEl, 2))
                let h = [(x[0] - p[0]) / rho, (x[1] - p[1]) / rho, (x[2] - p[2]) / rho, 1.0]
                rows.append(Row(h: h, v: s.range - (rho + b - s.clockM + tropo), sigma: sigma, sat: s))
            }

            if rows.count < 4 {
                return (nil, "\(rows.count) usable authenticated satellite(s) above the \(Int(elevationMaskDeg))° mask (4 needed)")
            }

            guard let ls = Self.leastSquares(rows.map { $0.h }, rows.map { $0.v }, rows.map { 1.0 / ($0.sigma * $0.sigma) }) else {
                return (nil, "singular geometry")
            }
            let dx = ls.0
            x[0] += dx[0]; x[1] += dx[1]; x[2] += dx[2]; b += dx[3]
            cov = ls.1
            if iter >= 3 && sqrt(dx[0] * dx[0] + dx[1] * dx[1] + dx[2] * dx[2]) < 1e-3 { break }
        }

        let llh = Geodesy.ecefToLlh(x)
        let residuals: [Double] = rows.map { rw in
            let p = Self.rotateEarth(rw.sat.pos, Self.omegaEarth * Self.distance(rw.sat.pos, x) / Self.speedOfLight)
            let el = Geodesy.elevation(x, p, llh.lat, llh.lon)
            return rw.sat.range - (Self.distance(p, x) + b - rw.sat.clockM + Self.troposphere(el, llh.h))
        }
        let normalised = residuals.enumerated().map { abs($0.element) / rows[$0.offset].sigma }
        let chi = normalised.reduce(0) { $0 + $1 * $1 }
        let rms = sqrt(residuals.reduce(0) { $0 + $1 * $1 } / Double(residuals.count))
        return (Solution(position: x, clockBiasM: b, used: rows.map { $0.sat }, covariance: cov ?? [],
                         normalisedResiduals: normalised, chiSquare: chi, residualRmsM: rms), "")
    }

    /// Chi-square threshold for a false-alarm probability of 0.1 %.
    private static func chiSquareThreshold(_ dof: Int) -> Double {
        switch dof {
        case 1: return 10.83
        case 2: return 13.82
        case 3: return 16.27
        case 4: return 18.47
        case 5: return 20.52
        case 6: return 22.46
        case 7: return 24.32
        case 8: return 26.12
        default: return Double(dof) + 3.09 * sqrt(2.0 * Double(dof)) + 3
        }
    }

    private static func formatSvids(_ svids: [Int]) -> String {
        let list = svids.sorted().map { String(format: "E%02d", $0) }
        return list.isEmpty ? "none" : list.joined(separator: ",")
    }

    /// Satellite clock offset (s) without the relativistic term; E1-only users subtract BGD(E1,E5b).
    static func satelliteClock(_ eph: GalileoEphemeris, _ t: Double, _ mode: AuthenticatedPvtMode) -> Double {
        let dt = wrapWeek(t - eph.toc)
        let clk = eph.af0 + eph.af1 * dt + eph.af2 * dt * dt
        return mode == .singleFrequencyE1NoIono ? clk - eph.bgdE1E5bSeconds : clk
    }

    /// ECEF position (m) at GST time of week t, and the relativistic clock term (s).
    static func satellitePosition(_ eph: GalileoEphemeris, _ t: Double) -> ([Double], Double) {
        let a = eph.sqrtA * eph.sqrtA
        let n0 = sqrt(mu / (a * a * a))
        let tk = wrapWeek(t - eph.toe)
        let n = n0 + eph.deltaN
        let m = eph.m0 + n * tk
        let e = eph.eccentricity
        var ek = m
        for _ in 0..<30 {
            let next = m + e * sin(ek)
            if abs(next - ek) < 1e-14 { ek = next; break }
            ek = next
        }
        let sinE = sin(ek), cosE = cos(ek)
        let nu = atan2(sqrt(1 - e * e) * sinE, cosE - e)
        let phi = nu + eph.omega
        let sin2 = sin(2 * phi), cos2 = cos(2 * phi)
        let u = phi + eph.cus * sin2 + eph.cuc * cos2
        let r = a * (1 - e * cosE) + eph.crs * sin2 + eph.crc * cos2
        let inc = eph.i0 + eph.cis * sin2 + eph.cic * cos2 + eph.idot * tk
        let xp = r * cos(u), yp = r * sin(u)
        let omega = eph.omega0 + (eph.omegaDot - omegaEarth) * tk - omegaEarth * eph.toe
        let cosO = cos(omega), sinO = sin(omega), cosI = cos(inc)
        let rel = relativisticF * e * eph.sqrtA * sinE
        return ([xp * cosO - yp * cosI * sinO, xp * sinO + yp * cosI * cosO, yp * sin(inc)], rel)
    }

    static func wrapWeek(_ dtIn: Double) -> Double {
        var dt = dtIn
        if dt > 302_400 { dt -= 604_800 } else if dt < -302_400 { dt += 604_800 }
        return dt
    }

    /// Standard-atmosphere zenith delay with a simple elevation mapping (metres).
    private static func troposphere(_ elevationRad: Double, _ heightM: Double) -> Double {
        let el = elevationRad <= 0 ? 0.05 : elevationRad
        let h = min(max(heightM, -500), 9000)
        let zenith = 2.3 * exp(-0.116e-3 * h)
        let s = sin(el)
        return zenith * 1.001 / sqrt(0.002001 + s * s)
    }

    private static func rotateEarth(_ p: [Double], _ angle: Double) -> [Double] {
        let c = cos(angle), s = sin(angle)
        return [c * p[0] + s * p[1], -s * p[0] + c * p[1], p[2]]
    }

    private static func distance(_ a: [Double], _ b: [Double]) -> Double {
        let dx = a[0] - b[0], dy = a[1] - b[1], dz = a[2] - b[2]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private static func norm(_ a: [Double]) -> Double {
        sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
    }

    private static func leastSquares(_ h: [[Double]], _ v: [Double], _ w: [Double]) -> ([Double], [[Double]])? {
        var n = Array(repeating: Array(repeating: 0.0, count: 4), count: 4)
        var y = Array(repeating: 0.0, count: 4)
        for k in 0..<h.count {
            for i in 0..<4 {
                y[i] += h[k][i] * w[k] * v[k]
                for j in 0..<4 {
                    n[i][j] += h[k][i] * w[k] * h[k][j]
                }
            }
        }
        guard let inv = invert4(n) else { return nil }
        var dx = Array(repeating: 0.0, count: 4)
        for i in 0..<4 {
            for j in 0..<4 {
                dx[i] += inv[i][j] * y[j]
            }
        }
        return (dx, inv)
    }

    private static func invert4(_ a: [[Double]]) -> [[Double]]? {
        let n = 4
        var m = Array(repeating: Array(repeating: 0.0, count: 2 * n), count: n)
        for i in 0..<n {
            for j in 0..<n { m[i][j] = a[i][j] }
            m[i][n + i] = 1
        }
        for col in 0..<n {
            var pivot = col
            for r in (col + 1)..<n where abs(m[r][col]) > abs(m[pivot][col]) {
                pivot = r
            }
            if abs(m[pivot][col]) < 1e-12 { return nil }
            if pivot != col { m.swapAt(col, pivot) }
            let d = m[col][col]
            for j in 0..<(2 * n) { m[col][j] /= d }
            for r in 0..<n where r != col {
                let f = m[r][col]
                for j in 0..<(2 * n) { m[r][j] -= f * m[col][j] }
            }
        }
        return (0..<n).map { i in (0..<n).map { j in m[i][n + j] } }
    }

    /// Geometric PDOP, HDOP and VDOP: unit weights, line-of-sight geometry only (the ESA/Navipedia definition),
    /// the same on every platform. The weighted least-squares covariance is a different quantity and is not used.
    private static func dops(_ used: [Sat], _ x: [Double], _ lat: Double, _ lon: Double) -> (pdop: Double, hdop: Double, vdop: Double) {
        let h: [[Double]] = used.map { s in
            let p = rotateEarth(s.pos, omegaEarth * distance(s.pos, x) / speedOfLight)
            let rho = distance(p, x)
            return [(x[0] - p[0]) / rho, (x[1] - p[1]) / rho, (x[2] - p[2]) / rho, 1.0]
        }
        guard let (_, q) = leastSquares(h, Array(repeating: 0.0, count: h.count), Array(repeating: 1.0, count: h.count)) else {
            return (0, 0, 0)
        }
        let r = Geodesy.enuRotation(lat, lon)
        var qe = Array(repeating: Array(repeating: 0.0, count: 3), count: 3)
        for i in 0..<3 {
            for j in 0..<3 {
                var s = 0.0
                for k in 0..<3 {
                    for l in 0..<3 {
                        s += r[i][k] * q[k][l] * r[j][l]
                    }
                }
                qe[i][j] = s
            }
        }
        let hdop = sqrt(max(0, qe[0][0] + qe[1][1]))
        let vdop = sqrt(max(0, qe[2][2]))
        let pdop = sqrt(max(0, q[0][0] + q[1][1] + q[2][2]))
        return (pdop, hdop, vdop)
    }
}

// MARK: - WGS-84 geodesy

enum Geodesy {
    private static let a = 6_378_137.0
    private static let f = 1 / 298.257223563
    private static let e2 = f * (2 - f)

    static func llhToEcef(_ latDeg: Double, _ lonDeg: Double, _ h: Double) -> [Double] {
        let lat = latDeg * .pi / 180, lon = lonDeg * .pi / 180
        let sinLat = sin(lat)
        let n = a / sqrt(1 - e2 * sinLat * sinLat)
        return [(n + h) * cos(lat) * cos(lon), (n + h) * cos(lat) * sin(lon), (n * (1 - e2) + h) * sinLat]
    }

    /// Latitude and longitude in radians, ellipsoidal height in metres.
    static func ecefToLlh(_ x: [Double]) -> (lat: Double, lon: Double, h: Double) {
        let p = sqrt(x[0] * x[0] + x[1] * x[1])
        let lon = atan2(x[1], x[0])
        var lat = atan2(x[2], p * (1 - e2))
        var h = 0.0
        for _ in 0..<10 {
            let sinLat = sin(lat)
            let n = a / sqrt(1 - e2 * sinLat * sinLat)
            h = p / cos(lat) - n
            lat = atan2(x[2], p * (1 - e2 * n / (n + h)))
        }
        return (lat, lon, h)
    }

    static func enuRotation(_ lat: Double, _ lon: Double) -> [[Double]] {
        let sl = sin(lat), cl = cos(lat), so = sin(lon), co = cos(lon)
        return [[-so, co, 0], [-sl * co, -sl * so, cl], [cl * co, cl * so, sl]]
    }

    /// East-North-Up vector (m) from origin to target.
    static func ecefToEnu(_ origin: [Double], _ target: [Double], _ lat: Double, _ lon: Double) -> [Double] {
        let r = enuRotation(lat, lon)
        let dx = target[0] - origin[0], dy = target[1] - origin[1], dz = target[2] - origin[2]
        return [
            r[0][0] * dx + r[0][1] * dy + r[0][2] * dz,
            r[1][0] * dx + r[1][1] * dy + r[1][2] * dz,
            r[2][0] * dx + r[2][1] * dy + r[2][2] * dz
        ]
    }

    static func elevation(_ receiver: [Double], _ satellite: [Double], _ lat: Double, _ lon: Double) -> Double {
        let enu = ecefToEnu(receiver, satellite, lat, lon)
        return atan2(enu[2], sqrt(enu[0] * enu[0] + enu[1] * enu[1]))
    }
}
