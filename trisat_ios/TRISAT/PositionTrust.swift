import SwiftUI

/// Answers one question on every screen: is there an OSNMA-authenticated position right now?
/// Independent of the threat score, which rates signals and navigation data, not the position.
/// Same rule and texts on Android (`PositionTrust.kt`) and Windows/Linux (`PositionTrust.cs`).
///
/// "Authenticated" means computed only from OSNMA-authenticated navigation data: pseudoranges are never
/// cryptographically protected.
struct PositionTrust: Equatable {
    enum Level { case notAuthenticated, authenticated, caution, alert }

    static let maxAge: TimeInterval = 10
    static let minSatellites = 4
    static let maxPdop = 10.0
    private static let notAuthenticatedTitle = "POSITION NOT AUTHENTICATED"
    private static let authenticatedTitle = "OSNMA-AUTHENTICATED POSITION"
    static let noRedundancy = "No redundancy check (4 satellites)"
    static let crossChecked = "Ranges cross-checked"
    /// Audit F05: one satellite to spare; in the lab sweep a 100 m error in one range passed the test.
    static let limitedCheck = "Limited range check (5 satellites): an error of 100 m can go unnoticed"

    /// What the residual test of a green fix is worth, by the satellites it used.
    static func redundancyText(_ fix: AuthenticatedPositionFix) -> String {
        if fix.consistency == .notTestable { return noRedundancy }
        return fix.usedSvids.count <= minSatellites + 1 ? limitedCheck : crossChecked
    }

    /// True when this fix, while fresh, is green: the first such fix is the session's first authenticated
    /// position. A fix that is computed but amber does not count (audit F12).
    static func isAdmissible(_ fix: AuthenticatedPositionFix) -> Bool {
        fix.consistency != .failed && fix.consistency != .ambiguous && !fix.approximate && fix.pdop <= maxPdop
    }

    /// PDOP for the session log: rounded up to hundredths, so the logged value passes PDOP <= 10 exactly when
    /// the fix did (audit F09). Plain rounding would log 10.004 as 10.00 and let the server call it green.
    static func logPdop(_ pdop: Double) -> String {
        String(format: "%.2f", (pdop * 100).rounded(.up) / 100)
    }

    static func ambiguityText(_ fix: AuthenticatedPositionFix) -> String {
        fix.alternativeSeparationM.map { String(format: "Another set of satellites also fits, %.0f m away", $0) }
            ?? "Too many satellites removed to tell which one was wrong"
    }

    let level: Level
    let title: String
    let detail: String

    /// `unavailableReason`: why this source can never give an authenticated position (simulation, device location).
    static func evaluate(summary: OsnmaLiveSummary, fix: AuthenticatedPositionFix?, hadFix: Bool, pvtStatusText: String,
                         unavailableReason: String?, now: Date = Date()) -> PositionTrust {
        if let unavailableReason {
            return PositionTrust(level: .notAuthenticated, title: notAuthenticatedTitle, detail: unavailableReason)
        }
        if summary.failedTags > 0 {
            return PositionTrust(level: .alert, title: "OSNMA CHECK FAILED",
                                 detail: "\(summary.failedTags) tag(s) did not match the navigation data: do not trust the position")
        }
        if let fix {
            let age = max(0, now.timeIntervalSince(fix.receivedAt))
            if age <= maxAge {
                let offset = fix.horizontalOffsetToReceiverM.map { String(format: " · %.1f m from the receiver position", $0) } ?? ""
                let detail = "\(fix.usedSvids.count) authenticated satellites · \(Int(age)) s ago\(offset)"
                if fix.consistency == .failed {
                    return PositionTrust(level: .caution, title: notAuthenticatedTitle,
                                         detail: "The satellite ranges are not consistent · \(detail)")
                }
                if fix.consistency == .ambiguous {
                    return PositionTrust(level: .caution, title: "\(authenticatedTitle) · AMBIGUOUS",
                                         detail: "\(ambiguityText(fix)) · \(detail)")
                }
                if fix.approximate {
                    return PositionTrust(level: .caution, title: "\(authenticatedTitle) · APPROXIMATE",
                                         detail: "Approximate position, weak signals · \(detail)")
                }
                if !isAdmissible(fix) {
                    return PositionTrust(level: .caution, title: "\(authenticatedTitle) · WEAK GEOMETRY", detail: detail)
                }
                // Green also with four or five satellites, but the detail says how little the ranges were checked
                return PositionTrust(level: .authenticated, title: authenticatedTitle, detail: "\(redundancyText(fix)) · \(detail)")
            }
        }
        let count = summary.usableSvids.count
        let reason: String
        if !summary.hasTrustedPublicKey {
            reason = "Load the public key in Settings"
        } else if !summary.hasVerifiedKroot {
            reason = "Waiting for the signed OSNMA root key"
        } else if count < minSatellites {
            reason = "\(count) of \(minSatellites) satellites authenticated"
        } else {
            reason = "\(count) satellites authenticated, no position: "
                + pvtStatusText.replacingOccurrences(of: "No authenticated fix: ", with: "")
        }
        return hadFix
            ? PositionTrust(level: .caution, title: "POSITION AUTHENTICATION LOST", detail: reason)
            : PositionTrust(level: .notAuthenticated, title: notAuthenticatedTitle, detail: reason)
    }
}

