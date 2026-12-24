import SwiftUI

struct ThreatAnalysisView: View {
    @ObservedObject var viewModel: GnssViewModel
    @ObservedObject var telemetryBridge: GnssTelemetryBridge
    @ObservedObject var rfMonitor: RtlSdrInterferenceMonitor
    @Environment(\.horizontalSizeClass) var horizontalSizeClass

    init(viewModel: GnssViewModel, telemetryBridge: GnssTelemetryBridge = GnssTelemetryBridge(), rfMonitor: RtlSdrInterferenceMonitor = RtlSdrInterferenceMonitor()) {
        self.rfMonitor = rfMonitor
        self.viewModel = viewModel
        self.telemetryBridge = telemetryBridge
    }

    private var isWideLayout: Bool {
        #if os(macOS)
        return true
        #else
        return horizontalSizeClass == .regular
        #endif
    }

    private var isTelemetryActive: Bool {
        if viewModel.selectedMode == 0 { return false }
        return viewModel.isTelemetryActive || telemetryBridge.isSdrEngineRunning
    }

    private var jamming: ThreatFinding { .jamming(viewModel, rf: rfMonitor.level, rfDetail: rfMonitor.levelDetail) }

    private var overall: ThreatFinding {
        var findings: [ThreatFinding] = [.spoofing(viewModel), jamming, .meaconing(viewModel)]
        if viewModel.simulatedThreatMode == .osnmaFailure {
            findings.append(ThreatFinding(status: viewModel.simulatedThreatMode.badgeText, tone: .simulated, details: ""))
        }
        return .overall(findings)
    }

    private var threatLevelColor: Color { overall.tone.color }

