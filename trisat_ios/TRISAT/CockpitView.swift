import SwiftUI
import MapKit
import UniformTypeIdentifiers

/// Where a cockpit value comes from. Every tile says it, so nothing looks more trustworthy than it is.
enum DataSource {
    case gnss, osnma, phoneSensor, computed, none
    var label: String {
        switch self {
        case .gnss: return "GNSS"
        case .osnma: return "OSNMA"
        case .phoneSensor: return "PHONE SENSOR"
        case .computed: return "COMPUTED"
        case .none: return "NO DATA"
        }
    }
    var color: Color {
        switch self {
        case .gnss: return .cyan
        case .osnma: return Color(red: 0, green: 0.78, blue: 0.33)
        case .phoneSensor: return .orange
        case .computed: return .purple
        case .none: return .gray
        }
    }
}

extension PointTrust {
    var color: Color {
        switch self {
        case .authenticated: return Color(red: 0, green: 0.78, blue: 0.33)
        case .caution: return .orange
        case .alert: return .red
        case .notAuthenticated: return .cyan
        case .simulated: return .gray
        }
    }
}

/// Which part of the cockpit a view shows. Landscape iPad and wide Mac windows lay the parts out as columns.
enum CockpitPart {
    /// Everything, in one card (phone, portrait iPad)
    case all
    /// Status, map, map buttons, recording and go-to
    case map
    /// Speed and signal ring, compass and horizon
    case instruments
    /// The tiles in one row, with the "not certified" note (full width under the columns)
    case tiles
    /// iPhone and iPad, Navigate: guidance to the target
    case guidance
    /// iPhone and iPad, Navigate: compass and horizon
    case dials
}

/// Cockpit dashboard: speed, track, altitude, accuracy, OSNMA state, compass and tilt, map with the GPX route,
/// and go-to guidance to a point of interest. Same layout and rules as Android `CockpitDashboard.kt`.
struct CockpitView: View {
    @ObservedObject var viewModel: GnssViewModel
    @ObservedObject var nav: NavigationController
    @ObservedObject var sensors: OrientationSensors
    /// iPad and Mac: map and ring side by side, then instruments and tiles side by side.
    var wide: Bool = false
    var part: CockpitPart = .all
    var tileColumns = 5

    @State private var showRoutes = false
    @State private var showPois = false
    @State private var showMaps = false
    @Environment(\.colorScheme) private var scheme

    init(viewModel: GnssViewModel, wide: Bool = false, part: CockpitPart = .all, tileColumns: Int = 5) {
        self.tileColumns = tileColumns
        self.viewModel = viewModel
        self.wide = wide
        self.part = part
        self.nav = viewModel.navigation
        self.sensors = viewModel.navigation.sensors
    }

