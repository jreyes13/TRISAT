import SwiftUI
import CoreLocation

struct DashboardView: View {
    @ObservedObject var viewModel: GnssViewModel
    @Environment(\.horizontalSizeClass) var horizontalSizeClass
    @State private var isCopied: Bool = false
    
    var body: some View {
        GeometryReader { proxy in
            let availableHeight = proxy.size.height
            let isWide = horizontalSizeClass == .regular || proxy.size.width >= 720
            let canFitWithoutScroll = availableHeight >= 640

            // Adaptive viewport filling matching Windows & Linux AdaptiveScrollViewer:
            // When the window is large, stretch modules to fill 100% of the viewport (no scrollbars).
            // When resized below 640px, automatically enable smooth vertical scrolling.
            if canFitWithoutScroll && isWide {
                adaptiveDashboardContent(availableHeight: availableHeight)
            } else {
                ScrollView {
                    scrollableDashboardContent(isWide: isWide)
                }
            }
        }
        .onAppear { viewModel.start() }
    }

    // MARK: - Adaptive 100% Viewport Layout (Desktop / Fullscreen Mode)

    private func adaptiveDashboardContent(availableHeight: CGFloat) -> some View {
        // Space distribution matching Windows/Linux MainWindow.xaml:
        // Left Column: SkyPlot (Height="*") + Constellation Matrix (Auto, ~155px)
        // Right Column: Position & Telemetry (~120px) + DOP (~90px) + MiniMap (Height="*")
        let verticalPadding: CGFloat = 28
        let netHeight = availableHeight - verticalPadding
        
        let skyPlotH = max(260, netHeight - 240)
        let miniMapH = max(180, netHeight - 270)

        return HStack(alignment: .top, spacing: 14) {
            // Left Column
            VStack(spacing: 12) {
                skyPlotSection(height: skyPlotH)
                constellationSummaryGridSection
            }
            .frame(maxWidth: .infinity)

            // Right Column
            VStack(spacing: 12) {
                positionTelemetrySection
                dopGeometrySection
                MiniMapView(coordinate: viewModel.effectiveCoordinate, height: miniMapH)
            }
            .frame(maxWidth: .infinity)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 14)
    }

    // MARK: - Compact / Scrollable Layout (Small Windows)

    private func scrollableDashboardContent(isWide: Bool) -> some View {
        VStack(spacing: 16) {
            if isWide {
                HStack(alignment: .top, spacing: 14) {
                    VStack(spacing: 14) {
                        skyPlotSection(height: 320)
                        constellationSummaryGridSection
                    }
                    .frame(maxWidth: .infinity)

                    VStack(spacing: 14) {
                        positionTelemetrySection
                        dopGeometrySection
                        MiniMapView(coordinate: viewModel.effectiveCoordinate, height: 180)
                    }
                    .frame(maxWidth: .infinity)
                }
            } else {
                VStack(spacing: 14) {
                    skyPlotSection(height: 240)
                    positionTelemetrySection
                    constellationSummaryGridSection
                    dopGeometrySection
                    MiniMapView(coordinate: viewModel.effectiveCoordinate, height: 160)
                }
            }
        }
        .padding(14)
        .padding(.bottom, 16)
    }

    // MARK: - Component Sections

    private func skyPlotSection(height: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Image(systemName: "globe.americas.fill")
                    .foregroundColor(.cyan)
                Text("Open Sky Satellite View")
                    .font(.subheadline)
                    .fontWeight(.bold)
                Spacer()
                Text(viewModel.skySourceLabel)
                    .font(.caption2)
                    .fontWeight(.bold)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(Color.green.opacity(0.2))
                    .foregroundColor(.green)
                    .cornerRadius(6)
            }

