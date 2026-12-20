import SwiftUI

/// Enumeration identifying the GNSS constellation
enum GnssConstellation: String, CaseIterable, Codable {
    case galileo = "Galileo"
    case gps = "GPS"
    case glonass = "GLONASS"
    case beidou = "BeiDou"

    var color: Color {
        switch self {
        case .galileo: return Color(red: 0.0, green: 0.9, blue: 1.0)  // Cyan
        case .gps: return Color(red: 1.0, green: 0.72, blue: 0.0)      // Amber
        case .glonass: return Color(red: 1.0, green: 0.0, blue: 0.33)  // Red
        case .beidou: return Color(red: 0.22, green: 0.7, blue: 0.0)   // Green
        }
    }
}

/// Represents a satellite in the celestial sphere with a guaranteed unique ID
struct SatelliteInfo: Identifiable {
    let id: String                // Unique Identifier (e.g., "Galileo_01", "GPS_12")
    let svid: Int                 // PRN / SVID number (1...36)
    let elevation: Double         // Elevation in degrees (0° at horizon, 90° at zenith)
    let azimuth: Double           // Azimuth in degrees (0° to 360°, clockwise from True North)
    var cno: Int                  // Primary C/N0 (E1 / L1 / B1 / G1) in dB-Hz
    var cnoSecondary: Int = 0     // Secondary C/N0 (E5b / L2C / B2 / G2) in dB-Hz
    let isGalileo: Bool           // Quick flag for Galileo
    let constellation: GnssConstellation // Associated constellation
    let usedInFix: Bool           // Whether satellite is used in PVT solution
    let hasInav: Bool             // Whether I/NAV frames are present for OSNMA
    var trackedBands: [String] = [] // e.g. ["E1", "E5b"] or ["L1", "L2C"]

    init(
        id: String,
        svid: Int,
        elevation: Double,
        azimuth: Double,
        cno: Int,
        cnoSecondary: Int = 0,
        isGalileo: Bool,
        constellation: GnssConstellation,
        usedInFix: Bool,
        hasInav: Bool,
        trackedBands: [String] = []
    ) {
        self.id = id
        self.svid = svid
        self.elevation = elevation
        self.azimuth = azimuth
        self.cno = cno
        self.cnoSecondary = cnoSecondary
        self.isGalileo = isGalileo
        self.constellation = constellation
        self.usedInFix = usedInFix
        self.hasInav = hasInav
        self.trackedBands = trackedBands
    }

    var isDualFrequency: Bool {
        (cnoSecondary > 0 && cno > 0) || trackedBands.count >= 2
    }

    var primaryBandName: String {
        switch constellation {
        case .galileo: return "E1"
        case .gps: return "L1"
        case .glonass: return "G1"
        case .beidou: return "B1"
        }
    }

    var secondaryBandName: String {
        switch constellation {
        case .galileo: return "E5b"
        case .gps: return "L2"
        case .glonass: return "G2"
        case .beidou: return "B2"
        }
    }

    var bandsLabel: String {
        if isDualFrequency {
            return "\(primaryBandName)•\(secondaryBandName)"
        } else if cnoSecondary > 0 && cno == 0 {
            return secondaryBandName
        } else {
            return primaryBandName
        }
    }

    var formattedLabel: String {
        switch constellation {
        case .galileo: return "E\(String(format: "%02d", svid))"
        case .gps: return "G\(String(format: "%02d", svid))"
        case .glonass: return "R\(String(format: "%02d", svid))"
        case .beidou: return "B\(String(format: "%02d", svid))"
        }
    }
}

/// Custom view rendering the celestial dome (polar Skyplot)
struct SkyPlotView: View {
    let satellites: [SatelliteInfo]
    /// Fixed height, or nil to fill the height the parent offers (minimum 250 pt).
    var height: CGFloat? = 220
    /// Marker size follows the larger macOS fonts.
    private let marker: CGFloat = 20 * Font.macFontScale

    var body: some View {
        GeometryReader { geometry in
            let center = CGPoint(x: geometry.size.width / 2, y: geometry.size.height / 2)
            let radius = min(geometry.size.width, geometry.size.height) / 2 - 20
            
            ZStack {
                // 1. Concentric elevation circles (0°, 30°, 60°)
                Circle()
                    .stroke(Color.gray.opacity(0.3), lineWidth: 1.5)
                    .frame(width: radius * 2, height: radius * 2)
                
                Circle()
                    .stroke(Color.gray.opacity(0.2), style: StrokeStyle(lineWidth: 1, dash: [4]))
                    .frame(width: radius * 4/3, height: radius * 4/3)
                
                Circle()
                    .stroke(Color.gray.opacity(0.2), style: StrokeStyle(lineWidth: 1, dash: [4]))
                    .frame(width: radius * 2/3, height: radius * 2/3)
                
                // 2. Cardinal direction axes (N-S, E-W)
                Path { path in
                    path.move(to: CGPoint(x: center.x, y: center.y - radius))
                    path.addLine(to: CGPoint(x: center.x, y: center.y + radius))
                    path.move(to: CGPoint(x: center.x - radius, y: center.y))
                    path.addLine(to: CGPoint(x: center.x + radius, y: center.y))
                }
                .stroke(Color.gray.opacity(0.3), lineWidth: 1)
                
                // Cardinal Direction Labels
                Text("N").font(.tCaption2).bold().position(x: center.x, y: center.y - radius - 12)
                Text("S").font(.tCaption2).bold().position(x: center.x, y: center.y + radius + 12)
                Text("E").font(.tCaption2).bold().position(x: center.x + radius + 12, y: center.y)
                Text("W").font(.tCaption2).bold().position(x: center.x - radius - 12, y: center.y)
                
                // 3. Draw each satellite in its polar position as a unified circle
                ForEach(satellites, id: \.id) { sat in
                    let point = pointForSatellite(sat, center: center, radius: radius)
                    
                    ZStack {
                        if sat.isDualFrequency {
                            // Outer glowing ring indicating dual-frequency (E1+E5b / L1+L2) carrier lock
                            Circle()
                                .stroke(Color.white.opacity(0.85), lineWidth: 1.5)
                                .frame(width: marker + 7, height: marker + 7)
                        }

                        Circle()
                            .stroke(sat.constellation.color, lineWidth: 2)
                            .background(Circle().fill(sat.constellation.color.opacity(0.35)))
                            .frame(width: marker, height: marker)

                        if sat.isDualFrequency {
                            Text("2F")
                                .font(.scaled(size: 6.5, weight: .black))
                                .foregroundColor(.white)
                        }

                        Text(sat.formattedLabel)
                            .font(.scaled(size: 8, weight: .bold, design: .monospaced))
                            .foregroundColor(.white)
                            .offset(y: marker * 0.8)
                    }
                    .position(point)
                }
            }
        }
        .frame(minHeight: height ?? 250, maxHeight: height ?? .infinity)
    }
    
    private func pointForSatellite(_ sat: SatelliteInfo, center: CGPoint, radius: CGFloat) -> CGPoint {
        let r = radius * CGFloat(90.0 - sat.elevation) / 90.0
        let rad = (sat.azimuth - 90.0) * .pi / 180.0
        
        let x = center.x + r * cos(rad)
        let y = center.y + r * sin(rad)
        
        return CGPoint(x: x, y: y)
    }
}
