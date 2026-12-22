import SwiftUI
import CoreLocation

struct DashboardView: View {
    @ObservedObject var viewModel: GnssViewModel
    @Environment(\.horizontalSizeClass) var horizontalSizeClass
    @State private var isCopied: Bool = false

    /// Window width measured by the GeometryReader in `body` (macOS only).
    @State private var windowWidth: CGFloat = 1200

    private var isWideLayout: Bool {
        #if os(macOS)
        // Like the Windows/Linux dashboard: two columns while each one keeps about 360 pt.
        return windowWidth >= 760
        #else
        return horizontalSizeClass == .regular
        #endif
    }

    /// Square skyplot: as tall as its column is wide (two columns on a portrait iPad, three in landscape).
    private func skyPlotHeight(for width: CGFloat, columns: CGFloat) -> CGFloat {
        min(max((width - 32 - 14 * (columns - 1)) / columns - 24, 300), 560)
    }

    var body: some View {
        GeometryReader { geometry in
            ScrollView {
                VStack(spacing: 12) {
                    // Compact Desktop Header Banner
                    topHeaderBanner

                    // Cockpit first (speed, track, altitude, accuracy, compass, map, GPX route, go-to).
                    // The skyplot and the authenticated position live in Signal Processing; with device
                    // location (mode 0) Signal Processing is in standby, so the TLE skyplot stays here.
                    if isWideLayout && geometry.size.width >= 1100 {
                        // Landscape iPad and wide Mac windows: three independent columns, each a stack,
                        // so no row leaves a hole under a short block.
                        //   where (map, position) · how (ring, compass, horizon, tiles) · sky (skyplot, signal, DOP)
                        let colWidth = (geometry.size.width - 32 - 28) / 3
                        HStack(alignment: .top, spacing: 14) {
                            VStack(spacing: 12) {
                                CockpitView(viewModel: viewModel, wide: true, part: .map)
                                positionTelemetrySection
                            }
                            .frame(maxWidth: .infinity, alignment: .top)
                            VStack(spacing: 12) {
                                CockpitView(viewModel: viewModel, wide: true, part: .instruments)
                                OsnmaCockpitCard(viewModel: viewModel)
                            }
                            .frame(maxWidth: .infinity, alignment: .top)
                            VStack(spacing: 12) {
                                if viewModel.selectedMode == 0 {
                                    skyPlotSection(height: min(colWidth - 24, 520))
                                }
                                constellationSummaryGridSection
                                dopGeometrySection
                            }
                            .frame(maxWidth: .infinity, alignment: .top)
                        }
                        .padding(.horizontal, 16)
                        // Tiles in one row under the three columns
                        CockpitView(viewModel: viewModel, wide: true, part: .tiles)
                            .padding(.horizontal, 16)
                    } else if isWideLayout {
                        // Portrait iPad and narrower Mac windows: two columns in rows.
                        // The page scrolls vertically; no block is squeezed into a narrow column.
                        VStack(spacing: 14) {
                            CockpitView(viewModel: viewModel, wide: true)
                            HStack(alignment: .top, spacing: 14) {
                                if viewModel.selectedMode == 0 {
                                    skyPlotSection(height: skyPlotHeight(for: geometry.size.width, columns: 2))
                                        .frame(maxWidth: .infinity, alignment: .top)
                                    VStack(spacing: 12) {
                                        positionTelemetrySection
                                        constellationSummaryGridSection
                                        dopGeometrySection
                                    }
                                    .frame(maxWidth: .infinity, alignment: .top)
                                } else {
                                    positionTelemetrySection
                                        .frame(maxWidth: .infinity, alignment: .top)
                                    VStack(spacing: 12) {
                                        constellationSummaryGridSection
                                        dopGeometrySection
                                    }
                                    .frame(maxWidth: .infinity, alignment: .top)
                                }
                            }
                        }
                        .padding(.horizontal, 16)
                    } else {
                        VStack(spacing: 14) {
                            CockpitView(viewModel: viewModel)
                            positionTelemetrySection
                            if viewModel.selectedMode == 0 {
                                skyPlotSection(height: 220)
                            }
                            constellationSummaryGridSection
                            dopGeometrySection
                        }
                        .padding(.horizontal)
                    }
                }
                .padding(.bottom, 16)
            }
            .onAppear { windowWidth = geometry.size.width }
            .onChange(of: geometry.size.width) { _, newWidth in windowWidth = newWidth }
        }
        .onAppear { viewModel.start() }
    }