    private var fix: NavFix? {
        guard let f = viewModel.navFix, viewModel.currentTime.timeIntervalSince(f.time) <= 10 else { return nil }
        return f
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if part == .all || part == .map { statusStrip }
            if part == .map {
                CockpitMap(nav: nav, fix: fix, heading: sensors.state.trueHeadingDeg, height: 380)
                mapActions
                if nav.recording != nil { recordBar }
                if nav.target != nil { goTo }
            } else if part == .instruments {
                ringView
                    .frame(maxWidth: 380)
                    .frame(maxWidth: .infinity)
                instrumentsView(dialHeight: 130, compact: true)
            } else if part == .tiles {
                tilesGrid(columns: tileColumns)
            } else if part == .guidance {
                goTo
            } else if part == .dials {
                instruments
            } else if wide {
                // iPad and Mac: map with its buttons beside the ring, then instruments beside the tiles
                HStack(alignment: .top, spacing: 14) {
                    VStack(alignment: .leading, spacing: 10) {
                        CockpitMap(nav: nav, fix: fix, heading: sensors.state.trueHeadingDeg, height: 360)
                        mapActions
                        if nav.recording != nil { recordBar }
                        if nav.target != nil { goTo }
                    }
                    .frame(maxWidth: .infinity)
                    VStack(spacing: 12) {
                        ringView
                            .frame(maxWidth: 420)
                            .frame(maxWidth: .infinity)
                        OsnmaCockpitCard(viewModel: viewModel)
                    }
                    .frame(maxWidth: .infinity)
                }
                HStack(alignment: .top, spacing: 14) {
                    instruments.frame(maxWidth: .infinity)
                    tiles.frame(maxWidth: .infinity)
                }
            } else {
                // Phone: map first, then the speed and signal ring, then compass and horizon (same order as Android)
                CockpitMap(nav: nav, fix: fix, heading: sensors.state.trueHeadingDeg)
                mapActions
                if nav.recording != nil { recordBar }
                if nav.target != nil { goTo }
                ringView
                    .frame(maxWidth: 420)
                    .frame(maxWidth: .infinity)
                OsnmaCockpitCard(viewModel: viewModel)
                instruments
                tiles
            }
            if part == .all || part == .tiles {
            Text("Supplementary aid, not certified for navigation. Speed, track and altitude come from the GNSS receiver and are not authenticated; the OSNMA state says whether an authenticated Galileo position confirms it.")
                .font(.caption2)
                .foregroundColor(.secondary)
            }
        }
        .padding(12)
        .cardSurface(16)
        .onAppear { sensors.acquire() }
        .onDisappear { sensors.release() }
        .sheet(isPresented: $showRoutes) { RoutesSheet(nav: nav) }
        .sheet(isPresented: $showPois) { PoiSheet(nav: nav, fix: fix) }
        .sheet(isPresented: $showMaps) { MapsSheet(nav: nav, showRoutes: $showRoutes) }
    }

    // MARK: - Speed and signal ring

    private var ringView: some View {
        ring
            .contentShape(Rectangle())
            .onTapGesture { nav.preferences.speedUnit = nav.preferences.speedUnit.next }
    }

    private var ring: some View {
        let p = nav.preferences
        let trust = viewModel.positionTrust(now: viewModel.currentTime)
        let simulated = viewModel.isSimulatedTelemetry
        let (label, color): (String, Color) = {
            if simulated { return ("SIMULATED", TrisatPalette.computed(scheme)) }
            switch trust.level {
            case .authenticated: return ("OSNMA · AUTH FIX", TrisatPalette.authenticated(scheme))
            case .caution: return ("OSNMA · CAUTION", TrisatPalette.caution(scheme))
            case .alert: return ("OSNMA · FAILED", TrisatPalette.alert(scheme))
            case .notAuthenticated: return ("NOT AUTHENTICATED", .secondary)
            }
        }()
        // Simulated or replayed data never marks a live satellite as authenticated
        let auth: Set<Int> = (simulated || viewModel.isReplayActive) ? [] : Set(viewModel.osnmaLiveSummary.usableSvids)
        let alt = fix?.mslAltitudeM ?? fix?.ellipsoidAltitudeM
        return SpeedSignalRing(
            speedMps: fix?.speedMps,
            speedUnitLabel: p.speedUnit.rawValue,
            perMps: p.speedUnit.perMps,
            // Mode 0 shows satellites predicted from TLE, not received signals: the ring stays empty
            satellites: viewModel.isTelemetryActive ? viewModel.displayedSatellites : [],
            authenticatedSvids: auth,
            osnmaLabel: label,
            osnmaColor: color,
            altitudeText: alt.map { String(format: "%.0f", $0 * p.altitudeUnit.perMeter) } ?? "---",
            altitudeUnit: p.altitudeUnit.rawValue + (fix?.mslAltitudeM == nil && alt != nil ? " ellipsoid" : ""),
            accuracyText: fix?.horizontalAccuracyM.map { String(format: "±%.0f", $0 * p.altitudeUnit.perMeter) } ?? "---",
            accuracyUnit: p.altitudeUnit.rawValue
        )
    }

    /// The map's three functions: maps (background and offline use), record a GPX route, go to a point of interest.
    private var mapActions: some View {
        HStack(spacing: 8) {
            Button { showMaps = true } label: {
                Label("Maps", systemImage: "square.3.layers.3d").frame(maxWidth: .infinity)
            }
            .buttonStyle(.bordered)
            Button {
                nav.recording == nil ? nav.startRecording() : nav.stopRecording()
            } label: {
                Label(nav.recording == nil ? "Record" : "Stop", systemImage: nav.recording == nil ? "record.circle" : "stop.fill")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .tint(nav.recording == nil ? TrisatPalette.alert(scheme).opacity(0.85) : TrisatPalette.alert(scheme))
            Button { showPois = true } label: {
                Label("Go to POI", systemImage: "location.north.line").frame(maxWidth: .infinity)
            }
            .buttonStyle(.bordered)
        }
        .font(.callout)
        .lineLimit(1)
        .minimumScaleFactor(0.8)
    }

    // MARK: - Status

    private var statusStrip: some View {
        let trust = viewModel.positionTrust(now: viewModel.currentTime)
        let color: Color = {
            switch trust.level {
            case .authenticated: return Color(red: 0, green: 0.78, blue: 0.33)
            case .alert: return .red
            case .caution: return .orange
            case .notAuthenticated: return .secondary
            }
        }()
        return HStack(alignment: .top) {
            VStack(alignment: .leading, spacing: 2) {
                Text(viewModel.isSimulatedTelemetry ? "SIMULATED DATA" : trust.title)
                    .font(.caption.weight(.bold))
                    .foregroundColor(viewModel.isSimulatedTelemetry ? .secondary : color)
                Text(fix.map { f in "\(f.sourceLabel)" + (f.satellitesInFix.map { " · \($0) satellites in fix" } ?? "") } ?? "No position")
                    .font(.caption2)
                    .foregroundColor(.secondary)
            }
            Spacer()
            TimelineView(.periodic(from: .now, by: 1)) { ctx in
                Text(Self.utc.string(from: viewModel.isReplayActive ? viewModel.currentTime : ctx.date) + "Z")
                    .font(.system(.title3, design: .monospaced).weight(.semibold))
            }
        }
    }

    private static let utc: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "HH:mm:ss"
        f.timeZone = TimeZone(identifier: "UTC")
        f.locale = Locale(identifier: "en_US_POSIX")
        return f
    }()

    // MARK: - Tiles

    private var tiles: some View { tilesGrid(columns: 2) }

    private func tilesGrid(columns: Int) -> some View {
        let p = nav.preferences
        let speed = fix?.speedMps
        let moving = NavMath.isMoving(speed)
        let alt = fix?.mslAltitudeM ?? fix?.ellipsoidAltitudeM
        let altDetail: String = {
            guard let f = fix else { return "Tap to change unit" }
            if f.mslAltitudeM != nil { return "Above mean sea level (receiver)" }
            if f.ellipsoidAltitudeM != nil { return "Above the WGS-84 ellipsoid, not MSL" }
            return "No altitude"
        }()
        let vs = nav.verticalSpeedMps
        let pressureAlt = sensors.state.pressureAltitudeM
        return LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: columns), spacing: 8) {
            CockpitTile(label: "TRK · true track",
                        value: moving ? fix?.courseDeg.map { String(format: "%03.0f", $0) } ?? "---" : "---",
                        unit: "°", source: moving && fix?.courseDeg != nil ? .gnss : .none,
                        detail: moving ? "Course over ground" : "Not moving: no track")
            CockpitTile(label: "ALT · GNSS",
                        value: alt.map { String(format: "%.0f", $0 * p.altitudeUnit.perMeter) } ?? "---",
                        unit: p.altitudeUnit.rawValue, source: alt == nil ? .none : .gnss, detail: altDetail) {
                nav.preferences.altitudeUnit = p.altitudeUnit.next
            }
            CockpitTile(label: "VS · vertical",
                        value: vs.map { p.altitudeUnit == .ft ? String(format: "%+.0f", $0 * 196.8504) : String(format: "%+.1f", $0) } ?? "---",
                        unit: p.altitudeUnit == .ft ? "ft/min" : "m/s", source: vs == nil ? .none : .computed,
                        detail: "From the GNSS altitude, 10 s")
            CockpitTile(label: "V-ACC · vertical",
                        value: fix?.verticalAccuracyM.map { String(format: "±%.0f", $0 * p.altitudeUnit.perMeter) } ?? "---",
                        unit: p.altitudeUnit.rawValue, source: fix?.verticalAccuracyM == nil ? .none : .gnss,
                        detail: "Vertical accuracy, estimated by the receiver")
            if let pressureAlt, let hpa = sensors.state.pressureHpa {
                CockpitTile(label: "P-ALT · pressure",
                            value: String(format: "%.0f", pressureAlt * p.altitudeUnit.perMeter),
                            unit: p.altitudeUnit.rawValue, source: .phoneSensor,
                            detail: String(format: "%.1f hPa · std 1013.25, cabin pressure, not QNH", hpa))
            } else {
                CockpitTile(label: "HDG · compass",
                            value: sensors.state.trueHeadingDeg.map { String(format: "%03.0f", $0) } ?? "---",
                            unit: "°T", source: sensors.state.trueHeadingDeg == nil ? .none : .phoneSensor,
                            detail: sensors.state.hasCompass ? "Phone compass" : "No compass on this device")
            }
        }
    }

    // MARK: - Instruments

    private var instruments: some View { instrumentsView(dialHeight: 170) }

    /// Compass and horizon. `compact` (landscape columns) leaves out the explanations; the footer
    /// and the portrait layout keep them.
    private func instrumentsView(dialHeight: CGFloat, compact: Bool = false) -> some View {
        let s = sensors.state
        let p = nav.preferences
        let targetBearing: Double? = {
            guard let t = nav.target, let f = fix else { return nil }
            return NavMath.bearingDeg(f.latitude, f.longitude, t.poi.latitude, t.poi.longitude)
        }()
        let track = NavMath.isMoving(fix?.speedMps) ? fix?.courseDeg : nil
        return HStack(alignment: .top, spacing: 12) {
            VStack(spacing: 6) {
                CompassRose(headingDeg: s.trueHeadingDeg ?? s.magneticHeadingDeg, trackDeg: track, targetBearingDeg: targetBearing)
                    .frame(height: dialHeight)
                Text(s.trueHeadingDeg.map { String(format: "HDG %03.0f°T", $0) } ?? s.magneticHeadingDeg.map { String(format: "HDG %03.0f°M", $0) } ?? "No compass")
                    .font(.system(.subheadline, design: .monospaced).weight(.bold))
                SourceTag(source: s.magneticHeadingDeg == nil ? .none : .phoneSensor)
                if !compact {
                    Text("Deflected in a car or aircraft: when moving, trust the GNSS track (cyan).")
                        .font(.caption2).foregroundColor(.secondary)
                        .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                }
            }
            .frame(maxWidth: .infinity)
            VStack(spacing: 6) {
                let pitch = s.pitchDeg - p.levelPitchDeg
                let roll = s.rollDeg - p.levelRollDeg
                TiltIndicator(pitchDeg: pitch, rollDeg: roll).frame(height: dialHeight)
                Text(s.hasTilt ? String(format: "P %+.0f°  R %+.0f°", pitch, roll) : "No tilt sensor")
                    .font(.system(.subheadline, design: .monospaced).weight(.bold))
                    .lineLimit(1)
                SourceTag(source: s.hasTilt ? .phoneSensor : .none)
                Button("Set level here") {
                    nav.preferences.levelPitchDeg = s.pitchDeg
                    nav.preferences.levelRollDeg = s.rollDeg
                }
                .font(.caption).disabled(!s.hasTilt)
                Text(compact ? "Phone tilt, not attitude" : "Phone tilt, not an attitude indicator: reads level in a coordinated turn.")
                    .font(.caption2).foregroundColor(.orange)
                    .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity)
        }
    }

    // MARK: - Go to

    private var goTo: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let t = nav.target {
                if let f = fix {
                    goToGuidance(t, f)
                } else {
                    Text("Waiting for a position to guide to \(t.poi.name).").font(.callout).foregroundColor(.secondary)
                }
            } else {
                Text("Choose a point of interest to get an arrow, distance, bearing and time to it.")
                    .font(.callout).foregroundColor(.secondary)
            }
            HStack {
                Button { showPois = true } label: { Label("Points of interest (\(nav.pois.count))", systemImage: "mappin.and.ellipse") }
                    .buttonStyle(.bordered)
                if nav.target != nil {
                    Button("Clear target") { nav.setTarget(nil, from: nil) }.buttonStyle(.bordered)
                }
            }
        }
    }

    @ViewBuilder
    private func goToGuidance(_ t: NavigationController.ActiveTarget, _ f: NavFix) -> some View {
        let p = nav.preferences
        let dist = NavMath.distanceM(f.latitude, f.longitude, t.poi.latitude, t.poi.longitude)
        let brg = NavMath.bearingDeg(f.latitude, f.longitude, t.poi.latitude, t.poi.longitude)
        let moving = NavMath.isMoving(f.speedMps)
        let reference: Double? = moving ? f.courseDeg : sensors.state.trueHeadingDeg
        let rel = reference.map { NavMath.relativeDeg(brg, $0) }
        let arrived = dist < 100
        let arrowColor: Color = arrived ? .green : rel.map { abs($0) < 10 ? .green : abs($0) < 45 ? .yellow : .orange } ?? .gray
        let altNow = f.mslAltitudeM
        let dAlt: Double? = { guard let a = t.poi.altitudeM, let b = altNow else { return nil }; return a - b }()
        let xtk: Double? = {
            guard let la = t.legStartLat, let lo = t.legStartLon else { return nil }
            return NavMath.crossTrackM(la, lo, t.poi.latitude, t.poi.longitude, f.latitude, f.longitude)
        }()

        HStack(alignment: .center, spacing: 14) {
            GuidanceArrow(relativeDeg: arrived ? nil : rel, color: arrowColor).frame(width: 120, height: 120)
            VStack(alignment: .leading, spacing: 4) {
                Text(t.poi.name).font(.headline).lineLimit(1)
                Text(arrived ? "ARRIVED · within 100 m"
                     : rel.map { abs($0) < 10 ? "Ahead" : String(format: "Turn %@ %.0f°", $0 < 0 ? "left" : "right", abs($0)) }
                        ?? "Not moving and no compass: follow the bearing")
                    .font(.subheadline.weight(.semibold)).foregroundColor(arrowColor)
                Text(moving ? "Relative to the GNSS track" : "Relative to the phone compass (stopped)")
                    .font(.caption2).foregroundColor(.secondary)
            }
        }
        LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible()), GridItem(.flexible())], spacing: 6) {
            MiniValue(label: "DIST", value: DistanceFormat.format(dist, unit: p.speedUnit))
            MiniValue(label: "BRG", value: String(format: "%03.0f°T", brg))
            MiniValue(label: "ETA", value: DistanceFormat.eta(NavMath.etaSeconds(dist, f.speedMps)))
            MiniValue(label: "XTK", value: xtk.map { String(format: "%@ %@", $0 >= 0 ? "R" : "L", DistanceFormat.format(abs($0), unit: p.speedUnit)) } ?? "--")
            MiniValue(label: "ΔALT", value: dAlt.map { String(format: "%+.0f %@", $0 * p.altitudeUnit.perMeter, p.altitudeUnit.rawValue) } ?? "--")
            MiniValue(label: "ANGLE", value: dAlt.map { String(format: "%+.1f°", NavMath.verticalAngleDeg(dist, $0)) } ?? "--")
            MiniValue(label: "SLANT", value: dAlt.map { DistanceFormat.format(NavMath.slantRangeM(dist, $0), unit: p.speedUnit) } ?? "--")
        }
        if t.poi.altitudeM == nil {
            Text("Add an altitude to the point for the vertical angle and slant distance.")
                .font(.caption2).foregroundColor(.secondary)
        }
    }

    // MARK: - Recording

    private var recordBar: some View {
        HStack {
            Spacer()
            if let r = nav.recording {
                VStack(spacing: 0) {
                    Text("Recording GPX route").font(.caption.weight(.bold)).foregroundColor(TrisatPalette.alert(scheme))
                    Text("\(r.points) points · \(DistanceFormat.format(r.distanceM, unit: nav.preferences.speedUnit))")
                        .font(.caption2).foregroundColor(.secondary)
                }
            }
            Spacer()
        }
    }
}

