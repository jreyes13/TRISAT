import Combine
import SwiftUI

// Look and navigation of the iPhone and iPad app: the layout of Android 2.7 (`DesignComponents.kt`, `Theme.kt`,
// `Screen.kt`). The Mac app keeps its own window and never sets `usesDesign`, so the shared cards look there as before.

/// Colours of one theme, the same values as Android `Theme.kt` and `ThemeMode.kt`. The ones with a meaning are the same
/// in every screen: green authenticated by OSNMA, blue GNSS, orange caution, purple computed or simulated, red alert.
struct TrisatColors: Equatable {
    let primary, primaryContainer, background, surface, card, cardHigh, text, secondaryText, outline, outlineVariant: Color
    let authenticated, authenticatedBg, gnss, caution, cautionBg, computed, computedBg, alert, alertBg, track: Color

    static let dark = TrisatColors(
        primary: .hex(0x62DCFF), primaryContainer: .hex(0x163B54), background: .hex(0x041422), surface: .hex(0x0A2035),
        card: .hex(0x10283F), cardHigh: .hex(0x17334C), text: .hex(0xEDF5FB), secondaryText: .hex(0xA9C0D4),
        outline: .hex(0x3C5872), outlineVariant: .hex(0x24405A),
        authenticated: .hex(0x4FE0B0), authenticatedBg: .hex(0x0E3A35), gnss: .hex(0x62DCFF), caution: .hex(0xFFB86B),
        cautionBg: .hex(0x3A2A18), computed: .hex(0xC4B5FD), computedBg: .hex(0x2A2450), alert: .hex(0xFF8A80),
        alertBg: .hex(0x4A1D1C), track: .hex(0x24405A))

    static let day = TrisatColors(
        primary: .hex(0x0756C9), primaryContainer: .hex(0xE1ECFC), background: .hex(0xF1F5FA), surface: .hex(0xFFFFFF),
        card: .hex(0xFFFFFF), cardHigh: .hex(0xEDF3F9), text: .hex(0x10243A), secondaryText: .hex(0x456078),
        outline: .hex(0xA9BBCB), outlineVariant: .hex(0xD3DFEA),
        authenticated: .hex(0x00755F), authenticatedBg: .hex(0xDDF3EC), gnss: .hex(0x0756C9), caution: .hex(0x9A4A06),
        cautionBg: .hex(0xFCEBD6), computed: .hex(0x5B21B6), computedBg: .hex(0xEDE5FB), alert: .hex(0xB91C1C),
        alertBg: .hex(0xFDE3E1), track: .hex(0xD3DFEA))

    /// Red on black. `NightFilter` still covers the whole window, for the map and the system controls.
    static let night = TrisatColors(
        primary: .hex(0xFF8369), primaryContainer: .hex(0x3D1712), background: .hex(0x100403), surface: .hex(0x170807),
        card: .hex(0x220D0B), cardHigh: .hex(0x2E1310), text: .hex(0xFFCEC0), secondaryText: .hex(0xFFAB97),
        outline: .hex(0xAC5649), outlineVariant: .hex(0x5A2921),
        authenticated: .hex(0xC9A24A), authenticatedBg: .hex(0x241A08), gnss: .hex(0xFF8369), caution: .hex(0xFFAD75),
        cautionBg: .hex(0x2A1409), computed: .hex(0xE58AA0), computedBg: .hex(0x2A0F17), alert: .hex(0xFF5A45),
        alertBg: .hex(0x4A120C), track: .hex(0x3A1713))

    /// Direct sun: dark, saturated colours and strong outlines on pure white.
    static let sun = TrisatColors(
        primary: .hex(0x003BA6), primaryContainer: .hex(0xDCE7FF), background: .hex(0xFFFFFF), surface: .hex(0xFFFFFF),
        card: .hex(0xFFFFFF), cardHigh: .hex(0xF0F4F8), text: .hex(0x030B17), secondaryText: .hex(0x192C40),
        outline: .hex(0x476178), outlineVariant: .hex(0x6B8190),
        authenticated: .hex(0x004F38), authenticatedBg: .hex(0xD5EFE5), gnss: .hex(0x003BA6), caution: .hex(0x8D2600),
        cautionBg: .hex(0xFFE9DC), computed: .hex(0x4A148C), computedBg: .hex(0xEDE3FA), alert: .hex(0xA00012),
        alertBg: .hex(0xFFE0DE), track: .hex(0xB7C5D1))