    // MARK: - Top Compact Banner

    private var topHeaderBanner: some View {
        Group {
            if isWideLayout {
                // macOS & iPad: Wide Single-Row Banner
                HStack(spacing: 14) {
                    Image("AppLogo")
                        .resizable()
                        .scaledToFit()
                        .frame(height: 52)

                    VStack(alignment: .leading, spacing: 2) {
                        Text("TRISAT — Multi-Constellation GNSS & Security Suite")
                            .font(.tHeadline)
                            .fontWeight(.bold)
                        Text("Galileo OSNMA v1.1 • E6 HAS-UA v2.0 • 4-Constellation Skyplot & CelesTrak SGP4")
                            .font(.tCaption)
                            .foregroundColor(.secondary)
                    }

                    Spacer()

                    // Quick Mode & Threat Status Pills
                    headerPills
                    ThemeCycleButton()
                }
            } else {
                // iPhone: Clean 2-Row Vertical Layout (Prevents title squishing)
                VStack(alignment: .leading, spacing: 8) {
                    // Line 1: Logo on the left, Mode & Threat pills on the right
                    HStack {
                        Image("AppLogo")
                            .resizable()
                            .scaledToFit()
                            .frame(height: 38)

                        Spacer()

                        headerPills
                        ThemeCycleButton()
                    }

                    // Line 2: Full-width Title & Subtitle
                    VStack(alignment: .leading, spacing: 2) {
                        Text("TRISAT — Multi-Constellation GNSS & Security Suite")
                            .font(.tSubheadline)
                            .fontWeight(.bold)
                            .fixedSize(horizontal: false, vertical: true)

                        Text("Galileo OSNMA v1.1 • E6 HAS-UA v2.0 • 4-Constellation SGP4")
                            .font(.tCaption2)
                            .foregroundColor(.secondary)
                    }
                }
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(12)
        .padding(.horizontal, 16)
        .padding(.top, 8)
    }

    private var headerPills: some View {
        HStack(spacing: 6) {
            PositionFixBadge(viewModel: viewModel)

            Text(modeBadgeTitle)
                .font(.scaled(size: 9.5, weight: .bold))
                .padding(.horizontal, 8)
                .padding(.vertical, 4)
                .background(Color.cyan.opacity(0.18))
                .foregroundColor(.cyan)
                .cornerRadius(6)

            if viewModel.simulatedThreatMode != .nominal {
                Text(viewModel.simulatedThreatMode.badgeText)
                    .font(.scaled(size: 9.5, weight: .bold))
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(Color.red.opacity(0.22))
                    .foregroundColor(.red)
                    .cornerRadius(6)
            }
        }
    }

    private var modeBadgeTitle: String {
        switch viewModel.selectedMode {
        case 0: return "DEVICE + PREDICTED SKY"
        case 1: return "EXTERNAL TELEMETRY"
        case 2: return "UDP / SIMULATOR"
        default: return "MODE: ACTIVE"
        }
    }

    // MARK: - Component Sections

    /// `height == nil`: the skyplot takes all the height its column leaves free (minimum 250 pt).
    private func skyPlotSection(height: CGFloat?) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: "globe.americas.fill")
                    .foregroundColor(.cyan)
                Text("Open Sky Satellite View")
                    .font(.tSubheadline)
                    .fontWeight(.bold)
                Spacer()
                Text(viewModel.skySourceLabel)
                    .font(.tCaption2)
                    .fontWeight(.bold)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(Color.green.opacity(0.2))
                    .foregroundColor(.green)
                    .cornerRadius(6)
            }

