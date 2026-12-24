import Foundation
#if canImport(UIKit)
import UIKit
#endif

/// Per-session text log, in the same format as TRISAT for Windows (`Trisat.Core/Services/SessionLogWriter.cs`),
/// so the web Log Analyzer reads iPad, iPhone and Mac sessions too.
///
/// One file per run, `YYYYMMDD_HHMMSS_TRISAT.log` after the local start time, created exclusively (a run started in
/// the same second gets `YYYYMMDD_HHMMSS_2_TRISAT.log`) with a session id in its header (audit F30), in `Documents/Logs`
/// (visible in the Files app under "On My iPad › TRISAT › Logs"). Each line is `UTC timestamp [CATEGORY] message`:
/// `RX`, `CLOCK`, `INAV` / `INAV-SIMULATED`, `RAWX`, `OSNMA`, `OSNMA-STATUS`, `AUTH-PVT` and `SYS`.
/// Writing never throws: if the file cannot be written the log disables itself and `lastError` says why.
final class SessionLogWriter {
    /// Version of the line formats, in the header (audit F28). 2: `[RAWX]` is a UBX frame or a RAWX payload in hex,
    /// Android's `PHONE WN ...` text, or `SUMMARY WN ...` without ranges; `[CLOCK]` lines. Files without it are version 1.
    nonisolated static let format = 2

    private let queue = DispatchQueue(label: "trisat.session-log", qos: .utility)
    private var handle: FileHandle?

    private(set) var fileURL: URL
    let sessionId = String(UUID().uuidString.prefix(8)).lowercased()
    private(set) var lastError: String?
    /// When data last reached the file, and when writing stopped (audit F31: shown so a stopped log is noticed).
    private(set) var lastSavedAt: Date?
    private(set) var stoppedAt: Date?
    var isActive: Bool { handle != nil }
    private let directory: URL
    private let baseName: String
    private let appLabel: String
    /// True while a session log is replayed: replayed data must never be written as if it were live.
    var isSuspended = false

