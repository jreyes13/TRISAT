import Foundation

/// The result of running a whole session log through the OSNMA verifier and the position solver, with the log's own clock.
struct SessionReport: Codable, Equatable {
    var file = ""
    var start = Date.distantPast
    var durationSeconds = 0.0
    var nmeaLines = 0
    var galileoPages = 0
    var crcOkPages = 0
    var rawxEpochs = 0
    var unusableRawxLines = 0
    var skippedSimulated = 0
    var clockJumps = 0
    var mixesSessions = false
    var newerFormat = false
    var hasTrustAnchors = false
    var krootVerified = false
    var verifiedTags = 0
    var failedTags = 0
    var slowMacTags = 0
    var authenticatedSatellites: [Int] = []
    var fixes = 0
    var admissibleFixes = 0
    var secondsToKroot: Double?
    var secondsToFirstFix: Double?
    var secondsToFirstAdmissibleFix: Double?
    var meanLatitude: Double?
    var meanLongitude: Double?
    var meanHeight: Double?
    /// Horizontal spread (RMS) of the admissible fixes around their mean.
    var spreadM: Double?
    var medianOffsetToReceiverM: Double?
    var lastFix: String?

    static let argument = "--session-report"
    /// A report runs in a process of its own, so it reads more than a replay on screen does.
    static let maxBytes = 512 * 1024 * 1024

    static func make(url: URL, anchors: EuspaTrustAnchors?, minCnoDbHz: Int = GalileoPvtSolver.defaultMinCnoDbHz) throws -> SessionReport {
        if let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize, size > maxBytes {
            throw CocoaError(.fileReadTooLarge)
        }
        let log = SessionLogParser.parse(String(decoding: try Data(contentsOf: url, options: .mappedIfSafe), as: UTF8.self))
        var report = SessionReport()
        report.file = url.lastPathComponent
        report.nmeaLines = log.nmeaLines
        report.unusableRawxLines = (log.rawxKinds["summary"] ?? 0) + (log.rawxKinds["unreadable"] ?? 0)
        report.skippedSimulated = log.skippedSimulated
        report.clockJumps = log.clockJumps
        report.mixesSessions = log.mixesSessions
        report.newerFormat = log.isNewerFormat
        report.hasTrustAnchors = anchors != nil
        guard let start = log.start else { return report }
        report.start = start
        report.durationSeconds = log.duration

        let session = ReceiverSession(name: report.file, anchors: anchors, minCnoDbHz: minCnoDbHz, start: start)
        var admissible: [AuthenticatedPositionFix] = [], offsets: [Double] = []
        session.onAuthenticatedFix = { _, fix in
            report.lastFix = SessionLogWriter.fixLine(fix)
            guard PositionTrust.isAdmissible(fix) else { return }
            admissible.append(fix)
            if let offset = fix.horizontalOffsetToReceiverM { offsets.append(offset) }
        }
        for entry in log.entries {
            autoreleasepool {
                switch entry.payload {
                case .nmea(let line):
                    session.ingest(line: line, at: entry.time)
                case .inav(let svid, let band, let wordType, let hex):
                    guard let data = GalileoINavMessage.decodeHexPayload(hex) else { return }
                    session.ingest(page: GalileoINavMessage(svid: svid, submessageId: wordType, data: data, status: 0, timestamp: entry.time, band: band))
                case .rawx(let hex):
                    if let epoch = UbxRawxParser.parseLogHex(hex, at: entry.time) { session.ingest(rawx: epoch) }
                case .phone(let text):
                    if let epoch = GnssViewModel.parsePhoneRawx(text, at: entry.time) { session.ingest(rawx: epoch) }
                }
            }
        }

        let summary = session.summary(now: log.end ?? start)
        report.galileoPages = session.pages
        report.crcOkPages = session.crcOkPages
        report.rawxEpochs = session.rawxEpochs
        report.krootVerified = summary.hasVerifiedKroot
        report.verifiedTags = summary.verifiedTags
        report.failedTags = summary.failedTags
        report.slowMacTags = summary.verifiedSlowMacTags
        report.authenticatedSatellites = Set(admissible.flatMap(\.usedSvids)).sorted()
        report.fixes = session.authenticatedFixCount
        report.admissibleFixes = admissible.count
        report.secondsToKroot = session.krootAt?.timeIntervalSince(start)
        report.secondsToFirstFix = session.firstFixAt?.timeIntervalSince(start)
        report.secondsToFirstAdmissibleFix = session.firstAdmissibleFixAt?.timeIntervalSince(start)
        if !admissible.isEmpty {
            // Averaged in ECEF, so a log on either side of the 180° meridian is right too
            let points = admissible.map { Geodesy.llhToEcef($0.latitudeDeg, $0.longitudeDeg, $0.heightM) }
            let mean = (0..<3).map { axis in points.reduce(0) { $0 + $1[axis] } / Double(points.count) }
            let llh = Geodesy.ecefToLlh(mean)
            (report.meanLatitude, report.meanLongitude, report.meanHeight) = (llh.lat * 180 / .pi, llh.lon * 180 / .pi, llh.h)
            let squares = points.map { p -> Double in
                let enu = Geodesy.ecefToEnu(mean, p, llh.lat, llh.lon)
                return enu[0] * enu[0] + enu[1] * enu[1]
            }
            report.spreadM = (squares.reduce(0, +) / Double(squares.count)).squareRoot()
        }
        if !offsets.isEmpty { report.medianOffsetToReceiverM = offsets.sorted()[offsets.count / 2] }
        return report
    }

    // MARK: Command line

    /// `--session-report FILE [--min-cno 30]`: prints the report as JSON. It uses the public keys loaded in the app.
    static func runCommandLine(_ arguments: [String]) -> Int32 {
        guard let i = arguments.firstIndex(of: argument), i + 1 < arguments.count else {
            FileHandle.standardError.write(Data("Usage: \(argument) FILE [--min-cno DBHZ]\n".utf8))
            return 2
        }
        var minCno = GalileoPvtSolver.defaultMinCnoDbHz
        if let j = arguments.firstIndex(of: "--min-cno"), j + 1 < arguments.count, let value = Int(arguments[j + 1]) {
            minCno = max(GalileoPvtSolver.weakSignalMinCnoDbHz, value) // never below the app's own weak-signal floor
        }
        do {
            let saved = EuspaKeyFileStore.loadSaved()
            let anchors = saved.merkleTreeXml == nil && saved.publicKeyXml == nil
                ? nil : try EuspaOsnmaXmlLoader.load(merkleTreeXml: saved.merkleTreeXml, publicKeyXml: saved.publicKeyXml)
            let encoder = JSONEncoder()
            encoder.dateEncodingStrategy = .iso8601
            encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
            FileHandle.standardOutput.write(try encoder.encode(try make(url: URL(fileURLWithPath: arguments[i + 1]), anchors: anchors, minCnoDbHz: minCno)))
            FileHandle.standardOutput.write(Data("\n".utf8))
            return 0
        } catch {
            FileHandle.standardError.write(Data("\(error.localizedDescription)\n".utf8))
            return 1
        }
    }
}