// MARK: - Building blocks

struct SourceTag: View {
    let source: DataSource
    var body: some View {
        Text(source.label)
            .font(.system(size: 9, weight: .bold))
            .padding(.horizontal, 5).padding(.vertical, 2)
            .background(source.color.opacity(0.18))
            .foregroundColor(source.color)
            .cornerRadius(4)
    }
}

struct CockpitTile: View {
    let label: String
    let value: String
    let unit: String
    let source: DataSource
    var detail: String? = nil
    var onTap: (() -> Void)? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .top) {
                Text(label).font(.caption.weight(.semibold)).foregroundColor(.secondary).lineLimit(1)
                Spacer(minLength: 2)
                SourceTag(source: source)
            }
            HStack(alignment: .firstTextBaseline, spacing: 3) {
                Text(value).font(.system(size: 26, weight: .bold, design: .monospaced)).lineLimit(1).minimumScaleFactor(0.6)
                Text(unit).font(.subheadline).foregroundColor(.secondary)
            }
            if let detail {
                Text(detail).font(.caption2).foregroundColor(.secondary).lineLimit(2)
            }
        }
        .padding(10)
        .frame(maxWidth: .infinity, minHeight: 96, alignment: .topLeading)
        .background(Color.gray.opacity(0.12))
        .cornerRadius(12)
        .contentShape(Rectangle())
        .onTapGesture { onTap?() }
    }
}

