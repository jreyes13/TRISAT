#if os(iOS)
import SwiftUI

/// The session log of this run, the saved ones, and their replay. Same as Android `LogScreen.kt`.
struct LogView: View {
    @ObservedObject var viewModel: GnssViewModel
    @ObservedObject var navigator: AppNavigator
    @State private var saved: [URL] = []
    @Environment(\.design) private var c

    var body: some View {
        ScreenPage(title: "Log", tabs: ["Session", "Replay"], tab: $navigator.logTab) {
            if navigator.logTab == 0 {
                AdaptivePair {
                    session
                    VStack(spacing: 4) {
                        EntryRow(icon: "point.topleft.down.to.point.bottomright.curvepath", title: "GPX routes", summary: "Recorded in Navigate, apart from the session log") { navigator.open(.navigate, tab: 1) }
                        EntryRow(icon: AppScreen.security.icon, title: "Events of this session", summary: "Results of the OSNMA checks") { navigator.open(.security, tab: 2) }
                    }
                } second: {
                    savedLogs
                }
            } else {
                SessionReplayCard(replayer: viewModel.logReplayer, viewModel: viewModel)
            }
        }
        .onAppear(perform: refresh)
    }

    private func refresh() { saved = SessionLogReplayer.savedLogs(excluding: viewModel.sessionLogURL) }

    private var session: some View {
        HeroCard {
            Kicker(text: "Session log")
            // Stays visible, so a log that stopped writing is noticed
            TimelineView(.periodic(from: .now, by: 2)) { _ in
                let log = viewModel.sessionLog
                VStack(alignment: .leading, spacing: 10) {
                    Text(log.statusText).font(.footnote).foregroundStyle(log.lastError == nil ? c.secondaryText : c.alert)
                        .fixedSize(horizontal: false, vertical: true)
                    HStack(spacing: 8) {
                        ShareLink(item: log.fileURL) { Label("Share", systemImage: "square.and.arrow.up") }
                        if log.lastError != nil {
                            Button("Start a new log file", systemImage: "doc.badge.plus") { log.startNewFile(); refresh() }
                        }
                    }
                    .buttonStyle(.bordered)
                }
            }
            Note("A log holds your positions: share it only with people you trust. All of them are in the Files app, under TRISAT.")
        }
    }

    private var savedLogs: some View {
        HeroCard {
            Kicker(text: "Saved on this device · \(saved.count)")
            if saved.isEmpty { Note("No earlier sessions.") }
            ForEach(saved.prefix(20), id: \.self) { url in
                HStack(spacing: 12) {
                    Text(url.lastPathComponent).font(.system(.caption, design: .monospaced)).lineLimit(2)
                    Spacer(minLength: 0)
                    Button {
                        viewModel.logReplayer.load(url: url)
                        navigator.logTab = 1
                    } label: { Image(systemName: "play.circle").frame(width: 40, height: 40) }
                        .accessibilityLabel("Replay \(url.lastPathComponent)")
                        .disabled(viewModel.isReplayActive)
                    ShareLink(item: url) { Image(systemName: "square.and.arrow.up").frame(width: 40, height: 40) }
                        .accessibilityLabel("Share \(url.lastPathComponent)")
                }
                .font(.body)
            }
            if saved.count > 20 { Note("The 20 most recent. The others are in the Files app.") }
        }
    }
}
#endif