    var body: some View {
        if !isTelemetryActive {
            threatStandbyView
        } else {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    // MARK: - Top Threat Header & Interactive Attack Simulator Bar
                    threatSimulatorBanner

                    // MARK: - Live Visual Telemetry Row: Skyplot + C/N0 SNR Bars
                    if isWideLayout {
                        HStack(alignment: .top, spacing: 14) {
                            threatSkyplotCard
                                .frame(width: 245)

                            threatSnrBarChartCard
                                .frame(maxWidth: .infinity)
                        }
                        .padding(.horizontal, 16)
                    } else {
                        VStack(spacing: 12) {
                            threatSkyplotCard
                            threatSnrBarChartCard
                        }
                        .padding(.horizontal)
                    }

                    // MARK: - Assisted OSNMA Control Card (Independent GST + 2s Bitwise Cross-Check)
                    if AssistedOsnmaFeature.enabled {
                        AssistedOsnmaCard(viewModel: viewModel)
                            .padding(.horizontal, isWideLayout ? 16 : 16)
                    }

                    // MARK: - Live OSNMA verification on the device (local public keys)
                    OsnmaLiveEventsCard(viewModel: viewModel)
                        .padding(.horizontal, 16)

                    // MARK: - RF interference monitor (RTL-SDR through rtl_tcp)
                    RfInterferenceCard(monitor: rfMonitor)
                        .padding(.horizontal, 16)

                    // MARK: - 6 Real-Time Threat Diagnostic Cards (2 Columns on Mac/iPad)
                    if isWideLayout {
                        HStack(alignment: .top, spacing: 14) {
                            VStack(spacing: 10) {
                                OsnmaStatusCard(viewModel: viewModel, telemetryBridge: telemetryBridge)
                                jammingThreatCard
                                hasUaSecurityCard
                            }
                            .frame(maxWidth: .infinity)

                            VStack(spacing: 10) {
                                spoofingThreatCard
                                meaconingThreatCard
                                ewssAndTimingCard
                            }
                            .frame(maxWidth: .infinity)
                        }
                        .padding(.horizontal, 16)
                    } else {
                        VStack(spacing: 10) {
                            OsnmaStatusCard(viewModel: viewModel, telemetryBridge: telemetryBridge)
                            jammingThreatCard
                            spoofingThreatCard
                            meaconingThreatCard
                            hasUaSecurityCard
                            ewssAndTimingCard
                        }
                        .padding(.horizontal)
                    }
                }
                .padding(.bottom, 16)
            }
        }
    }

    // MARK: - Standby Mode when no receiver/simulator is active

    private var threatStandbyView: some View {
        VStack(spacing: 20) {
            Spacer()

            ZStack {
                Circle()
                    .fill(Color.orange.opacity(0.12))
                    .frame(width: 96, height: 96)
                Image(systemName: "shield.slash.fill")
                    .font(.scaled(size: 44))
                    .foregroundColor(.orange)
            }

            VStack(spacing: 8) {
                Text("Threat Analysis Standby")
                    .font(.tTitle3)
                    .fontWeight(.bold)

                Text("Electronic warfare, jamming, spoofing, and OSNMA verification metrics require an active RF telemetry stream from a Bluetooth receiver, UDP, or the Simulator.")
                    .font(.tSubheadline)
                    .foregroundColor(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 36)
            }

            Button(action: {
                viewModel.selectedMode = 2
                telemetryBridge.startTrisatSdrEngine()
            }) {
                Label("Start Simulator", systemImage: "play.fill")
                    .font(.tSubheadline.weight(.semibold))
            }
            .buttonStyle(.borderedProminent)
            .tint(.orange)
            .padding(.top, 4)

            HStack(spacing: 6) {
                Circle()
                    .fill(Color.gray)
                    .frame(width: 8, height: 8)
                Text("Sensor Status: Offline (No Active RF Stream)")
                    .font(.tCaption)
                    .foregroundColor(.secondary)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 6)
            .background(Color.gray.opacity(0.1))
            .cornerRadius(12)

            // The RTL-SDR monitor measures the RF band itself, so it is shown even without GNSS telemetry
            // (RTL-SDR plugged in alone). It never feeds the position or the OSNMA status.
            if rfMonitor.isConnected {
                RfInterferenceCard(monitor: rfMonitor)
                    .frame(maxWidth: 640)
                    .padding(.horizontal, 16)
            }

            Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        #if os(macOS)
        .background(Color(NSColor.windowBackgroundColor))
        #else
        .background(Color(UIColor.systemBackground))
        #endif
    }

    // MARK: - Interactive Threat Simulator & Score Banner

    private var threatSimulatorBanner: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .center, spacing: 12) {
                Image(systemName: viewModel.simulatedThreatMode.iconName)
                    .font(.scaled(size: isWideLayout ? 26 : 22))
                    .foregroundColor(threatLevelColor)

                VStack(alignment: .leading, spacing: 2) {
                    Text("Threat & Attack Simulation")
                        .font(isWideLayout ? .tHeadline : .tSubheadline)
                        .fontWeight(.bold)
                    Text(viewModel.simulatedThreatMode.summaryDescription)
                        .font(.tCaption2)
                        .foregroundColor(.secondary)
                        .lineLimit(isWideLayout ? 2 : 1)
                }

                Spacer()

                // Most serious finding of the cards below
                VStack(alignment: .trailing, spacing: 2) {
                    Text(overall.status)
                        .font(.scaled(size: 8.5, weight: .bold))
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2.5)
                        .background(threatLevelColor.opacity(0.18))
                        .foregroundColor(threatLevelColor)
                        .cornerRadius(6)
                }
            }

            Divider()

            // Interactive Attack Simulation Buttons
            if isWideLayout {
                HStack(spacing: 8) {
                    Text("Simulate Scenario:")
                        .font(.tCaption)
                        .fontWeight(.bold)
                        .foregroundColor(.secondary)

                    ForEach(SimulatedThreatMode.allCases) { mode in
                        scenarioButton(mode)
                    }

                    Spacer()

                    constellationFilterChips
                }
            } else {
                // iPhone: Horizontal Scroll for Attack Modes + Dedicated Filter Row
                VStack(alignment: .leading, spacing: 8) {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach(SimulatedThreatMode.allCases) { mode in
                                scenarioButton(mode)
                            }
                        }
                    }

                    HStack {
                        Text("Filters:")
                            .font(.tCaption2)
                            .foregroundColor(.secondary)
                        Spacer()
                        constellationFilterChips
                    }
                }
            }
        }
        .padding(12)
        .background(Color.gray.opacity(0.1))
        .cornerRadius(14)
        .padding(.horizontal, 16)
        .padding(.top, 8)
    }

    private func scenarioButton(_ mode: SimulatedThreatMode) -> some View {
        Button(action: {
            withAnimation(.easeInOut(duration: 0.2)) {
                viewModel.simulatedThreatMode = mode
            }
        }) {
            HStack(spacing: 4) {
                Image(systemName: mode.iconName)
                    .font(.scaled(size: 10, weight: .bold))
                Text(mode.rawValue)
                    .font(.tCaption2)
                    .fontWeight(.bold)
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 5)
            .background(
                viewModel.simulatedThreatMode == mode
                    ? buttonColor(for: mode).opacity(0.28)
                    : Color.gray.opacity(0.14)
            )
            .foregroundColor(
                viewModel.simulatedThreatMode == mode
                    ? buttonColor(for: mode)
                    : .primary
            )
            .overlay(
                RoundedRectangle(cornerRadius: 7)
                    .stroke(
                        viewModel.simulatedThreatMode == mode ? buttonColor(for: mode) : Color.clear,
                        lineWidth: 1.5
                    )
            )
            .cornerRadius(7)
        }
        .buttonStyle(.plain)
    }

    private var constellationFilterChips: some View {
        HStack(spacing: 5) {
            FilterToggleChip(title: "GAL", iconName: "globe.europe.africa.fill", isSelected: $viewModel.isGalileoEnabled, color: .cyan)
            FilterToggleChip(title: "GPS", iconName: "location.north.line.fill", isSelected: $viewModel.isGpsEnabled, color: .orange)
            FilterToggleChip(title: "GLO", iconName: "antenna.radiowaves.left.and.right", isSelected: $viewModel.isGlonassEnabled, color: .red)
            FilterToggleChip(title: "BDS", iconName: "star.fill", isSelected: $viewModel.isBeidouEnabled, color: .green)
        }
    }

    private func buttonColor(for mode: SimulatedThreatMode) -> Color {
        switch mode {
        case .nominal: return .green
        case .jamming: return .red
        case .spoofing: return .orange
        case .meaconing: return .yellow
        case .osnmaFailure: return .pink
        }
    }

    // MARK: - Compact Skyplot & C/N0 SNR Bar Chart for Real-Time Attack Visualization

    private var threatSkyplotCard: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Image(systemName: "safari.fill")
                    .foregroundColor(.cyan)
                Text("Spatial Geometry Skyplot")
                    .font(.tCaption)
                    .fontWeight(.bold)
                    .foregroundColor(.secondary)
                Spacer()
                Text("\(viewModel.displayedSatellites.filter { $0.usedInFix }.count)/\(viewModel.displayedSatellites.count) Used")
                    .font(.scaled(size: 9, weight: .bold))
                    .foregroundColor(viewModel.simulatedThreatMode == .jamming ? .red : .cyan)
            }

            SkyPlotView(satellites: viewModel.displayedSatellites, height: 170)
                .padding(2)
        }
        .padding(10)
        .cardSurface(12)
    }

    private var threatSnrBarChartCard: some View {
        let avgCno = viewModel.displayedSatellites.isEmpty
            ? 0
            : viewModel.displayedSatellites.map { $0.cno }.reduce(0, +) / viewModel.displayedSatellites.count

        return VStack(alignment: .leading, spacing: 6) {
            HStack {
                Image(systemName: "chart.bar.xaxis")
                    .foregroundColor(threatLevelColor)
                Text("Satellite C/N0 Spectrum Profile (Avg: \(avgCno) dB-Hz)")
                    .font(.tCaption)
                    .fontWeight(.bold)
                    .foregroundColor(.secondary)
                Spacer()
                Text(snrProfileHint)
                    .font(.scaled(size: 9, weight: .bold))
                    .foregroundColor(threatLevelColor)
            }

            if viewModel.displayedSatellites.isEmpty {
                VStack(spacing: 8) {
                    Image(systemName: "satellite.fill")
                        .font(.tTitle2)
                        .foregroundColor(.secondary)
                        .padding(.top, 28)
                    Text("No active constellations selected.")
                        .font(.tCaption2)
                        .foregroundColor(.secondary)
                    Spacer()
                }
                .frame(maxWidth: .infinity, minHeight: 170)
            } else {
                ScrollView(.horizontal, showsIndicators: true) {
                    HStack(alignment: .bottom, spacing: 9) {
                        ForEach(viewModel.displayedSatellites) { sat in
                            VStack(spacing: 3) {
                                if sat.isDualFrequency {
                                    HStack(spacing: 2) {
                                        Text("\(sat.cno)")
                                            .font(.scaled(size: 7.5, weight: .bold, design: .monospaced))
                                            .foregroundColor(barColor(for: sat))
                                        Text("/")
                                            .font(.scaled(size: 6.5, weight: .light))
                                            .foregroundColor(.secondary)
                                        Text("\(sat.cnoSecondary)")
                                            .font(.scaled(size: 7.5, weight: .bold, design: .monospaced))
                                            .foregroundColor(secondaryBarColor(for: sat))
                                    }

                                    HStack(alignment: .bottom, spacing: 2.5) {
                                        // Primary Carrier Bar
                                        ZStack(alignment: .bottom) {
                                            RoundedRectangle(cornerRadius: 2.5)
                                                .fill(Color.gray.opacity(0.15))
                                                .frame(width: 10, height: 120)

                                            RoundedRectangle(cornerRadius: 2.5)
                                                .fill(barColor(for: sat))
                                                .frame(width: 10, height: CGFloat(min(max(sat.cno, 0), 54)) * 2.2)
                                        }

                                        // Secondary Carrier Bar
                                        ZStack(alignment: .bottom) {
                                            RoundedRectangle(cornerRadius: 2.5)
                                                .fill(Color.gray.opacity(0.15))
                                                .frame(width: 10, height: 120)

                                            RoundedRectangle(cornerRadius: 2.5)
                                                .fill(secondaryBarColor(for: sat))
                                                .frame(width: 10, height: CGFloat(min(max(sat.cnoSecondary, 0), 54)) * 2.2)
                                        }
                                    }
                                } else {
                                    Text("\(sat.cno)")
                                        .font(.scaled(size: 9, weight: .bold, design: .monospaced))
                                        .foregroundColor(barColor(for: sat))

                                    ZStack(alignment: .bottom) {
                                        RoundedRectangle(cornerRadius: 3)
                                            .fill(Color.gray.opacity(0.15))
                                            .frame(width: 19, height: 120)

                                        RoundedRectangle(cornerRadius: 3)
                                            .fill(barColor(for: sat))
                                            .frame(width: 19, height: CGFloat(min(max(sat.cno, 0), 54)) * 2.2)
                                    }
                                }

                                Text(sat.formattedLabel)
                                    .font(.scaled(size: 8, weight: .bold, design: .monospaced))
                                    .padding(.horizontal, 3)
                                    .padding(.vertical, 2)
                                    .background(sat.constellation.color.opacity(0.22))
                                    .foregroundColor(sat.constellation.color)
                                    .cornerRadius(3)

                                Text(sat.bandsLabel)
                                    .font(.scaled(size: 6.5, weight: sat.isDualFrequency ? .heavy : .semibold, design: .monospaced))
                                    .padding(.horizontal, 2.5)
                                    .padding(.vertical, 1)
                                    .background(sat.isDualFrequency ? Color.purple.opacity(0.35) : Color.gray.opacity(0.18))
                                    .foregroundColor(sat.isDualFrequency ? .purple : .secondary)
                                    .cornerRadius(2)
                            }
                        }
                    }
                    .padding(.vertical, 4)
                    .padding(.horizontal, 6)
                }
                .frame(minHeight: 170)
            }
        }
        .padding(10)
        .cardSurface(12)
    }

    private var snrProfileHint: String {
        switch viewModel.simulatedThreatMode {
        case .nominal:
            if viewModel.isPredictedSky { return "ESTIMATED, NOT RECEIVED" }
            return viewModel.isSimulatedTelemetry && !viewModel.isReplayActive ? "SIMULATED" : "REPORTED BY THE RECEIVER"
        case .jamming: return "SIMULATED: SEVERE ATTENUATION (-22 dB SNR DROP)"
        case .spoofing: return "SIMULATED: ANOMALOUS FLAT POWER (51–52 dB-Hz)"
        case .meaconing: return "SIMULATED: MULTIPATH RIPPLE (+420ns REPLAY)"
        case .osnmaFailure: return "SIMULATED: NORMAL RF POWER / INVALID OSNMA TAG"
        }
    }

    private func barColor(for sat: SatelliteInfo) -> Color {
        switch viewModel.simulatedThreatMode {
        case .jamming:
            return sat.cno < 24 ? .red : .orange
        case .spoofing:
            return .orange
        case .meaconing:
            return .yellow
        case .osnmaFailure:
            return sat.constellation == .galileo ? .pink : .green
        case .nominal:
            if sat.cno >= 35 { return .green }
            if sat.cno >= 25 { return .yellow }
            return .red
        }
    }

    private func secondaryBarColor(for sat: SatelliteInfo) -> Color {
        switch viewModel.simulatedThreatMode {
        case .jamming:
            return sat.cnoSecondary < 24 ? .red : .purple
        case .spoofing:
            return .purple
        case .meaconing:
            return .indigo
        case .osnmaFailure:
            return sat.constellation == .galileo ? .pink : .purple
        case .nominal:
            if sat.cnoSecondary >= 35 { return .purple }
            if sat.cnoSecondary >= 25 { return .indigo }
            return .red.opacity(0.8)
        }
    }

    // MARK: - Threat Cards 2 to 6 (texts in `ThreatFinding`)

    private var jammingThreatCard: some View {
        ThreatMetricCard(title: "Jamming & RF Interference", icon: "wifi.exclamationmark", finding: jamming)
    }

    private var spoofingThreatCard: some View {
        ThreatMetricCard(title: "Spoofing", icon: "exclamationmark.triangle.fill", finding: .spoofing(viewModel))
    }

    private var meaconingThreatCard: some View {
        ThreatMetricCard(title: "Meaconing / Replay Delay", icon: "clock.badge.exclamationmark.fill", finding: .meaconing(viewModel))
    }

    private var hasUaSecurityCard: some View {
        ThreatMetricCard(title: "Galileo HAS Integrity", icon: "checkmark.shield.fill", finding: .has)
    }

    private var ewssAndTimingCard: some View {
        ThreatMetricCard(title: "Galileo EWSS & Timing Service", icon: "bell.badge.waveform.fill", finding: .warnings)
    }
}

