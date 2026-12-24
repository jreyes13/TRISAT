#if os(iOS)
import SwiftUI

/// The iPhone and iPad app: five tabs under a floating header, with Settings and the function search as sheets.
struct AppShell: View {
    @ObservedObject var viewModel: GnssViewModel
    @ObservedObject var bluetoothManager: BluetoothManager
    @ObservedObject var telemetryBridge: GnssTelemetryBridge
    @ObservedObject var usbManager: IpadUsbGnssManager
    @ObservedObject var rfMonitor: RtlSdrInterferenceMonitor
    @StateObject private var navigator = AppNavigator()

    var body: some View {
        TabView(selection: $navigator.screen) {
            page(.home) {
                clocked { HomeView(viewModel: viewModel, navigation: viewModel.navigation, rfMonitor: rfMonitor, navigator: navigator, now: $0) }
            }
            page(.navigate) {
                clocked { NavigateView(viewModel: viewModel, navigation: viewModel.navigation, navigator: navigator, now: $0) }
            }
            page(.signal) {
                SignalView(viewModel: viewModel, telemetryBridge: telemetryBridge, bluetoothManager: bluetoothManager, navigator: navigator)
            }
            page(.security) {
                clocked { SecurityView(viewModel: viewModel, telemetryBridge: telemetryBridge, rfMonitor: rfMonitor, navigator: navigator, now: $0) }
            }
            page(.log) {
                LogView(viewModel: viewModel, navigator: navigator)
            }
        }
        .modifier(DesignTheme())
        .sheet(item: $navigator.sheet) { sheet in
            Group {
                switch sheet {
                case .settings:
                    SettingsHomeView(navigator: navigator) { section in
                        SettingsView(bluetoothManager: bluetoothManager, viewModel: viewModel, telemetryBridge: telemetryBridge,
                                     usbManager: usbManager, rfMonitor: rfMonitor, section: section)
                    }
                case .search:
                    FunctionSearchView(navigator: navigator)
                }
            }
            .modifier(DesignTheme())
        }
        // Here, not in Settings: the mode also changes from other screens
        .onChange(of: viewModel.selectedMode) { _, mode in
            viewModel.updateSatellites()
            if mode == 2 {
                // The simulator on this device needs no network
                guard !telemetryBridge.isSdrEngineRunning else { return }
                if telemetryBridge.isListening { telemetryBridge.startPingEngine() } else { telemetryBridge.startUdpListener(port: 9090) }
            } else {
                if mode == 0 && telemetryBridge.isSdrEngineRunning { telemetryBridge.stopTrisatSdrEngine(quiet: true) }
                telemetryBridge.stopPingEngine()
            }
        }
    }

    /// Evaluated again every second, so a position does not stay on the screen when the data stops.
    private func clocked<Content: View>(@ViewBuilder _ content: @escaping (Date) -> Content) -> some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            // The clock of the log during a replay
            content(viewModel.isReplayActive ? viewModel.currentTime : context.date)
        }
    }

    private func page<Content: View>(_ screen: AppScreen, @ViewBuilder _ content: () -> Content) -> some View {
        content()
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .safeAreaInset(edge: .top, spacing: 0) {
                VStack(spacing: 4) {
                    AppHeader(viewModel: viewModel, navigator: navigator)
                    ReplayBanner(replayer: viewModel.logReplayer)
                    OsnmaFailureBanner(viewModel: viewModel)
                }
                .modifier(ChromeBackground(clear: screen == .home))
            }
            .modifier(PageBackground())
            .tabItem { Label(screen.title, systemImage: screen.icon) }
            .tag(screen)
    }
}

private struct PageBackground: ViewModifier {
    @Environment(\.design) private var c
    func body(content: Content) -> some View { content.background(c.background.ignoresSafeArea()) }
}

/// Home shows its map around the header; the other screens scroll under it.
private struct ChromeBackground: ViewModifier {
    let clear: Bool
    @Environment(\.design) private var c
    func body(content: Content) -> some View { content.background((clear ? Color.clear : c.background).ignoresSafeArea(edges: .top)) }
}

/// Colours of the chosen theme for everything inside. Sheets need it again: they do not inherit the filter.
struct DesignTheme: ViewModifier {
    @AppStorage(ThemeMode.storageKey) private var themeRaw = ThemeMode.auto.rawValue
    @Environment(\.colorScheme) private var scheme