private struct MiniValue: View {
    let label: String
    let value: String
    var body: some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(label).font(.system(size: 10, weight: .bold)).foregroundColor(.secondary)
            Text(value).font(.system(.subheadline, design: .monospaced).weight(.bold)).lineLimit(1).minimumScaleFactor(0.7)
        }
        .padding(6)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.gray.opacity(0.12))
        .cornerRadius(8)
    }
}

/// Compass card turning with the heading: lubber line at the top, GNSS track (cyan) and target (green) markers.
struct CompassRose: View {
    let headingDeg: Double?
    let trackDeg: Double?
    let targetBearingDeg: Double?

    var body: some View {
        Canvas { ctx, size in
            let r = min(size.width, size.height) / 2 - 4
            let c = CGPoint(x: size.width / 2, y: size.height / 2)
            let heading = headingDeg ?? 0
            func point(_ bearing: Double, _ radius: CGFloat) -> CGPoint {
                let a = (bearing - heading - 90) * .pi / 180
                return CGPoint(x: c.x + radius * cos(a), y: c.y + radius * sin(a))
            }
            ctx.stroke(Path(ellipseIn: CGRect(x: c.x - r, y: c.y - r, width: 2 * r, height: 2 * r)), with: .color(.gray.opacity(0.5)), lineWidth: 1.5)
            for d in stride(from: 0, to: 360, by: 10) {
                var p = Path()
                p.move(to: point(Double(d), r))
                p.addLine(to: point(Double(d), r - (d % 30 == 0 ? 12 : 6)))
                ctx.stroke(p, with: .color(.primary.opacity(0.7)), lineWidth: d % 30 == 0 ? 2 : 1)
            }
            let labels = [0: "N", 90: "E", 180: "S", 270: "W"]
            for d in stride(from: 0, to: 360, by: 30) {
                let text = labels[d] ?? "\(d / 10)"
                ctx.draw(Text(text).font(.system(size: 13, weight: .bold)).foregroundColor(d == 0 ? .red : .primary),
                         at: point(Double(d), r - 24))
            }
            if let trackDeg {
                var p = Path(); p.move(to: c); p.addLine(to: point(trackDeg, r - 4))
                ctx.stroke(p, with: .color(.cyan), style: StrokeStyle(lineWidth: 3, lineCap: .round))
            }
            if let targetBearingDeg {
                let tp = point(targetBearingDeg, r - 2)
                ctx.fill(Path(ellipseIn: CGRect(x: tp.x - 6, y: tp.y - 6, width: 12, height: 12)), with: .color(.green))
            }
            // Lubber line
            var lub = Path(); lub.move(to: CGPoint(x: c.x, y: c.y - r - 2)); lub.addLine(to: CGPoint(x: c.x, y: c.y - r + 16))
            ctx.stroke(lub, with: .color(.orange), lineWidth: 3)
            var cross = Path()
            cross.move(to: CGPoint(x: c.x - 14, y: c.y)); cross.addLine(to: CGPoint(x: c.x + 14, y: c.y))
            cross.move(to: CGPoint(x: c.x, y: c.y - 10)); cross.addLine(to: CGPoint(x: c.x, y: c.y + 16))
            ctx.stroke(cross, with: .color(.primary), lineWidth: 2)
            if headingDeg == nil {
                ctx.draw(Text("NO COMPASS").font(.caption2.weight(.bold)).foregroundColor(.secondary), at: CGPoint(x: c.x, y: c.y + 32))
            }
        }
    }
}

