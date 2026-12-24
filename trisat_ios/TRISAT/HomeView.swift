#if os(iOS)
import SwiftUI

/// Map first, with a panel that slides over it: state of the position, OSNMA lights, sky and the main values.
/// Fully open, the panel adds the speedometer. Wide screens show both side by side. Same as Android `HomeScreen.kt`.
struct HomeView: View {
    @ObservedObject var viewModel: GnssViewModel
    @ObservedObject var navigation: NavigationController
    @ObservedObject var rfMonitor: RtlSdrInterferenceMonitor
    @ObservedObject var navigator: AppNavigator
    /// 0 closed, 1 half, 2 fully open
    @SceneStorage("homePanel") private var level = 1
    @GestureState private var drag: CGFloat = 0
    @Environment(\.design) private var c

    let now: Date
    private var fix: NavFix? { viewModel.currentFix(now: now) }

    var body: some View {
        let warning = self.warning
        GeometryReader { geo in
            if geo.size.width >= 640 {
                HStack(spacing: 0) {
                    CockpitMap(nav: navigation, fix: fix, heading: nil, fullScreen: true)
                        .overlay(alignment: .top) { warningBar(warning) }
                        .frame(width: geo.size.width * 0.55)
                    ScrollView {
                        panel(full: true).padding(16)
                    }
                    .background(c.surface.ignoresSafeArea())
                }
            } else {
                // Fully open it stops below the warning, which would cover the position title
                let anchors = [96, min(geo.size.height * 0.68, 196 + (geo.size.width - 44) * 0.52), geo.size.height - (warning == nil ? 0 : 56)]
                let height = min(max(anchors[level] - drag, anchors[0]), anchors[2])
                ZStack(alignment: .bottom) {
                    // The map only follows the settled position, so it does not move while the panel does
                    CockpitMap(nav: navigation, fix: fix, heading: nil, fullScreen: true, topInset: warning == nil ? 0 : 52,
                               bottomInset: anchors[min(level, 1)])
                        .overlay(alignment: .top) { warningBar(warning) }
                    VStack(spacing: 0) {
                        handle(anchors)
                        ScrollView { panel(full: level == 2).padding(.horizontal, 16).padding(.bottom, 16) }
                            .scrollBounceBehavior(.basedOnSize)
                    }
                    .frame(height: height)
                    .background {
                        UnevenRoundedRectangle(topLeadingRadius: 28, topTrailingRadius: 28).fill(c.surface)
                            .overlay(UnevenRoundedRectangle(topLeadingRadius: 28, topTrailingRadius: 28).stroke(c.outlineVariant, lineWidth: 1))
                            .shadow(color: .black.opacity(0.25), radius: 10, y: -2)
                            .ignoresSafeArea(edges: .bottom)
                    }
                }
                .animation(.snappy(duration: 0.28), value: level)
            }
        }
        .onAppear { viewModel.start() }
    }

    private func handle(_ anchors: [CGFloat]) -> some View {
        Capsule().fill(c.outline).frame(width: 46, height: 5)
            .frame(maxWidth: .infinity, minHeight: 28)
            .contentShape(Rectangle())
            .onTapGesture { level = level == 2 ? 1 : level + 1 }
            .gesture(DragGesture(minimumDistance: 4, coordinateSpace: .global)
                .updating($drag) { value, state, _ in state = value.translation.height }
                .onEnded { value in
                    let end = anchors[level] - value.predictedEndTranslation.height
                    level = anchors.indices.min { abs(anchors[$0] - end) < abs(anchors[$1] - end) } ?? 1
                })
            .accessibilityElement()
            .accessibilityLabel("Panel")
            .accessibilityValue(["Closed", "Half open", "Fully open"][level])
            .accessibilityAdjustableAction { direction in
                level = direction == .increment ? min(level + 1, 2) : max(level - 1, 0)
            }
    }

    // MARK: - Warning

    /// The most serious finding of Security. A failed OSNMA check has its own red strip above every tab.
    private var warning: ThreatFinding? {
        let findings = [ThreatFinding.spoofing(viewModel), .jamming(viewModel, rf: rfMonitor.level, rfDetail: rfMonitor.levelDetail), .meaconing(viewModel)]
        if viewModel.simulatedThreatMode != .nominal {
            return ThreatFinding(status: viewModel.simulatedThreatMode.badgeText, tone: .simulated, details: "")
        }
        let overall = ThreatFinding.overall(findings)
        switch overall.tone {
        case .alert, .caution: return overall
        case .clear, .notChecked, .simulated: return nil
        }
    }

    @ViewBuilder
    private func warningBar(_ warning: ThreatFinding?) -> some View {
        if let warning {
            let (ink, background) = warning.tone == .alert ? (c.alert, c.alertBg)
                : warning.tone == .simulated ? (c.computed, c.computedBg) : (c.caution, c.cautionBg)
            Button { navigator.open(.security, tab: 0) } label: {
                HStack(spacing: 8) {
                    Image(systemName: "exclamationmark.triangle.fill")
                    Text(warning.status.sentenceCased).fontWeight(.bold).lineLimit(1)
                    Spacer(minLength: 0)
                    Image(systemName: "chevron.right")
                }
                .font(.footnote)
                .foregroundStyle(ink)
                .padding(.horizontal, 14).frame(height: 44)
                .background(background, in: RoundedRectangle(cornerRadius: 14))
                .overlay(RoundedRectangle(cornerRadius: 14).stroke(ink.opacity(0.5), lineWidth: 1))
            }
            .buttonStyle(.plain)
            .padding(.horizontal, 12)
            .accessibilityHint("Opens Security")
        }
    }

    // MARK: - Panel

