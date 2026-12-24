import SwiftUI

/// App theme chosen by the user. Auto follows the system; Night is red on black, to keep night vision.
/// Same modes and order as Android `ThemeMode.kt`; the theme button in the header cycles them.
enum ThemeMode: String, CaseIterable, Identifiable {
    case auto = "Auto", day = "Day", dark = "Dark", night = "Night", sun = "Sun"
    /// Sun (high contrast) needs the colours of `TrisatColors`, which the Mac windows do not use.
    #if os(macOS)
    static let allCases: [ThemeMode] = [.auto, .day, .dark, .night]
    #else
    static let allCases: [ThemeMode] = [.auto, .day, .dark, .night, .sun]
    #endif
    var id: String { rawValue }
    var next: ThemeMode {
        let all = Self.allCases
        return all[((all.firstIndex(of: self) ?? 0) + 1) % all.count]
    }
    var colorScheme: ColorScheme? {
        switch self {
        case .auto: return nil
        case .day, .sun: return .light
        case .dark, .night: return .dark
        }
    }
    var systemImage: String {
        switch self {
        case .auto: return "circle.lefthalf.filled"
        case .day: return "sun.max.fill"
        case .dark: return "moon.fill"
        case .night: return "moon.stars.fill"
        case .sun: return "sunglasses.fill"
        }
    }
    static let storageKey = "themeMode"
}

/// Red filter for the Night theme: everything is drawn, then multiplied by this colour, so whites become red
/// and blues and greens go dark. Applied once at the root of the window.
struct NightFilter: ViewModifier {
    let active: Bool
    func body(content: Content) -> some View {
        if active {
            content.colorMultiply(Color(red: 1.0, green: 0.32, blue: 0.24))
        } else {
            content
        }
    }
}

/// Colours with a meaning, the same in every screen: green authenticated by OSNMA, blue GNSS or used in the fix,
/// grey tracked but weak, orange caution or phone sensor, purple computed or point of interest, red alert.
enum TrisatPalette {
    static func authenticated(_ s: ColorScheme) -> Color { s == .dark ? Color(red: 0.24, green: 0.86, blue: 0.52) : Color(red: 0.07, green: 0.44, blue: 0.25) }
    static func gnss(_ s: ColorScheme) -> Color { s == .dark ? Color(red: 0.22, green: 0.74, blue: 0.97) : Color(red: 0.04, green: 0.42, blue: 0.61) }
    static func weak(_ s: ColorScheme) -> Color { s == .dark ? Color(red: 0.23, green: 0.29, blue: 0.35) : Color(red: 0.71, green: 0.75, blue: 0.79) }
    static func track(_ s: ColorScheme) -> Color { s == .dark ? Color(red: 0.12, green: 0.17, blue: 0.22) : Color(red: 0.89, green: 0.91, blue: 0.93) }
    static func caution(_ s: ColorScheme) -> Color { s == .dark ? Color(red: 0.98, green: 0.75, blue: 0.14) : Color(red: 0.60, green: 0.29, blue: 0.02) }
    static func computed(_ s: ColorScheme) -> Color { s == .dark ? Color(red: 0.77, green: 0.71, blue: 0.99) : Color(red: 0.36, green: 0.13, blue: 0.71) }
    static func alert(_ s: ColorScheme) -> Color { s == .dark ? Color(red: 0.97, green: 0.44, blue: 0.44) : Color(red: 0.73, green: 0.11, blue: 0.11) }
}

/// Header button that cycles through the themes.
struct ThemeCycleButton: View {
    @AppStorage(ThemeMode.storageKey) private var themeRaw = ThemeMode.auto.rawValue
    var body: some View {
        let mode = ThemeMode(rawValue: themeRaw) ?? .auto
        Button {
            themeRaw = mode.next.rawValue
        } label: {
            Image(systemName: mode.systemImage)
                .font(.title3)
                .frame(width: 36, height: 36)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Theme: \(mode.rawValue). Tap to change")
    }
}

/// Auto-ranging speed scale: 0–30 at first, steps up when the speed passes the top, never steps down while
/// the app runs, so the arc does not jump around. Same steps as Android `SpeedScale`.
enum SpeedScale {
    private static let steps = [30, 50, 100, 150, 200, 300, 400, 600, 800, 1000]
    private static var maxSeenMps = 0.0
    static func maxFor(speedMps: Double?, perMps: Double) -> Int {
        if let s = speedMps, s > maxSeenMps { maxSeenMps = s }
        let top = maxSeenMps * perMps
        return steps.first { Double($0) >= top } ?? steps.last!
    }
}

/// Double ring: the outer arc is the ground speed on the auto-ranging scale, the inner arc has one segment per
/// tracked satellite (green authenticated by OSNMA, blue used in the fix, grey tracked but not used).
/// Speed and signal weigh the same, because the app is often used static. Same design as Android `SpeedSignalRing`.
struct SpeedSignalRing: View {
    enum SatState: Int { case authenticated = 0, used, weak }
    let speedMps: Double?
    let speedUnitLabel: String
    let perMps: Double
    let satellites: [SatelliteInfo]
    let authenticatedSvids: Set<Int>
    let osnmaLabel: String
    let osnmaColor: Color
    let altitudeText: String
    let altitudeUnit: String
    let accuracyText: String
    let accuracyUnit: String
    @Environment(\.colorScheme) private var scheme