    func body(content: Content) -> some View {
        let mode = ThemeMode(rawValue: themeRaw) ?? .auto
        let c = TrisatColors.of(mode, system: scheme)
        content
            .environment(\.design, c)
            .environment(\.usesDesign, true)
            .tint(c.primary)
            .preferredColorScheme(mode.colorScheme)
            .modifier(NightFilter(active: mode == .night))
    }
}

/// Logo, where the position comes from and whether it is authenticated, theme, search and settings.
struct AppHeader: View {
    @ObservedObject var viewModel: GnssViewModel
    @ObservedObject var navigator: AppNavigator
    @Environment(\.design) private var c

    var body: some View {
        HStack(spacing: 8) {
            // Its own colours, except at night: the red filter would hide the blue and the green
            Image("AppMark").renderingMode(c == .night ? .template : .original).resizable().scaledToFit()
                .foregroundStyle(c.primary)
                .padding(3).frame(width: 36, height: 36)
                .background(c.logoBackground, in: RoundedRectangle(cornerRadius: 10))
                .overlay(RoundedRectangle(cornerRadius: 10).stroke(c.outlineVariant, lineWidth: 1))
                .accessibilityHidden(true)
            Text("TRISAT").font(.system(size: 16, weight: .heavy)).kerning(1.5).lineLimit(1).fixedSize()
            Spacer(minLength: 0)
            // Re-evaluated every second so an old fix never stays green
            TimelineView(.periodic(from: .now, by: 1)) { context in
                let status = viewModel.homeStatus(now: viewModel.isReplayActive ? viewModel.currentTime : context.date)
                Button { navigator.open(.security, tab: 1) } label: {
                    Text(status.badge)
                        .font(.system(size: 10, weight: .bold)).multilineTextAlignment(.center).lineLimit(2).minimumScaleFactor(0.8)
                        .foregroundStyle(status.tone.ink(c))
                        .padding(.horizontal, 10).padding(.vertical, 6)
                        .background(status.tone.background(c), in: RoundedRectangle(cornerRadius: 10))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("\(status.title). \(status.detail)")
                .accessibilityHint("Opens OSNMA")
            }
            HStack(spacing: 0) {
                ThemeCycleButton()
                button("magnifyingglass", "Search functions") { navigator.sheet = .search }
                button("gearshape.fill", "Settings") { navigator.openSettings() }
            }
        }
        .padding(.leading, 10).padding(.trailing, 6)
        .frame(height: 52)
        .background(c.surface.opacity(0.95), in: RoundedRectangle(cornerRadius: 18))
        .overlay(RoundedRectangle(cornerRadius: 18).stroke(c.outlineVariant, lineWidth: 1))
        .shadow(color: .black.opacity(0.18), radius: 4, y: 2)
        .padding(.horizontal, 12).padding(.vertical, 6)
        .frame(maxWidth: 1100)
        .frame(maxWidth: .infinity)
    }

    private func button(_ icon: String, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon).font(.title3).frame(width: 40, height: 44).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}

/// Settings by sections.
struct SettingsHomeView<Section: View>: View {
    @ObservedObject var navigator: AppNavigator
    @ViewBuilder let content: (SettingsSection) -> Section
    @Environment(\.design) private var c

    var body: some View {
        NavigationStack(path: $navigator.settingsPath) {
            ScrollView {
                VStack(spacing: 4) {
                    ForEach(SettingsSection.allCases) { s in
                        EntryRow(icon: s.icon, title: s.title, summary: s.summary) { navigator.settingsPath = [s] }
                    }
                }
                .padding(.horizontal, 16)
            }
            .background(c.background)
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { done }
            .navigationDestination(for: SettingsSection.self) { s in
                content(s)
                    .background(c.background)
                    .navigationTitle(s.title)
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar { done }
            }
        }
    }

    private var done: some ToolbarContent {
        ToolbarItem(placement: .confirmationAction) { Button("Done") { navigator.sheet = nil } }
    }
}

struct FunctionSearchView: View {
    @ObservedObject var navigator: AppNavigator
    @State private var query = ""
    @Environment(\.design) private var c

    var body: some View {
        let matches = AppFunction.matching(query)
        NavigationStack {
            ScrollView {
                LazyVStack(spacing: 4) {
                    if matches.isEmpty { Text("Nothing found.").foregroundStyle(c.secondaryText).padding(.vertical, 24) }
                    ForEach(matches) { f in
                        EntryRow(icon: f.icon, title: f.title, summary: f.summary) { f.open(navigator) }
                    }
                }
                .padding(.horizontal, 16)
            }
            .background(c.background)
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "GPX, clock, theme…")
            .navigationTitle("Search functions")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { navigator.sheet = nil } } }
        }
    }
}
#endif
