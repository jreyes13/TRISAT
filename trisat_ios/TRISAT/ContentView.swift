import SwiftUI

struct ContentView: View {
    @StateObject private var viewModel: GnssViewModel
    
    // Simulated satellite list with all required parameters and unique SVID
    @State private var mockSatellites: [SatelliteInfo] = [
        SatelliteInfo(id: "Galileo_01", svid: 1, elevation: 65, azimuth: 45, cno: 42, isGalileo: true, constellation: .galileo, usedInFix: true, hasInav: true),
        SatelliteInfo(id: "Galileo_02", svid: 2, elevation: 30, azimuth: 120, cno: 38, isGalileo: true, constellation: .galileo, usedInFix: true, hasInav: true),
        SatelliteInfo(id: "Galileo_05", svid: 5, elevation: 80, azimuth: 210, cno: 45, isGalileo: true, constellation: .galileo, usedInFix: true, hasInav: true),
        SatelliteInfo(id: "Galileo_11", svid: 11, elevation: 20, azimuth: 300, cno: 32, isGalileo: true, constellation: .galileo, usedInFix: false, hasInav: true),
        SatelliteInfo(id: "GPS_12", svid: 12, elevation: 45, azimuth: 180, cno: 40, isGalileo: false, constellation: .gps, usedInFix: true, hasInav: false),
        SatelliteInfo(id: "BeiDou_24", svid: 24, elevation: 15, azimuth: 75, cno: 29, isGalileo: false, constellation: .beidou, usedInFix: false, hasInav: false)
    ]
    
    init() {
        _viewModel = StateObject(wrappedValue: GnssViewModel())
    }
    
    var body: some View {
        MainTabView()
    }
}

// MARK: - Readable font sizes on macOS
//
// SwiftUI text styles are small on macOS (caption2 is about 10 pt) and Dynamic Type does not
// apply there, so a Mac window is hard to read from a normal desk distance. These helpers keep
// the iOS/iPadOS sizes unchanged and use sizes close to the Windows/Linux apps on macOS
// (base text 12-13 pt, section titles 15-16 pt).
extension Font {
    #if os(macOS)
    static let macFontScale: CGFloat = 1.25
    #else
    static let macFontScale: CGFloat = 1.0
    #endif

    /// Fixed-size system font, enlarged on macOS.
    static func scaled(size: CGFloat, weight: Font.Weight = .regular, design: Font.Design = .default) -> Font {
        .system(size: size * macFontScale, weight: weight, design: design)
    }

    /// Text style with a design (for example monospaced), enlarged on macOS.
    static func styled(_ style: Font.TextStyle, design: Font.Design = .default) -> Font {
        #if os(macOS)
        return .system(size: macPointSize(for: style), weight: style == .headline ? .semibold : .regular, design: design)
        #else
        return .system(style, design: design)
        #endif
    }

    #if os(macOS)
    static func macPointSize(for style: Font.TextStyle) -> CGFloat {
        switch style {
        case .caption2: return 12
        case .caption: return 13
        case .footnote: return 13
        case .subheadline: return 14
        case .callout: return 15
        case .body: return 15
        case .headline: return 16
        case .title3: return 19
        case .title2: return 22
        case .title: return 26
        default: return 15
        }
    }
    #endif

    static var tCaption2: Font { styled(.caption2) }
    static var tCaption: Font { styled(.caption) }
    static var tFootnote: Font { styled(.footnote) }
    static var tSubheadline: Font { styled(.subheadline) }
    static var tBody: Font { styled(.body) }
    static var tHeadline: Font { styled(.headline) }
    static var tTitle3: Font { styled(.title3) }
    static var tTitle2: Font { styled(.title2) }
}
