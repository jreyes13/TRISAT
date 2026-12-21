import SwiftUI
import UniformTypeIdentifiers

private let replayTint = Color(red: 0.62, green: 0.4, blue: 1.0)

private let utcTimeFormatter: DateFormatter = {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.timeZone = TimeZone(identifier: "UTC")
    f.dateFormat = "HH:mm:ss"
    return f
}()

private let utcDateTimeFormatter: DateFormatter = {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.timeZone = TimeZone(identifier: "UTC")
    f.dateFormat = "yyyy-MM-dd HH:mm:ss"
    return f
}()

private func durationText(_ seconds: TimeInterval) -> String {
    let s = Int(seconds.rounded())
    return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
}

private func speedLabel(_ speed: Double) -> String { "\(Int(speed))×" }

/// Strip above every tab while a session log is replayed: the data on screen is not live.
struct ReplayBanner: View {
    @ObservedObject var replayer: SessionLogReplayer

    var body: some View {
        if replayer.isRunning {
            HStack(spacing: 10) {
                Image(systemName: "clock.arrow.circlepath")
                    .font(.tSubheadline)
                VStack(alignment: .leading, spacing: 1) {
                    Text(replayer.state == .finished ? "REPLAY FINISHED · NOT LIVE DATA" : "REPLAY · NOT LIVE DATA")
                        .font(.tSubheadline)
                        .fontWeight(.heavy)
                    Text("\(replayer.fileName ?? "session log") · log time \(replayer.logTime.map { utcTimeFormatter.string(from: $0) } ?? "--") UTC · \(speedLabel(replayer.speed))")
                        .font(.tCaption2)
                        .lineLimit(1)
                }
                Spacer(minLength: 0)
                ReplayTransportButtons(replayer: replayer, compact: true)
            }
            .foregroundColor(.white)
            .padding(.horizontal, 16)
            .padding(.vertical, 6)
            .background(replayTint.opacity(0.85))
            .accessibilityElement(children: .contain)
        }
    }
}

/// Play / pause and stop.
private struct ReplayTransportButtons: View {
    @ObservedObject var replayer: SessionLogReplayer
    var compact = false

    var body: some View {
        HStack(spacing: 8) {
            if replayer.state == .playing {
                Button { replayer.pause() } label: { Label("Pause", systemImage: "pause.fill") }
            } else {
                Button { replayer.play() } label: {
                    Label(replayer.state == .finished ? "Replay again" : (replayer.state == .paused ? "Resume" : "Play"),
                          systemImage: replayer.state == .finished ? "arrow.counterclockwise" : "play.fill")
                }
                .disabled(replayer.log == nil || replayer.state == .loading)
            }
            if replayer.isRunning {
                Button(role: .destructive) { replayer.stop() } label: { Label("Stop", systemImage: "stop.fill") }
            }
        }
        .labelStyle(compact ? AnyLabelStyle(.iconOnly) : AnyLabelStyle(.titleAndIcon))
        .font(.tCaption)
        .buttonStyle(.bordered)
        .tint(compact ? .white : replayTint)
    }
}

private struct AnyLabelStyle: LabelStyle {
    private let make: (Configuration) -> AnyView
    init<S: LabelStyle>(_ style: S) { make = { AnyView(style.makeBody(configuration: $0)) } }
    func makeBody(configuration: Configuration) -> some View { make(configuration) }
}

/// Settings card: choose a session log, where to start and how fast, and play it back.
struct SessionReplayCard: View {
    @ObservedObject var replayer: SessionLogReplayer
    @ObservedObject var viewModel: GnssViewModel
    @State private var showImporter = false
    @State private var savedLogs: [URL] = []
    @State private var showSaved = false