/// Phone tilt as a horizon ball (sky blue, ground brown). Not an attitude indicator.
struct TiltIndicator: View {
    let pitchDeg: Double
    let rollDeg: Double

    var body: some View {
        Canvas { ctx, size in
            let r = min(size.width, size.height) / 2 - 4
            let c = CGPoint(x: size.width / 2, y: size.height / 2)
            let circle = Path(ellipseIn: CGRect(x: c.x - r, y: c.y - r, width: 2 * r, height: 2 * r))
            var inner = ctx
            inner.clip(to: circle)
            inner.translateBy(x: c.x, y: c.y)
            inner.rotate(by: .degrees(-rollDeg))
            let shift = CGFloat(max(-45, min(45, pitchDeg))) / 45 * r
            inner.fill(Path(CGRect(x: -2 * r, y: -3 * r + shift, width: 4 * r, height: 3 * r)), with: .color(Color(red: 0.2, green: 0.5, blue: 0.85)))
            inner.fill(Path(CGRect(x: -2 * r, y: shift, width: 4 * r, height: 3 * r)), with: .color(Color(red: 0.55, green: 0.36, blue: 0.2)))
            for step in [-20.0, -10.0, 10.0, 20.0] {
                let y = shift - CGFloat(step) / 45 * r
                var l = Path(); l.move(to: CGPoint(x: -r * 0.25, y: y)); l.addLine(to: CGPoint(x: r * 0.25, y: y))
                inner.stroke(l, with: .color(.white.opacity(0.8)), lineWidth: 1)
            }
            var h = Path(); h.move(to: CGPoint(x: -2 * r, y: shift)); h.addLine(to: CGPoint(x: 2 * r, y: shift))
            inner.stroke(h, with: .color(.white), lineWidth: 2)
            ctx.stroke(circle, with: .color(.gray), lineWidth: 2)
            var wings = Path()
            wings.move(to: CGPoint(x: c.x - r * 0.55, y: c.y)); wings.addLine(to: CGPoint(x: c.x - r * 0.15, y: c.y))
            wings.move(to: CGPoint(x: c.x + r * 0.15, y: c.y)); wings.addLine(to: CGPoint(x: c.x + r * 0.55, y: c.y))
            ctx.stroke(wings, with: .color(.orange), style: StrokeStyle(lineWidth: 4, lineCap: .round))
            ctx.fill(Path(ellipseIn: CGRect(x: c.x - 4, y: c.y - 4, width: 8, height: 8)), with: .color(.orange))
        }
    }
}

