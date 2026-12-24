#if os(iOS)
import SwiftUI

// Building blocks of the iPhone and iPad screens (Android `DesignComponents.kt`, `SkyView.kt`, `Speedometer.kt`).

/// A screen under the header: title, tabs and its cards.
struct ScreenPage<Content: View>: View {
    let title: String
    var action: String?
    var onAction: () -> Void = {}
    let tabs: [String]
    @Binding var tab: Int
    @ViewBuilder let content: () -> Content

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Text(title).font(.title.weight(.bold)).accessibilityAddTraits(.isHeader)
                    Spacer()
                    if let action { Button(action, action: onAction).font(.body.weight(.bold)) }
                }
                .frame(minHeight: 44)
                DesignTabs(labels: tabs, selection: $tab)
                content()
            }
            .padding(.horizontal, 16)
            .padding(.bottom, 28)
            .frame(maxWidth: 1100)
            .frame(maxWidth: .infinity)
        }
    }
}

struct DesignTabs: View {
    let labels: [String]
    @Binding var selection: Int
    @Environment(\.design) private var c

    var body: some View {
        HStack(spacing: 4) {
            ForEach(labels.indices, id: \.self) { i in
                let on = i == selection
                Button { selection = i } label: {
                    Text(labels[i])
                        .font(.subheadline.weight(on ? .bold : .medium))
                        .lineLimit(1).minimumScaleFactor(0.7)
                        .foregroundStyle(on ? c.primary : c.secondaryText)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(on ? c.primaryContainer : .clear, in: RoundedRectangle(cornerRadius: 13))
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(on ? .isSelected : [])
            }
        }
        .padding(4)
        .background(c.cardHigh, in: RoundedRectangle(cornerRadius: 16))
    }
}

/// The main card of a screen.
struct HeroCard<Content: View>: View {
    @ViewBuilder let content: () -> Content
    var body: some View {
        VStack(alignment: .leading, spacing: 8, content: content)
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .cardSurface(22)
    }
}

struct Kicker: View {
    let text: String
    var color: Color?
    @Environment(\.design) private var c
    var body: some View {
        Text(text.uppercased()).font(.caption2.weight(.bold)).kerning(1.1).foregroundStyle(color ?? c.primary)
    }
}

struct Note: View {
    let text: String
    @Environment(\.design) private var c
    init(_ text: String) { self.text = text }
    var body: some View {
        Text(text).font(.footnote).foregroundStyle(c.secondaryText).fixedSize(horizontal: false, vertical: true)
    }
}

struct IconTile: View {
    let icon: String
    var tint: Color?
    @Environment(\.design) private var c
    var body: some View {
        Image(systemName: icon).font(.system(size: 18, weight: .semibold))
            .foregroundStyle(tint ?? c.primary)
            .frame(width: 40, height: 40)
            .background(tint.map { $0.opacity(0.16) } ?? c.primaryContainer, in: RoundedRectangle(cornerRadius: 12))
            .accessibilityHidden(true)
    }
}

/// A row that opens something else.
struct EntryRow: View {
    let icon: String
    let title: String
    let summary: String
    let action: () -> Void
    @Environment(\.design) private var c

    var body: some View {
        Button(action: action) {
            HStack(spacing: 14) {
                IconTile(icon: icon)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.body.weight(.bold)).foregroundStyle(c.text)
                    Text(summary).font(.footnote).foregroundStyle(c.secondaryText)
                }
                .multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                Image(systemName: "chevron.right").foregroundStyle(c.secondaryText)
            }
            .padding(.vertical, 8)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

/// A line with its result, and the explanation when it is tapped.
struct ExpandRow<Content: View>: View {
    let title: String
    var value: String?
    var dot: Color?
    var hollowDot = false
    @ViewBuilder let content: () -> Content
    @State private var open = false
    @Environment(\.design) private var c

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Button { withAnimation(.easeInOut(duration: 0.2)) { open.toggle() } } label: {
                HStack(spacing: 12) {
                    if let dot {
                        Circle().strokeBorder(dot, lineWidth: hollowDot ? 1.5 : 5).frame(width: 9, height: 9)
                    }
                    Text(title).font(.body.weight(.bold)).foregroundStyle(c.text)
                    Spacer(minLength: 8)
                    if let value {
                        Text(value).font(.footnote.weight(.semibold))
                            .foregroundStyle(hollowDot ? c.secondaryText : dot ?? c.secondaryText)
                            .multilineTextAlignment(.trailing)
                    }
                    Image(systemName: open ? "chevron.up" : "chevron.down").font(.footnote).foregroundStyle(c.secondaryText)
                }
                .frame(minHeight: 52)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint(open ? "Hides the details" : "Shows the details")
            if open { content().padding(.bottom, 14) }
            Divider().overlay(c.outlineVariant)
        }
    }
}

struct InfoRow: View {
    let label: String
    let value: String
    @Environment(\.design) private var c
    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text(label).foregroundStyle(c.secondaryText)
            Spacer()
            Text(value).fontWeight(.semibold).multilineTextAlignment(.trailing)
        }
        .font(.subheadline)
        .accessibilityElement(children: .combine)
    }
}