// MARK: - Assisted OSNMA control card

struct AssistedOsnmaCard: View {
    @ObservedObject var viewModel: GnssViewModel

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Label("Assisted OSNMA (GST Sync & 2s Bitwise Check)", systemImage: "antenna.radiowaves.left.and.right")
                    .font(.tSubheadline.weight(.bold))
                    .foregroundColor(.cyan)
                Spacer()
                Text(viewModel.assistedOsnmaStatusText)
                    .font(.scaled(size: 10, weight: .semibold, design: .monospaced))
                    .foregroundColor(viewModel.isAssistedOsnmaConnected ? .green : .secondary)
            }

            HStack(spacing: 8) {
                TextField("http://192.168.1.10:8095", text: $viewModel.assistedOsnmaUrl)
                    .textFieldStyle(.roundedBorder)
                    .font(.scaled(size: 12, design: .monospaced))
                Button(viewModel.isAssistedOsnmaConnected ? "Disconnect" : "Connect") {
                    if viewModel.isAssistedOsnmaConnected {
                        viewModel.disconnectAssistedOsnma()
                    } else {
                        viewModel.connectAssistedOsnma()
                    }
                }
                .buttonStyle(.borderedProminent)
                .tint(viewModel.isAssistedOsnmaConnected ? .red : .cyan)
            }

            Text(viewModel.assistedGstBanner)
                .font(.scaled(size: 11, design: .monospaced))
                .foregroundColor(viewModel.isTimeSpoofingSuspected ? .red : .cyan)
            Text(viewModel.assistedBitwiseBanner)
                .font(.scaled(size: 11, design: .monospaced))
                .foregroundColor(viewModel.bitwiseMismatchCount > 0 ? .red : .secondary)
        }
        .padding(12)
        .cardSurface(12)
    }
}