/// Arrow pointing to the target relative to the direction of travel (nil: no reference, a dot is shown).
struct GuidanceArrow: View {
    let relativeDeg: Double?
    let color: Color

    var body: some View {
        Canvas { ctx, size in
            let c = CGPoint(x: size.width / 2, y: size.height / 2)
            let r = min(size.width, size.height) / 2 - 4
            ctx.stroke(Path(ellipseIn: CGRect(x: c.x - r, y: c.y - r, width: 2 * r, height: 2 * r)), with: .color(color.opacity(0.4)), lineWidth: 2)
            guard let rel = relativeDeg else {
                ctx.fill(Path(ellipseIn: CGRect(x: c.x - 12, y: c.y - 12, width: 24, height: 24)), with: .color(color))
                return
            }
            var a = ctx
            a.translateBy(x: c.x, y: c.y)
            a.rotate(by: .degrees(rel))
            var p = Path()
            p.move(to: CGPoint(x: 0, y: -r * 0.85))
            p.addLine(to: CGPoint(x: r * 0.45, y: r * 0.1))
            p.addLine(to: CGPoint(x: r * 0.15, y: r * 0.1))
            p.addLine(to: CGPoint(x: r * 0.15, y: r * 0.7))
            p.addLine(to: CGPoint(x: -r * 0.15, y: r * 0.7))
            p.addLine(to: CGPoint(x: -r * 0.15, y: r * 0.1))
            p.addLine(to: CGPoint(x: -r * 0.45, y: r * 0.1))
            p.closeSubpath()
            a.fill(p, with: .color(color))
        }
    }
}

// MARK: - Map

struct CockpitMap: View {
    @ObservedObject var nav: NavigationController
    let fix: NavFix?
    let heading: Double?
    var height: CGFloat = 300
    /// Home on iPhone and iPad: the map fills the screen behind the header and the panel, without the legend.
    var fullScreen = false
    var topInset: CGFloat = 0
    var bottomInset: CGFloat = 0
    /// Kept while following, so a new position does not undo the zoom.
    @State private var distance: Double = 3000
    @State private var camera: MapCameraPosition = .automatic
    @State private var follow = true

    /// Consecutive trail points of the same trust, drawn as one coloured line each.
    private var segments: [(id: Int, trust: PointTrust, coords: [CLLocationCoordinate2D])] {
        var out: [(Int, PointTrust, [CLLocationCoordinate2D])] = []
        for p in nav.trail {
            let c = CLLocationCoordinate2D(latitude: p.latitude, longitude: p.longitude)
            if let last = out.last, last.1 == p.trust {
                out[out.count - 1].2.append(c)
            } else {
                out.append((out.count, p.trust, (out.last?.2.last).map { [$0, c] } ?? [c]))
            }
        }
        return out.map { (id: $0.0, trust: $0.1, coords: $0.2) }
    }