    private static let utcFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(identifier: "UTC")
        f.dateFormat = "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'"
        return f
    }()

    private static func localFormatter(_ format: String) -> DateFormatter {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = format
        return f
    }

    static var defaultDirectory: URL {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        #if os(macOS)
        return docs.appendingPathComponent("TRISAT/Logs", isDirectory: true)
        #else
        return docs.appendingPathComponent("Logs", isDirectory: true)
        #endif
    }

    init(directory: URL = SessionLogWriter.defaultDirectory, start: Date = Date(), appLabel: String = "TRISAT") {
        self.directory = directory
        self.appLabel = appLabel
        baseName = Self.localFormatter("yyyyMMdd_HHmmss").string(from: start)
        fileURL = directory.appendingPathComponent(baseName + "_TRISAT.log")
        open(start: start, note: "")
    }

    /// Creates the next free `…_TRISAT.log` / `…_n_TRISAT.log` with O_EXCL, so no run ever appends to another's file.
    private func open(start: Date, note: String) {
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            var created: (URL, Int32)?
            for n in 1...99 where created == nil {
                let url = directory.appendingPathComponent(n == 1 ? "\(baseName)_TRISAT.log" : "\(baseName)_\(n)_TRISAT.log")
                let fd = Darwin.open(url.path, O_WRONLY | O_CREAT | O_EXCL, 0o644)
                if fd >= 0 { created = (url, fd) } else if errno != EEXIST { throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO) }
            }
            guard let (url, fd) = created else { throw POSIXError(.EEXIST) }
            fileURL = url
            let h = FileHandle(fileDescriptor: fd, closeOnDealloc: true)
            try h.write(contentsOf: Data([0xEF, 0xBB, 0xBF])) // UTF-8 BOM, as on Windows
            handle = h
            lastSavedAt = Date()
            let local = Self.localFormatter("yyyy-MM-dd HH:mm:ss").string(from: start)
            let zone = Self.localFormatter("xxx").string(from: start)
            append("# \(appLabel) session log · started \(local) local (\(zone)) · timestamps below are UTC · session \(sessionId) · format \(Self.format)\(note)\n")
        } catch {
            lastError = error.localizedDescription
            stoppedAt = Date()
            handle = nil
        }
    }

    /// After a write error: continues the session in a new file. Returns whether logging works again.
    @discardableResult
    func startNewFile() -> Bool {
        queue.sync {
            guard lastError != nil else { return }
            lastError = nil
            stoppedAt = nil
            open(start: Date(), note: " (new file after a write error)")
        }
        return isActive
    }

    /// One line for the screen: where the log goes and when data last reached it, or why it stopped.
    var statusText: String {
        let time = Self.localFormatter("HH:mm:ss")
        let saved = lastSavedAt.map { "last saved \(time.string(from: $0))" } ?? "nothing saved yet"
        let name = fileURL.lastPathComponent
        if let error = lastError {
            return "STOPPED\(stoppedAt.map { " at \(time.string(from: $0))" } ?? ""): \(error) · \(saved) · \(name) is incomplete"
        }
        return isActive ? "Recording to \(name) · \(saved)" : "Closed · \(name) · \(saved)"
    }

    /// Not through `queue`: a queued write can hold the last reference, and then this runs on that queue. Nothing else
    /// can be using the file here, since every queued write keeps the writer alive.
    deinit {
        closeFile()
    }

    func write(_ category: String, _ message: String, at date: Date = Date()) {
        guard handle != nil, !isSuspended else { return }
        let line = "\(Self.utcFormatter.string(from: date)) [\(category)] \(message)\n"
        append(line)
    }

    func close() {
        queue.sync { closeFile() }
    }

    private func closeFile() {
        guard let h = handle else { return }
        let local = Self.localFormatter("yyyy-MM-dd HH:mm:ss").string(from: Date())
        try? h.write(contentsOf: Data("# session closed \(local) local\n".utf8))
        try? h.close()
        handle = nil
    }

    private func append(_ text: String) {
        let data = Data(text.utf8)
        queue.async { [self] in // strong: with a weak reference the lines still queued at the end were lost
            guard let h = self.handle else { return }
            do {
                try h.write(contentsOf: data)
                self.lastSavedAt = Date()
            } catch {
                self.lastError = error.localizedDescription
                self.stoppedAt = Date()
                try? h.close()
                self.handle = nil
            }
        }
    }

    // MARK: - Line formats shared with TRISAT for Windows (read by trisat_web/src/components/logAnalysis.ts)

    /// Windows band names, which the log analyzer expects (`GAL_E1` marks the first E1-B page).
    static func logBand(_ band: String) -> String {
        if band.contains("E1") { return "GAL_E1" }
        if band.contains("E5b") || band.contains("E5B") { return "GAL_E5B" }
        if band.contains("E6") { return "GAL_E6" }
        return band
    }

    /// Windows event names are PascalCase (`KrootVerified`); the Swift enum is lowerCamelCase.
    static func logEventKind(_ kind: OsnmaLiveEventKind) -> String {
        let raw = kind.rawValue
        return raw.prefix(1).uppercased() + raw.dropFirst()
    }

    /// OSNMA status names used by TRISAT for Windows (`ThreatAnalyzer`), so status transitions line up in the analyzer.
    static func statusLabel(_ status: OsnmaAuthStatus) -> String {
        switch status {
        case .authenticated: return "AUTHENTICATED (LIVE)"
        case .bitwiseVerified: return "BITWISE VERIFIED (2s)"
        case .tamperDetected: return "OSNMA TAMPER DETECTED"
        case .notAvailable: return "NO I/NAV DATA"
        case .unverified: return "I/NAV RECEIVED · UNVERIFIED"
        }
    }

    static var platformLabel: String {
        #if os(macOS)
        return "macOS"
        #else
        return ProcessInfo.processInfo.isiOSAppOnMac ? "macOS" : (UIDevice.current.userInterfaceIdiom == .pad ? "iPadOS" : "iOS")
        #endif
    }

    static func inavLine(_ msg: GalileoINavMessage) -> String {
        String(format: "E%02d %@ WT%d %@ %@", msg.svid, logBand(msg.band), msg.submessageId,
               msg.crcValid ? "CRC OK" : "CRC FAIL", msg.hexPayload)
    }

    static func fixLine(_ fix: AuthenticatedPositionFix) -> String {
        let sats = fix.usedSvids.map { String(format: "E%02d", $0) }.joined(separator: ",")
        let excluded = fix.excludedSvids.isEmpty ? ""
            : " · excluded (weak/inconsistent): " + fix.excludedSvids.map { String(format: "E%02d", $0) }.joined(separator: ",")
        let removed = fix.faultExcludedSvids.isEmpty ? ""
            : " · removed by the residual test: " + fix.faultExcludedSvids.map { String(format: "E%02d", $0) }.joined(separator: ",")
        let alternative = fix.alternativeSeparationM.map { String(format: " · alternative fit %.1f m away", $0) } ?? ""
        var offset = ""
        if let h = fix.horizontalOffsetToReceiverM, let v = fix.verticalOffsetToReceiverM {
            offset = String(format: " · vs receiver: %.1f m horizontal, %+.1f m vertical", h, v)
        }
        return String(format: "FIX %.7f,%.7f,%.2f · %@ · %d SVs %@%@ · %@ · PDOP %@ HDOP %.2f VDOP %.2f · RMS %.2f m · %@%@",
                      fix.latitudeDeg, fix.longitudeDeg, fix.heightM, fix.gst.formatted, fix.usedSvids.count, sats, excluded + removed,
                      fix.modeLabel, PositionTrust.logPdop(fix.pdop), fix.hdop, fix.vdop, fix.residualRmsM, fix.consistencyLabel, offset) + alternative
            + cnoText(fix) + (fix.approximate ? " · approximate (weak signals)" : "")
    }

    /// C/N0 floor applied to this fix and the used satellites below the strong-signal floor, so the server can
    /// classify the fix from what was used, not from the option selected (audit F11). Same text on Android and Windows.
    static func cnoText(_ fix: AuthenticatedPositionFix) -> String {
        (fix.minCnoDbHz > 0 ? " · min C/N0 \(fix.minCnoDbHz) dB-Hz" : "")
            + (fix.weakSvids.isEmpty ? "" : " · weak signals used: " + fix.weakSvids.map { String(format: "E%02d", $0) }.joined(separator: ","))
    }
}

