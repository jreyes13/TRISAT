import AppKit
import CoreLocation
import SwiftUI

/// The Mac window: the screens shared with iPhone and iPad, plus the desktop ones (receiver comparison, SDR, log analysis).
struct MacMainView: View {
    enum Tab: Hashable { case cockpit, signal, threats, receivers, sdr, logs, settings }

    @StateObject private var bluetoothManager: BluetoothManager
    @StateObject private var viewModel: GnssViewModel
    @StateObject private var telemetryBridge: GnssTelemetryBridge
    @StateObject private var macSerialManager = MacSerialPortManager()
    @StateObject private var rfMonitor = RtlSdrInterferenceMonitor()
    @StateObject private var sdrManager = SdrProcessManager()
    @StateObject private var receiverHub = ReceiverHub()
    @StateObject private var logAnalyzer = LogAnalyzer()
    @State private var selectedTab: Tab = .cockpit
    @State private var isFullscreen = false
    @State private var keyMonitor: Any?
    @AppStorage(ThemeMode.storageKey) private var themeRaw = ThemeMode.auto.rawValue

    init() {
        let ble = BluetoothManager()
        let model = GnssViewModel(bluetoothManager: ble)
        _bluetoothManager = StateObject(wrappedValue: ble)
        _viewModel = StateObject(wrappedValue: model)
        _telemetryBridge = StateObject(wrappedValue: GnssTelemetryBridge(viewModel: model, bluetoothManager: ble))
    }

