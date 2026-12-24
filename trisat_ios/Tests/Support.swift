import XCTest
@testable import TRISAT

/// Shared test data and small builders. The data lives in `testdata/` at the root of the repository, the same files the
/// Android, .NET and web suites use.
enum Fixtures {
    static let repository = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()

    static func data(_ path: String) throws -> Data {
        try Data(contentsOf: repository.appendingPathComponent("testdata/" + path))
    }

    static func lines(_ path: String) throws -> [String] {
        String(decoding: try data(path), as: UTF8.self).split(whereSeparator: \.isNewline).map(String.init).filter { !$0.hasPrefix("#") }
    }

    static let merkleXml = "osnma/OSNMA_MerkleTree_20251210100000_newPKID_2.xml"
    static let keyXml = "osnma/OSNMA_PublicKey_20251210100000_newPKID_2.xml"

    static func anchors() throws -> EuspaTrustAnchors {
        try EuspaOsnmaXmlLoader.load(merkleTreeXml: data(merkleXml), publicKeyXml: data(keyXml))
    }

    /// A phone capture (29-byte pages): arrival, page and its hex.
    static func phoneCapture(_ name: String) throws -> [(at: Date, page: ParsedGalileoINavPage, hex: String)] {
        let iso = ISO8601DateFormatter()
        iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return try lines(name).map { line in
            let f = line.split(separator: ",").map(String.init)
            let at = try XCTUnwrap(Double(f[0]).map { Date(timeIntervalSince1970: $0 / 1000) } ?? iso.date(from: f[0]))
            let page = try XCTUnwrap(GalileoINavBitParser.parseAndroid228(svid: XCTUnwrap(Int(f[1])), data: Data(XCTUnwrap(OsnmaHex.decode(f[2])))))
            return (at, page, f[2])
        }
    }

    static let slowMac = "osnma/s22_zedf9p_e1b_inav_slowmac.csv"

    /// A verifier that has seen the whole slow-MAC capture: six authenticated ephemerides.
    static func verifierAfterSlowMac() throws -> OsnmaLiveVerifier {
        let verifier = OsnmaLiveVerifier()
        verifier.applyTrustAnchors(try anchors())
        for p in try phoneCapture(slowMac) { verifier.ingest(page: p.page, receivedAt: p.at) }
        return verifier
    }

    /// The six ephemerides of that capture with the issues of data the shared position cases were calculated with (IODNAV
    /// in make_pvt_cases.py). At the end of the capture the verifier has authenticated a newer one of E15.
    static func slowMacEphemerides() throws -> [Int: AuthenticatedEphemeris] {
        let issues = [5: 56, 13: 56, 15: 50, 21: 56, 27: 56, 34: 56]
        let verifier = OsnmaLiveVerifier()
        verifier.applyTrustAnchors(try anchors())
        var result: [Int: AuthenticatedEphemeris] = [:]
        for p in try phoneCapture(slowMac) {
            verifier.ingest(page: p.page, receivedAt: p.at)
            for (svid, a) in verifier.currentAuthenticatedEphemerides() where a.ephemeris.iodNav == issues[svid] { result[svid] = a }
        }
        XCTAssertEqual(Set(result.keys), Set(issues.keys))
        XCTAssertEqual(verifier.currentAuthenticatedEphemerides()[15]?.ephemeris.iodNav, 56)
        return result
    }

    static func temporaryDirectory() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("trisat-tests-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }
}

/// One case of `testdata/pvt/pvt_cases.csv`, whose answers were calculated apart from the engines.
struct PvtCase {
    let name: String, receiver: [Double], tow: Double, week: Int, dual: Bool, ranges: [(svid: Int, range: Double)]
    let used: [Int], pdop: Double, state: String, level: String, errorM: Double

    init(_ line: String) {
        let f = line.split(separator: ",").map(String.init)
        func d(_ i: Int) -> Double { Double(f[i])! }
        name = f[0]
        receiver = Geodesy.llhToEcef(d(1), d(2), d(3))
        (tow, week, dual) = (d(4), Int(f[5])!, f[6] == "dual")
        ranges = f[7].split(separator: "+").map { let m = $0.split(separator: ":"); return (Int(m[0])!, Double(m[1])!) }
        (used, pdop, state, level, errorM) = (f[8].split(separator: "+").map { Int($0)! }, d(9), f[10], f[11], d(12))
    }

    static func all() throws -> [PvtCase] { try Fixtures.lines("pvt/pvt_cases.csv").dropFirst().map(PvtCase.init) }

    func epoch(at: Date = Date(timeIntervalSince1970: 0), cno: (Int) -> Int = { _ in 40 }, e5bSigma: Double = 0.5) -> RawxEpoch {
        RawxEpoch(rcvTowSeconds: tow, week: week, leapSeconds: 18, measurements: ranges.flatMap { r in
            (dual ? [0, 5] : [0]).map {
                RawxMeasurement(gnssId: 2, svId: r.svid, sigId: $0, pseudorangeM: r.range, cnoDbHz: cno(r.svid),
                                pseudorangeStdevM: $0 == 5 ? e5bSigma : 0.5, pseudorangeValid: true)
            }
        }, receivedAt: at)
    }

    /// The same epoch as a UBX-RXM-RAWX payload (sigma code 6 = 0.64 m).
    var rawxPayload: [UInt8] {
        func le(_ v: UInt64, _ n: Int) -> [UInt8] { (0..<n).map { UInt8(truncatingIfNeeded: v >> (8 * UInt64($0))) } }
        var p = le(tow.bitPattern, 8) + le(UInt64(week), 2) + [18, UInt8(ranges.count), 1, 1, 0, 0]
        for r in ranges {
            p += le(r.range.bitPattern, 8) + [UInt8](repeating: 0, count: 12) + [2, UInt8(r.svid), 0, 0, 0, 0, 40, 6, 0, 0, 1, 0]
        }
        return p
    }
}

func nmea(_ body: String) -> String {
    "$\(body)*" + String(format: "%02X", body.utf8.reduce(UInt8(0)) { $0 ^ $1 })
}
