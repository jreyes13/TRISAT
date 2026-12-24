#if os(iOS)
import SwiftUI

/// Checks of the signals, OSNMA, and its events. In standby without a receiver. Same as Android `ThreatAnalysisScreen.kt`.
struct SecurityView: View {
    @ObservedObject var viewModel: GnssViewModel
    @ObservedObject var telemetryBridge: GnssTelemetryBridge
    @ObservedObject var rfMonitor: RtlSdrInterferenceMonitor
    @ObservedObject var navigator: AppNavigator
    let now: Date
    @Environment(\.design) private var c

    private var findings: [(title: String, finding: ThreatFinding)] {
        [("Spoofing", .spoofing(viewModel)),
         ("Jamming and RF interference", .jamming(viewModel, rf: rfMonitor.level, rfDetail: rfMonitor.levelDetail)),
         ("Delayed signals (meaconing)", .meaconing(viewModel)),
         ("Galileo HAS integrity", .has),
         ("Galileo emergency warnings", .warnings)]
    }

    var body: some View {
        if viewModel.selectedMode == 0 || !(viewModel.isTelemetryActive || telemetryBridge.isSdrEngineRunning) {
            StandbyPage(title: "Security", icon: "shield.slash.fill", headline: "Nothing to check",
                        text: "Jamming, spoofing and OSNMA are checked on the signals of a receiver. The location of this device comes without them.",
                        viewModel: viewModel, telemetryBridge: telemetryBridge, navigator: navigator) {
                // A scenario left on can always be turned off
                if viewModel.simulatedThreatMode != .nominal { scenario }
                // The RTL-SDR measures the RF band itself, so it is shown without GNSS too
                if rfMonitor.isConnected { RfInterferenceCard(monitor: rfMonitor) }
            }
        } else {
            ScreenPage(title: "Security", action: "Keys", onAction: { navigator.openSettings(.keys) },
                       tabs: ["Summary", "OSNMA", "Events"], tab: $navigator.securityTab) {
                switch navigator.securityTab {
                case 0: summary
                case 1:
                    AdaptivePair {
                        AuthenticationLightsCard(viewModel: viewModel)
                        OsnmaStatusCard(viewModel: viewModel, telemetryBridge: telemetryBridge)
                        if AssistedOsnmaFeature.enabled { AssistedOsnmaCard(viewModel: viewModel) }
                    } second: {
                        AuthenticatedPositionCard(viewModel: viewModel)
                    }
                default: OsnmaLiveEventsCard(viewModel: viewModel)
                }
            }
        }
    }

    private var summary: some View {
        let trust = viewModel.positionTrust(now: now)
        return AdaptivePair {
            overview
            EntryRow(icon: "key.fill", title: "Galileo OSNMA", summary: trust.title.sentenceCased) { navigator.securityTab = 1 }
            if viewModel.isSimulatorData || telemetryBridge.isSdrEngineRunning || viewModel.simulatedThreatMode != .nominal { scenario }
        } second: {
            VStack(spacing: 0) {
                ForEach(findings, id: \.title) { title, finding in
                    ExpandRow(title: title, value: finding.status.sentenceCased, dot: finding.tone.ink(c), hollowDot: finding.tone == .notChecked) { Note(finding.details) }
                }
                ExpandRow(title: "Satellite geometry", value: Double(viewModel.hdopValue).map { String(format: "HDOP %.2f", $0) } ?? "No data") {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack(spacing: 10) {
                            DopMetricTile(label: "HDOP", value: viewModel.hdopValue, sub: "Horizontal")
                            DopMetricTile(label: "VDOP", value: viewModel.vdopValue, sub: "Vertical")
                            DopMetricTile(label: "PDOP", value: viewModel.pdopValue, sub: "3D Position")
                        }
                        Note(viewModel.dopQualityLabel.sentenceCased + ". The lower the value, the better the satellites are spread.")
                    }
                }
            }
            RfInterferenceCard(monitor: rfMonitor)
            EntryRow(icon: SettingsSection.rf.icon, title: "RF interference monitor", summary: "Set up the RTL-SDR") { navigator.openSettings(.rf) }
        }
    }

    /// The most serious result, with one segment per check: the unlit ones had no data.
    private var overview: some View {
        let list = findings.map(\.finding)
        let checked = list.filter { $0.tone != .notChecked && $0.tone != .simulated }.count
        let simulated = viewModel.isSimulatorData || viewModel.simulatedThreatMode != .nominal
        let failure = viewModel.simulatedThreatMode == .osnmaFailure
            ? [ThreatFinding(status: viewModel.simulatedThreatMode.badgeText, tone: .simulated, details: "")] : []
        return HeroCard {
            Kicker(text: simulated ? "Checks · simulated" : viewModel.isReplayActive ? "Checks · replayed log" : "Checks",
                   color: simulated || viewModel.isReplayActive ? c.computed : nil)
            Text(ThreatFinding.overall(list + failure).status.sentenceCased).font(.title2.weight(.bold))
            HStack(spacing: 6) {
                ForEach(list.indices, id: \.self) { i in Capsule().fill(list[i].tone.ink(c)).frame(height: 5) }
            }
            .padding(.vertical, 6)
            .accessibilityHidden(true)
            Note((simulated ? "Simulated data or scenario. " : "\(checked) of \(list.count) checks had data. ")
                 + "This does not say whether the position is authenticated: see OSNMA.")
        }
    }

    private var scenario: some View {
        HeroCard {
            Kicker(text: "Simulated scenario", color: c.computed)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(SimulatedThreatMode.allCases) { mode in
                        let on = mode == viewModel.simulatedThreatMode
                        Button { viewModel.simulatedThreatMode = mode } label: {
                            Label(mode.rawValue, systemImage: mode.iconName).font(.footnote.weight(.bold))
                                .foregroundStyle(on ? c.computed : c.secondaryText)
                                .padding(.horizontal, 12).frame(minHeight: 40)
                                .background(on ? c.computedBg : .clear, in: RoundedRectangle(cornerRadius: 10))
                                .overlay(RoundedRectangle(cornerRadius: 10).stroke(on ? c.computed : c.outlineVariant, lineWidth: 1))
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(on ? .isSelected : [])
                    }
                }
                .padding(1)
            }
            Note(viewModel.simulatedThreatMode.summaryDescription)
        }
    }
}
#endif