    private static let logType = UTType(filenameExtension: "log") ?? .plainText

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Image(systemName: "clock.arrow.circlepath")
                    .foregroundColor(replayTint)
                Text("Session Log Replay")
                    .font(.tSubheadline)
                    .fontWeight(.bold)
                Spacer()
                Text(statusBadge)
                    .font(.scaled(size: 9.5, weight: .bold))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(replayTint.opacity(0.18))
                    .foregroundColor(replayTint)
                    .cornerRadius(6)
            }

            Text("Plays a TRISAT session log back through OSNMA, the start lights and the authenticated position, with the log's own clock. Signatures and tags are verified again with the public key on this device. Replayed data is labelled REPLAY, live receivers are ignored meanwhile, and nothing is written to the session log.")
                .font(.tCaption2)
                .foregroundColor(.secondary)
                .fixedSize(horizontal: false, vertical: true)

            // Audit F31: the live session log's state stays visible, so a log that stopped writing is noticed.
            TimelineView(.periodic(from: .now, by: 2)) { _ in
                let log = viewModel.sessionLog
                VStack(alignment: .leading, spacing: 4) {
                    Text(log.statusText)
                        .font(.tCaption2)
                        .foregroundColor(log.lastError == nil ? .secondary : .red)
                        .fixedSize(horizontal: false, vertical: true)
                    if log.lastError != nil {
                        Button("Start a new log file") { log.startNewFile() }
                            .buttonStyle(.bordered)
                            .font(.tCaption)
                    }
                }
            }

            HStack(spacing: 8) {
                Button("Choose log file…") { showImporter = true }
                    .buttonStyle(.bordered)
                if replayer.state == .loading {
                    ProgressView().controlSize(.small)
                }
            }
            .font(.tCaption)
            .disabled(replayer.isRunning || replayer.state == .loading)

            if !savedLogs.isEmpty {
                DisclosureGroup("Sessions saved on this device (\(savedLogs.count))", isExpanded: $showSaved) {
                    VStack(alignment: .leading, spacing: 4) {
                        ForEach(savedLogs.prefix(12), id: \.self) { url in
                            Button {
                                replayer.load(url: url)
                                showSaved = false
                            } label: {
                                Label(url.lastPathComponent, systemImage: "doc.text")
                            }
                            .buttonStyle(.borderless)
                        }
                    }
                    .padding(.top, 4)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .font(.tCaption)
                .disabled(replayer.isRunning || replayer.state == .loading)
            }

            if let error = replayer.errorText {
                Text(error)
                    .font(.tCaption2)
                    .foregroundColor(.orange)
            }

            if let log = replayer.log, let start = log.start {
                logSummary(log, start: start)
            }
        }
        .padding(14)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(16)
        .onAppear { savedLogs = SessionLogReplayer.savedLogs(excluding: viewModel.sessionLogURL) }
        .onChange(of: showSaved) { _, open in
            if open { savedLogs = SessionLogReplayer.savedLogs(excluding: viewModel.sessionLogURL) }
        }
        .fileImporter(isPresented: $showImporter, allowedContentTypes: [Self.logType, .plainText, .data]) { result in
            if case .success(let url) = result { replayer.load(url: url) }
        }
    }

    private var statusBadge: String {
        switch replayer.state {
        case .idle: return "NO LOG"
        case .loading: return "READING"
        case .ready: return "READY"
        case .playing: return "PLAYING \(speedLabel(replayer.speed))"
        case .paused: return "PAUSED"
        case .finished: return "FINISHED"
        }
    }

    @ViewBuilder
    private func logSummary(_ log: ParsedSessionLog, start: Date) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(replayer.fileName ?? "")
                .font(.tCaption)
                .fontWeight(.semibold)
            Text("\(utcDateTimeFormatter.string(from: start)) UTC · \(durationText(log.duration)) · \(log.galileoPages) Galileo pages · \(log.rawxEpochs) RAWX epochs · \(log.nmeaLines) NMEA lines")
                .font(.tCaption2)
                .foregroundColor(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            if log.galileoPages == 0 {
                warning("No Galileo I/NAV pages: OSNMA cannot run on this log.")
            } else if log.rawxEpochs == 0 {
                warning("No RAWX epochs: the start lights and keys work, but no authenticated position can be computed.")
            }
            if !log.rawxKindsText.isEmpty {
                Text("Pseudorange lines: \(log.rawxKindsText)")
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
            }
            if log.isNewerFormat {
                warning("Written by a newer TRISAT (log format \(log.formatVersion)). Lines this version does not know are left out.")
            }
            Text(log.clockNote)
                .font(.tCaption2)
                .foregroundColor(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            if log.trailingSilence >= 1 {
                warning("The last measurement is \(durationText(log.trailingSilence)) before the end of the log; the replay runs on to the end, so its final state is the state when the log ended.")
            }
            if log.mixesSessions {
                warning("This file holds \(log.sessionStarts) sessions (an older version appended runs started in the same second to one file). They are replayed as one session.")
            }
            if log.skippedSimulated > 0 {
                warning("\(log.skippedSimulated) simulated pages are left out: simulated data is never replayed.")
            }
            if viewModel.euspaAnchors == nil {
                warning("No public key loaded: nothing can be authenticated. Load them in OSNMA Trust Anchors.")
            }

            if replayer.isRunning {
                ProgressView(value: replayer.progress)
                    .tint(replayTint)
                Text("Log time \(replayer.logTime.map { utcTimeFormatter.string(from: $0) } ?? "--") UTC · \(durationText(replayer.logTime.map { $0.timeIntervalSince(start) } ?? 0)) of \(durationText(log.duration))")
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
            } else if log.duration > 0 {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Start at \(utcTimeFormatter.string(from: start.addingTimeInterval(replayer.startOffset))) UTC (+\(durationText(replayer.startOffset)))")
                        .font(.tCaption2)
                    Slider(value: $replayer.startOffset, in: 0...log.duration, step: 10)
                        .tint(replayTint)
                }
            }

            HStack {
                Picker("Speed", selection: $replayer.speed) {
                    ForEach(SessionLogReplayer.speeds, id: \.self) { Text(speedLabel($0)).tag($0) }
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                .frame(maxWidth: 220)
                Spacer()
                ReplayTransportButtons(replayer: replayer)
            }
        }
        .padding(10)
        .background(Color.gray.opacity(0.1))
        .cornerRadius(10)
    }

    private func warning(_ text: String) -> some View {
        Label(text, systemImage: "exclamationmark.triangle.fill")
            .font(.tCaption2)
            .foregroundColor(.orange)
            .fixedSize(horizontal: false, vertical: true)
    }
}
