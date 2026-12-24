import AppKit
import Combine
import SwiftUI
import UniformTypeIdentifiers

/// Analyzes many session logs at once. Each one runs in its own copy of the app without a window, one per free
/// processor core, so the screen stays free and a very large log cannot take the app down.
final class LogAnalyzer: ObservableObject {
    enum Outcome { case waiting, running, done(SessionReport), failed(String) }
    struct Item: Identifiable {
        let url: URL
        var outcome: Outcome
        var id: URL { url }
    }

    @Published private(set) var items: [Item] = []
    private var processes: [URL: Process] = [:]
    static let parallel = max(1, ProcessInfo.processInfo.activeProcessorCount / 2)
    var isBusy: Bool { !processes.isEmpty }

    func add(_ urls: [URL], minCnoDbHz: Int) {
        for url in urls where processes[url] == nil {
            items.removeAll { $0.url == url }
            items.append(Item(url: url, outcome: .waiting))
        }
        startNext(minCnoDbHz)
    }

    func cancel() {
        for i in items.indices { if case .waiting = items[i].outcome { items[i].outcome = .failed("Cancelled") } }
        processes.values.forEach { $0.terminate() }
    }

    func clear() {
        guard !isBusy else { return }
        items.removeAll()
    }

    private func startNext(_ minCno: Int) {
        while processes.count < Self.parallel, let i = items.firstIndex(where: { if case .waiting = $0.outcome { return true } else { return false } }) {
            let url = items[i].url
            let process = Process(), output = Pipe(), errors = Pipe()
            process.executableURL = Bundle.main.executableURL
            process.arguments = [SessionReport.argument, url.path, "--min-cno", "\(minCno)"]
            process.standardOutput = output
            process.standardError = errors
            do {
                try process.run()
            } catch {
                items[i].outcome = .failed(error.localizedDescription)
                continue
            }
            items[i].outcome = .running
            processes[url] = process
            Task {
                // The report and the messages are a few hundred bytes: neither pipe can fill up
                let (json, message) = await Task.detached {
                    (output.fileHandleForReading.readDataToEndOfFile(), errors.fileHandleForReading.readDataToEndOfFile())
                }.value
                processes[url] = nil
                let decoder = JSONDecoder()
                decoder.dateDecodingStrategy = .iso8601
                if let k = items.firstIndex(where: { $0.url == url }) {
                    if let report = try? decoder.decode(SessionReport.self, from: json) {
                        items[k].outcome = .done(report)
                    } else {
                        let text = String(decoding: message, as: UTF8.self).split(whereSeparator: \.isNewline).last.map(String.init)
                        items[k].outcome = .failed(text ?? "Stopped before the end")
                    }
                }
                startNext(minCno)
            }
        }
    }
}

struct LogAnalysisView: View {
    @ObservedObject var analyzer: LogAnalyzer
    @ObservedObject var viewModel: GnssViewModel
    let showCockpit: () -> Void