    /// Behind the logo: the tint of the light themes, and the darkest colour of the dark ones, where its blue shows best.
    var logoBackground: Color { self == .day || self == .sun ? primaryContainer : background }

    static func of(_ mode: ThemeMode, system: ColorScheme) -> TrisatColors {
        switch mode {
        case .auto: return system == .dark ? .dark : .day
        case .day: return .day
        case .dark: return .dark
        case .night: return .night
        case .sun: return .sun
        }
    }
}

extension Color {
    static func hex(_ v: UInt32) -> Color {
        Color(red: Double(v >> 16 & 0xFF) / 255, green: Double(v >> 8 & 0xFF) / 255, blue: Double(v & 0xFF) / 255)
    }
}

private struct DesignKey: EnvironmentKey { static let defaultValue = TrisatColors.dark }
private struct UsesDesignKey: EnvironmentKey { static let defaultValue = false }

extension EnvironmentValues {
    var design: TrisatColors {
        get { self[DesignKey.self] }
        set { self[DesignKey.self] = newValue }
    }
    /// True on iPhone and iPad. False in the Mac windows, where the shared cards keep their grey background.
    var usesDesign: Bool {
        get { self[UsesDesignKey.self] }
        set { self[UsesDesignKey.self] = newValue }
    }
}

/// Background of the cards shared with the Mac.
private struct CardSurface: ViewModifier {
    let radius: CGFloat
    let opacity: Double
    @Environment(\.design) private var c
    @Environment(\.usesDesign) private var usesDesign

    @ViewBuilder
    func body(content: Content) -> some View {
        if usesDesign {
            let shape = RoundedRectangle(cornerRadius: max(radius, 18), style: .continuous)
            content
                .background(LinearGradient(colors: [c.card, c.cardHigh], startPoint: .topLeading, endPoint: .bottomTrailing))
                .clipShape(shape)
                .overlay(shape.stroke(c.outlineVariant, lineWidth: 1))
        } else {
            content.background(Color.gray.opacity(opacity)).cornerRadius(radius)
        }
    }
}

extension View {
    func cardSurface(_ radius: CGFloat, opacity: Double = 0.08) -> some View { modifier(CardSurface(radius: radius, opacity: opacity)) }
}

// MARK: - Where the user is

enum AppScreen: Int, CaseIterable, Identifiable {
    case home, navigate, signal, security, log
    var id: Int { rawValue }
    var title: String {
        switch self {
        case .home: return "Home"
        case .navigate: return "Navigate"
        case .signal: return "Signal"
        case .security: return "Security"
        case .log: return "Log"
        }
    }
    var icon: String {
        switch self {
        case .home: return "house.fill"
        case .navigate: return "location.north.fill"
        case .signal: return "chart.bar.fill"
        case .security: return "checkmark.shield.fill"
        case .log: return "doc.text.fill"
        }
    }
}

enum SettingsSection: String, CaseIterable, Identifiable {
    case appearance, source, keys, rf, about
    var id: String { rawValue }
    var title: String {
        switch self {
        case .appearance: return "Appearance and units"
        case .source: return "Position source"
        case .keys: return "Galileo OSNMA keys"
        case .rf: return "RF interference monitor"
        case .about: return "About TRISAT"
        }
    }
    var summary: String {
        switch self {
        case .appearance: return "Theme, speed and altitude"
        case .source: return "This device, Bluetooth, USB or Wi-Fi receiver, simulator"
        case .keys: return "Public key, Merkle tree and weak signals"
        case .rf: return "RTL-SDR over rtl_tcp"
        case .about: return "Version"
        }
    }
    var icon: String {
        switch self {
        case .appearance: return "paintpalette.fill"
        case .source: return "antenna.radiowaves.left.and.right"
        case .keys: return "key.fill"
        case .rf: return "waveform"
        case .about: return "info.circle.fill"
        }
    }
}