    private var sats: [(SatState, Int)] {
        var seen = Set<String>()
        return satellites.filter { seen.insert($0.id).inserted }
            .map { s -> (SatState, Int) in
                if s.isGalileo && authenticatedSvids.contains(s.svid) { return (.authenticated, s.cno) }
                return (s.usedInFix ? .used : .weak, s.cno)
            }
            .sorted { ($0.0.rawValue, -$0.1) < ($1.0.rawValue, -$1.1) }
    }

    var body: some View {
        let maxScale = SpeedScale.maxFor(speedMps: speedMps, perMps: perMps)
        let value = speedMps.map { $0 * perMps }
        let fraction = min(max((value ?? 0) / Double(maxScale), 0), 1)
        let list = sats
        let nAuth = list.filter { $0.0 == .authenticated }.count
        let nUsed = list.filter { $0.0 != .weak }.count
        let used = list.filter { $0.0 != .weak }.map { Double($0.1) }
        let avg: Double? = used.isEmpty ? nil : used.reduce(0, +) / Double(used.count)
        let speedText = value.map { String(format: "%.0f", $0) } ?? "---"

        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            let small = side < 260
            let outerW = side * 0.055
            let innerW = side * 0.038
            let rOuter = side / 2 - outerW / 2 - 2
            let rInner = rOuter - outerW / 2 - innerW / 2 - side * 0.035
            let c = CGPoint(x: geo.size.width / 2, y: geo.size.height / 2)
            ZStack {
                Canvas { ctx, _ in
                    func arc(_ r: CGFloat, _ from: Double, _ sweep: Double) -> Path {
                        var p = Path()
                        p.addArc(center: c, radius: r, startAngle: .degrees(from), endAngle: .degrees(from + sweep), clockwise: false)
                        return p
                    }
                    ctx.stroke(arc(rOuter, 140, 260), with: .color(TrisatPalette.track(scheme)), style: StrokeStyle(lineWidth: outerW, lineCap: .round))
                    if fraction > 0 {
                        ctx.stroke(arc(rOuter, 140, 260 * fraction), with: .color(TrisatPalette.gnss(scheme)), style: StrokeStyle(lineWidth: outerW, lineCap: .round))
                    }
                    if list.isEmpty {
                        ctx.stroke(arc(rInner, 140, 260), with: .color(TrisatPalette.track(scheme)), lineWidth: innerW)
                    } else {
                        let seg = 260.0 / Double(list.count)
                        for (i, s) in list.enumerated() {
                            let color: Color
                            switch s.0 {
                            case .authenticated: color = TrisatPalette.authenticated(scheme)
                            case .used: color = TrisatPalette.gnss(scheme)
                            case .weak: color = TrisatPalette.weak(scheme)
                            }
                            ctx.stroke(arc(rInner, 140 + Double(i) * seg + 1.25, seg - 2.5), with: .color(color), lineWidth: innerW)
                        }
                    }
                }
                VStack(spacing: small ? 4 : 8) {
                    Text(osnmaLabel)
                        .font(.system(size: small ? 9 : 11, weight: .bold))
                        .padding(.horizontal, 8).padding(.vertical, 3)
                        .background(osnmaColor.opacity(0.16), in: RoundedRectangle(cornerRadius: 8))
                        .foregroundColor(osnmaColor)
                        .lineLimit(1)
                    HStack(spacing: 0) {
                        cell("SPEED", speedText, speedUnitLabel, small)
                        cell("ALT MSL", altitudeText, altitudeUnit, small)
                    }
                    HStack(spacing: 0) {
                        cell("SATS", "\(nUsed)", "\(nAuth) auth", small, unitColor: TrisatPalette.authenticated(scheme))
                        cell("ACCURACY", accuracyText, accuracyUnit, small)
                    }
                }
                .frame(width: side * 0.56)
                .position(c)
                Text("0").font(.caption2).foregroundColor(.secondary)
                    .position(x: c.x - side * 0.30, y: c.y + side * 0.40)
                Text("\(maxScale)").font(.caption2).foregroundColor(.secondary)
                    .position(x: c.x + side * 0.30, y: c.y + side * 0.40)
                VStack(spacing: 1) {
                    Text(avg.map { String(format: "SIGNAL · %.0f dB-Hz avg", $0) }
                         ?? (list.isEmpty ? "SIGNAL · no satellites" : "SIGNAL · \(list.count) tracked, none in fix"))
                        .font(.system(size: small ? 9 : 11, weight: .bold)).foregroundColor(.secondary)
                    Text("speed scale 0–\(maxScale) \(speedUnitLabel)").font(.system(size: small ? 8 : 10)).foregroundColor(.secondary)
                }
                .position(x: c.x, y: c.y + side * 0.45)
            }
        }
        .aspectRatio(1, contentMode: .fit)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Speed \(speedText) \(speedUnitLabel) on a 0 to \(maxScale) scale. \(list.count) satellites tracked, \(nUsed) used, \(nAuth) authenticated. \(osnmaLabel).")
    }

    private func cell(_ label: String, _ value: String, _ unit: String, _ small: Bool, unitColor: Color? = nil) -> some View {
        VStack(spacing: 1) {
            Text(label).font(.system(size: small ? 8 : 10, weight: .bold)).foregroundColor(.secondary).lineLimit(1)
            Text(value).font(.system(size: small ? 18 : 24, weight: .bold, design: .monospaced)).lineLimit(1).minimumScaleFactor(0.6)
            Text(unit).font(.system(size: small ? 9 : 11)).foregroundColor(unitColor ?? .secondary).lineLimit(1)
        }
        .frame(maxWidth: .infinity)
    }
}