    var body: some View {
        Group {
            if fullScreen {
                map.safeAreaPadding(.top, topInset).safeAreaPadding(.bottom, bottomInset).ignoresSafeArea()
                    .overlay(alignment: .topTrailing) { buttons.padding(.top, topInset) }
            } else {
                VStack(alignment: .leading, spacing: 6) {
                    ZStack(alignment: .topTrailing) {
                        map
                        buttons
                    }
                    .frame(height: height)
                    .cornerRadius(12)
                    TrailLegend()
                }
            }
        }
        .onAppear { recenter() }
        .onChange(of: fix?.latitude) { if follow { recenter() } }
        .onChange(of: fix?.longitude) { if follow { recenter() } }
    }

    private var map: some View {
        Map(position: $camera) {
            ForEach(segments, id: \.id) { s in
                MapPolyline(coordinates: s.coords).stroke(s.trust.color, lineWidth: 4)
            }
            ForEach(nav.pois) { poi in
                Marker(poi.name, systemImage: "mappin", coordinate: CLLocationCoordinate2D(latitude: poi.latitude, longitude: poi.longitude))
                    .tint(nav.target?.poi == poi ? .green : .orange)
            }
            if let t = nav.target, let f = fix {
                MapPolyline(coordinates: [CLLocationCoordinate2D(latitude: f.latitude, longitude: f.longitude),
                                          CLLocationCoordinate2D(latitude: t.poi.latitude, longitude: t.poi.longitude)])
                    .stroke(.green, style: StrokeStyle(lineWidth: 2, dash: [6, 6]))
            }
            if let f = fix {
                Annotation("", coordinate: CLLocationCoordinate2D(latitude: f.latitude, longitude: f.longitude)) {
                    ZStack {
                        Circle().fill(Color.orange.opacity(0.25)).frame(width: 30, height: 30)
                        Circle().fill(Color.orange).frame(width: 14, height: 14)
                            .overlay(Circle().stroke(Color.white, lineWidth: 2))
                        if let course = NavMath.isMoving(f.speedMps) ? f.courseDeg : nil {
                            Image(systemName: "location.north.fill").foregroundColor(.cyan)
                                .offset(y: -22).rotationEffect(.degrees(course))
                        }
                    }
                }
            }
        }
        .mapStyle(nav.preferences.mapTiles ? .standard(elevation: .flat) : .hybrid(elevation: .flat))
        // A drag or zoom by the user stops following the position
        .onMapCameraChange(frequency: .onEnd) { context in
            if camera.positionedByUser { follow = false; distance = context.camera.distance }
        }
    }

    private var buttons: some View {
        VStack(spacing: 8) {
            mapButton(follow ? "location.fill" : "location") { follow = true; recenter() }
            mapButton(nav.preferences.mapTiles ? "globe.europe.africa" : "map") { nav.preferences.mapTiles.toggle() }
        }
        .padding(8)
    }

    private func recenter() {
        guard let f = fix else { return }
        withAnimation(.easeInOut(duration: 0.3)) {
            camera = .camera(MapCamera(centerCoordinate: CLLocationCoordinate2D(latitude: f.latitude, longitude: f.longitude),
                                       distance: distance))
        }
    }

    private func mapButton(_ icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon).frame(width: 36, height: 36)
                .background(.thinMaterial, in: Circle())
        }
        .buttonStyle(.plain)
    }

}

/// Colours of the trail on the map.
struct TrailLegend: View {
    var body: some View {
        HStack(spacing: 10) {
            entry(.authenticated, "authenticated")
            entry(.notAuthenticated, "not authenticated")
            entry(.caution, "caution")
            entry(.simulated, "simulated")
        }
        .font(.caption2)
    }

    private func entry(_ t: PointTrust, _ text: String) -> some View {
        HStack(spacing: 3) { Circle().fill(t.color).frame(width: 7, height: 7); Text(text).foregroundColor(.secondary) }
    }
}

// MARK: - Sheets

/// Map background and offline use. Apple Maps keeps recently viewed areas in its own cache; TRISAT cannot
/// download areas on purpose, so the sheet says what works without a connection.
struct MapsSheet: View {
    @ObservedObject var nav: NavigationController
    @Binding var showRoutes: Bool
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                Section("Map") {
                    Picker("Style", selection: $nav.preferences.mapTiles) {
                        Text("Standard").tag(true)
                        Text("Satellite").tag(false)
                    }
                    .pickerStyle(.segmented)
                }
                Section("Without a connection") {
                    Text("Apple Maps keeps the areas you have viewed recently in its cache, and they may show offline. Before a flight or a trip with no coverage, pan over the route at the zoom levels you need. Apps cannot download map areas on purpose with Apple Maps. Without a map, the track, the points of interest and the go-to guidance keep working.")
                        .font(.callout).foregroundColor(.secondary)
                }
                Section("Routes") {
                    Button("Saved routes (GPX): share, import, delete") {
                        dismiss()
                        nav.refreshRoutes()
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { showRoutes = true }
                    }
                }
            }
            .navigationTitle("Maps")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Close") { dismiss() } } }
        }
        #if os(macOS)
        .frame(minWidth: 420, minHeight: 380)
        #endif
    }
}