// MARK: - Threat card 1: OSNMA authentication

struct OsnmaStatusCard: View {
    @ObservedObject var viewModel: GnssViewModel
    @ObservedObject var telemetryBridge: GnssTelemetryBridge

    var body: some View {
        let received = viewModel.messages.filter { !$0.isSimulated && $0.band == "E1-B" }
        let hasSimulation = viewModel.messages.contains { $0.isSimulated } || telemetryBridge.isSdrEngineRunning
        let annexAPassed = OsnmaEngine.verifyEuspaAnnexATestVector()
        let (statusText, color, sessionDetails): (String, Color, String) = {
            if telemetryBridge.isSdrEngineRunning && viewModel.simulatedThreatMode == .osnmaFailure {
                return ("SIMULATED AUTH FAILURE", .orange, "The selected scenario injects an OSNMA failure.")
            }
            // Live cryptographic verification on this device (DSM-KROOT signed by the local public key)
            let live = viewModel.osnmaLiveSummary
            if !telemetryBridge.isSdrEngineRunning {
                if live.status == .tamperDetected {
                    return ("OSNMA TAG FAILURE", .red, live.detailText)
                }
                if live.status == .authenticated {
                    return ("AUTHENTICATED (LIVE)", .green, live.detailText)
                }
            }
            if viewModel.assistedOsnmaAuthStatus == .tamperDetected || viewModel.bitwiseMismatchCount > 0 {
                return ("BITWISE MISMATCH ALERT", .red, viewModel.lastBitwiseReason ?? "40-bit OSNMA mismatch detected against Assisted OSNMA reference.")
            }
            if viewModel.assistedOsnmaAuthStatus == .authenticated {
                return ("AUTHENTICATED (ASSISTED)", .green, "Galileo OSNMA verified using Assisted OSNMA cryptographic material.")
            }
            if viewModel.assistedOsnmaAuthStatus == .bitwiseVerified {
                return ("BITWISE VERIFIED (2s)", .green, "40-bit OSNMA frames matched Assisted OSNMA reference (\(viewModel.bitwiseMatchedCount) frames).")
            }
            if OsnmaEngine().receptionStatus(inavMessages: received) == .unverified {
                return ("I/NAV RECEIVED - UNVERIFIED", .orange, live.detailText)
            }
            if hasSimulation {
                return ("SIMULATED", .cyan, "The session contains generated navigation messages.")
            }
            return ("NO I/NAV DATA", .gray, "Awaiting Galileo E1-B navigation messages.")
        }()
        let details = "\(sessionDetails) Annex A TESLA/HMAC self-test: \(annexAPassed ? "PASS" : "FAIL")."

        return ThreatMetricCard(
            title: "Galileo OSNMA",
            status: statusText,
            statusColor: color,
            icon: "lock.shield.fill",
            details: details
        )
    }
}

