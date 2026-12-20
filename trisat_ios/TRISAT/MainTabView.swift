import SwiftUI

struct MainTabView: View {
    @StateObject private var bluetoothManager: BluetoothManager
    @StateObject private var viewModel: GnssViewModel
    @StateObject private var telemetryBridge: GnssTelemetryBridge
    #if os(macOS)
    @StateObject private var macSerialManager = MacSerialPortManager()
    #else
    @StateObject private var usbManager = IpadUsbGnssManager()
    #endif
    @StateObject private var rfMonitor = RtlSdrInterferenceMonitor()
    @State private var selectedTab: Int = 0
    @AppStorage(ThemeMode.storageKey) private var themeRaw = ThemeMode.auto.rawValue
    #if os(iOS)
    @Environment(\.scenePhase) private var scenePhase
    #endif
    
    init() {
        let sharedBle = BluetoothManager()
        let vm = GnssViewModel(bluetoothManager: sharedBle)
        let bridge = GnssTelemetryBridge(viewModel: vm, bluetoothManager: sharedBle)

        _bluetoothManager = StateObject(wrappedValue: sharedBle)
        _viewModel = StateObject(wrappedValue: vm)
        _telemetryBridge = StateObject(wrappedValue: bridge)
    }
    
    var body: some View {
        VStack(spacing: 0) {
            ReplayBanner(replayer: viewModel.logReplayer)
            OsnmaFailureBanner(viewModel: viewModel)

            TabView(selection: $selectedTab) {
                // Tab 1: Cockpit
                DashboardView(viewModel: viewModel)
                    .tabItem {
                        Image(systemName: "gauge.with.needle.fill")
                        Text("Cockpit")
                    }
                    .tag(0)

                // Tab 2: Signal Processing
                SignalProcessingView(viewModel: viewModel, telemetryBridge: telemetryBridge, bluetoothManager: bluetoothManager)
                    .tabItem {
                        Image(systemName: "waveform.path.ecg")
                        Text("Signal")
                    }
                    .tag(1)

                // Tab 3: Threat Analysis
                ThreatAnalysisView(viewModel: viewModel, telemetryBridge: telemetryBridge, rfMonitor: rfMonitor)
                    .tabItem {
                        Image(systemName: "exclamationmark.shield.fill")
                        Text("Threats")
                    }
                    .tag(2)

                // Tab 4: Settings & Logs
            #if os(macOS)
                SettingsView(bluetoothManager: bluetoothManager, viewModel: viewModel, telemetryBridge: telemetryBridge, macSerialManager: macSerialManager, rfMonitor: rfMonitor)
                    .tabItem {
                        Image(systemName: "gearshape.fill")
                        Text("Settings")
                    }
                    .tag(3)
            #else
                SettingsView(bluetoothManager: bluetoothManager, viewModel: viewModel, telemetryBridge: telemetryBridge, usbManager: usbManager, rfMonitor: rfMonitor)
                    .tabItem {
                        Image(systemName: "gearshape.fill")
                        Text("Settings")
                    }
                    .tag(3)
            #endif
            }
        }
        .accentColor(.cyan)
        .preferredColorScheme((ThemeMode(rawValue: themeRaw) ?? .auto).colorScheme)
        .modifier(NightFilter(active: themeRaw == ThemeMode.night.rawValue))
        #if os(iOS)
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .background: suspendForBackground()
            case .active: resumeFromBackground()
            default: break
            }
        }
        #endif
        .onAppear {
            telemetryBridge.configure(viewModel: viewModel, bluetoothManager: bluetoothManager)
            // A replay owns the UDP mode: the simulator and the UDP listener pause until it stops
            viewModel.logReplayer.onBegin = {
                if telemetryBridge.isSdrEngineRunning { telemetryBridge.stopTrisatSdrEngine(quiet: true) }
                telemetryBridge.stopUdpListener()
            }
            viewModel.logReplayer.onEnd = {
                if viewModel.selectedMode == 2 { telemetryBridge.startUdpListener(port: 9090) }
            }
            rfMonitor.onLog = { line in viewModel.logSystem(line) }
            #if os(macOS)
            macSerialManager.onLineReceived = { line in
                DispatchQueue.main.async {
                    // Mute hardware USB serial if Simulator is active or mode is Simulator
                    guard !telemetryBridge.isSdrEngineRunning && viewModel.selectedMode != 2 else { return }

                    if viewModel.selectedMode == 0 {
                        viewModel.selectedMode = 1
                    }
                    bluetoothManager.isConnected = true
                    let isDirect = macSerialManager.connectedPortName.contains("usbmodem")
                    let portType = isDirect ? "USB Directo" : "ESP32 Bridge"
                    bluetoothManager.connectedPeripheralName = "u-blox ZED-F9P (\(portType))"
                    if bluetoothManager.nmeaSentences.count >= 100 {
                        bluetoothManager.nmeaSentences.removeFirst()
                    }
                    bluetoothManager.nmeaSentences.append(line)
                    bluetoothManager.onNmeaLineReceived?(line)
                }
            }

            macSerialManager.onInavFrameReceived = { inavMsg in
                DispatchQueue.main.async {
                    // Mute hardware USB serial if Simulator is active or mode is Simulator
                    guard !telemetryBridge.isSdrEngineRunning && viewModel.selectedMode != 2 else { return }
                    viewModel.handleInavMessage(inavMsg)
                }
            }

            macSerialManager.onRawxReceived = { epoch in
                DispatchQueue.main.async {
                    guard !telemetryBridge.isSdrEngineRunning && viewModel.selectedMode != 2 else { return }
                    viewModel.handleRawxEpoch(epoch)
                }
            }

            macSerialManager.onDisconnection = {
                DispatchQueue.main.async {
                    bluetoothManager.isConnected = false
                    bluetoothManager.connectedPeripheralName = "None"
                    viewModel.resetHardwareTelemetry()
                }
            }

            macSerialManager.onDataTimeout = {
                DispatchQueue.main.async {
                    viewModel.resetHardwareTelemetry()
                }
            }

            macSerialManager.refreshPortsAndAutoConnect()
            #else
            // u-blox receiver on USB-C through the TRISATUbloxDriver DriverKit extension (M-series iPad).
            // Like the macOS serial port it feeds Mode 1; Mode 1 is selected only on the connection transition.
            usbManager.onConnected = {
                guard !telemetryBridge.isSdrEngineRunning else { return }
                if viewModel.selectedMode == 0 {
                    viewModel.selectedMode = 1
                }
                bluetoothManager.isConnected = true
                bluetoothManager.connectedPeripheralName = "u-blox receiver (USB-C)"
                viewModel.logSystem("[USB] u-blox receiver connected over USB-C (DriverKit)")
                DispatchQueue.main.async { viewModel.logSystem("[USB] \(usbManager.statusText)") }
                DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { viewModel.logSystem("[USB] \(usbManager.driverDiagnostics)") }
            }
            usbManager.onDiagnostics = { text in
                viewModel.logSystem("[USB] \(text)")
            }
            usbManager.onDisconnected = {
                if bluetoothManager.connectedPeripheralName == "u-blox receiver (USB-C)" {
                    bluetoothManager.isConnected = false
                    bluetoothManager.connectedPeripheralName = "None"
                }
                viewModel.logSystem("[USB] \(usbManager.statusText) Bytes received: \(usbManager.bytesReceived).")
                viewModel.resetHardwareTelemetry()
            }
            usbManager.onLineReceived = { line in
                guard viewModel.selectedMode == 1 else { return }
                if bluetoothManager.nmeaSentences.count >= 100 {
                    bluetoothManager.nmeaSentences.removeFirst()
                }
                bluetoothManager.nmeaSentences.append(line)
                bluetoothManager.onNmeaLineReceived?(line)
            }
            usbManager.onInavFrameReceived = { msg in
                guard viewModel.selectedMode == 1 else { return }
                viewModel.handleInavMessage(msg)
            }
            usbManager.onRawxReceived = { epoch, frameHex in
                guard viewModel.selectedMode == 1 else { return }
                viewModel.handleRawxEpoch(epoch, rawHex: frameHex)
            }
            usbManager.start()
            #endif
        }
    }

    #if os(iOS)
    /// Battery: with the cover closed or another app in front, nothing runs except a connected Bluetooth receiver.
    private func suspendForBackground() {
        if bluetoothManager.isScanning { bluetoothManager.stopScanning() }
        telemetryBridge.suspendForBackground()
        usbManager.suspendForBackground()
        rfMonitor.suspendForBackground()
        viewModel.suspendForBackground(keepTracking: bluetoothManager.hasWirelessReceiver)
    }

    private func resumeFromBackground() {
        viewModel.resumeFromBackground()
        telemetryBridge.resumeFromBackground()
        usbManager.resumeFromBackground()
        rfMonitor.resumeFromBackground()
    }
    #endif
}