    private func panel(full: Bool) -> some View {
        let p = navigation.preferences
        let predicted = viewModel.isPredictedSky
        let satellites = viewModel.displayedSatellites
        let altitude = fix?.mslAltitudeM ?? fix?.ellipsoidAltitudeM
        return VStack(alignment: .leading, spacing: 14) {
            positionRow
            if viewModel.selectedMode == 0 { standbyLights } else { AuthenticationLightsCard(viewModel: viewModel, plain: true) }
            HStack(spacing: 12) {
                VStack(spacing: 2) {
                    SkyDome(satellites: satellites, authenticated: viewModel.authenticatedSkySvids, predicted: predicted)
                    // The position may be real while the sky is not: each says what it is
                    if predicted { Kicker(text: "Predicted sky", color: c.computed) }
                }
                .frame(maxWidth: .infinity)
                .contentShape(Rectangle())
                .onTapGesture { openSky() }
                .accessibilityAddTraits(.isButton)
                VStack(spacing: 8) {
                    metric("arrow.up.and.down", altitude != nil && fix?.mslAltitudeM == nil ? "Altitude · ellipsoid" : "Altitude · MSL",
                           altitude.map { String(format: "%.0f", $0 * p.altitudeUnit.perMeter) } ?? "---", p.altitudeUnit.rawValue) {
                        navigation.preferences.altitudeUnit = p.altitudeUnit.next
                    }
                    metric("scope", "Accuracy",
                           fix?.horizontalAccuracyM.map { String(format: "±%.0f", $0 * p.altitudeUnit.perMeter) } ?? "---", p.altitudeUnit.rawValue) {
                        navigator.open(.navigate, tab: 2)
                    }
                    metric("dot.radiowaves.up.forward", predicted ? "Predicted in view" : "In use / visible",
                           predicted ? "\(satellites.count)" : "\(satellites.filter(\.usedInFix).count)/\(satellites.count)", "", action: openSky)
                }
                .frame(maxWidth: .infinity)
            }
            if viewModel.selectedMode == 0 && viewModel.tleDownloader.parsedTles.isEmpty { orbitDownload }
            if full {
                Speedometer(speedMps: viewModel.currentSpeed(now: now), unit: p.speedUnit, trust: viewModel.positionTrust(now: now), simulated: viewModel.isSimulatorData)
                    .frame(width: 210)
                    .contentShape(Rectangle())
                    .onTapGesture { navigation.preferences.speedUnit = p.speedUnit.next }
                    .accessibilityHint("Changes the speed unit")
                    .frame(maxWidth: .infinity)
                Note("Supplementary aid, not certified for navigation. Speed, track and altitude come from the GNSS receiver and are not authenticated; the OSNMA state says whether an authenticated Galileo position confirms it.")
            }
        }
    }

    private func openSky() {
        if viewModel.selectedMode == 0 { navigator.openSettings(.source) } else { navigator.open(.signal, tab: 0) }
    }

    private var positionRow: some View {
        let status = viewModel.homeStatus(now: now)
        return Button { navigator.open(.security, tab: 1) } label: {
            HStack(spacing: 12) {
                IconTile(icon: "location.fill", tint: status.tone.ink(c))
                VStack(alignment: .leading, spacing: 2) {
                    // "Position confirmed by OSNMA" must never lose its last word
                    Text(status.title).font(.headline).foregroundStyle(c.text).lineLimit(2)
                    Text(status.detail).font(.footnote).foregroundStyle(c.secondaryText).lineLimit(2)
                }
                .multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                Image(systemName: "chevron.right").foregroundStyle(c.secondaryText)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityHint("Opens OSNMA")
    }

    /// Device location: there are no Galileo messages, so there is nothing to light.
    private var standbyLights: some View {
        Button { navigator.openSettings(.source) } label: {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 0) {
                    ForEach(["Key", "Sat 1", "Sat 2", "Sat 3", "Sat 4", "Position"], id: \.self) { label in
                        VStack(spacing: 4) {
                            Circle().strokeBorder(c.outline, lineWidth: 1.5).frame(width: 20, height: 20)
                            Text(label).font(.caption2).foregroundStyle(c.secondaryText).lineLimit(1).fixedSize()
                        }
                        .frame(maxWidth: .infinity)
                    }
                }
                Text("OSNMA needs a receiver. Tap to choose one.").font(.caption2).foregroundStyle(c.secondaryText)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("OSNMA in standby: it needs a receiver")
        .accessibilityAddTraits(.isButton)
    }

    private func metric(_ icon: String, _ label: String, _ value: String, _ unit: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 8) {
                Image(systemName: icon).font(.system(size: 17)).foregroundStyle(c.primary).frame(width: 22)
                VStack(alignment: .leading, spacing: 0) {
                    Text(label).font(.caption).foregroundStyle(c.secondaryText).lineLimit(1).minimumScaleFactor(0.75)
                    HStack(alignment: .firstTextBaseline, spacing: 4) {
                        Text(value).font(.title3.weight(.bold)).foregroundStyle(c.text)
                        if !unit.isEmpty { Text(unit).font(.footnote).foregroundStyle(c.secondaryText) }
                    }
                    .lineLimit(1).minimumScaleFactor(0.7)
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 10).padding(.vertical, 7)
            .background(c.card, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(c.outlineVariant, lineWidth: 1))
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
    }

    private var orbitDownload: some View {
        Button {
            Task {
                await viewModel.tleDownloader.fetchAllTleOrbits()
                viewModel.updateSatellites()
            }
        } label: {
            Label("Download the orbits for the predicted sky", systemImage: "arrow.clockwise.icloud").font(.footnote)
        }
        .disabled(viewModel.tleDownloader.isDownloading)
    }
}
#endif