// MARK: - What each threat card may say

/// Result of one threat card. It names only checks that TRISAT makes: a check without data, or one that the app does not
/// have, says so instead of reporting that all is well, and the simulated scenarios always say "simulated".
struct ThreatFinding: Equatable {
    enum Tone { case clear, notChecked, caution, alert, simulated }

    let status: String
    let tone: Tone
    let details: String

    /// Difference between Galileo time and the device clock from which the clocks are said to disagree.
    static let maxClockDifference = 5.0
    /// Mean C/N0 (dB-Hz) of the tracked satellites below which the signals are called weak.
    static let weakSignalCno = 25

    /// Why nothing is measured now, whatever the card: the sky is predicted or the receiver is the simulator.
    private static func withoutSignals(_ vm: GnssViewModel) -> ThreatFinding? {
        if vm.isPredictedSky {
            return ThreatFinding(status: "NOT CHECKED", tone: .notChecked, details: "The sky shown is predicted from the orbits: no signal is being received.")
        }
        if vm.isSimulatedTelemetry && !vm.isReplayActive {
            return ThreatFinding(status: "SIMULATED", tone: .simulated, details: "The data comes from the simulator: no signal is being received.")
        }
        return nil
    }

    private static func clockMismatch(_ vm: GnssViewModel) -> ThreatFinding? {
        guard let difference = vm.gstClockDifferenceSeconds, difference > maxClockDifference else { return nil }
        return ThreatFinding(status: "CLOCK MISMATCH", tone: .caution, details: String(format: "Galileo time differs by %.1f s from the clock of this device. Either this clock is wrong or the signals are old or false.", difference))
    }