            // Constellation Filter Toggles with SF Symbol Icons
            HStack(spacing: 6) {
                FilterToggleChip(title: "Galileo", iconName: "globe.europe.africa.fill", isSelected: $viewModel.isGalileoEnabled, color: .cyan)
                FilterToggleChip(title: "GPS", iconName: "location.north.line.fill", isSelected: $viewModel.isGpsEnabled, color: .orange)
                FilterToggleChip(title: "GLONASS", iconName: "antenna.radiowaves.left.and.right", isSelected: $viewModel.isGlonassEnabled, color: .red)
                FilterToggleChip(title: "BeiDou", iconName: "star.fill", isSelected: $viewModel.isBeidouEnabled, color: .green)
            }

            // TLE Simulation 24h Time Scrubbing Slider (Mode 2)
            if viewModel.selectedMode == 2 {
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("Orbit Propagation Offset:")
                            .font(.tCaption2)
                            .foregroundColor(.secondary)
                        Spacer()
                        Text(String(format: "%+.1f h (±12h)", viewModel.timeOffsetHours))
                            .font(.tCaption2)
                            .fontWeight(.bold)
                            .foregroundColor(.cyan)
                    }
                    
                    Slider(value: $viewModel.timeOffsetHours, in: -12.0...12.0, step: 0.5) { _ in
                        viewModel.updateSatellites()
                    }
                }
                .padding(.vertical, 4)
                .padding(.horizontal, 8)
                .background(Color.cyan.opacity(0.1))
                .cornerRadius(8)
            }

            if viewModel.isPredictedSky && viewModel.tleDownloader.parsedTles.isEmpty {
                Button {
                    Task {
                        await viewModel.tleDownloader.fetchAllTleOrbits()
                        viewModel.updateSatellites()
                    }
                } label: {
                    Label(viewModel.tleDownloader.downloadStatusText, systemImage: "arrow.clockwise.icloud")
                        .font(.tCaption2)
                }
                .disabled(viewModel.tleDownloader.isDownloading)
            }

            SkyPlotView(satellites: viewModel.displayedSatellites, height: height)
                .padding(.vertical, 2)
        }
        .padding(12)
        .frame(maxHeight: height == nil ? .infinity : nil, alignment: .top)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(14)
    }

    private var positionTelemetrySection: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: "location.fill")
                    .foregroundColor(.blue)
                Text("Position & Telemetry")
                    .font(.tSubheadline)
                    .fontWeight(.bold)
                Spacer()
                Text(isCopied ? "COPIED!" : viewModel.selectedMode == 0 ? "DEVICE LOCATION" : "3D FIX (\(viewModel.numSatellitesInFix) SVs)")
                    .font(.tCaption2)
                    .fontWeight(.bold)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(isCopied ? Color.green.opacity(0.2) : Color.blue.opacity(0.2))
                    .foregroundColor(isCopied ? .green : .blue)
                    .cornerRadius(6)
            }

            Text(viewModel.locationText)
                .font(.styled(.body, design: .monospaced))
                .fontWeight(.semibold)

            Text(viewModel.accuracyText)
                .font(.tCaption)
                .foregroundColor(.gray)
                .lineLimit(1)

            HStack(spacing: 10) {
                Button(action: {
                    let lat = viewModel.currentCoordinate.latitude
                    let lon = viewModel.currentCoordinate.longitude
                    let coordStr = String(format: "%.6f, %.6f", lat, lon)
                    #if os(iOS)
                    UIPasteboard.general.string = coordStr
                    #elseif os(macOS)
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(coordStr, forType: .string)
                    #endif
                    isCopied = true
                    DispatchQueue.main.asyncAfter(deadline: .now() + 2) {
                        isCopied = false
                    }
                }) {
                    HStack {
                        Image(systemName: "doc.on.doc")
                        Text("Copy Coords")
                    }
                    .font(.tCaption.weight(.bold))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 6)
                    .background(Color.blue)
                    .foregroundColor(.white)
                    .cornerRadius(8)
                }
                .buttonStyle(.plain)
                
                Button(action: {
                    let lat = viewModel.currentCoordinate.latitude
                    let lon = viewModel.currentCoordinate.longitude
                    if let url = URL(string: "https://maps.apple.com/?q=\(lat),\(lon)&ll=\(lat),\(lon)") {
                        #if os(iOS)
                        UIApplication.shared.open(url)
                        #elseif os(macOS)
                        NSWorkspace.shared.open(url)
                        #endif
                    }
                }) {
                    HStack {
                        Image(systemName: "map")
                        Text("Apple Maps")
                    }
                    .font(.tCaption.weight(.bold))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 6)
                    .background(Color.gray.opacity(0.2))
                    .foregroundColor(.primary)
                    .cornerRadius(8)
                }
                .buttonStyle(.plain)
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.gray.opacity(0.12))
        .cornerRadius(14)
    }

    // MARK: - Constellation & DOP Feature Cards

    private var constellationSummaryGridSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: "chart.bar.fill")
                    .foregroundColor(.cyan)
                Text("Constellation Signal Matrix")
                    .font(.tSubheadline)
                    .fontWeight(.bold)
                Spacer()
                Text("4 NETWORKS")
                    .font(.tCaption2)
                    .fontWeight(.bold)
                    .foregroundColor(.secondary)
            }

            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 8) {
                let galSats = viewModel.displayedSatellites.filter { $0.constellation == .galileo }
                let gpsSats = viewModel.displayedSatellites.filter { $0.constellation == .gps }
                let gloSats = viewModel.displayedSatellites.filter { $0.constellation == .glonass }
                let bdsSats = viewModel.displayedSatellites.filter { $0.constellation == .beidou }

                ConstellationStatTile(
                    name: "Galileo",
                    count: galSats.count,
                    dualCount: galSats.filter { $0.isDualFrequency }.count,
                    avgCno: viewModel.averageCno(for: .galileo),
                    color: .cyan
                )
                ConstellationStatTile(
                    name: "GPS",
                    count: gpsSats.count,
                    dualCount: gpsSats.filter { $0.isDualFrequency }.count,
                    avgCno: viewModel.averageCno(for: .gps),
                    color: .orange
                )
                ConstellationStatTile(
                    name: "GLONASS",
                    count: gloSats.count,
                    dualCount: gloSats.filter { $0.isDualFrequency }.count,
                    avgCno: viewModel.averageCno(for: .glonass),
                    color: .red
                )
                ConstellationStatTile(
                    name: "BeiDou",
                    count: bdsSats.count,
                    dualCount: bdsSats.filter { $0.isDualFrequency }.count,
                    avgCno: viewModel.averageCno(for: .beidou),
                    color: .green
                )
            }
        }
        .padding(12)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(14)
    }

    private var dopGeometrySection: some View {
        let label = viewModel.dopQualityLabel
        let isDegraded = label.hasPrefix("DEGRADED") || label.hasSuffix("MODERATE") || label.hasSuffix("POOR")
        return VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: "scope")
                    .foregroundColor(isDegraded ? .orange : .blue)
                Text("DOP Geometry Quality")
                    .font(.tSubheadline)
                    .fontWeight(.bold)
                Spacer()
                Text(label)
                    .font(.tCaption2)
                    .fontWeight(.bold)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background((isDegraded ? Color.orange : Color.blue).opacity(0.2))
                    .foregroundColor(isDegraded ? .orange : .blue)
                    .cornerRadius(6)
            }

            HStack(spacing: 10) {
                DopMetricTile(label: "HDOP", value: viewModel.hdopValue, sub: "Horizontal")
                DopMetricTile(label: "VDOP", value: viewModel.vdopValue, sub: "Vertical")
                DopMetricTile(label: "PDOP", value: viewModel.pdopValue, sub: "3D Position")
            }
        }
        .padding(12)
        .background(Color.gray.opacity(0.1))
        .cornerRadius(14)
    }
}

