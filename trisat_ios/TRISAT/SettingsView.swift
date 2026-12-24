import SwiftUI

struct SettingsView: View {
    @ObservedObject var bluetoothManager: BluetoothManager
    @ObservedObject var viewModel: GnssViewModel
    @ObservedObject var telemetryBridge: GnssTelemetryBridge

    @Environment(\.horizontalSizeClass) var horizontalSizeClass
    @State private var showBlePickerSheet: Bool = false
    @State private var selectedBleDeviceName: String = ""
    @State private var selectedBridgeOption: Int = 1
    @ObservedObject var rfMonitor: RtlSdrInterferenceMonitor

    #if os(macOS)
    @ObservedObject var macSerialManager: MacSerialPortManager

    init(bluetoothManager: BluetoothManager, viewModel: GnssViewModel, telemetryBridge: GnssTelemetryBridge = GnssTelemetryBridge(), macSerialManager: MacSerialPortManager = MacSerialPortManager(), rfMonitor: RtlSdrInterferenceMonitor = RtlSdrInterferenceMonitor()) {
        self.rfMonitor = rfMonitor
        self.bluetoothManager = bluetoothManager
        self.viewModel = viewModel
        self.telemetryBridge = telemetryBridge
        self.macSerialManager = macSerialManager
    }
    #else
    @ObservedObject var usbManager: IpadUsbGnssManager
    /// One section at a time: `SettingsHomeView` lists them.
    let section: SettingsSection

    init(bluetoothManager: BluetoothManager, viewModel: GnssViewModel, telemetryBridge: GnssTelemetryBridge = GnssTelemetryBridge(), usbManager: IpadUsbGnssManager = IpadUsbGnssManager(), rfMonitor: RtlSdrInterferenceMonitor = RtlSdrInterferenceMonitor(), section: SettingsSection) {
        self.section = section
        self.rfMonitor = rfMonitor
        self.bluetoothManager = bluetoothManager
        self.viewModel = viewModel
        self.telemetryBridge = telemetryBridge
        self.usbManager = usbManager
    }
    #endif

    private var isWideLayout: Bool {
        #if os(macOS)
        return true
        #else
        return horizontalSizeClass == .regular
        #endif
    }