    static func jamming(_ vm: GnssViewModel, rf: RtlSdrInterferenceMonitor.Level, rfDetail: String) -> ThreatFinding {
        let monitor = rf == .off ? "" : " RTL-SDR monitor: \(rf.rawValue)" + (rfDetail.isEmpty ? "." : " (\(rfDetail)).")
        if rf == .interference {
            return ThreatFinding(status: "INTERFERENCE DETECTED", tone: .alert, details: "Measured in the radio band by the RTL-SDR." + monitor)
        }
        let levels = vm.displayedSatellites.map(\.cno).filter { $0 > 0 }
        let mean = levels.isEmpty ? 0 : levels.reduce(0, +) / levels.count
        if vm.simulatedThreatMode == .jamming {
            return ThreatFinding(status: "SIMULATED JAMMING", tone: .simulated, details: "Simulation: the signal levels are lowered by 22 dB, to a mean of \(mean) dB-Hz." + monitor)
        }
        if let none = withoutSignals(vm) { return ThreatFinding(status: none.status, tone: none.tone, details: none.details + monitor) }
        if vm.displayedSatellites.isEmpty {
            return ThreatFinding(status: "NOT CHECKED", tone: .notChecked, details: "No satellites received." + monitor)
        }
        let measured = "Mean C/N0 of \(mean) dB-Hz over \(levels.count) satellites with signal, as reported by the receiver."
        if mean < weakSignalCno {
            return ThreatFinding(status: "WEAK SIGNALS", tone: .caution, details: "\(measured) Jamming does this, but so does being indoors or a covered antenna." + monitor)
        }
        return ThreatFinding(status: "NORMAL LEVELS", tone: .clear, details: measured + monitor)
    }