struct FilterToggleChip: View {
    let title: String
    let iconName: String
    @Binding var isSelected: Bool
    let color: Color

    var body: some View {
        Button(action: { isSelected.toggle() }) {
            HStack(spacing: 4) {
                Image(systemName: iconName)
                    .font(.scaled(size: 10, weight: .bold))
                Text(title)
                    .font(.scaled(size: 11, weight: .bold))
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity)
            .padding(.horizontal, 4)
            .padding(.vertical, 6)
            .background(isSelected ? color.opacity(0.25) : Color.gray.opacity(0.15))
            .foregroundColor(isSelected ? color : Color.gray)
            .cornerRadius(6)
        }
        .buttonStyle(.plain)
    }
}

struct ConstellationStatTile: View {
    let name: String
    let count: Int
    var dualCount: Int = 0
    let avgCno: String
    let color: Color

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Circle()
                    .fill(color)
                    .frame(width: 8, height: 8)
                Text(name)
                    .font(.tCaption)
                    .fontWeight(.bold)
                Spacer()
                Text("\(count) SVs")
                    .font(.tCaption)
                    .fontWeight(.bold)
                    .foregroundColor(color)
            }
            HStack {
                Text("Avg: \(avgCno)")
                    .font(.scaled(size: 10))
                    .foregroundColor(.secondary)
                Spacer()
                if dualCount > 0 {
                    Text("\(dualCount) 2F")
                        .font(.scaled(size: 8.5, weight: .black))
                        .padding(.horizontal, 4)
                        .padding(.vertical, 1)
                        .background(color.opacity(0.25))
                        .foregroundColor(color)
                        .cornerRadius(4)
                }
            }
        }
        .padding(8)
        .background(color.opacity(0.12))
        .cornerRadius(10)
    }
}

