#if os(iOS)
import SwiftUI

/// Satellites, bands and Galileo pages of a receiver. In standby with the device location, which has none.
/// Same as Android `SignalMonitorScreen.kt`.
struct SignalView: View {
    @ObservedObject var viewModel: GnssViewModel
    @ObservedObject var telemetryBridge: GnssTelemetryBridge
    @ObservedObject var bluetoothManager: BluetoothManager
    @ObservedObject var navigator: AppNavigator
    /// One filter for the bars, the sky and the position card (nil = all)
    @State private var constellation: GnssConstellation?
    @State private var selected: String?
    @Environment(\.design) private var c

    var body: some View {
        if viewModel.selectedMode == 0 || !(viewModel.isTelemetryActive || telemetryBridge.isSdrEngineRunning) {
            StandbyPage(title: "Signal", icon: "chart.bar.fill", headline: "No receiver connected",
                        text: "The location of this device comes without satellites, C/N0 or Galileo messages. Connect a receiver over Bluetooth, USB or Wi-Fi, or start the simulator.",
                        viewModel: viewModel, telemetryBridge: telemetryBridge, navigator: navigator) { EmptyView() }
        } else {
            ScreenPage(title: "Signal", action: "Source", onAction: { navigator.openSettings(.source) },
                       tabs: ["Satellites", "Bands", "I/NAV"], tab: $navigator.signalTab) {
                switch navigator.signalTab {
                case 0: satellites
                case 1: bands
                default:
                    if let source { Kicker(text: source, color: c.computed) }
                    AdaptivePair {
                        GalileoInavCard(viewModel: viewModel, contentHeight: 420)
                    } second: {
                        NmeaStreamCard(bluetoothManager: bluetoothManager, contentHeight: 420)
                    }
                }
            }
        }
    }

    /// In use first, then Galileo, then the rest.
    private var shown: [SatelliteInfo] {
        let order = GnssConstellation.allCases
        return viewModel.displayedSatellites.filter { constellation == nil || $0.constellation == constellation }
            .sorted { a, b in
                (a.usedInFix ? 0 : 1, order.firstIndex(of: a.constellation)!, a.svid) < (b.usedInFix ? 0 : 1, order.firstIndex(of: b.constellation)!, b.svid)
            }
    }

    /// What the data is, when it is not received now.
    private var source: String? {
        if viewModel.isReplayActive { return "Replayed log" }
        if viewModel.isPredictedSky { return "Predicted sky · C/N0 estimated" }
        if viewModel.isSimulatedTelemetry || viewModel.simulatedThreatMode != .nominal { return "Simulated" }
        return nil
    }

    private var satellites: some View {
        AdaptivePair {
            overview
            FilteredPositionCard(viewModel: viewModel, selected: constellation)
        } second: {
            HeroCard {
                Kicker(text: "Sky" + (source.map { " · \($0)" } ?? ""), color: source == nil ? nil : c.computed)
                SkyDome(satellites: shown, authenticated: viewModel.authenticatedSkySvids, predicted: viewModel.isPredictedSky,
                        selected: selected) { selected = $0 }
                    .frame(maxWidth: 460).frame(maxWidth: .infinity)
                if !viewModel.isPredictedSky { SkyLegend(showAuthenticated: !viewModel.authenticatedSkySvids.isEmpty) }
            }
            ExpandRow(title: "How to read C/N0") {
                Note("The height of a bar is the signal's strength over the noise, in dB-Hz. A satellite can be strong and still not take part in the position. Green: OSNMA authenticated its navigation data, which says nothing about its strength.")
            }
        }
    }

