import SwiftUI

/// Constellation chips shared by the skyplot, the C/N0 bars and the position card (nil = all).
struct ConstellationFilterBar: View {
    let satellites: [SatelliteInfo]
    @Binding var selected: GnssConstellation?

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                chip(title: "All \(satellites.count)", color: .blue, isOn: selected == nil) { selected = nil }
                ForEach(GnssConstellation.allCases, id: \.self) { c in
                    let n = satellites.filter { $0.constellation == c }.count
                    chip(title: "\(c.rawValue) \(n)", color: c.color, isOn: selected == c) { selected = c }
                }
            }
        }
    }

    private func chip(title: String, color: Color, isOn: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.scaled(size: 11, weight: .bold))
                .padding(.horizontal, 10).padding(.vertical, 5)
                .background(isOn ? color.opacity(0.28) : Color.gray.opacity(0.12))
                .foregroundColor(isOn ? color : .secondary)
                .cornerRadius(8)
        }
        .buttonStyle(.plain)
    }
}

/// Position for the constellation chosen in the filter. Galileo: the OSNMA-authenticated position.
/// Any other choice: the receiver's own position, labelled as not authenticated, with how many satellites
/// of that constellation the receiver used. Same rules as Android `FilteredPositionCard.kt`.
struct FilteredPositionCard: View {
    @ObservedObject var viewModel: GnssViewModel
    let selected: GnssConstellation?

    var body: some View {
        if selected == .galileo {
            AuthenticatedPositionCard(viewModel: viewModel)
        } else {
            receiverCard
        }
    }

    private var receiverCard: some View {
        let sats = viewModel.displayedSatellites
        let inFix = sats.filter { $0.usedInFix && (selected == nil || $0.constellation == selected) }
        let title = selected.map { "Position · \($0.rawValue)" } ?? "Position · all constellations"
        let fix = viewModel.navFix.flatMap { viewModel.currentTime.timeIntervalSince($0.time) <= 10 ? $0 : nil }
        return VStack(alignment: .leading, spacing: 6) {
            HStack {
                Image(systemName: "location.circle.fill").foregroundColor(.cyan)
                Text(title).font(.tSubheadline).fontWeight(.bold)
                Spacer()
                Text(viewModel.isSimulatedTelemetry ? "SIMULATED" : "RECEIVER POSITION · NOT AUTHENTICATED")
                    .font(.scaled(size: 9.5, weight: .bold))
                    .padding(.horizontal, 6).padding(.vertical, 2)
                    .background(Color.gray.opacity(0.18))
                    .foregroundColor(.secondary)
                    .cornerRadius(4)
            }
            if let f = fix {
                Text(String(format: "%.6f°, %.6f°", f.latitude, f.longitude))
                    .font(.system(.body, design: .monospaced).weight(.semibold))
                Text([f.mslAltitudeM.map { String(format: "Alt %.1f m MSL", $0) },
                      f.horizontalAccuracyM.map { String(format: "±%.1f m", $0) },
                      f.sourceLabel].compactMap { $0 }.joined(separator: " · "))
                    .font(.tCaption2).foregroundColor(.secondary)
            } else {
                Text("No receiver position").font(.tCaption).foregroundColor(.secondary)
            }
            let byConstellation = GnssConstellation.allCases.compactMap { c -> String? in
                let n = sats.filter { $0.usedInFix && $0.constellation == c }.count
                return n > 0 ? "\(c.rawValue) \(n)" : nil
            }
            Text("Satellites in the receiver fix: " + (byConstellation.isEmpty ? "none reported" : byConstellation.joined(separator: " · ")))
                .font(.tCaption2).foregroundColor(.secondary)
            if let c = selected {
                Text("\(inFix.count) \(c.rawValue) satellites are in the receiver's fix. TRISAT does not compute a \(c.rawValue)-only position yet: this is the receiver's own multi-constellation position. Only Galileo can be authenticated (OSNMA).")
                    .font(.tCaption2).foregroundColor(.orange)
            } else {
                Text("Only Galileo can be authenticated (OSNMA): choose Galileo to see the authenticated position.")
                    .font(.tCaption2).foregroundColor(.secondary)
            }
        }
        .padding(12)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(14)
    }
}
