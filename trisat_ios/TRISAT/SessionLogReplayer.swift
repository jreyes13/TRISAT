import Foundation
import Combine

/// One line of a TRISAT session log that a replay feeds back into the app.
nonisolated struct ReplayEntry: Sendable {
    enum Payload: Sendable {
        case nmea(String)
        case inav(svid: Int, band: String, wordType: Int, hex: String)
        case rawx(hex: String)
        /// Android's own measurements: `PHONE WN <week> TOW <s> · E<sv> sig <id> <m> m <dB-Hz> dB-Hz sigma <m> m ...`
        case phone(String)
    }
    let time: Date
    let payload: Payload
}

/// A session log read for replay: the lines the app can feed back, in time order, and what was left out.
nonisolated struct ParsedSessionLog: Sendable {
    var entries: [ReplayEntry] = []
    var header: String?
    var nmeaLines = 0
    var galileoPages = 0
    var rawxEpochs = 0
    /// `[RAWX]` lines by form (audit F28): "frame", "payload", "phone", "summary" (no ranges), "unreadable".
    var rawxKinds: [String: Int] = [:]
    var rawxKindsText: String {
        let labels = [("frame", "UBX frames"), ("payload", "RAWX payloads"), ("phone", "phone epochs"),
                      ("summary", "summaries without ranges (not replayable)"), ("unreadable", "unreadable (not replayable)")]
        return labels.compactMap { key, label in rawxKinds[key].map { "\($0) \(label)" } }.joined(separator: " · ")
    }
    /// Format version in the header (audit F28); 1 when the header has none.
    var formatVersion = 1
    /// Written by a later TRISAT: lines this version does not know are left out.
    var isNewerFormat: Bool { formatVersion > SessionLogWriter.format }
    /// The latest `[CLOCK]` line (audit F18): what the recording device knew about its clock.
    var clockText: String?
    var clockJumps = 0
    /// A replay runs on the times in the log. It cannot show that they were right.
    var clockNote: String {
        let recorded: String
        if let clockText {
            recorded = "Recorded: " + (clockText.components(separatedBy: " · monotonic").first ?? clockText)
                + (clockJumps > 0 ? ". The clock was moved \(clockJumps) time(s) during the session." : ".")
        } else {
            recorded = "The log does not say how good that clock was."
        }
        return "The replay runs on the log's own clock, which it cannot check. " + recorded
    }
    /// Simulated I/NAV pages (`[INAV-SIMULATED]`): never replayed, so simulated data can never look authenticated.
    var skippedSimulated = 0
    /// "session log · started" headers: logs written before audit F30 could append two runs to one file.
    var sessionStarts = 0
    var mixesSessions: Bool { sessionStarts > 1 }

    var start: Date? { entries.first?.time }
    /// Last line with a valid UTC time, of any category: the replay's clock runs on to it, so the end state is the
    /// state when the log ended, not when the last measurement arrived (audit F33).
    var lastLineTime: Date?
    var lastMeasurementTime: Date? { entries.last?.time }
    var end: Date? { [lastMeasurementTime, lastLineTime].compactMap { $0 }.max() }
    var trailingSilence: TimeInterval {
        guard let e = end, let m = lastMeasurementTime else { return 0 }
        return e.timeIntervalSince(m)
    }
    var duration: TimeInterval {
        guard let s = start, let e = end else { return 0 }
        return e.timeIntervalSince(s)
    }
}