    /// Every satellite as one bar: filled = in use, hollow = tracked only, green = data authenticated by OSNMA.
    private var overview: some View {
        let list = shown
        let predicted = viewModel.isPredictedSky
        let authenticated = viewModel.authenticatedSkySvids
        let levels = list.map(\.cno).filter { $0 > 0 }
        let index = list.firstIndex { $0.id == selected }
        let current = index.map { list[$0] }
        func color(_ s: SatelliteInfo) -> Color { predicted ? c.computed : s.isGalileo && authenticated.contains(s.svid) ? c.authenticated : c.gnss }
        func step(_ by: Int) {
            guard !list.isEmpty else { return }
            selected = list[index.map { ($0 + by + list.count) % list.count } ?? 0].id
        }
        return HeroCard {
            if let source { Kicker(text: source, color: c.computed) }
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 0) {
                    Text(predicted ? "\(list.count)" : "\(list.filter(\.usedInFix).count) / \(list.count)")
                        .font(.largeTitle.weight(.bold)).foregroundStyle(predicted ? c.computed : c.primary)
                    Text(predicted ? "Predicted in view" : "In use / tracked").font(.footnote).foregroundStyle(c.secondaryText)
                }
                Spacer()
                VStack(alignment: .trailing, spacing: 0) {
                    Text(levels.isEmpty ? "--" : String(format: "%.1f dB-Hz", Double(levels.reduce(0, +)) / Double(levels.count))).font(.headline)
                    Text(predicted ? "Estimated C/N0" : "Mean C/N0").font(.footnote).foregroundStyle(c.secondaryText)
                }
                .padding(.top, 10)
            }
            ConstellationFilterBar(satellites: viewModel.displayedSatellites, selected: $constellation)
                .onChange(of: constellation) { selected = nil }
            if list.isEmpty {
                Note(viewModel.displayedSatellites.isEmpty ? "Waiting for satellites from the receiver." : "No satellites of this constellation.")
            } else {
                GeometryReader { geo in
                    Canvas { ctx, size in
                        let slot = size.width / CGFloat(list.count), bar = min(slot * 0.7, 22)
                        for (i, s) in list.enumerated() {
                            let h = size.height * min(max(CGFloat(s.cno) / 55, 0.03), 1)
                            let rect = CGRect(x: slot * CGFloat(i) + (slot - bar) / 2, y: size.height - h, width: bar, height: h)
                            if s.usedInFix && !predicted { ctx.fill(Path(roundedRect: rect, cornerRadius: 3), with: .color(color(s))) }
                            else { ctx.stroke(Path(roundedRect: rect.insetBy(dx: 0.75, dy: 0.75), cornerRadius: 3), with: .color(color(s)), lineWidth: 1.5) }
                            if i == index {
                                ctx.stroke(Path(roundedRect: CGRect(x: slot * CGFloat(i) + 0.75, y: 0.75, width: slot - 1.5, height: size.height - 1.5), cornerRadius: 3), with: .color(c.caution), lineWidth: 1.5)
                            }
                        }
                    }
                    .contentShape(Rectangle())
                    .gesture(SpatialTapGesture().onEnded { tap in
                        let i = Int(tap.location.x / geo.size.width * CGFloat(list.count))
                        if list.indices.contains(i) { selected = list[i].id }
                    })
                }
                .frame(height: 104)
                .accessibilityElement()
                .accessibilityLabel("Signal strength of \(list.count) satellites. Use the buttons below to go through them.")
                HStack {
                    arrow("chevron.left", "Previous satellite") { step(-1) }
                    VStack(spacing: 2) {
                        Text(current.map { "\($0.formattedLabel) · \($0.cno) dB-Hz" } ?? "Tap a satellite").fontWeight(.bold).foregroundStyle(c.primary)
                        Text(state(current, authenticated, predicted)).font(.caption).foregroundStyle(c.secondaryText).multilineTextAlignment(.center)
                    }
                    .frame(maxWidth: .infinity)
                    arrow("chevron.right", "Next satellite") { step(1) }
                }
                if let s = current {
                    InfoRow(label: "Constellation", value: s.constellation.rawValue)
                    InfoRow(label: "Bands", value: s.bandsLabel + (s.cnoSecondary > 0 ? " · \(s.cno) / \(s.cnoSecondary) dB-Hz" : ""))
                    InfoRow(label: "Elevation · azimuth", value: String(format: "%.0f° · %.0f°", s.elevation, s.azimuth))
                }
            }
        }
    }

    private func state(_ s: SatelliteInfo?, _ authenticated: Set<Int>, _ predicted: Bool) -> String {
        guard let s else { return predicted ? "0–55 dB-Hz · estimated, not received" : "0–55 dB-Hz · filled = in use" }
        if predicted { return "Predicted, not received" }
        if s.isGalileo && authenticated.contains(s.svid) { return "Data authenticated by OSNMA" }
        return s.usedInFix ? "In use" : "Tracked, not in use"
    }

    private func arrow(_ icon: String, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon).fontWeight(.bold).foregroundStyle(c.primary).frame(width: 44, height: 44).background(c.primaryContainer, in: Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }

    private var bands: some View {
        let all = viewModel.displayedSatellites
        return AdaptivePair {
            HeroCard {
                Kicker(text: "Constellations" + (source.map { " · \($0)" } ?? ""), color: source == nil ? nil : c.computed)
                ForEach(GnssConstellation.allCases, id: \.self) { g in
                    let list = all.filter { $0.constellation == g }
                    ConstellationStatTile(name: g.rawValue, count: list.count, dualCount: list.filter(\.isDualFrequency).count,
                                          avgCno: viewModel.averageCno(for: g), color: c == .night ? c.primary : g.color) // the red filter hides cyan and green
                }
            }
        } second: {
            HeroCard {
                Kicker(text: "Fix and corrections" + (source.map { " · \($0)" } ?? ""), color: source == nil ? nil : c.computed)
                InfoRow(label: "Fix", value: viewModel.fixTypeDesc)
                InfoRow(label: "Satellites on two bands", value: viewModel.isDualFrequencyActive ? "\(viewModel.numDualFrequencySatellites) of \(all.count)" : "None")
                InfoRow(label: "Correction source", value: viewModel.dgpsStationId)
                InfoRow(label: "Age of the corrections", value: viewModel.dgpsAge)
                InfoRow(label: "Range error (GST)", value: viewModel.gstRmsError)
            }
        }
    }
}

/// Signal and Security without a receiver.
struct StandbyPage<Extra: View>: View {
    let title: String
    let icon: String
    let headline: String
    let text: String
    @ObservedObject var viewModel: GnssViewModel
    @ObservedObject var telemetryBridge: GnssTelemetryBridge
    @ObservedObject var navigator: AppNavigator
    @ViewBuilder let extra: () -> Extra
    @Environment(\.design) private var c

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text(title).font(.title.weight(.bold)).accessibilityAddTraits(.isHeader).frame(minHeight: 44)
                HeroCard {
                    HStack(spacing: 12) {
                        IconTile(icon: icon)
                        VStack(alignment: .leading, spacing: 2) {
                            Kicker(text: "Standby", color: c.secondaryText)
                            Text(headline).font(.title3.weight(.bold))
                        }
                    }
                    Note(text)
                    Button { navigator.openSettings(.source) } label: {
                        Text("Choose a receiver").fontWeight(.bold).foregroundStyle(c.primary)
                            .frame(maxWidth: .infinity, minHeight: 50).background(c.primaryContainer, in: RoundedRectangle(cornerRadius: 14))
                    }
                    .buttonStyle(.plain)
                    Button("Start the simulator") { telemetryBridge.startTrisatSdrEngine() }
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                extra()
            }
            .padding(.horizontal, 16).padding(.bottom, 28)
            .frame(maxWidth: 640)
            .frame(maxWidth: .infinity)
        }
    }
}
#endif
