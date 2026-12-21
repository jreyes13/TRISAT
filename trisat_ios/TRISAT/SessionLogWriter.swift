import Foundation
#if canImport(UIKit)
import UIKit
#endif

/// Per-session text log, in the same format as TRISAT for Windows (`Trisat.Core/Services/SessionLogWriter.cs`),
/// so the web Log Analyzer reads iPad, iPhone and Mac sessions too.
///
/// One file per run, `YYYYMMDD_HHMMSS_TRISAT.log` after the local start time, in `Documents/Logs`
/// (visible in the Files app under "On My iPad › TRISAT › Logs"). Each line is `UTC timestamp [CATEGORY] message`:
/// `RX`, `INAV` / `INAV-SIMULATED`, `RAWX`, `OSNMA`, `OSNMA-STATUS`, `AUTH-PVT` and `SYS`.
/// Writing never throws: if the file cannot be written the log disables itself and `lastError` says why.
final class SessionLogWriter {
    private let queue = DispatchQueue(label: "trisat.session-log", qos: .utility)
    private var handle: FileHandle?

    let fileURL: URL
    private(set) var lastError: String?
    var isActive: Bool { handle != nil }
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
        let name = Self.localFormatter("yyyyMMdd_HHmmss").string(from: start) + "_TRISAT.log"
        fileURL = directory.appendingPathComponent(name)
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            if !FileManager.default.fileExists(atPath: fileURL.path) {
                FileManager.default.createFile(atPath: fileURL.path, contents: Data([0xEF, 0xBB, 0xBF])) // UTF-8 BOM, as on Windows
            }
            let h = try FileHandle(forWritingTo: fileURL)
            try h.seekToEnd()
            handle = h
            let local = Self.localFormatter("yyyy-MM-dd HH:mm:ss").string(from: start)
            let zone = Self.localFormatter("xxx").string(from: start)
            append("# \(appLabel) session log · started \(local) local (\(zone)) · timestamps below are UTC\n")
        } catch {
            lastError = error.localizedDescription
            handle = nil
        }
    }

    deinit {
        close()
    }

    func write(_ category: String, _ message: String, at date: Date = Date()) {
        guard handle != nil, !isSuspended else { return }
        let line = "\(Self.utcFormatter.string(from: date)) [\(category)] \(message)\n"
        append(line)
    }

    func close() {
        queue.sync {
            guard let h = handle else { return }
            let local = Self.localFormatter("yyyy-MM-dd HH:mm:ss").string(from: Date())
            try? h.write(contentsOf: Data("# session closed \(local) local\n".utf8))
            try? h.close()
            handle = nil
        }
    }

    private func append(_ text: String) {
        let data = Data(text.utf8)
        queue.async { [weak self] in
            guard let self, let h = self.handle else { return }
            do {
                try h.write(contentsOf: data)
            } catch {
                self.lastError = error.localizedDescription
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