    private var minCno: Int { viewModel.acceptWeakSignals ? GalileoPvtSolver.weakSignalMinCnoDbHz : GalileoPvtSolver.defaultMinCnoDbHz }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text("Log Analysis")
                    .font(.tHeadline)
                Text("Runs whole session logs through the OSNMA verification and the authenticated position, \(LogAnalyzer.parallel) at a time, with the public keys loaded in Settings and the times in the log. The logs stay on this Mac. A log is a plain file: this shows what it contains, not that nobody changed it.")
                    .font(.tCaption)
                    .foregroundColor(.secondary)
                HStack {
                    Button("Choose logs…", action: choose)
                    Button("Analyze saved logs") { analyzer.add(SessionLogReplayer.savedLogs(excluding: viewModel.sessionLogURL), minCnoDbHz: minCno) }
                    if analyzer.isBusy {
                        Button("Cancel") { analyzer.cancel() }
                        ProgressView().controlSize(.small)
                    } else if !analyzer.items.isEmpty {
                        Button("Clear list") { analyzer.clear() }
                    }
                    Spacer()
                    Text("Minimum E1 C/N0 \(minCno) dB-Hz")
                        .font(.tCaption2)
                        .foregroundColor(.secondary)
                }
                ForEach(analyzer.items) { item in card(item) }
            }
            .padding(16)
        }
    }

    private func choose() {
        let panel = NSOpenPanel()
        panel.allowsMultipleSelection = true
        panel.allowedContentTypes = [.log, .plainText, .text]
        if panel.runModal() == .OK { analyzer.add(panel.urls, minCnoDbHz: minCno) }
    }

    private func card(_ item: LogAnalyzer.Item) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(item.url.lastPathComponent)
                    .font(.tSubheadline)
                    .bold()
                Spacer()
                if case .done(let report) = item.outcome, report.durationSeconds > 0 {
                    Button("Replay on screen") {
                        viewModel.logReplayer.load(url: item.url)
                        showCockpit()
                    }
                    .disabled(viewModel.isReplayActive)
                    .help("Loads the log. Start it in Settings, Session Log Replay.")
                }
            }
            switch item.outcome {
            case .waiting: Text("Waiting").foregroundColor(.secondary)
            case .running: Text("Analyzing…").foregroundColor(.cyan)
            case .failed(let reason): Text(reason).foregroundColor(.orange)
            case .done(let report) where report.durationSeconds == 0: Text("No receiver data in this log.").foregroundColor(.secondary)
            case .done(let report): details(report)
            }
        }
        .font(.tCaption)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(12)
    }

    @ViewBuilder
    private func details(_ r: SessionReport) -> some View {
        Text("\(minutes(r.durationSeconds)) · \(r.nmeaLines) NMEA · \(r.galileoPages) Galileo pages (\(r.crcOkPages) CRC OK) · \(r.rawxEpochs) pseudorange epochs")
        if !r.hasTrustAnchors {
            Text("No public key loaded in Settings: nothing could be authenticated.").foregroundColor(.orange)
        } else {
            Text("DSM-KROOT \(r.krootVerified ? "verified after \(minutes(r.secondsToKroot ?? 0))" : "not verified") · \(r.verifiedTags) tags verified · \(r.failedTags) failed · \(r.slowMacTags) slow MAC")
                .foregroundColor(r.failedTags > 0 ? .red : .primary)
        }
        if let lat = r.meanLatitude, let lon = r.meanLongitude, let h = r.meanHeight {
            Text(String(format: "Authenticated position, mean of %d: %.7f, %.7f · %.1f m · spread %.2f m", r.admissibleFixes, lat, lon, h, r.spreadM ?? 0))
                .textSelection(.enabled)
            Text("First after \(minutes(r.secondsToFirstAdmissibleFix ?? 0)) · satellites \(r.authenticatedSatellites.map { "E\($0)" }.joined(separator: " "))"
                 + (r.medianOffsetToReceiverM.map { String(format: " · median %.1f m from the receiver's own position", $0) } ?? ""))
        } else {
            Text(r.fixes > 0 ? "\(r.fixes) positions from authenticated data, none reliable enough to count." : "No position from authenticated data.")
        }
        if r.unusableRawxLines > 0 { Text("\(r.unusableRawxLines) pseudorange lines have no data to calculate with.").foregroundColor(.orange) }
        if r.skippedSimulated > 0 { Text("\(r.skippedSimulated) simulated pages left out.").foregroundColor(.orange) }
        if r.mixesSessions { Text("The file mixes several sessions: read the results with care.").foregroundColor(.orange) }
        if r.clockJumps > 0 { Text("The recording device's clock jumped \(r.clockJumps) times.").foregroundColor(.orange) }
        if r.newerFormat { Text("Written by a newer TRISAT: some lines may be left out.").foregroundColor(.orange) }
    }

    private func minutes(_ seconds: Double) -> String {
        String(format: "%d:%02d min", Int(seconds) / 60, Int(seconds) % 60)
    }
}