/// The open screen, the open tab of each screen, and what is shown over them.
final class AppNavigator: ObservableObject {
    enum Sheet: String, Identifiable {
        case settings, search
        var id: String { rawValue }
    }

    @Published var screen: AppScreen = .home
    @Published var navigateTab = 0
    @Published var signalTab = 0
    @Published var securityTab = 0
    @Published var logTab = 0
    @Published var sheet: Sheet?
    @Published var settingsPath: [SettingsSection] = []

    func open(_ screen: AppScreen, tab: Int? = nil) {
        if let tab {
            switch screen {
            case .home: break
            case .navigate: navigateTab = tab
            case .signal: signalTab = tab
            case .security: securityTab = tab
            case .log: logTab = tab
            }
        }
        sheet = nil
        self.screen = screen
    }

    func openSettings(_ section: SettingsSection? = nil) {
        settingsPath = section.map { [$0] } ?? []
        sheet = .settings
    }
}

/// One entry of the function search.
struct AppFunction: Identifiable {
    let title: String
    let summary: String
    let icon: String
    let open: (AppNavigator) -> Void
    var id: String { title }

    private static func screen(_ title: String, _ place: String, _ s: AppScreen, _ tab: Int? = nil) -> AppFunction {
        AppFunction(title: title, summary: place, icon: s.icon) { $0.open(s, tab: tab) }
    }

    static let all: [AppFunction] = [
        screen("Map and position", "Home", .home),
        screen("Compass, tilt and speed", "Navigate · Instruments", .navigate, 0),
        screen("Go to a point of interest", "Navigate · Routes", .navigate, 1),
        screen("Record a GPX route", "Navigate · Routes", .navigate, 1),
        screen("Coordinates and accuracy", "Navigate · Position", .navigate, 2),
        screen("Satellites, C/N0 and sky view", "Signal · Satellites", .signal, 0),
        screen("Frequency bands and constellations", "Signal · Bands", .signal, 1),
        screen("Galileo I/NAV pages and NMEA", "Signal · I/NAV", .signal, 2),
        screen("Spoofing, jamming, clock and geometry (DOP)", "Security · Summary", .security, 0),
        screen("OSNMA authentication and authenticated position", "Security · OSNMA", .security, 1),
        screen("OSNMA events", "Security · Events", .security, 2),
        screen("Share a session log", "Log · Session", .log, 0),
        screen("Replay a session log", "Log · Replay", .log, 1),
        AppFunction(title: "Predicted sky and orbits (TLE)", summary: "Settings · Position source", icon: "globe") { $0.openSettings(.source) },
        AppFunction(title: "Simulator", summary: "Settings · Position source", icon: "play.circle") { $0.openSettings(.source) },
    ] + SettingsSection.allCases.map { s in
        AppFunction(title: s.title, summary: "Settings · \(s.summary)", icon: s.icon) { $0.openSettings(s) }
    }

    /// Every word must appear, in any order.
    static func matching(_ query: String) -> [AppFunction] {
        let words = query.lowercased().split(separator: " ")
        return all.filter { f in words.allSatisfy { "\(f.title) \(f.summary)".lowercased().contains($0) } }
    }
}

// MARK: - What Home and the header may say

/// State of the position in words. Only `PositionTrust` can make it green.
struct HomeStatus: Equatable {
    enum Tone { case neutral, gnss, authenticated, caution, alert, computed }
    static let maxAge: TimeInterval = 10
    /// iOS renews the location of a device that does not move much less often than a receiver does.
    static let maxDeviceAge: TimeInterval = 60

    static func maxAge(mode: Int) -> TimeInterval { mode == 0 ? maxDeviceAge : maxAge }

    let title: String
    let detail: String
    let tone: Tone
    /// Short text of the header.
    let badge: String