// MARK: - Start lights

/// Formula 1 style start lights, so the user sees that the wait of several minutes is moving. Six lights, as on
/// Android (`AuthenticationLights.kt`):
///  - Key: red without the signed OSNMA root key, orange while it is received, green once it is verified.
///  - Four satellites: red without OSNMA, orange while OSNMA is received, green when authenticated.
///  - Position: red without one, blue when it is not authenticated, orange when it uses some authenticated
///    satellite, green when authenticated. `PositionTrust` alone decides the green one.
struct AuthenticationLights: Equatable {
    enum LightColor { case red, orange, green, blue }

    struct Light: Equatable {
        let label: String
        let color: LightColor
        let description: String
    }

    let key: Light
    let satellites: [Light]
    let position: Light
    let hint: String
    /// Time since the first Galileo page, until the first authenticated position of the session.
    let waitedSeconds: Int?

    var all: [Light] { [key] + satellites + [position] }

    /// Nil when there is nothing to wait for: simulated data, device location, or a failed OSNMA check.
    static func evaluate(viewModel vm: GnssViewModel, trust: PositionTrust, now: Date = Date()) -> AuthenticationLights? {
        if vm.selectedMode == 0 || vm.isSimulatedTelemetry || trust.level == .alert { return nil }
        let summary = vm.osnmaLiveSummary
        let hasSignal = summary.activeOsnmaSatellites > 0
            && (vm.lastOsnmaPageAt.map { now.timeIntervalSince($0) <= OsnmaLiveVerifier.signalTimeout } ?? false)

        let key: Light
        if summary.hasVerifiedKroot {
            key = Light(label: "Key", color: .green, description: "OSNMA key verified")
        } else if summary.hasTrustedPublicKey && hasSignal {
            key = Light(label: "Key \(summary.krootPercent)%", color: .orange,
                        description: "receiving the OSNMA key, \(summary.krootPercent) percent")
        } else {
            key = Light(label: "Key", color: .red, description: "no OSNMA key")
        }

        let hint: String
        if trust.level == .authenticated {
            hint = trust.detail
        } else if !summary.hasTrustedPublicKey {
            hint = "Load the public key in Settings"
        } else if !hasSignal {
            hint = "No Galileo OSNMA signal: go outdoors, with a clear view of the sky"
        } else if !summary.hasVerifiedKroot {
            hint = "Receiving the signed OSNMA root key: \(summary.krootPercent) %"
        } else {
            hint = trust.detail
        }

        let receiverHasFix = vm.lastReceiverFixAt.map { now.timeIntervalSince($0) <= PositionTrust.maxAge } ?? false
        let waited = vm.firstAuthenticatedFixAt == nil
            ? vm.firstOsnmaPageAt.map { max(0, Int(now.timeIntervalSince($0))) }
            : nil
        return AuthenticationLights(
            key: key,
            satellites: satelliteLights(summary, inPosition: vm.authenticatedFix?.usedSvids ?? [], hasSignal: hasSignal),
            position: positionLight(vm, trust, receiverHasFix: receiverHasFix, now: now),
            hint: hint,
            waitedSeconds: waited)
    }

