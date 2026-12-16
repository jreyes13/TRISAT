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
                if fix.pdop > maxPdop {
                    return PositionTrust(level: .caution, title: "\(authenticatedTitle) · WEAK GEOMETRY", detail: detail)
                }
                return PositionTrust(level: .authenticated, title: authenticatedTitle, detail: detail)
            }
        }
        let count = summary.authenticatedSvids.count
        let reason: String
        if !summary.hasTrustedPublicKey {
            reason = "Load the EUSPA keys in Settings"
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

/// Strip above every tab: is the position authenticated right now, and if not, why.
struct PositionTrustBanner: View {
    @ObservedObject var viewModel: GnssViewModel

    private var unavailableReason: String? {
        if viewModel.selectedMode == 0 { return "Device location: OSNMA needs an external receiver" }
        if viewModel.isSimulatedTelemetry { return "Simulated data is never authenticated" }
        return nil
    }

    private func style(_ level: PositionTrust.Level) -> (background: Color, foreground: Color, icon: String) {
        switch level {
        case .authenticated: return (Color(red: 0, green: 0.78, blue: 0.33), .black, "checkmark.shield.fill")
        case .caution: return (.orange, .black, "exclamationmark.shield.fill")
        case .alert: return (Color(red: 0.8, green: 0, blue: 0.1), .white, "xmark.shield.fill")
        case .notAuthenticated: return (Color.gray.opacity(0.25), .primary, "lock.open.fill")
        }
    }

    var body: some View {
        // Re-evaluated every second so an old fix never stays green
        TimelineView(.periodic(from: .now, by: 1)) { _ in
            let trust = PositionTrust.evaluate(summary: viewModel.osnmaLiveSummary, fix: viewModel.authenticatedFix,
                                               hadFix: viewModel.firstAuthenticatedFixAt != nil,
                                               pvtStatusText: viewModel.authPvtStatusText,
                                               unavailableReason: unavailableReason)
            let look = style(trust.level)
            HStack(spacing: 10) {
                Image(systemName: look.icon)
                    .font(.tSubheadline)
                VStack(alignment: .leading, spacing: 1) {
                    Text(trust.title)
                        .font(.tSubheadline)
                        .fontWeight(.heavy)
                    Text(trust.detail)
                        .font(.tCaption2)
                        .lineLimit(2)
                }
                Spacer(minLength: 0)
            }
            .foregroundColor(look.foreground)
            .padding(.horizontal, 16)
            .padding(.vertical, 6)
            .background(look.background)
            .accessibilityElement(children: .combine)
        }
    }
}
