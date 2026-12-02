import SwiftUI
#if os(macOS)
import AppKit
#endif

struct MainTabView: View {
    @StateObject private var bluetoothManager: BluetoothManager
    @StateObject private var viewModel: GnssViewModel
    @StateObject private var telemetryBridge: GnssTelemetryBridge
    #if os(macOS)
    @StateObject private var sdrManager: SdrProcessManager
    @State private var isFullscreen: Bool = false
    #endif
    @State private var selectedTab: Int = 0
    
    init() {
        let sharedBle = BluetoothManager()
        let vm = GnssViewModel(bluetoothManager: sharedBle)
        let bridge = GnssTelemetryBridge(viewModel: vm, bluetoothManager: sharedBle)

        _bluetoothManager = StateObject(wrappedValue: sharedBle)
        _viewModel = StateObject(wrappedValue: vm)
        _telemetryBridge = StateObject(wrappedValue: bridge)
        #if os(macOS)
        _sdrManager = StateObject(wrappedValue: SdrProcessManager())
        #endif
    }
    
    var body: some View {
        VStack(spacing: 0) {
            #if os(macOS)
            cockpitHeaderBar
            Divider()
            #endif

            TabView(selection: $selectedTab) {
                // Tab 1: Dashboard
                DashboardView(viewModel: viewModel)
                    .tabItem {
                        Image(systemName: "gauge.with.needle.fill")
                        Text("Dashboard")
                    }
                    .tag(0)

                // Tab 2: Signal Processing
                SignalProcessingView(viewModel: viewModel)
                    .tabItem {
                        Image(systemName: "waveform.path.ecg")
                        Text("Signal Proc.")
                    }
                    .tag(1)

                // Tab 3: Threat Analysis
                ThreatAnalysisView(viewModel: viewModel)
                    .tabItem {
                        Image(systemName: "exclamationmark.shield.fill")
                        Text("Threat Analysis")
                    }
                    .tag(2)

                #if os(macOS)
                // Tab 4: SDR & SBF Tools (Parity with Windows & Linux desktop cockpits)
                SdrSbfToolsView(sdrManager: sdrManager)
                    .tabItem {
                        Image(systemName: "waveform.badge.magnifyingglass")
                        Text("SDR & SBF")
                    }
                    .tag(3)
                #endif

                // Tab 5: Settings & Hardware
                SettingsView(bluetoothManager: bluetoothManager, viewModel: viewModel)
                    .tabItem {
                        Image(systemName: "gearshape.fill")
                        Text("Settings")
                    }
                    .tag(4)
            }
            .accentColor(.cyan)
        }
        .onAppear {
            telemetryBridge.configure(viewModel: viewModel, bluetoothManager: bluetoothManager)
            #if os(macOS)
            NSEvent.addLocalMonitorForEvents(matching: .keyDown) { event in
                // Keycode 103 = F11, Keycode 53 = Escape
                if event.keyCode == 103 {
                    toggleFullscreen()
                    return nil
                } else if event.keyCode == 53 && isFullscreen {
                    toggleFullscreen()
                    return nil
                }
                return event
            }
            #endif
        }
        #if os(macOS)
        .onReceive(NotificationCenter.default.publisher(for: NSWindow.didEnterFullScreenNotification)) { _ in
            isFullscreen = true
        }
        .onReceive(NotificationCenter.default.publisher(for: NSWindow.didExitFullScreenNotification)) { _ in
            isFullscreen = false
        }
        #endif
    }

    #if os(macOS)
    // MARK: - Cockpit Header Bar (Parity with Windows & Linux)

    private var cockpitHeaderBar: some View {
        HStack(spacing: 12) {
            Image("AppLogo")
                .resizable()
                .scaledToFit()
                .frame(height: 26)

            VStack(alignment: .leading, spacing: 1) {
                Text("TRISAT · MACOS NATIVE COCKPIT")
                    .font(.system(size: 13, weight: .bold))
                    .foregroundColor(.cyan)
                Text(activeSourceSubtitle)
                    .font(.system(size: 10))
                    .foregroundColor(.secondary)
            }

            Spacer()

            // Sky Source Badge
            Text(viewModel.skySourceLabel)
                .font(.system(size: 10, weight: .bold, design: .monospaced))
                .padding(.horizontal, 8)
                .padding(.vertical, 3)
                .background(viewModel.selectedMode == 1 && !viewModel.externalSatellites.isEmpty ? Color.green.opacity(0.2) : Color.cyan.opacity(0.15))
                .foregroundColor(viewModel.selectedMode == 1 && !viewModel.externalSatellites.isEmpty ? .green : .cyan)
                .cornerRadius(6)

            // Download TLEs Quick Button
            Button(action: {
                Task {
                    await viewModel.tleDownloader.fetchAllTleOrbits()
                    viewModel.updateSatellites()
                }
            }) {
                HStack(spacing: 4) {
                    Image(systemName: "arrow.clockwise.icloud")
                    Text("Download TLEs")
                }
                .font(.system(size: 11, weight: .medium))
            }
            .buttonStyle(.bordered)
            .controlSize(.small)

            // Fullscreen (F11) Toggle Button
            Button(action: { toggleFullscreen() }) {
                HStack(spacing: 4) {
                    Image(systemName: isFullscreen ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right")
                    Text(isFullscreen ? "Exit Fullscreen (Esc)" : "Fullscreen (F11)")
                }
                .font(.system(size: 11, weight: .semibold))
            }
            .buttonStyle(.borderedProminent)
            .tint(isFullscreen ? .orange : .cyan)
            .controlSize(.small)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 7)
        .background(Color(nsColor: .windowBackgroundColor))
    }

    private var activeSourceSubtitle: String {
        switch viewModel.selectedMode {
        case 0:
            return "Internal Apple Location + CelesTrak TLE Propagations"
        case 1:
            return bluetoothManager.isConnected
                ? "External Receiver Active: \(bluetoothManager.connectedPeripheralName)"
                : "External Hardware Bridge (COM / BLE / UDP :9090)"
        case 2:
            return "TLE Orbit Simulation · Site: \(viewModel.selectedSitePreset.name)"
        default:
            return "TRISAT Multi-Constellation GNSS Cockpit"
        }
    }

    private func toggleFullscreen() {
        if let window = NSApp.keyWindow ?? NSApp.windows.first {
            window.toggleFullScreen(nil)
        }
    }
    #endif
}