    /// Authenticated satellites first, the ones in the position before the others.
    private static func satelliteLights(_ summary: OsnmaLiveSummary, inPosition: [Int], hasSignal: Bool) -> [Light] {
        // Same set as the authenticated position: a recent tag, or an authenticated ephemeris still valid
        let authenticated = hasSignal ? summary.usableSvids : []
        let recent = Set(summary.authenticatedSvids)
        let receiving = hasSignal ? summary.receivingSvids.filter { !authenticated.contains($0) } : []
        let name = { (svid: Int) in String(format: "E%02d", svid) }
        let lights = authenticated
            .sorted { (inPosition.contains($0) ? 0 : 1, $0) < (inPosition.contains($1) ? 0 : 1, $1) }
            .map { Light(label: name($0), color: .green,
                         description: recent.contains($0) ? "\(name($0)) authenticated"
                             : "\(name($0)) navigation data authenticated earlier, still valid") }
            + receiving.sorted().map { Light(label: name($0), color: .orange, description: "\(name($0)) receiving OSNMA") }
        return (0..<PositionTrust.minSatellites).map { i in
            i < lights.count ? lights[i] : Light(label: "Sat \(i + 1)", color: .red, description: "satellite \(i + 1) without OSNMA")
        }
    }

    private static func positionLight(_ vm: GnssViewModel, _ trust: PositionTrust, receiverHasFix: Bool, now: Date) -> Light {
        let partial = vm.authenticatedFix.map {
            now.timeIntervalSince($0.receivedAt) <= PositionTrust.maxAge && $0.consistency != .failed
        } ?? false
        let authenticated = Set(vm.osnmaLiveSummary.usableSvids)
        if trust.level == .authenticated {
            return Light(label: "Position", color: .green, description: "position authenticated")
        }
        if partial || (receiverHasFix && !vm.receiverGalileoSvidsInFix.isDisjoint(with: authenticated)) {
            return Light(label: "Position", color: .orange, description: "position partly authenticated")
        }
        if receiverHasFix {
            return Light(label: "Position", color: .blue, description: "position not authenticated")
        }
        return Light(label: "Position", color: .red, description: "no position")
    }
}

extension GnssViewModel {
    /// Why this source can never give an authenticated position (device location, simulation).
    var positionTrustUnavailableReason: String? {
        if selectedMode == 0 { return "Device location: OSNMA needs an external receiver" }
        if isSimulatedTelemetry { return "Simulated data is never authenticated" }
        return nil
    }

    func positionTrust(now: Date = Date()) -> PositionTrust {
        PositionTrust.evaluate(summary: osnmaLiveSummary, fix: authenticatedFix,
                               hadFix: firstAuthenticatedFixAt != nil, pvtStatusText: authPvtStatusText,
                               unavailableReason: positionTrustUnavailableReason, now: now)
    }
}

private extension AuthenticationLights.LightColor {
    var color: Color {
        switch self {
        case .red: return Color(red: 0.86, green: 0.15, blue: 0.15)
        case .orange: return .orange
        case .green: return Color(red: 0, green: 0.78, blue: 0.33)
        case .blue: return Color(red: 0.13, green: 0.59, blue: 0.95)
        }
    }
}

/// The start lights and, below them, what is still missing and for how long. Hidden in device-location mode;
/// with simulated data or a failed OSNMA check only the line is shown.
struct AuthenticationLightsCard: View {
    @ObservedObject var viewModel: GnssViewModel
    /// Only the lights and their line, without title or card (Home on iPhone and iPad).
    var plain = false
    @State private var blinkOn = false