struct DopMetricTile: View {
    let label: String
    let value: String
    let sub: String

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label)
                .font(.tCaption2)
                .fontWeight(.bold)
                .foregroundColor(.secondary)
            Text(value)
                .font(.styled(.subheadline, design: .monospaced))
                .fontWeight(.bold)
            Text(sub)
                .font(.scaled(size: 9))
                .foregroundColor(.gray)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(8)
        .background(Color.gray.opacity(0.12))
        .cornerRadius(8)
    }
}

/// The OSNMA start lights under the speed ring (iPad and Mac). In device-location mode there is no Galileo
/// navigation data, so the card says how to get an authenticated position instead of showing lights.
struct OsnmaCockpitCard: View {
    @ObservedObject var viewModel: GnssViewModel

    @ViewBuilder
    var body: some View {
        if viewModel.selectedMode != 0 {
            AuthenticationLightsCard(viewModel: viewModel)
        } else {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 6) {
                    Image(systemName: "shield.lefthalf.filled").foregroundColor(.cyan)
                    Text("Galileo OSNMA Authentication").font(.tSubheadline).fontWeight(.bold)
                    Spacer()
                    Text("STANDBY")
                        .font(.tCaption2).fontWeight(.bold)
                        .padding(.horizontal, 6).padding(.vertical, 2)
                        .background(Color.gray.opacity(0.2))
                        .foregroundColor(.secondary)
                        .cornerRadius(6)
                }
                // Same spacing as the live lights: spread evenly across the card
                HStack(spacing: 0) {
                    ForEach(0..<6, id: \.self) { _ in
                        Circle().fill(Color.gray.opacity(0.25)).frame(width: 20, height: 20)
                            .frame(maxWidth: .infinity)
                    }
                }
                .padding(.vertical, 4)
                Text("The device location carries no Galileo navigation messages, so nothing can be authenticated. Connect a receiver (Bluetooth or USB) or the UDP bridge to start the OSNMA checks.")
                    .font(.tCaption)
                    .foregroundColor(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Color.gray.opacity(0.08))
            .cornerRadius(14)
        }
    }
}
