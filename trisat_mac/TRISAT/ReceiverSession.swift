import Combine
import Foundation

/// A position reported by a receiver ($xxGGA) or calculated from authenticated navigation data.
struct ReceiverPosition: Equatable {
    let latitude: Double
    let longitude: Double
    /// Height above the WGS-84 ellipsoid; nil when the receiver did not give the geoid separation.
    let height: Double?
    let satellites: Int
    let at: Date
}

/// One receiver, or one session log: its own OSNMA verifier and position solver, the same engine as the main screens.
/// Nothing is shared between two sessions, so one receiver can never authenticate another's data.
final class ReceiverSession: ObservableObject, Identifiable {
    let id = UUID()
    let name: String

    /// Changes at most once a second while data arrives; the screens read the values below then.
    @Published private(set) var revision = 0

    private(set) var lastDataAt: Date?
    private(set) var nmeaLines = 0
    private(set) var rejectedLines = 0
    private(set) var pages = 0
    private(set) var crcOkPages = 0
    private(set) var rawxEpochs = 0
    private(set) var fixQuality = 0
    private(set) var receiverPosition: ReceiverPosition?
    private(set) var authenticatedFix: AuthenticatedPositionFix?
    private(set) var authenticatedFixCount = 0
    /// Fixes that the main screen would show in green (`PositionTrust.isAdmissible`).
    private(set) var admissibleFixCount = 0
    private(set) var statusText = "Waiting for data."
    private(set) var firstPageAt: Date?
    private(set) var krootAt: Date?
    private(set) var firstFixAt: Date?
    private(set) var firstAdmissibleFixAt: Date?
    let hasTrustAnchors: Bool

    var onReceiverPosition: ((Int, ReceiverPosition) -> Void)?
    var onAuthenticatedFix: ((Int, AuthenticatedPositionFix) -> Void)?

    private let verifier = OsnmaLiveVerifier()
    private let solver = GalileoPvtSolver()
    private var reference: (latDeg: Double, lonDeg: Double, heightM: Double)?
    private var lastRevisionAt = Date.distantPast

    init(name: String, anchors: EuspaTrustAnchors?, minCnoDbHz: Int = GalileoPvtSolver.defaultMinCnoDbHz, start: Date = Date()) {
        self.name = name
        hasTrustAnchors = anchors != nil
        solver.minCnoDbHz = minCnoDbHz
        if let anchors { verifier.applyTrustAnchors(anchors, now: start) }
    }

    func summary(now: Date = Date()) -> OsnmaLiveSummary {
        verifier.summary(hasAnyInavMessages: pages > 0, now: now)
    }

    // MARK: Input

    func ingest(line raw: String, at date: Date = Date()) {
        let line = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard line.hasPrefix("$") else { return }
        guard SerialStreamFramer.lineIsValid(line) else {
            rejectedLines += 1
            return
        }
        received(date)
        if line.hasPrefix(UbxRawxParser.relaySentencePrefix) {
            if let epoch = UbxRawxParser.parseRelaySentence(line, receivedAt: date) { ingest(rawx: epoch) }
            return
        }
        nmeaLines += 1
        let f = (line.split(separator: "*").first ?? "").split(separator: ",", omittingEmptySubsequences: false).map(String.init)
        if f[0] == "$GALINAV" {
            guard f.count >= 4, let svid = Int(f[1]), (1...36).contains(svid), let wordType = Int(f[2]),
                  let data = GalileoINavMessage.decodeHexPayload(f[3]) else { return }
            ingest(page: GalileoINavMessage(svid: svid, submessageId: wordType, data: data, status: 0, timestamp: date, band: "E1-B"))
        } else if f[0].hasSuffix("GGA"), f.count >= 12 {
            ingest(gga: f, at: date)
        }
    }

    func ingest(page message: GalileoINavMessage) {
        guard !message.isSimulated else { return }
        received(message.timestamp)
        pages += 1
        let page: ParsedGalileoINavPage?
        switch message.data.count {
        case 32...: page = GalileoINavBitParser.parseUbxSfrbx228(svid: message.svid, data: message.data)
        case 30, 31: page = GalileoINavBitParser.parseFull240Bit(svid: message.svid, data: message.data)
        case 29: page = GalileoINavBitParser.parseAndroid228(svid: message.svid, data: message.data)
        default: page = nil
        }
        if page?.crcValid == true { crcOkPages += 1 }
        guard let page, !message.band.contains("E5") else { return } // E5b-I carries no OSNMA
        verifier.ingest(page: page, receivedAt: message.timestamp)
        _ = verifier.drainEvents()
        if firstPageAt == nil { firstPageAt = message.timestamp }
        if krootAt == nil, summary(now: message.timestamp).hasVerifiedKroot { krootAt = message.timestamp }
    }

    func ingest(rawx epoch: RawxEpoch) {
        received(epoch.receivedAt)
        rawxEpochs += 1
        let authenticated = verifier.currentAuthenticatedEphemerides()
        guard !authenticated.isEmpty else {
            statusText = hasTrustAnchors ? "Pseudoranges received; no authenticated ephemeris yet."
                                         : "No EUSPA public key loaded: nothing can be authenticated."
            return
        }
        let result = solver.solve(epoch: epoch, authenticated: authenticated, receiverReference: reference)
        guard let fix = result.fix else {
            statusText = "No authenticated fix: \(result.reason)"
            if let last = authenticatedFix, epoch.receivedAt.timeIntervalSince(last.receivedAt) > 30 { authenticatedFix = nil }
            return
        }
        authenticatedFix = fix
        authenticatedFixCount += 1
        if firstFixAt == nil { firstFixAt = fix.receivedAt }
        if PositionTrust.isAdmissible(fix) {
            admissibleFixCount += 1
            if firstAdmissibleFixAt == nil { firstAdmissibleFixAt = fix.receivedAt }
        }
        statusText = "\(fix.usedSvids.count) authenticated satellites · \(fix.modeLabel) · \(fix.consistencyLabel)"
        onAuthenticatedFix?(Int(epoch.rcvTowSeconds.rounded()), fix)
    }

    private func ingest(gga f: [String], at date: Date) {
        fixQuality = Int(f[6]) ?? 0
        guard fixQuality != 0, let utc = Double(f[1]), let latitude = Self.coordinate(f[2], f[3]), let longitude = Self.coordinate(f[4], f[5]) else { return }
        let altitude = Double(f[9]), separation = Double(f[11])
        if let altitude { reference = (latitude, longitude, altitude + (separation ?? 0)) }
        let position = ReceiverPosition(latitude: latitude, longitude: longitude,
                                        height: altitude.flatMap { a in separation.map { a + $0 } },
                                        satellites: Int(f[7]) ?? 0, at: date)
        receiverPosition = position
        onReceiverPosition?(Int((utc * 10).rounded()), position)
    }

    private static func coordinate(_ value: String, _ direction: String) -> Double? {
        guard let raw = Double(value), ["N", "S", "E", "W"].contains(direction) else { return nil }
        let degrees = (raw / 100).rounded(.down)
        let result = degrees + (raw - degrees * 100) / 60
        return direction == "S" || direction == "W" ? -result : result
    }

    private func received(_ date: Date) {
        lastDataAt = date
        let now = Date()
        if now.timeIntervalSince(lastRevisionAt) >= 1 {
            lastRevisionAt = now
            revision += 1
        }
    }
}