    var body: some View {
        if viewModel.selectedMode != 0 {
            // Re-evaluated every second so an old fix never stays green
            TimelineView(.periodic(from: .now, by: 1)) { context in
                // `currentTime` is the log's clock during a replay
                let now = viewModel.isReplayActive ? viewModel.currentTime : context.date
                let trust = viewModel.positionTrust(now: now)
                let lights = AuthenticationLights.evaluate(viewModel: viewModel, trust: trust, now: now)
                VStack(alignment: .leading, spacing: 10) {
                    if !plain {
                        HStack(spacing: 6) {
                            Image(systemName: "shield.lefthalf.filled")
                                .foregroundColor(.cyan)
                            Text("Galileo OSNMA Authentication")
                                .font(.tSubheadline)
                                .fontWeight(.bold)
                        }
                    }
                    if let lights { lamps(lights) }
                    Text(caption(trust, lights))
                        .font(.tCaption2)
                        .foregroundColor(trust.level == .alert ? .red : .secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(plain ? 0 : 12)
                .frame(maxWidth: .infinity, alignment: .leading)
                .modifier(LightsBackground(plain: plain))
            }
            .onAppear {
                withAnimation(.easeInOut(duration: 0.7).repeatForever(autoreverses: true)) { blinkOn = true }
            }
        }
    }

    private func caption(_ trust: PositionTrust, _ lights: AuthenticationLights?) -> String {
        guard let lights else { return trust.level == .alert ? "\(trust.title): \(trust.detail)" : trust.detail }
        let waited = lights.waitedSeconds.map { String(format: " · %d:%02d", $0 / 60, $0 % 60) } ?? ""
        return lights.hint + waited
    }

    private func lamps(_ lights: AuthenticationLights) -> some View {
        HStack(spacing: 0) {
            ForEach(Array(lights.all.enumerated()), id: \.offset) { index, light in
                let blinking = index == 0 && light.color == .orange
                VStack(spacing: 4) {
                    Circle()
                        .fill(light.color.color)
                        .frame(width: 20, height: 20)
                        .opacity(blinking ? (blinkOn ? 1 : 0.25) : 1)
                    Text(light.label)
                        .font(.tCaption2)
                        .lineLimit(1)
                        .fixedSize()
                }
                .frame(maxWidth: .infinity)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(lights.all.map { "\($0.description)" }.joined(separator: ", "))
    }
}

private struct LightsBackground: ViewModifier {
    let plain: Bool
    func body(content: Content) -> some View {
        if plain { content } else { content.cardSurface(12, opacity: 0.1) }
    }
}

/// Small badge: FIX (neutral), AUTH FIX (green) or OSNMA FAILED (red). Green only while `PositionTrust` says the
/// position is authenticated.
struct PositionFixBadge: View {
    @ObservedObject var viewModel: GnssViewModel

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            let now = viewModel.isReplayActive ? viewModel.currentTime : context.date
            let trust = viewModel.positionTrust(now: now)
            let look = style(trust.level, now: now)
            HStack(spacing: 3) {
                if trust.level == .authenticated {
                    Image(systemName: "checkmark.shield.fill")
                        .font(.scaled(size: 9, weight: .bold))
                }
                // A replayed fix is computed again from a log: it is never shown as a live one
                Text(viewModel.isReplayActive ? "REPLAY · \(look.text)" : look.text)
                    .font(.scaled(size: 9.5, weight: .bold))
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(look.color.opacity(0.18))
            .foregroundColor(look.color)
            .cornerRadius(6)
            .accessibilityLabel(trust.title)
        }
    }

    private func style(_ level: PositionTrust.Level, now: Date) -> (text: String, color: Color) {
        switch level {
        case .authenticated: return ("AUTH FIX", Color(red: 0, green: 0.78, blue: 0.33))
        case .alert: return ("OSNMA FAILED", .red)
        case .caution, .notAuthenticated:
            if viewModel.isSimulatedTelemetry { return ("SIMULATED", .secondary) }
            if viewModel.selectedMode == 0 { return ("DEVICE", .secondary) }
            let fix = viewModel.lastReceiverFixAt.map { now.timeIntervalSince($0) <= PositionTrust.maxAge } ?? false
            return (fix ? "FIX" : "NO FIX", .secondary)
        }
    }
}

/// Red strip above every tab, only while an OSNMA check has failed: the one alarm that must never be missed.
struct OsnmaFailureBanner: View {
    @ObservedObject var viewModel: GnssViewModel

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            let trust = viewModel.positionTrust(now: viewModel.isReplayActive ? viewModel.currentTime : context.date)
            if trust.level == .alert {
                HStack(spacing: 10) {
                    Image(systemName: "xmark.shield.fill")
                        .font(.tSubheadline)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(viewModel.isReplayActive ? "REPLAY · \(trust.title)" : trust.title)
                            .font(.tSubheadline)
                            .fontWeight(.heavy)
                        Text(trust.detail)
                            .font(.tCaption2)
                            .lineLimit(2)
                    }
                    Spacer(minLength: 0)
                }
                .foregroundColor(.white)
                .padding(.horizontal, 16)
                .padding(.vertical, 6)
                .background(Color(red: 0.8, green: 0, blue: 0.1))
                .accessibilityElement(children: .combine)
            }
        }
    }
}