            // Constellation Filter Toggles with SF Symbol Icons
            HStack(spacing: 8) {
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
                            .font(.caption2)
                            .foregroundColor(.secondary)
                        Spacer()
                        Text(String(format: "%.1f h (±12h)", viewModel.timeOffsetHours))
                            .font(.caption2)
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

            SkyPlotView(
                satellites: viewModel.displayedSatellites,
                height: height,
                isAwaitingLocation: viewModel.isAwaitingLocation,
                isAwaitingTle: viewModel.isAwaitingTle
            )
            .padding(.vertical, 4)

            // Warning Banner if TLE or Location is missing
            if viewModel.isAwaitingTle {
                HStack(spacing: 8) {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .foregroundColor(.yellow)
                    Text("No TLE orbits loaded · Download in Settings")
                        .font(.caption2)
                        .fontWeight(.semibold)
                        .foregroundColor(.secondary)
                    Spacer()
                    Button("Download") {
                        Task {
                            await viewModel.tleDownloader.fetchAllTleOrbits()
                            viewModel.updateSatellites()
                        }
                    }
                    .font(.caption2)
                    .buttonStyle(.borderedProminent)
                    .tint(.blue)
                }
                .padding(8)
                .background(Color.yellow.opacity(0.12))
                .cornerRadius(8)
            } else if viewModel.isAwaitingLocation {
                HStack(spacing: 8) {
                    Image(systemName: "location.slash")
                        .foregroundColor(.orange)
                    Text("Waiting for location fix to project orbits...")
                        .font(.caption2)
                        .fontWeight(.semibold)
                        .foregroundColor(.secondary)
                    Spacer()
                }
                .padding(8)
                .background(Color.orange.opacity(0.12))
                .cornerRadius(8)
            }
        }
        .padding()
        .background(Color.gray.opacity(0.08))
        .cornerRadius(14)
    }

    private var positionTelemetrySection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Image(systemName: "location.fill")
                    .foregroundColor(.blue)
                Text("Position & Telemetry")
                    .font(.subheadline)
                    .fontWeight(.bold)
                Spacer()
                Text(isCopied ? "COPIED!" : "DISPLAYED POSITION")
                    .font(.caption2)
                    .fontWeight(.bold)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(isCopied ? Color.green.opacity(0.2) : Color.blue.opacity(0.2))
                    .foregroundColor(isCopied ? .green : .blue)
                    .cornerRadius(6)
            }

            Text(viewModel.locationText)
                .font(.system(.body, design: .monospaced))
                .fontWeight(.semibold)

            Text(viewModel.accuracyText)
                .font(.caption)
                .foregroundColor(.gray)

            HStack(spacing: 10) {
                Button(action: {
                    guard let coord = viewModel.effectiveCoordinate else { return }
                    let lat = coord.latitude
                    let lon = coord.longitude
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
                    .font(.caption)
                    .fontWeight(.bold)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 8)
                    .background(Color.blue)
                    .foregroundColor(.white)
                    .cornerRadius(8)
                }
                .disabled(viewModel.effectiveCoordinate == nil)
                .opacity(viewModel.effectiveCoordinate == nil ? 0.4 : 1.0)
                
                Button(action: {
                    guard let coord = viewModel.effectiveCoordinate else { return }
                    let lat = coord.latitude
                    let lon = coord.longitude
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
                    .font(.caption)
                    .fontWeight(.bold)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 8)
                    .background(Color.gray.opacity(0.2))
                    .foregroundColor(.primary)
                    .cornerRadius(8)
                }
                .disabled(viewModel.effectiveCoordinate == nil)
                .opacity(viewModel.effectiveCoordinate == nil ? 0.4 : 1.0)
            }
        }
        .padding()
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.gray.opacity(0.12))
        .cornerRadius(14)
    }

    // MARK: - iPad High-Value Feature Cards

    private var constellationSummaryGridSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Image(systemName: "chart.bar.fill")
                    .foregroundColor(.cyan)
                Text("Constellation Signal Matrix")
                    .font(.subheadline)
                    .fontWeight(.bold)
                Spacer()
                Text("4 NETWORKS")
                    .font(.caption2)
                    .fontWeight(.bold)
                    .foregroundColor(.secondary)
            }

            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 10) {
                ConstellationStatTile(name: "Galileo", count: viewModel.displayedSatellites.filter { $0.constellation == .galileo }.count, avgCno: "41.5 dB-Hz", color: .cyan)
                ConstellationStatTile(name: "GPS", count: viewModel.displayedSatellites.filter { $0.constellation == .gps }.count, avgCno: "39.2 dB-Hz", color: .orange)
                ConstellationStatTile(name: "GLONASS", count: viewModel.displayedSatellites.filter { $0.constellation == .glonass }.count, avgCno: "36.8 dB-Hz", color: .red)
                ConstellationStatTile(name: "BeiDou", count: viewModel.displayedSatellites.filter { $0.constellation == .beidou }.count, avgCno: "38.0 dB-Hz", color: .green)
            }
        }
        .padding()
        .background(Color.gray.opacity(0.08))
        .cornerRadius(14)
    }

    private var dopGeometrySection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Image(systemName: "scope")
                    .foregroundColor(.blue)
                Text("DOP Geometry Quality")
                    .font(.subheadline)
                    .fontWeight(.bold)
                Spacer()
                Text("EXCELLENT 3D")
                    .font(.caption2)
                    .fontWeight(.bold)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(Color.blue.opacity(0.2))
                    .foregroundColor(.blue)
                    .cornerRadius(6)
            }

            HStack(spacing: 12) {
                DopMetricTile(label: "HDOP", value: "0.85", sub: "Horizontal")
                DopMetricTile(label: "VDOP", value: "1.10", sub: "Vertical")
                DopMetricTile(label: "PDOP", value: "1.38", sub: "3D Position")
            }
        }
        .padding()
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
                    .font(.system(size: 10, weight: .bold))
                Text(title)
                    .font(.caption2)
                    .fontWeight(.bold)
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 5)
            .background(isSelected ? color.opacity(0.25) : Color.gray.opacity(0.15))
            .foregroundColor(isSelected ? color : Color.gray)
            .cornerRadius(6)
        }
    }
}

struct ConstellationStatTile: View {
    let name: String
    let count: Int
    let avgCno: String
    let color: Color

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Circle()
                    .fill(color)
                    .frame(width: 8, height: 8)
                Text(name)
                    .font(.caption)
                    .fontWeight(.bold)
                Spacer()
                Text("\(count) SVs")
                    .font(.caption)
                    .fontWeight(.bold)
                    .foregroundColor(color)
            }
            Text("Avg C/N0: \(avgCno)")
                .font(.system(size: 10))
                .foregroundColor(.secondary)
        }
        .padding(10)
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
                .font(.caption2)
                .fontWeight(.bold)
                .foregroundColor(.secondary)
            Text(value)
                .font(.system(.subheadline, design: .monospaced))
                .fontWeight(.bold)
            Text(sub)
                .font(.system(size: 9))
                .foregroundColor(.gray)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(8)
        .background(Color.gray.opacity(0.12))
        .cornerRadius(8)
    }
}
