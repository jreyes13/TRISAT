#if os(iOS)
import SwiftUI

/// Instruments, routes and points of interest, and the coordinates. Same as Android `NavigateScreen.kt`, with the
/// coordinates in place of its position history, which this app does not keep.
struct NavigateView: View {
    @ObservedObject var viewModel: GnssViewModel
    @ObservedObject var navigation: NavigationController
    @ObservedObject var navigator: AppNavigator
    @State private var showPois = false
    @State private var showRoutes = false
    @State private var showMaps = false
    @State private var copied = false
    @Environment(\.design) private var c
    @Environment(\.horizontalSizeClass) private var width

    let now: Date
    private var fix: NavFix? { viewModel.currentFix(now: now) }

    var body: some View {
        ScreenPage(title: "Navigate", action: "Units", onAction: { navigator.openSettings(.appearance) },
                   tabs: ["Instruments", "Routes", "Position"], tab: $navigator.navigateTab) {
            switch navigator.navigateTab {
            case 0: instruments
            case 1: routes
            default: position
            }
        }
        .sheet(isPresented: $showPois) { PoiSheet(nav: navigation, fix: fix).modifier(DesignTheme()) }
        .sheet(isPresented: $showRoutes) { RoutesSheet(nav: navigation).modifier(DesignTheme()) }
        .sheet(isPresented: $showMaps) { MapsSheet(nav: navigation, showRoutes: $showRoutes).modifier(DesignTheme()) }
    }

    private var instruments: some View {
        VStack(alignment: .leading, spacing: 14) {
            AdaptivePair {
                if navigation.target != nil {
                    CockpitView(viewModel: viewModel, part: .guidance)
                } else {
                    EntryRow(icon: "mappin.and.ellipse", title: "Choose a destination", summary: "Distance, bearing and guidance to a point") { showPois = true }
                }
                speedCard
            } second: {
                CockpitView(viewModel: viewModel, part: .dials)
            }
            CockpitView(viewModel: viewModel, part: .tiles, tileColumns: width == .regular ? 5 : 2)
        }
    }

    private var speedCard: some View {
        let p = navigation.preferences
        let simulated = viewModel.isSimulatorData
        let altitude = fix?.mslAltitudeM ?? fix?.ellipsoidAltitudeM
        return HeroCard {
            HStack(alignment: .bottom) {
                VStack(alignment: .leading, spacing: 4) {
                    Kicker(text: simulated ? "Speed · simulated" : "Speed", color: simulated ? c.computed : nil)
                    Text((viewModel.currentSpeed(now: now).map { String(format: "%.0f", $0 * p.speedUnit.perMps) } ?? "---") + " \(p.speedUnit.rawValue)")
                        .font(.largeTitle.weight(.bold)).foregroundStyle(c.primary)
                }
                Spacer()
                VStack(alignment: .trailing, spacing: 4) {
                    Text(altitude != nil && fix?.mslAltitudeM == nil ? "Altitude · ellipsoid" : "Altitude · MSL")
                        .font(.footnote).foregroundStyle(c.secondaryText)
                    Text((altitude.map { String(format: "%.0f", $0 * p.altitudeUnit.perMeter) } ?? "---") + " \(p.altitudeUnit.rawValue)")
                        .font(.title3.weight(.bold))
                }
            }
        }
    }

    private var routes: some View {
        AdaptivePair {
            HeroCard {
                let recording = navigation.recording
                Kicker(text: recording == nil ? "GPX route" : "Recording", color: recording == nil ? nil : c.alert)
                Text(recording == nil ? "Record your route" : "Your route is being recorded").font(.title3.weight(.bold))
                if let recording {
                    Text("\(recording.points) points · \(DistanceFormat.format(recording.distanceM, unit: navigation.preferences.speedUnit))")
                        .font(.subheadline.weight(.semibold))
                }
                Note("Kept on this device. Each point says whether an OSNMA-authenticated position confirmed it.")
                Button {
                    recording == nil ? navigation.startRecording() : navigation.stopRecording()
                } label: {
                    Label(recording == nil ? "Record GPX route" : "Stop recording", systemImage: recording == nil ? "record.circle" : "stop.fill")
                        .fontWeight(.bold).foregroundStyle(recording == nil ? c.primary : c.alert)
                        .frame(maxWidth: .infinity, minHeight: 50)
                        .background(recording == nil ? c.primaryContainer : c.alertBg, in: RoundedRectangle(cornerRadius: 14))
                }
                .buttonStyle(.plain)
                if let error = navigation.lastError { Text(error).font(.footnote).foregroundStyle(c.alert) }
            }
        } second: {
            VStack(spacing: 4) {
                EntryRow(icon: "mappin.and.ellipse", title: "Points of interest", summary: "\(navigation.pois.count) saved · add, import, go to") { showPois = true }
                EntryRow(icon: "folder.fill", title: "Saved routes", summary: "Share or delete") { navigation.refreshRoutes(); showRoutes = true }
                EntryRow(icon: "map.fill", title: "Map background", summary: navigation.preferences.mapTiles ? "Map" : "Satellite") { showMaps = true }
                TrailLegend().frame(maxWidth: .infinity, alignment: .leading).padding(.top, 6)
            }
        }
    }

    private var position: some View {
        AdaptivePair {
            HeroCard {
                let simulated = viewModel.isSimulatorData
                Kicker(text: simulated ? "Position · simulated" : "Position", color: simulated ? c.computed : nil)
                if let f = fix {
                    Text(String(format: "%.6f°, %.6f°", f.latitude, f.longitude))
                        .font(.system(.title3, design: .monospaced).weight(.bold)).lineLimit(1).minimumScaleFactor(0.6)
                        .textSelection(.enabled)
                    HStack(spacing: 8) {
                        Button(copied ? "Copied" : "Copy", systemImage: copied ? "checkmark" : "doc.on.doc") {
                            UIPasteboard.general.string = String(format: "%.6f, %.6f", f.latitude, f.longitude)
                            copied = true
                            DispatchQueue.main.asyncAfter(deadline: .now() + 2) { copied = false }
                        }
                        Button("Apple Maps", systemImage: "map") {
                            let at = "\(f.latitude),\(f.longitude)"
                            if let url = URL(string: "https://maps.apple.com/?q=\(at)&ll=\(at)") { UIApplication.shared.open(url) }
                        }
                    }
                    .buttonStyle(.bordered)
                } else {
                    Text("No position").font(.title3.weight(.bold))
                }
                Note("The position of the receiver, not authenticated. The authenticated Galileo position is in Security, OSNMA.")
            }
        } second: {
            HeroCard {
                let unit = navigation.preferences.altitudeUnit
                let length = { (v: Double?, sign: String) in v.map { String(format: "\(sign)%.1f %@", $0 * unit.perMeter, unit.rawValue) } ?? "--" }
                InfoRow(label: "Source", value: fix?.sourceLabel ?? "--")
                InfoRow(label: "Horizontal accuracy", value: length(fix?.horizontalAccuracyM, "±"))
                InfoRow(label: "Vertical accuracy", value: length(fix?.verticalAccuracyM, "±"))
                InfoRow(label: "Altitude, mean sea level", value: length(fix?.mslAltitudeM, ""))
                InfoRow(label: "Altitude, WGS-84 ellipsoid", value: length(fix?.ellipsoidAltitudeM, ""))
                InfoRow(label: "Satellites in the fix", value: fix?.satellitesInFix.map(String.init) ?? "--")
                Note("Accuracy is estimated by the receiver itself, not measured against a known point.")
            }
        }
    }
}
#endif