    var body: some View {
        VStack(spacing: 0) {
            headerBar
            Divider()
            ReplayBanner(replayer: viewModel.logReplayer)
            OsnmaFailureBanner(viewModel: viewModel)

            TabView(selection: $selectedTab) {
                DashboardView(viewModel: viewModel)
                    .tabItem { Label("Cockpit", systemImage: "gauge.with.needle.fill") }
                    .tag(Tab.cockpit)
                SignalProcessingView(viewModel: viewModel, telemetryBridge: telemetryBridge, bluetoothManager: bluetoothManager)
                    .tabItem { Label("Signal", systemImage: "waveform.path.ecg") }
                    .tag(Tab.signal)
                ThreatAnalysisView(viewModel: viewModel, telemetryBridge: telemetryBridge, rfMonitor: rfMonitor)
                    .tabItem { Label("Threats", systemImage: "exclamationmark.shield.fill") }
                    .tag(Tab.threats)
                ReceiversView(hub: receiverHub, serial: macSerialManager)
                    .tabItem { Label("Receivers", systemImage: "cable.connector") }
                    .tag(Tab.receivers)
                SdrSbfToolsView(sdrManager: sdrManager, rfMonitor: rfMonitor)
                    .tabItem { Label("SDR & SBF", systemImage: "waveform.badge.magnifyingglass") }
                    .tag(Tab.sdr)
                LogAnalysisView(analyzer: logAnalyzer, viewModel: viewModel) { selectedTab = .cockpit }
                    .tabItem { Label("Logs", systemImage: "doc.text.magnifyingglass") }
                    .tag(Tab.logs)
                SettingsView(bluetoothManager: bluetoothManager, viewModel: viewModel, telemetryBridge: telemetryBridge,
                             macSerialManager: macSerialManager, rfMonitor: rfMonitor)
                    .tabItem { Label("Settings", systemImage: "gearshape.fill") }
                    .tag(Tab.settings)
            }
        }
        .tint(.cyan)
        .preferredColorScheme((ThemeMode(rawValue: themeRaw) ?? .auto).colorScheme)
        .modifier(NightFilter(active: themeRaw == ThemeMode.night.rawValue))
        .onAppear(perform: connect)
        .onReceive(NotificationCenter.default.publisher(for: NSWindow.didEnterFullScreenNotification)) { _ in isFullscreen = true }
        .onReceive(NotificationCenter.default.publisher(for: NSWindow.didExitFullScreenNotification)) { _ in isFullscreen = false }
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.willTerminateNotification)) { _ in
            sdrManager.stopAll()
            receiverHub.removeAll()
            logAnalyzer.cancel()
        }
    }

    private func connect() {
        telemetryBridge.configure(viewModel: viewModel, bluetoothManager: bluetoothManager)
        // A replay owns the UDP mode: the simulator and the UDP listener pause until it stops
        viewModel.logReplayer.onBegin = {
            if telemetryBridge.isSdrEngineRunning { telemetryBridge.stopTrisatSdrEngine(quiet: true) }
            telemetryBridge.stopUdpListener()
        }
        viewModel.logReplayer.onEnd = {
            if viewModel.selectedMode == 2 { telemetryBridge.startUdpListener(port: 9090) }
        }
        rfMonitor.onLog = { viewModel.logSystem($0) }
        receiverHub.onLog = { viewModel.logSystem($0) }
        macSerialManager.attach(viewModel: viewModel, bluetoothManager: bluetoothManager, telemetryBridge: telemetryBridge)
        receiverHub.follow(macSerialManager)
        macSerialManager.refreshPortsAndAutoConnect()
        if keyMonitor == nil {
            keyMonitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { event in
                guard event.keyCode == 103 else { return event } // F11
                toggleFullscreen()
                return nil
            }
        }
    }

    // MARK: Header

    private var headerBar: some View {
        HStack(spacing: 12) {
            Image("AppLogo")
                .resizable()
                .scaledToFit()
                .frame(height: 26)
            VStack(alignment: .leading, spacing: 1) {
                Text("TRISAT for Mac")
                    .font(.tSubheadline)
                    .bold()
                Text(sourceText)
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
            }
            Spacer()
            if viewModel.selectedMode == 2 && viewModel.skySourceLabel == "PREDICTED SKY" { predictedSkyMenu }
            Text(viewModel.skySourceLabel)
                .font(.scaled(size: 9, weight: .bold, design: .monospaced))
                .padding(.horizontal, 8)
                .padding(.vertical, 3)
                .background(Color.cyan.opacity(0.15))
                .cornerRadius(6)
            Button {
                Task {
                    await viewModel.tleDownloader.fetchAllTleOrbits()
                    viewModel.updateSatellites()
                }
            } label: {
                Label("Download TLEs", systemImage: "arrow.clockwise.icloud")
            }
            Button(action: toggleFullscreen) {
                Label(isFullscreen ? "Exit Full Screen (F11)" : "Full Screen (F11)",
                      systemImage: isFullscreen ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right")
            }
        }
        .controlSize(.small)
        .padding(.horizontal, 14)
        .padding(.vertical, 7)
        .background(Color(nsColor: .windowBackgroundColor))
    }

    private var sourceText: String {
        if viewModel.isReplayActive { return "Replaying \(viewModel.replayFileName ?? "a session log")" }
        switch viewModel.selectedMode {
        case 0: return "This Mac's location and predicted orbits (CelesTrak TLE)"
        case 1: return bluetoothManager.isConnected ? "Receiver: \(bluetoothManager.connectedPeripheralName)" : "Waiting for a USB or Bluetooth receiver"
        default: return viewModel.isSimulatedTelemetry ? "Simulator" : "UDP port \(telemetryBridge.listenerPort)"
        }
    }

    private static let sites: [(name: String, latitude: Double, longitude: Double)] = [
        ("Fuentecén (Ribera del Duero, ES)", 41.6378, -3.8689),
        ("Madrid (ES)", 40.4168, -3.7038),
        ("Prague, EUSPA (CZ)", 50.0755, 14.4378),
        ("Noordwijk, ESA ESTEC (NL)", 52.2179, 4.4211),
        ("Toulouse, CNES (FR)", 43.5608, 1.4810),
    ]

    /// Only the predicted sky moves to the site: the app never shows it as a position.
    private var predictedSkyMenu: some View {
        Menu {
            Button("Current position") { setObserver(nil) }
            Divider()
            ForEach(Self.sites, id: \.name) { site in
                Button(site.name) { setObserver(CLLocationCoordinate2D(latitude: site.latitude, longitude: site.longitude)) }
            }
        } label: {
            Text("Predicted sky from: " + (Self.sites.first { $0.latitude == viewModel.predictedSkyObserver?.latitude }?.name ?? "current position"))
        }
        .fixedSize()
    }

    private func setObserver(_ coordinate: CLLocationCoordinate2D?) {
        viewModel.predictedSkyObserver = coordinate
        viewModel.updateSatellites()
    }

    private func toggleFullscreen() {
        (NSApp.keyWindow ?? NSApp.windows.first)?.toggleFullScreen(nil)
    }
}