struct RoutesSheet: View {
    @ObservedObject var nav: NavigationController
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                if nav.routes.isEmpty {
                    Text("No routes yet. Tap Record to save a GPX track, separate from the session log.")
                        .foregroundColor(.secondary)
                }
                ForEach(nav.routes) { r in
                    HStack {
                        VStack(alignment: .leading) {
                            Text(r.name).font(.callout.monospaced())
                            Text(ByteCountFormatter.string(fromByteCount: Int64(r.sizeBytes), countStyle: .file))
                                .font(.caption).foregroundColor(.secondary)
                        }
                        Spacer()
                        ShareLink(item: r.url) { Image(systemName: "square.and.arrow.up") }
                            .disabled(nav.recording?.fileName == r.name)
                    }
                    .swipeActions {
                        if nav.recording?.fileName != r.name {
                            Button("Delete", role: .destructive) { nav.deleteRoute(r) }
                        }
                    }
                }
            }
            .navigationTitle("GPX routes")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        .frame(minWidth: 360, minHeight: 360)
    }
}

struct PoiSheet: View {
    @ObservedObject var nav: NavigationController
    let fix: NavFix?
    @Environment(\.dismiss) private var dismiss
    @State private var adding = false
    @State private var importing = false
    @State private var message: String?

    private var exportUrl: URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("TRISAT_POI.gpx")
        try? Data(nav.poisGpx.utf8).write(to: url, options: .atomic)
        return url
    }

    var body: some View {
        NavigationStack {
            List {
                if let message { Text(message).font(.caption).foregroundColor(.secondary) }
                if nav.pois.isEmpty {
                    Text("No points yet. Add one, or import a GPX file with waypoints or a route.").foregroundColor(.secondary)
                }
                ForEach(nav.pois) { poi in
                    HStack {
                        VStack(alignment: .leading) {
                            Text(poi.name).font(.headline)
                            Text(String(format: "%.5f, %.5f", poi.latitude, poi.longitude) + (poi.altitudeM.map { String(format: " · %.0f m MSL", $0) } ?? ""))
                                .font(.caption.monospaced()).foregroundColor(.secondary)
                        }
                        Spacer()
                        Button(nav.target?.poi == poi ? "Active" : "Go") {
                            nav.setTarget(poi, from: fix)
                            dismiss()
                        }
                        .buttonStyle(.borderedProminent)
                        .tint(nav.target?.poi == poi ? .green : .blue)
                    }
                    .swipeActions { Button("Delete", role: .destructive) { nav.deletePoi(poi) } }
                }
            }
            .navigationTitle("Points of interest")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } }
                ToolbarItemGroup(placement: .primaryAction) {
                    Button { importing = true } label: { Image(systemName: "square.and.arrow.down") }
                    ShareLink(item: exportUrl) { Image(systemName: "square.and.arrow.up") }.disabled(nav.pois.isEmpty)
                    Button { adding = true } label: { Image(systemName: "plus") }
                }
            }
            .sheet(isPresented: $adding) { AddPoiSheet(nav: nav, fix: fix) }
            .fileImporter(isPresented: $importing, allowedContentTypes: [UTType(filenameExtension: "gpx") ?? .xml, .xml]) { result in
                switch result {
                case .success(let url):
                    do { message = "Imported \(try nav.importPois(from: url)) points" }
                    catch { message = "Could not read that GPX file" }
                case .failure: message = "Import cancelled"
                }
            }
        }
        .frame(minWidth: 380, minHeight: 420)
    }
}

struct AddPoiSheet: View {
    @ObservedObject var nav: NavigationController
    let fix: NavFix?
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var lat = ""
    @State private var lon = ""
    @State private var alt = ""

    private var unit: AltitudeUnit { nav.preferences.altitudeUnit }
    private var parsed: (Double, Double)? { parseCoordinates(lat, lon) }

    var body: some View {
        NavigationStack {
            Form {
                TextField("Name", text: $name)
                    .autocorrectionDisabled()
                TextField("Latitude (or \"lat, lon\")", text: $lat)
                TextField("Longitude", text: $lon)
                TextField("Altitude MSL in \(unit.rawValue) (optional)", text: $alt)
                if let f = fix {
                    Button("Use my current position") {
                        lat = String(format: "%.6f", f.latitude)
                        lon = String(format: "%.6f", f.longitude)
                        if let a = f.mslAltitudeM { alt = String(format: "%.0f", a * unit.perMeter) }
                    }
                }
                if !lat.isEmpty && parsed == nil {
                    Text("Latitude −90…90 and longitude −180…180, decimal degrees").font(.caption).foregroundColor(.orange)
                }
            }
            .navigationTitle("New point")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Add") {
                        guard let (la, lo) = parsed else { return }
                        let altM = Double(alt.replacingOccurrences(of: ",", with: ".")).map { $0 / unit.perMeter }
                        let n = name.trimmingCharacters(in: .whitespaces)
                        nav.addPoi(Poi(name: n.isEmpty ? "WPT \(nav.pois.count + 1)" : n, latitude: la, longitude: lo, altitudeM: altM))
                        dismiss()
                    }
                    .disabled(parsed == nil)
                }
            }
        }
        .frame(minWidth: 360, minHeight: 320)
    }
}