    static func spoofing(_ vm: GnssViewModel) -> ThreatFinding {
        // A failed check of real signals is never hidden by a simulated scenario
        let none = withoutSignals(vm)
        if none == nil, vm.bitwiseMismatchCount > 0 {
            return ThreatFinding(status: "SPOOFING SUSPECTED", tone: .alert, details: "\(vm.bitwiseMismatchCount) OSNMA frame(s) differ from the Assisted OSNMA reference. \(vm.lastBitwiseReason ?? "")")
        }
        let osnma = vm.osnmaLiveSummary
        if none == nil, osnma.failedTags > 0 {
            return ThreatFinding(status: "OSNMA CHECK FAILED", tone: .alert, details: "\(osnma.failedTags) OSNMA tag(s) did not match the navigation data received: do not trust the position.")
        }
        if vm.simulatedThreatMode == .spoofing {
            return ThreatFinding(status: "SIMULATED SPOOFING", tone: .simulated, details: "Simulation: equal signal levels of 51 dB-Hz, satellites drawn towards one direction and an error of \(vm.gstRmsError).")
        }
        if let none { return none }
        if let clock = clockMismatch(vm) { return clock }
        let error = vm.gstRmsError == "--" ? "" : " Range error reported by the receiver (GST): \(vm.gstRmsError)."
        let limits = " Signal levels, Doppler and satellite directions are not compared with the orbits."
        if osnma.status == .authenticated {
            return ThreatFinding(status: "NO SIGN FOUND", tone: .clear, details: "\(osnma.verifiedTags) OSNMA tags verified and none failed. This protects the Galileo navigation data, not the ranges or the other constellations.\(error)\(limits)")
        }
        return ThreatFinding(status: "NOT CHECKED", tone: .notChecked, details: "No satellite is authenticated with OSNMA now, so false signals would not be noticed.\(error)\(limits)")
    }