    static func make(trust: PositionTrust, fix: NavFix?, mode: Int, simulated: Bool, replay: Bool, now: Date) -> HomeStatus {
        let prefix = replay ? "REPLAY\n" : ""
        if simulated {
            let current = fix.map { now.timeIntervalSince($0.time) <= maxAge } ?? false
            return HomeStatus(title: "Simulated data", detail: current ? "Simulated position" : "No position", tone: .computed, badge: "SIMULATED")
        }
        if trust.level == .alert {
            return HomeStatus(title: "Do not trust the position", detail: "OSNMA check failed", tone: .alert, badge: prefix + "FAILED")
        }
        if trust.level == .authenticated {
            return HomeStatus(title: "Position confirmed by OSNMA", detail: "Galileo navigation data authenticated", tone: .authenticated, badge: prefix + "AUTH FIX")
        }
        guard let fix else {
            return HomeStatus(title: "No position", detail: mode == 0 ? "Waiting for the location of this device" : "Waiting for the receiver",
                              tone: replay ? .computed : .neutral, badge: replay ? "REPLAY" : "NO FIX")
        }
        let age = now.timeIntervalSince(fix.time)
        if age > maxAge(mode: mode) {
            return HomeStatus(title: "Position lost", detail: "Last one \(Int(age)) s ago", tone: .caution, badge: replay ? "REPLAY" : "NO FIX")
        }
        let detail = mode == 0 ? "From this device" + (age > maxAge ? " \(Int(age)) s ago" : "") + " · not authenticated" : trust.level == .caution ? "OSNMA: caution" : "Not authenticated"
        return HomeStatus(title: "Position available", detail: detail, tone: replay ? .computed : .gnss,
                          badge: replay ? "REPLAY" : mode == 0 ? "DEVICE" : "FIX")
    }
}

extension HomeStatus.Tone {
    func ink(_ c: TrisatColors) -> Color {
        switch self {
        case .neutral: return c.secondaryText
        case .gnss: return c.gnss
        case .authenticated: return c.authenticated
        case .caution: return c.caution
        case .alert: return c.alert
        case .computed: return c.computed
        }
    }
    func background(_ c: TrisatColors) -> Color {
        switch self {
        case .neutral, .gnss: return c.primaryContainer
        case .authenticated: return c.authenticatedBg
        case .caution: return c.cautionBg
        case .alert: return c.alertBg
        case .computed: return c.computedBg
        }
    }
}

extension GnssViewModel {
    /// Generated by the simulator, not received or replayed.
    var isSimulatorData: Bool { isSimulatedTelemetry && !isReplayActive }

    /// The position while it is recent enough to be shown as the current one.
    func currentFix(now: Date) -> NavFix? {
        navFix.flatMap { now.timeIntervalSince($0.time) <= HomeStatus.maxAge(mode: selectedMode) ? $0 : nil }
    }

    /// A speed ages faster than a position: never one of more than 10 s.
    func currentSpeed(now: Date) -> Double? {
        navFix.flatMap { now.timeIntervalSince($0.time) <= HomeStatus.maxAge ? $0.speedMps : nil }
    }

    func homeStatus(now: Date) -> HomeStatus {
        HomeStatus.make(trust: positionTrust(now: now), fix: navFix, mode: selectedMode, simulated: isSimulatorData, replay: isReplayActive, now: now)
    }

    /// Galileo satellites that may be drawn green: never simulated ones, nor live ones because of a replayed log.
    var authenticatedSkySvids: Set<Int> {
        isSimulatedTelemetry || isReplayActive || isPredictedSky ? [] : Set(osnmaLiveSummary.usableSvids)
    }
}

extension ThreatFinding.Tone {
    func ink(_ c: TrisatColors) -> Color {
        switch self {
        case .clear: return c.authenticated
        case .notChecked: return c.outline
        case .caution: return c.caution
        case .alert: return c.alert
        case .simulated: return c.computed
        }
    }
}

extension String {
    /// "NO SIGN FOUND" -> "No sign found", keeping the acronyms.
    var sentenceCased: String {
        split(separator: " ").enumerated().map { i, word in
            if ["OSNMA", "RF", "GNSS", "NMEA"].contains(word) { return String(word) }
            return i == 0 ? word.prefix(1).uppercased() + word.dropFirst().lowercased() : word.lowercased()
        }.joined(separator: " ")
    }
}