/// `[CLOCK]` lines of the session log (audit F18): what is known about the clock that stamps the other lines. OSNMA
/// rejects keys that arrive too late, so its result is worth no more than this clock; without a record, a log cannot
/// show how good it was. One line when data starts, one a minute, and one at once when the clock is moved. The same
/// text on every platform; "unknown" is written when nothing measured it. Apple's systems set the clock from the network
/// but do not tell apps how well, so here it is "unknown". A replay writes none: it runs on the log's clock.
///
/// The monotonic time never jumps, so the reception time of each line can be checked against its neighbours.
struct ClockEvidence {
    static let interval: TimeInterval = 60
    static let jumpThreshold: TimeInterval = 0.5

    private var last: (wall: Date, monotonic: TimeInterval)?

    /// Seconds since the device started, sleep included.
    static func monotonicNow() -> TimeInterval {
        Double(clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW)) / 1e9
    }

    /// The next line, or nil while none is due.
    mutating func next(wall: Date = Date(), monotonic: TimeInterval = ClockEvidence.monotonicNow()) -> String? {
        var jump = 0.0
        if let last {
            jump = wall.timeIntervalSince(last.wall) - (monotonic - last.monotonic)
            if abs(jump) < Self.jumpThreshold && monotonic - last.monotonic < Self.interval { return nil }
        }
        last = (wall, monotonic)
        return String(format: "source device clock · offset unknown · uncertainty unknown · monotonic %.3f s", monotonic)
            + " · keys checked against the device clock"
            + (abs(jump) >= Self.jumpThreshold ? String(format: " · JUMP %+.3f s", jump) : "")
    }
}