    static func meaconing(_ vm: GnssViewModel) -> ThreatFinding {
        if vm.simulatedThreatMode == .meaconing {
            return ThreatFinding(status: "SIMULATED MEACONING", tone: .simulated, details: "Simulation: satellites turned by 25 degrees, corrections \(vm.dgpsAge) old and an error of \(vm.gstRmsError).")
        }
        if let none = withoutSignals(vm) { return none }
        if let clock = clockMismatch(vm) { return clock }
        guard let difference = vm.gstClockDifferenceSeconds else {
            return ThreatFinding(status: "NOT CHECKED", tone: .notChecked, details: "No Galileo time received to compare with the clock of this device.")
        }
        return ThreatFinding(status: "NO LARGE DELAY", tone: .clear, details: String(format: "Galileo time and the clock of this device agree within %.1f s. Signals repeated with a delay under %.0f s would not be noticed.", difference, maxClockDifference))
    }

    static let has = ThreatFinding(status: "NOT AVAILABLE", tone: .notChecked, details: "This app does not decode the Galileo High Accuracy Service (E6-B): it applies no HAS corrections and makes no integrity test with them.")
    static let warnings = ThreatFinding(status: "NOT AVAILABLE", tone: .notChecked, details: "This app does not decode the Galileo emergency warnings (EWSS) or the timing service messages, so it cannot warn of them.")

    /// Banner over the cards: the most serious finding.
    static func overall(_ findings: [ThreatFinding]) -> ThreatFinding {
        if let alert = findings.first(where: { $0.tone == .alert }) { return alert }
        if let simulated = findings.first(where: { $0.tone == .simulated }) { return simulated }
        if let caution = findings.first(where: { $0.tone == .caution }) { return caution }
        if findings.contains(where: { $0.tone == .clear }) {
            let unchecked = findings.contains { $0.tone == .notChecked }
            return ThreatFinding(status: unchecked ? "NO ALERTS, NOT ALL CHECKED" : "NO ALERTS", tone: unchecked ? .notChecked : .clear, details: "")
        }
        return ThreatFinding(status: "NOT CHECKED", tone: .notChecked, details: "")
    }
}

extension ThreatFinding.Tone {
    var color: Color {
        switch self {
        case .clear: return .green
        case .notChecked: return .gray
        case .caution: return .orange
        case .alert: return .red
        case .simulated: return .cyan
        }
    }
}

extension ThreatMetricCard {
    init(title: String, icon: String, finding: ThreatFinding) {
        self.init(title: title, status: finding.status, statusColor: finding.tone.color, icon: icon, details: finding.details)
    }
}

// MARK: - Reusable Threat Metric Card View

struct ThreatMetricCard: View {
    let title: String
    let status: String
    let statusColor: Color
    let icon: String
    let details: String
    
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Image(systemName: icon)
                    .foregroundColor(statusColor)
                    .font(.tBody)
                Text(title)
                    .font(.tSubheadline)
                    .fontWeight(.bold)
                Spacer()
                Text(status)
                    .font(.scaled(size: 9, weight: .bold))
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(statusColor.opacity(0.15))
                    .foregroundColor(statusColor)
                    .cornerRadius(6)
            }
            
            Text(details)
                .font(.tCaption)
                .foregroundColor(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(12)
        .cardSurface(12)
    }
}