/// Side by side on an iPad, one under the other on a phone.
struct AdaptivePair<A: View, B: View>: View {
    @ViewBuilder let first: () -> A
    @ViewBuilder let second: () -> B
    @Environment(\.horizontalSizeClass) private var width
    var body: some View {
        let layout = width == .regular ? AnyLayout(HStackLayout(alignment: .top, spacing: 14)) : AnyLayout(VStackLayout(spacing: 14))
        layout {
            VStack(spacing: 14, content: first).frame(maxWidth: .infinity)
            VStack(spacing: 14, content: second).frame(maxWidth: .infinity)
        }
    }
}

// MARK: - Sky

/// One shape per constellation, so the sky can be read without telling colours apart.
private func symbol(_ type: GnssConstellation, _ p: CGPoint, _ r: CGFloat) -> Path {
    func polygon(_ points: [(CGFloat, CGFloat)]) -> Path {
        var path = Path()
        path.addLines(points.map { CGPoint(x: p.x + $0.0 * r, y: p.y + $0.1 * r) })
        path.closeSubpath()
        return path
    }
    switch type {
    case .galileo: return Path(ellipseIn: CGRect(x: p.x - r, y: p.y - r, width: 2 * r, height: 2 * r))
    case .gps: return polygon([(0, -1.15), (1.1, 0.85), (-1.1, 0.85)])
    case .glonass: return Path(CGRect(x: p.x - 0.9 * r, y: p.y - 0.9 * r, width: 1.8 * r, height: 1.8 * r))
    case .beidou: return polygon([(0, -1.25), (1.25, 0), (0, 1.25), (-1.25, 0)])
    }
}

/// Sky from above, north up. Filled = used in the fix, hollow = tracked only, green = navigation data authenticated by
/// OSNMA. A predicted sky is purple and hollow: nothing is received and nothing is in use.
struct SkyDome: View {
    let satellites: [SatelliteInfo]
    var authenticated: Set<Int> = []
    var predicted = false
    var selected: String?
    var onSelect: ((String) -> Void)?
    @Environment(\.design) private var c

    private static let margin: CGFloat = 16

    private func place(_ s: SatelliteInfo, _ size: CGSize) -> CGPoint {
        let full = min(size.width, size.height) / 2 - Self.margin
        let r = full * 0.94 * (90 - min(max(s.elevation, 0), 90)) / 90
        let a = s.azimuth * .pi / 180
        return CGPoint(x: size.width / 2 + r * sin(a), y: size.height / 2 - r * cos(a))
    }

    var body: some View {
        GeometryReader { geo in
            Canvas { ctx, size in
                let m = CGPoint(x: size.width / 2, y: size.height / 2)
                let full = min(size.width, size.height) / 2 - Self.margin
                func circle(_ r: CGFloat) -> Path { Path(ellipseIn: CGRect(x: m.x - r, y: m.y - r, width: 2 * r, height: 2 * r)) }
                ctx.fill(circle(full), with: .color(c.cardHigh))
                for k in [1.0, 0.66, 0.33] { ctx.stroke(circle(full * k), with: .color(c.outline), lineWidth: 1) }
                var lines = Path()
                lines.move(to: CGPoint(x: m.x - full, y: m.y)); lines.addLine(to: CGPoint(x: m.x + full, y: m.y))
                lines.move(to: CGPoint(x: m.x, y: m.y - full)); lines.addLine(to: CGPoint(x: m.x, y: m.y + full))
                for deg in stride(from: 0, to: 360, by: 10) {
                    let a = Double(deg) * .pi / 180, inner = full - (deg % 30 == 0 ? 7 : 4)
                    lines.move(to: CGPoint(x: m.x + full * sin(a), y: m.y - full * cos(a)))
                    lines.addLine(to: CGPoint(x: m.x + inner * sin(a), y: m.y - inner * cos(a)))
                }
                ctx.stroke(lines, with: .color(c.outline), lineWidth: 1)
                let r = min(max(full * 0.044, 3.5), 7)
                for s in satellites {
                    let p = place(s, size)
                    let green = s.isGalileo && authenticated.contains(s.svid)
                    let color = predicted ? c.computed : green ? c.authenticated : c.gnss
                    if s.usedInFix && !predicted { ctx.fill(symbol(s.constellation, p, r), with: .color(color)) }
                    else { ctx.stroke(symbol(s.constellation, p, r), with: .color(color), lineWidth: 1.5) }
                    if s.id == selected { ctx.stroke(symbol(.galileo, p, r * 2.1), with: .color(c.caution), lineWidth: 2) }
                }
                for (t, dx, dy) in [("N", 0.0, -1.0), ("E", 1.0, 0.0), ("S", 0.0, 1.0), ("W", -1.0, 0.0)] {
                    ctx.draw(Text(t).font(.system(size: 11, weight: .bold)).foregroundColor(t == "N" ? c.primary : c.secondaryText),
                             at: CGPoint(x: m.x + dx * (full + 9), y: m.y + dy * (full + 9)))
                }
            }
            .contentShape(Rectangle())
            .gesture(SpatialTapGesture().onEnded { tap in
                let near = satellites.map { ($0.id, hypot(place($0, geo.size).x - tap.location.x, place($0, geo.size).y - tap.location.y)) }
                    .min { $0.1 < $1.1 }
                if let near, near.1 < 28 { onSelect?(near.0) }
            }, including: onSelect == nil ? .none : .all)
        }
        .aspectRatio(1, contentMode: .fit)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(predicted ? "Predicted sky: \(satellites.count) satellites, none received"
                            : "Sky view: \(satellites.count) satellites, \(satellites.filter(\.usedInFix).count) in use")
    }
}