/// Reads the session logs written by `SessionLogWriter` (and by TRISAT for Windows, same format):
/// `UTC timestamp [CATEGORY] message`. Replayed: `[RX]` NMEA sentences, `[INAV]` Galileo pages
/// (`E25 GAL_E1 WT1 CRC OK <hex>`) and `[RAWX]` epochs in hex. Results (`[OSNMA]`, `[AUTH-PVT]`...) are not
/// replayed: the app computes them again.
nonisolated enum SessionLogParser {
    /// `2026-12-18T17:42:25.123Z`, the form every TRISAT app writes, without a formatter: a 64 MiB log has half a million
    /// lines, and the formatter alone took most of the 20 s it needed. Nil for any other form or an impossible date.
    static func fastTime(_ stamp: Substring) -> Date? {
        let b = Array(stamp.utf8)
        guard b.count == 24, b[4] == 0x2D, b[7] == 0x2D, b[10] == 0x54, b[13] == 0x3A, b[16] == 0x3A, b[19] == 0x2E, b[23] == 0x5A else { return nil }
        func n(_ from: Int, _ count: Int) -> Int? {
            var v = 0
            for i in from..<(from + count) {
                guard (0x30...0x39).contains(b[i]) else { return nil }
                v = v * 10 + Int(b[i] - 0x30)
            }
            return v
        }
        guard let y = n(0, 4), let mo = n(5, 2), let d = n(8, 2), let h = n(11, 2), let mi = n(14, 2), let s = n(17, 2), let ms = n(20, 3),
              (1...12).contains(mo), h < 24, mi < 60, s < 60 else { return nil }
        let leap = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0
        guard d >= 1, d <= [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][mo - 1] else { return nil }
        // Days since 1970-01-01, counting years from March so that the leap day comes last
        let yy = mo > 2 ? y : y - 1, era = yy / 400, yoe = yy - era * 400
        let doy = (153 * (mo + (mo > 2 ? -3 : 9)) + 2) / 5 + d - 1
        let days = era * 146_097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719_468
        return Date(timeIntervalSince1970: Double(days * 86_400 + h * 3_600 + mi * 60 + s) + Double(ms) / 1_000)
    }

    static func parse(_ text: String) -> ParsedSessionLog {
        let iso = ISO8601DateFormatter()
        iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        let isoNoFraction = ISO8601DateFormatter()
        isoNoFraction.formatOptions = [.withInternetDateTime]

        var log = ParsedSessionLog()
        for rawLine in text.split(whereSeparator: \.isNewline) {
            var line = Substring(rawLine)
            if line.first == "\u{FEFF}" { line = line.dropFirst() }
            if line.hasPrefix("#") {
                if log.header == nil { log.header = String(line.dropFirst().trimmingCharacters(in: .whitespaces)) }
                if line.contains(" session log · started ") { log.sessionStarts += 1 }
                if let r = line.range(of: #" · format \d+"#, options: .regularExpression), let v = Int(line[r].split(separator: " ").last ?? "") {
                    log.formatVersion = max(log.formatVersion, v)
                }
                continue
            }
            // "<timestamp> [<category>] <message>"
            guard let firstSpace = line.firstIndex(of: " ") else { continue }
            let stamp = line[..<firstSpace]
            let rest = line[line.index(after: firstSpace)...]
            guard rest.hasPrefix("["), let close = rest.firstIndex(of: "]") else { continue }
            let category = rest[rest.index(after: rest.startIndex)..<close]
            let message = rest[rest.index(after: close)...].trimmingCharacters(in: .whitespaces)
            guard let time = fastTime(stamp) ?? iso.date(from: String(stamp)) ?? isoNoFraction.date(from: String(stamp)) else { continue }
            if log.lastLineTime.map({ time > $0 }) ?? true { log.lastLineTime = time }

            switch category {
            case "RX":
                guard message.hasPrefix("$") else { continue }
                log.entries.append(ReplayEntry(time: time, payload: .nmea(message)))
                log.nmeaLines += 1
            case "INAV":
                // E25 GAL_E1 WT1 CRC OK <hex>
                let f = message.split(separator: " ")
                guard f.count >= 6, f[0].hasPrefix("E"), let svid = Int(f[0].dropFirst()), (1...36).contains(svid),
                      f[2].hasPrefix("WT"), let wt = Int(f[2].dropFirst(2)) else { continue }
                let band: String
                switch f[1] {
                case "GAL_E1": band = "E1-B"
                case "GAL_E5B": band = "E5b-I"
                default: continue
                }
                log.entries.append(ReplayEntry(time: time, payload: .inav(svid: svid, band: band, wordType: wt, hex: String(f[f.count - 1]))))
                log.galileoPages += 1
            case "CLOCK":
                log.clockText = message
                if message.contains(" · JUMP ") { log.clockJumps += 1 }
            case "INAV-SIMULATED":
                log.skippedSimulated += 1
            case "RAWX":
                // Audit F28: a UBX frame or a bare payload in hex, or Android's PHONE text; summaries have no ranges
                let kind: String
                if GnssViewModel.parsePhoneRawx(message, at: time) != nil {
                    kind = "phone"
                    log.entries.append(ReplayEntry(time: time, payload: .phone(message)))
                    log.rawxEpochs += 1
                } else if UbxRawxParser.parseLogHex(message, at: time) != nil {
                    kind = message.uppercased().hasPrefix("B562") ? "frame" : "payload"
                    log.entries.append(ReplayEntry(time: time, payload: .rawx(hex: message)))
                    log.rawxEpochs += 1
                } else {
                    kind = message.range(of: #"^(SUMMARY )?WN \d+ TOW"#, options: .regularExpression) != nil ? "summary" : "unreadable"
                }
                log.rawxKinds[kind, default: 0] += 1
            default:
                continue
            }
        }
        // Lines are written from several queues: keep the log's own time order (stable)
        log.entries = log.entries.enumerated()
            .sorted { $0.element.time != $1.element.time ? $0.element.time < $1.element.time : $0.offset < $1.offset }
            .map(\.element)
        return log
    }
}

/// Plays a session log back through the live pipeline (OSNMA verifier, start lights, authenticated position)
/// at 1x to 60x, with the log's own clock. While it runs, `GnssViewModel.isReplayActive` is true: live inputs are
/// ignored, the UI is labelled REPLAY and nothing is written to the session log.
final class SessionLogReplayer: ObservableObject {
    enum State: Equatable {
        case idle, loading, ready, playing, paused, finished
    }

    static let speeds: [Double] = [1, 4, 16, 60]

    @Published private(set) var state: State = .idle
    @Published private(set) var fileName: String?
    @Published private(set) var log: ParsedSessionLog?
    @Published private(set) var errorText: String?
    /// Where playback starts, in seconds after the first line of the log.
    @Published var startOffset: TimeInterval = 0
    @Published var speed: Double = 1
    /// Log time reached by the replay.
    @Published private(set) var logTime: Date?

    /// Called when a replay starts and when it stops (the UDP listener and the simulator are paused meanwhile).
    var onBegin: (() -> Void)?
    var onEnd: (() -> Void)?

    private weak var viewModel: GnssViewModel?
    private var timer: Timer?
    private var index = 0
    private var lastTick: Date?

    init(viewModel: GnssViewModel) {
        self.viewModel = viewModel
    }

    /// A replay is on screen (playing, paused or at its end).
    var isRunning: Bool { state == .playing || state == .paused || state == .finished }

    var progress: Double {
        guard let log, let start = log.start, let t = logTime, log.duration > 0 else { return 0 }
        return min(1, max(0, t.timeIntervalSince(start) / log.duration))
    }

    // MARK: Loading

    /// The largest log a replay reads (audit F32): the size at which the Android app starts a new log part.
    static let maxReplayBytes = 64 * 1024 * 1024

    func load(url: URL) {
        guard !isRunning else { return }
        state = .loading
        errorText = nil
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        // Audit F32: refuse a log over the replay budget before reading it, and release the previous one first
        let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
        if size > Self.maxReplayBytes {
            state = log == nil ? .idle : .ready
            errorText = "\(url.lastPathComponent) is larger than \(Self.maxReplayBytes / (1024 * 1024)) MiB, the most a replay reads here. Open it in the web Log Analyzer instead."
            return
        }
        log = nil
        guard let data = try? Data(contentsOf: url) else {
            state = .idle
            errorText = "Could not read \(url.lastPathComponent)."
            return
        }
        let name = url.lastPathComponent
        Task {
            let parsed = await Task.detached(priority: .userInitiated) {
                SessionLogParser.parse(String(decoding: data, as: UTF8.self))
            }.value
            if parsed.entries.isEmpty {
                self.state = self.log == nil ? .idle : .ready
                self.errorText = "\(name) has no NMEA, Galileo I/NAV or RAWX lines to replay."
                return
            }
            self.log = parsed
            self.fileName = name
            self.startOffset = 0
            self.logTime = nil
            self.state = .ready
        }
    }

    /// Session logs in the app's own log folder, newest first, without the one being written now.
    static func savedLogs(excluding current: URL?) -> [URL] {
        let dir = SessionLogWriter.defaultDirectory
        let files = (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.fileSizeKey])) ?? []
        return files
            .filter { $0.pathExtension == "log" && $0.lastPathComponent != current?.lastPathComponent }
            .sorted { $0.lastPathComponent > $1.lastPathComponent }
    }

    // MARK: Playback

    func play() {
        switch state {
        case .ready, .finished:
            begin()
        case .paused:
            lastTick = Date()
            state = .playing
            startTimer()
        default:
            break
        }
    }

    func pause() {
        guard state == .playing else { return }
        timer?.invalidate()
        timer = nil
        state = .paused
    }

    func stop() {
        guard isRunning else { return }
        timer?.invalidate()
        timer = nil
        state = log == nil ? .idle : .ready
        logTime = nil
        viewModel?.endReplay()
        onEnd?()
    }

    private func begin() {
        guard let log, let first = log.start, let viewModel else { return }
        let start = first.addingTimeInterval(min(max(0, startOffset), log.duration))
        index = log.entries.firstIndex { $0.time >= start } ?? log.entries.count
        logTime = start
        lastTick = Date()
        onBegin?()
        viewModel.beginReplay(fileName: fileName ?? "session log", at: start)
        state = .playing
        startTimer()
    }

    private func startTimer() {
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 0.1, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
    }

    private func tick() {
        guard state == .playing, let log, let viewModel, let now = logTime else { return }
        let wall = Date()
        let elapsed = wall.timeIntervalSince(lastTick ?? wall)
        lastTick = wall
        let end = log.end ?? now
        let target = min(now.addingTimeInterval(elapsed * speed), max(end, now))
        while index < log.entries.count, log.entries[index].time <= target {
            let entry = log.entries[index]
            index += 1
            switch entry.payload {
            case .nmea(let line):
                viewModel.replayNmea(line, at: entry.time)
            case .inav(let svid, let band, let wordType, let hex):
                viewModel.replayInavPage(svid: svid, band: band, wordType: wordType, hex: hex, at: entry.time)
            case .phone(let text):
                viewModel.replayPhoneRawx(text, at: entry.time)
            case .rawx(let hex):
                viewModel.replayRawx(hex: hex, at: entry.time)
            }
        }
        if index >= log.entries.count, target >= end {
            logTime = end
            viewModel.advanceReplayClock(to: end)
            timer?.invalidate()
            timer = nil
            state = .finished
            return
        }
        logTime = target
        viewModel.advanceReplayClock(to: target)
    }
}