    #if os(iOS)
    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                switch section {
                case .appearance:
                    AppearanceSettingsCard(nav: viewModel.navigation)
                case .source:
                    modeSelectorHeader
                    modePanel
                    constellationFilter
                case .keys:
                    OsnmaTrustAnchorsCard(viewModel: viewModel)
                    osnmaSection
                case .rf:
                    RfInterferenceSettingsSection(monitor: rfMonitor)
                        .padding(12)
                        .cardSurface(12)
                case .about:
                    aboutSection
                }
            }
            .padding(16)
        }
    }

    /// For every mode: it also hides satellites of a receiver.
    private var constellationFilter: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Constellations shown").font(.subheadline.weight(.bold))
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 130), spacing: 8)], spacing: 8) { constellationToggles }
        }
        .padding(14)
        .cardSurface(16)
    }
    #else
    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                // Top Header Banner
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Settings")
                            .font(.tHeadline)
                            .bold()
                        Text("Select an operating mode to configure telemetry and constellation tracking")
                            .font(.tCaption)
                            .foregroundColor(.secondary)
                    }
                    Spacer()
                    ThemeCycleButton()
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)

                AppearanceSettingsCard(nav: viewModel.navigation)
                    .padding(.horizontal, 16)

                // MARK: - Central 3-Mode Primary Selector
                modeSelectorHeader

                // MARK: - Mode-Specific View Panels (Mutually Exclusive)
                modePanel
                .padding(.horizontal, 16)

                // Quick Diagnostics & About (Stacked vertically)
                VStack(spacing: 12) {
                    // RTL-SDR interference monitor: independent of the operating mode, so it works with the
                    // RTL-SDR alone or next to the u-blox receiver.
                    RfInterferenceSettingsSection(monitor: rfMonitor)
                        .padding(12)
                        .cardSurface(12)
                    OsnmaTrustAnchorsCard(viewModel: viewModel)
                    SessionReplayCard(replayer: viewModel.logReplayer, viewModel: viewModel)
                    osnmaSection
                    aboutSection
                }
                .padding(.horizontal, 16)
                .padding(.top, 6)
            }
            .padding(.bottom, 20)
        }
        .sheet(isPresented: $showBlePickerSheet) {
            BleDevicePickerSheet(bluetoothManager: bluetoothManager)
        }
    }
    #endif

    @ViewBuilder
    private var modePanel: some View {
        switch viewModel.selectedMode {
        case 1: bluetoothSection // External receivers (USB, BLE Nordic UART and MFi)
        case 2: udpServerSection // UDP telemetry stream (:9090) and simulator
        default: internalTleSection // Device location and the sky predicted from the orbits
        }
    }

    @ViewBuilder
    private var constellationToggles: some View {
        FilterToggleChip(title: "Galileo", iconName: "globe.europe.africa.fill", isSelected: $viewModel.isGalileoEnabled, color: .cyan)
        FilterToggleChip(title: "GPS", iconName: "location.north.line.fill", isSelected: $viewModel.isGpsEnabled, color: .orange)
        FilterToggleChip(title: "GLONASS", iconName: "antenna.radiowaves.left.and.right", isSelected: $viewModel.isGlonassEnabled, color: .red)
        FilterToggleChip(title: "BeiDou", iconName: "star.fill", isSelected: $viewModel.isBeidouEnabled, color: .green)
    }

    // MARK: - Primary 3-Mode Segmented Selector

    private var modeSelectorHeader: some View {
        VStack(alignment: .leading, spacing: 8) {
            Picker("Operating Mode", selection: $viewModel.selectedMode) {
                #if os(macOS)
                Text("🛰️ Internal + TLE").tag(0)
                Text("📡 Bluetooth/External").tag(1)
                Text("🌐 UDP").tag(2)
                #else
                Text("This device").tag(0)
                Text("Receiver").tag(1)
                Text("Wi-Fi (UDP)").tag(2)
                #endif
            }
            .pickerStyle(.segmented)
            #if os(macOS) // On iPhone and iPad `AppShell` does this, whatever the open screen
            .onChange(of: viewModel.selectedMode) { _, newMode in
                viewModel.updateSatellites()
                if newMode == 0 {
                    if telemetryBridge.isSdrEngineRunning {
                        telemetryBridge.stopTrisatSdrEngine(quiet: true)
                    }
                    telemetryBridge.stopPingEngine()
                } else if newMode == 1 {
                    telemetryBridge.stopPingEngine()
                    // Bluetooth stays off until the user presses "Scan BLE".
                } else if newMode == 2 {
                    if !telemetryBridge.isListening {
                        telemetryBridge.startUdpListener(port: 9090)
                    } else {
                        telemetryBridge.startPingEngine()
                    }
                }
            }
            #endif
        }
        #if os(macOS)
        .padding(.horizontal, 16)
        #endif
    }

    // MARK: - MODE 1: Internal GPS + CelesTrak TLE 24-Hour Orbit Propagator

    private var internalTleSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Image(systemName: "globe.americas.fill")
                    .foregroundColor(.cyan)
                Text("Internal GNSS + CelesTrak TLE (24h Orbit)")
                    .font(.tSubheadline)
                    .fontWeight(.bold)
                Spacer()
                Text("\(viewModel.displayedSatellites.count) SATS VISIBLE")
                    .font(.scaled(size: 9, weight: .bold))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 3)
                    .background(Color.cyan.opacity(0.2))
                    .foregroundColor(.cyan)
                    .cornerRadius(6)
            }

            // 4-Constellation TLE Catalog Badges
            HStack(spacing: 8) {
                tleCountBadge(name: "Galileo", count: viewModel.tleDownloader.galileoCount, color: .cyan)
                tleCountBadge(name: "GPS", count: viewModel.tleDownloader.gpsCount, color: .orange)
                tleCountBadge(name: "GLONASS", count: viewModel.tleDownloader.glonassCount, color: .red)
                tleCountBadge(name: "BeiDou", count: viewModel.tleDownloader.beidouCount, color: .green)
            }

            #if os(macOS)
            // Interactive Constellation Filter Toggles
            HStack(spacing: 6) { constellationToggles }
            #endif

            SkyPlotView(satellites: viewModel.displayedSatellites, height: 210)
                .padding(.vertical, 2)

            // 24-Hour SGP4 Orbit Propagation Slider (±12h)
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Image(systemName: "clock.arrow.circlepath")
                        .foregroundColor(.cyan)
                    Text("24h Time Scrubbing (SGP4 Orbit Offset):")
                        .font(.tCaption)
                        .fontWeight(.semibold)
                    Spacer()
                    Text(String(format: "%+.1f h", viewModel.timeOffsetHours))
                        .font(.tCaption)
                        .fontWeight(.bold)
                        .foregroundColor(.cyan)
                    if viewModel.timeOffsetHours != 0.0 {
                        Button("Reset 0h") {
                            viewModel.timeOffsetHours = 0.0
                            viewModel.updateSatellites()
                        }
                        .font(.tCaption2)
                        .buttonStyle(.plain)
                        .foregroundColor(.orange)
                    }
                }

                Slider(value: $viewModel.timeOffsetHours, in: -12.0...12.0, step: 0.5) { _ in
                    viewModel.updateSatellites()
                }
            }
            .padding(10)
            .background(Color.cyan.opacity(0.08))
            .cornerRadius(10)

            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(viewModel.tleDownloader.downloadStatusText)
                        .font(.tCaption2)
                        .fontWeight(.bold)
                        .foregroundColor(.cyan)
                    Text(["Downloaded: \(viewModel.tleDownloader.formattedLastDownloadDate)", viewModel.tleDownloader.orbitAgeText]
                        .compactMap { $0 }.joined(separator: " · "))
                        .font(.scaled(size: 10))
                        .foregroundColor(.secondary)
                }
                Spacer()
                Button(action: {
                    Task {
                        await viewModel.tleDownloader.fetchAllTleOrbits()
                        viewModel.updateSatellites()
                    }
                }) {
                    HStack(spacing: 4) {
                        Image(systemName: "arrow.clockwise.icloud")
                        Text(viewModel.tleDownloader.isDownloading ? "Syncing..." : "Refresh TLEs")
                    }
                    .font(.tCaption.weight(.bold))
                    .padding(.horizontal, 10)
                    .padding(.vertical, 6)
                    .background(Color.blue.opacity(0.2))
                    .foregroundColor(.blue)
                    .cornerRadius(8)
                }
                .buttonStyle(.plain)
                .disabled(viewModel.tleDownloader.isDownloading)
            }
        }
        .padding(14)
        .cardSurface(16)
    }

    private func tleCountBadge(name: String, count: Int, color: Color) -> some View {
        VStack(spacing: 2) {
            Text(name)
                .font(.scaled(size: 9, weight: .bold))
                .foregroundColor(.secondary)
            Text("\(count)")
                .font(.scaled(size: 12, weight: .bold, design: .monospaced))
                .foregroundColor(color)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 5)
        .background(color.opacity(0.1))
        .cornerRadius(6)
    }

    // MARK: - MODE 2: External Hardware & Bluetooth GNSS Receivers

    private var bluetoothSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            #if os(macOS)
            // USB Connected Receivers (u-blox / SXBlue) FIRST on macOS!
            macSerialSection

            Divider()
            #else
            ipadUsbSection

            Divider()
            #endif

            HStack {
                Image(systemName: "antenna.radiowaves.left.and.right")
                    .foregroundColor(.blue)
                Text("Bluetooth GNSS Receivers (BLE / MFi)")
                    .font(.tSubheadline)
                    .fontWeight(.bold)
                Spacer()
                Text(bluetoothManager.isConnected ? "CONNECTED" : "DISCONNECTED")
                    .font(.scaled(size: 9, weight: .bold))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 3)
                    .background(bluetoothManager.isConnected ? Color.green.opacity(0.2) : Color.red.opacity(0.2))
                    .foregroundColor(bluetoothManager.isConnected ? .green : .red)
                    .cornerRadius(6)
            }

            if bluetoothManager.isConnected {
                HStack {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundColor(.green)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Active Receiver:")
                            .font(.tCaption2)
                            .foregroundColor(.secondary)
                        Text(bluetoothManager.connectedPeripheralName)
                            .font(.tCaption)
                            .fontWeight(.bold)
                            .lineLimit(1)
                    }
                    Spacer()
                    Button("Disconnect") {
                        #if os(macOS)
                        macSerialManager.disconnect()
                        #endif
                        bluetoothManager.disconnect()
                        viewModel.resetHardwareTelemetry()
                    }
                    .font(.tCaption)
                    .buttonStyle(.bordered)
                    .tint(.red)
                }
                .padding(10)
                .background(Color.green.opacity(0.1))
                .cornerRadius(10)
            }

            HStack {
                Text("Discovered Devices (\(bluetoothManager.discoveredPeripherals.count)):")
                    .font(.tCaption)
                    .foregroundColor(.secondary)
                Spacer()
                Button(bluetoothManager.isScanning ? "Stop Scan" : "Scan BLE") {
                    if bluetoothManager.isScanning {
                        bluetoothManager.stopScanning()
                    } else {
                        bluetoothManager.startScanning(trisatOnly: false)
                        #if os(macOS)
                        // Also list paired Bluetooth serial devices in the port picker from now on.
                        macSerialManager.includeBluetoothPorts = true
                        macSerialManager.refreshPorts()
                        #endif
                    }
                }
                .font(.tCaption)
                .buttonStyle(.borderedProminent)
                .tint(.blue)
            }

            if !bluetoothManager.discoveredPeripherals.isEmpty {
                VStack(spacing: 8) {
                    ForEach(bluetoothManager.discoveredPeripherals) { item in
                        Button(action: {
                            bluetoothManager.connect(to: item)
                        }) {
                            HStack {
                                Image(systemName: "wave.3.right")
                                    .foregroundColor(.blue)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(item.name)
                                        .font(.tSubheadline)
                                        .fontWeight(.semibold)
                                        .foregroundColor(.primary)
                                        .lineLimit(1)
                                    Text("RSSI: \(item.rssi) dBm")
                                        .font(.tCaption2)
                                        .foregroundColor(.secondary)
                                }
                                Spacer()
                                Image(systemName: "chevron.right")
                                    .font(.tCaption2)
                                    .foregroundColor(.secondary)
                            }
                            .padding(10)
                            .background(Color.gray.opacity(0.1))
                            .cornerRadius(10)
                        }
                        .buttonStyle(.plain)
                    }
                }
            } else if bluetoothManager.isScanning {
                HStack {
                    Spacer()
                    ProgressView("Scanning nearby Bluetooth GNSS receivers...")
                        .font(.tCaption)
                        .foregroundColor(.secondary)
                    Spacer()
                }
                .padding(.vertical, 16)
            } else {
                Text("Tap 'Scan BLE' to search for Bluetooth GNSS receivers.")
                    .font(.tCaption)
                    .foregroundColor(.secondary)
                    .padding(.vertical, 8)
            }
        }
        .padding(14)
        .cardSurface(16)
    }

    // MARK: - MODE 3: UDP Telemetry Stream & SDR Engine

    private var udpServerSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Image(systemName: "network")
                    .foregroundColor(.green)
                Text("UDP Telemetry Stream (:9090)")
                    .font(.tSubheadline)
                    .fontWeight(.bold)
                Spacer()
                Text(telemetryBridge.isListening ? "UDP STREAM ACTIVE" : "STOPPED")
                    .font(.scaled(size: 9, weight: .bold))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 3)
                    .background(telemetryBridge.isListening ? Color.green.opacity(0.2) : Color.red.opacity(0.2))
                    .foregroundColor(telemetryBridge.isListening ? .green : .red)
                    .cornerRadius(6)
            }

            Text("Listens on UDP Port 9090 for incoming NMEA sentences and raw binary frames from the ESP32 Wi-Fi AP, Raspberry Pi station, or TRISAT-SDR engine.")
                .font(.tCaption)
                .foregroundColor(.secondary)

            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Listening Port:")
                        .font(.tCaption2)
                        .foregroundColor(.secondary)
                    Text(verbatim: "UDP :\(telemetryBridge.listenerPort)")
                        .font(.tSubheadline)
                        .bold()
                }
                Spacer()
                Button(telemetryBridge.isListening ? "Stop Listener" : "Start Listener (:9090)") {
                    if telemetryBridge.isListening {
                        telemetryBridge.stopUdpListener()
                    } else {
                        telemetryBridge.startUdpListener(port: 9090)
                    }
                }
                .font(.tCaption)
                .buttonStyle(.borderedProminent)
                .tint(telemetryBridge.isListening ? .red : .green)
                .disabled(viewModel.isReplayActive)
            }
            .padding(10)
            .background(Color.gray.opacity(0.1))
            .cornerRadius(10)

            HStack {
                Text(telemetryBridge.statusText)
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
                    .lineLimit(1)
                Spacer()
                Text("Datagrams Rx: \(telemetryBridge.packetsReceivedCount)")
                    .font(.tCaption2)
                    .fontWeight(.bold)
                    .foregroundColor(.cyan)
            }

            Divider()

            // In-Device Telemetry & Constellation Simulator (iOS & macOS)
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Telemetry Simulator")
                            .font(.tSubheadline)
                            .fontWeight(.bold)
                        Text("Simulates live Galileo & GPS constellations, NMEA sentences ($GAGSV, $GPGSV, $GNGGA), C/N0 SNR and I/NAV frames on device")
                            .font(.tCaption2)
                            .foregroundColor(.secondary)
                    }
                    Spacer()
                    Button(telemetryBridge.isSdrEngineRunning ? "Stop Simulator" : "Start Simulator") {
                        if telemetryBridge.isSdrEngineRunning {
                            telemetryBridge.stopTrisatSdrEngine()
                        } else {
                            telemetryBridge.startTrisatSdrEngine()
                        }
                    }
                    .font(.tCaption)
                    .buttonStyle(.borderedProminent)
                    .tint(telemetryBridge.isSdrEngineRunning ? .red : .cyan)
                    .disabled(viewModel.isReplayActive)
                }

                if telemetryBridge.isSdrEngineRunning {
                    HStack(spacing: 8) {
                        Circle()
                            .fill(Color.green)
                            .frame(width: 8, height: 8)
                        Text("Simulator active: Streaming Galileo + GPS satellites to Signal Processing & Skyplot at 1 Hz")
                            .font(.tCaption2)
                            .fontWeight(.semibold)
                            .foregroundColor(.green)
                    }
                }

                #if os(macOS)
                Divider()
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("u-blox ZED-F9P USB Bridge (Red Board):")
                            .font(.tCaption)
                            .fontWeight(.semibold)
                        Text("Routes USB /dev/cu.usbmodem* directly into UDP :9090 (Available to Mac & iPhone on Wi-Fi)")
                            .font(.tCaption2)
                            .foregroundColor(.secondary)
                    }
                    Spacer()
                    Button(telemetryBridge.isF9pBridgeRunning ? "Stop F9P Bridge" : "Launch F9P Bridge") {
                        if telemetryBridge.isF9pBridgeRunning {
                            telemetryBridge.stopF9pBridge()
                        } else {
                            telemetryBridge.startF9pBridge()
                        }
                    }
                    .font(.tCaption)
                    .buttonStyle(.borderedProminent)
                    .tint(telemetryBridge.isF9pBridgeRunning ? .red : .green)
                }

                Divider()
                HStack {
                    Text("TRISAT-SDR Dual-HackRF Backend:")
                        .font(.tCaption2)
                        .foregroundColor(.secondary)
                    Spacer()
                    Button("Open Web Dashboard") {
                        telemetryBridge.openWebDashboard()
                    }
                    .font(.tCaption2)
                    .buttonStyle(.bordered)
                }
                #endif
            }
            .padding(12)
            .background(telemetryBridge.isSdrEngineRunning ? Color.cyan.opacity(0.1) : Color.gray.opacity(0.06))
            .cornerRadius(12)
        }
        .padding(14)
        .cardSurface(16)
    }

    // MARK: - Section: macOS Hardware Serial Ports

    #if os(iOS)
    // MARK: - u-blox receiver on USB-C (DriverKit, M-series iPad)

    private var ipadUsbSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: "cable.connector.horizontal")
                    .foregroundColor(.green)
                VStack(alignment: .leading, spacing: 2) {
                    Text("u-blox Receiver on USB-C (DriverKit)")
                        .font(.tSubheadline)
                        .fontWeight(.bold)
                    Text("ZED-F9P / NEO-M8 plugged into an M-series iPad")
                        .font(.tCaption2)
                        .foregroundColor(.secondary)
                }
                Spacer()
                Text(usbManager.isConnected ? "CONNECTED" : "NOT CONNECTED")
                    .font(.scaled(size: 9, weight: .bold))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 3)
                    .background(usbManager.isConnected ? Color.green.opacity(0.2) : Color.secondary.opacity(0.15))
                    .foregroundColor(usbManager.isConnected ? .green : .secondary)
                    .cornerRadius(6)
            }

            Text(usbManager.statusText)
                .font(.tCaption2)
                .foregroundColor(usbManager.isConnected ? .green : .secondary)
                .fixedSize(horizontal: false, vertical: true)

            if case .unsupported(let reason) = usbManager.state {
                Text(reason)
                    .font(.tCaption2)
                    .foregroundColor(.orange)
            } else if usbManager.isConnected {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Receiver firmware: \(usbManager.receiverFirmware.isEmpty ? "— (no UBX-MON-VER reply yet)" : usbManager.receiverFirmware)")
                    Text("Galileo E1 SFRBX pages: \(usbManager.galileoPages) · CRC OK: \(usbManager.galileoCrcOkPages) · OSNMA ≠ 0: \(usbManager.galileoOsnmaPages)")
                    Text("RAWX epochs: \(usbManager.rawxEpochs) · received \(usbManager.bytesReceived / 1024) KiB\(usbManager.droppedBytes > 0 ? " · dropped \(usbManager.droppedBytes) bytes" : "")")
                }
                .font(.tCaption2)
                .foregroundColor(.secondary)

                HStack(spacing: 8) {
                    Button("Enable SFRBX + RAWX") { usbManager.configureForOsnma() }
                    Button("🇪🇺 Galileo Only") { usbManager.configureGalileoOnly() }
                    Button("🛰️ Multi-GNSS") { usbManager.configureAllConstellations() }
                }
                .font(.tCaption2)
                .buttonStyle(.bordered)
            } else {
                Text("First use: plug the receiver in, then allow TRISAT in Settings › General › Drivers. Use a powered USB-C hub to connect the receiver and the RTL-SDR at the same time.")
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }
    #endif

    #if os(macOS)
    private var macSerialSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: "cable.connector.horizontal")
                    .foregroundColor(.green)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Direct USB Receivers (u-blox / SXBlue)")
                        .font(.tSubheadline)
                        .fontWeight(.bold)
                    Text("Plug & Play USB CDC-ACM & Serial Ports (/dev/cu.*)")
                        .font(.tCaption2)
                        .foregroundColor(.secondary)
                }
                Spacer()
                Button(action: { macSerialManager.refreshPortsAndAutoConnect() }) {
                    Label("Refresh", systemImage: "arrow.clockwise")
                        .font(.tCaption2)
                }
                .buttonStyle(.bordered)
            }

            if !macSerialManager.availablePorts.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Picker("USB Serial Port", selection: $macSerialManager.selectedPortPath) {
                            ForEach(macSerialManager.availablePorts) { port in
                                Text(port.name).tag(port.path)
                            }
                        }
                        .labelsHidden()
                        .pickerStyle(.menu)

                        if macSerialManager.isConnected {
                            Button("Disconnect") {
                                macSerialManager.disconnect()
                                bluetoothManager.isConnected = false
                                bluetoothManager.connectedPeripheralName = "None"
                                viewModel.resetHardwareTelemetry()
                            }
                            .font(.tCaption)
                            .buttonStyle(.borderedProminent)
                            .tint(.red)
                        } else {
                            Button("Connect") {
                                macSerialManager.connectToSelectedPort()
                            }
                            .font(.tCaption)
                            .buttonStyle(.borderedProminent)
                            .tint(.green)
                        }
                    }

                    if let err = macSerialManager.lastError {
                        HStack(spacing: 6) {
                            Image(systemName: "exclamationmark.triangle.fill")
                                .foregroundColor(.orange)
                                .font(.tCaption)
                            Text(err)
                                .font(.tCaption2)
                                .foregroundColor(.red)
                                .lineLimit(2)
                        }
                        .padding(.vertical, 2)
                    }

                    if macSerialManager.isConnected {
                        HStack(spacing: 6) {
                            Circle()
                                .fill(Color.green)
                                .frame(width: 8, height: 8)
                            Text("Connected to: \(macSerialManager.connectedPortName) (115200 bps)")
                                .font(.tCaption2)
                                .fontWeight(.semibold)
                                .foregroundColor(.green)
                        }

                        // Receiver identity and Galileo E1 I/NAV page counters (UBX-MON-VER / UBX-RXM-SFRBX)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Receiver firmware: \(macSerialManager.receiverFirmware.isEmpty ? "— (no UBX-MON-VER reply yet)" : macSerialManager.receiverFirmware)")
                                .font(.tCaption2)
                                .foregroundColor(.secondary)
                            Text("Galileo E1 SFRBX pages: \(macSerialManager.galileoPages) · CRC OK: \(macSerialManager.galileoCrcOkPages) · OSNMA ≠ 0: \(macSerialManager.galileoOsnmaPages)")
                                .font(.tCaption2)
                                .foregroundColor(.secondary)
                        }

                        // Hardware Constellation Quick Switcher
                        VStack(alignment: .leading, spacing: 4) {
                            Text("Receiver Tracking Mode:")
                                .font(.scaled(size: 10, weight: .semibold))
                                .foregroundColor(.secondary)
                            HStack(spacing: 8) {
                                Button("🇪🇺 Galileo Only (OSNMA)") {
                                    macSerialManager.configureReceiverGalileoOnly()
                                }
                                .font(.tCaption2)
                                .buttonStyle(.bordered)

                                Button("🛰️ Multi-GNSS (GPS+GAL+GLO+BDS)") {
                                    macSerialManager.configureReceiverAllConstellations()
                                }
                                .font(.tCaption2)
                                .buttonStyle(.bordered)
                            }
                        }
                        .padding(.top, 4)
                    }
                }
            } else {
                Text("No direct USB serial ports found.")
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
            }
        }
        .padding(12)
        .background(macSerialManager.isConnected ? Color.green.opacity(0.08) : Color.gray.opacity(0.06))
        .cornerRadius(12)
    }
    #endif

    // MARK: - Section: OSNMA & About Cards

    private var osnmaSection: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Image(systemName: "key.fill")
                    .foregroundColor(.orange)
                Text("OSNMA Engine")
                    .font(.tSubheadline)
                    .fontWeight(.bold)
            }

            HStack {
                Text("Root Key")
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
                Spacer()
                Text("Galileo HKROOT v1.1")
                    .font(.tCaption2)
                    .fontWeight(.bold)
            }

            HStack {
                Text("ECDSA / MAC")
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
                Spacer()
                Text("P-256 / HMAC-256")
                    .font(.tCaption2)
                    .fontWeight(.bold)
            }

            HStack {
                Text("HAS Decoder")
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
                Spacer()
                Text("Not available in this app")
                    .font(.tCaption2)
                    .fontWeight(.bold)
                    .foregroundColor(.secondary)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .cardSurface(14)
    }

    private var aboutSection: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Image(systemName: "info.circle.fill")
                    .foregroundColor(.gray)
                Text("TRISAT Engine")
                    .font(.tSubheadline)
                    .fontWeight(.bold)
            }

            HStack {
                Text("Version")
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
                Spacer()
                #if os(macOS)
                Text("2.0.4 (Multiplatform)")
                    .font(.tCaption2)
                    .fontWeight(.bold)
                #else
                Text(["CFBundleShortVersionString", "CFBundleVersion"].compactMap { Bundle.main.infoDictionary?[$0] as? String }.joined(separator: " · build "))
                    .font(.tCaption2)
                    .fontWeight(.bold)
                #endif
            }

            HStack {
                Text("Platform")
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
                Spacer()
                #if os(macOS)
                Text("macOS Native")
                    .font(.tCaption2)
                    .fontWeight(.bold)
                #else
                Text("iOS Native")
                    .font(.tCaption2)
                    .fontWeight(.bold)
                #endif
            }

            HStack {
                Text("Architecture")
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
                Spacer()
                Text("Tri-Band / Tri-Service")
                    .font(.tCaption2)
                    .fontWeight(.bold)
                    .foregroundColor(.green)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .cardSurface(14)
    }
}


/// Theme and units, shared by every screen. Same options as Android Settings › Appearance.
struct AppearanceSettingsCard: View {
    @ObservedObject var nav: NavigationController
    @AppStorage(ThemeMode.storageKey) private var themeRaw = ThemeMode.auto.rawValue

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Appearance").font(.headline)
            Picker("Theme", selection: $themeRaw) {
                ForEach(ThemeMode.allCases) { Text($0.rawValue).tag($0.rawValue) }
            }
            .pickerStyle(.segmented)
            Text("Auto follows the system. Night is red on black, to keep night vision. \(ThemeMode.allCases.contains(.sun) ? "Sun has high contrast, for direct sunlight. " : "")The theme button in the header also changes it.")
                .font(.caption).foregroundColor(.secondary)
            Picker("Speed unit", selection: $nav.preferences.speedUnit) {
                ForEach(SpeedUnit.allCases, id: \.self) { Text($0.rawValue).tag($0) }
            }
            .pickerStyle(.segmented)
            Picker("Altitude unit", selection: $nav.preferences.altitudeUnit) {
                ForEach(AltitudeUnit.allCases, id: \.self) { Text($0.rawValue).tag($0) }
            }
            .pickerStyle(.segmented)
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .cardSurface(14)
    }
}