struct SkyLegend: View {
    let showAuthenticated: Bool
    @Environment(\.design) private var c

    private func entry(_ type: GnssConstellation, _ label: String, filled: Bool = true, color: Color? = nil) -> some View {
        HStack(spacing: 5) {
            Canvas { ctx, size in
                let path = symbol(type, CGPoint(x: size.width / 2, y: size.height / 2), 4)
                if filled { ctx.fill(path, with: .color(color ?? c.gnss)) } else { ctx.stroke(path, with: .color(color ?? c.gnss), lineWidth: 1.5) }
            }
            .frame(width: 12, height: 12)
            Text(label).font(.caption).foregroundStyle(c.secondaryText).lineLimit(1)
        }
    }

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 92), alignment: .leading)], alignment: .leading, spacing: 6) {
            entry(.galileo, "Galileo")
            entry(.gps, "GPS")
            entry(.glonass, "GLONASS")
            entry(.beidou, "BeiDou")
            entry(.galileo, "Not in use", filled: false)
            if showAuthenticated { entry(.galileo, "OSNMA", color: c.authenticated) }
        }
        .accessibilityElement(children: .combine)
    }
}

// MARK: - Speedometer

/// The ground speed on the auto-ranging scale and, in the centre, whether OSNMA confirms the position.
struct Speedometer: View {
    let speedMps: Double?
    let unit: SpeedUnit
    let trust: PositionTrust
    let simulated: Bool
    @Environment(\.design) private var c

    var body: some View {
        let top = SpeedScale.maxFor(speedMps: speedMps, perMps: unit.perMps)
        let value = speedMps.map { $0 * unit.perMps }
        let fraction = min(max((value ?? 0) / Double(top), 0), 1)
        let text = value.map { String(format: "%.0f", $0) } ?? "---"
        let (label, tone): (String, HomeStatus.Tone) = simulated ? ("SIMULATED", .computed)
            : trust.level == .authenticated ? ("OSNMA · AUTH FIX", .authenticated)
            : trust.level == .caution ? ("OSNMA · CAUTION", .caution)
            : trust.level == .alert ? ("OSNMA · FAILED", .alert) : ("NOT AUTHENTICATED", .neutral)
        // Wider than tall: the arc is open at the bottom, where the ends of the scale go
        ZStack {
            Canvas { ctx, size in
                let w = size.width * 0.07, r = size.width / 2 - w / 2
                func arc(_ sweep: Double) -> Path {
                    var p = Path()
                    p.addArc(center: CGPoint(x: size.width / 2, y: r + w / 2), radius: r, startAngle: .degrees(160), endAngle: .degrees(160 + sweep), clockwise: false)
                    return p
                }
                let style = StrokeStyle(lineWidth: w, lineCap: .round)
                ctx.stroke(arc(220), with: .color(c.track), style: style)
                if fraction > 0 { ctx.stroke(arc(220 * fraction), with: .color(c.gnss), style: style) }
            }
            VStack(spacing: 1) {
                Text(text).font(.system(size: 44, weight: .bold, design: .monospaced)).lineLimit(1).minimumScaleFactor(0.6)
                Text(unit.rawValue).font(.system(size: 14)).foregroundStyle(c.secondaryText)
                Text(label).font(.system(size: 10, weight: .bold)).foregroundStyle(tone.ink(c)).lineLimit(1)
                    .padding(.horizontal, 8).padding(.vertical, 3)
                    .background(tone.background(c), in: RoundedRectangle(cornerRadius: 8))
                    .padding(.top, 5)
            }
            VStack {
                Spacer()
                HStack { Text("0"); Spacer(); Text("\(top)") }
                    .font(.system(size: 11)).foregroundStyle(c.secondaryText).padding(.horizontal, 8)
            }
        }
        .aspectRatio(1.18, contentMode: .fit)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Speed \(text) \(unit.rawValue) on a 0 to \(top) scale. \(label)")
    }
}
#endif
