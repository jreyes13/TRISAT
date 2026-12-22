import Foundation
import Combine

/// One satellite of a CelesTrak element set (TLE).
struct TleData: Identifiable, Codable {
    let name: String
    let constellation: String
    let line1: String
    let line2: String

    /// The number receivers use (PRN, SV ID or GLONASS slot); nil when the satellite has none.
    let number: Int?
    /// Nil when the two lines are damaged or describe another kind of orbit.
    let orbit: Sgp4DeepSpace?

    var id: String { "\(constellation)_\(line1.prefix(7))" }

    private enum CodingKeys: String, CodingKey { case name, constellation, line1, line2 }

    init(name: String, constellation: String, line1: String, line2: String) {
        self.name = name
        self.constellation = constellation
        self.line1 = line1
        self.line2 = line2
        number = GnssSatelliteNumbers.number(name: name, constellation: constellation)
        orbit = Sgp4DeepSpace(line1: line1, line2: line2)
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        try self.init(name: c.decode(String.self, forKey: .name), constellation: c.decode(String.self, forKey: .constellation),
                      line1: c.decode(String.self, forKey: .line1), line2: c.decode(String.self, forKey: .line2))
    }
}

/// Downloads the element sets of the four constellations and keeps the last ones. There is no built-in catalogue: without
/// a download there is no predicted sky.
@MainActor
class TleDownloader: ObservableObject {
    static let noDataText = "No TLE data: download it to see the predicted sky"

    @Published var isDownloading: Bool = false
    @Published var lastDownloadDate: Date?
    @Published var totalTleCount: Int = 0
    @Published var galileoCount: Int = 0
    @Published var gpsCount: Int = 0
    @Published var glonassCount: Int = 0
    @Published var beidouCount: Int = 0
    @Published var downloadStatusText: String = TleDownloader.noDataText
    @Published var parsedTles: [TleData] = []

    var formattedLastDownloadDate: String {
        guard let date = lastDownloadDate else { return "never" }
        let formatter = DateFormatter()
        formatter.dateStyle = .medium
        formatter.timeStyle = .short
        return formatter.string(from: date)
    }

    /// Age of the orbits themselves (median epoch), which is what decides how good the prediction is.
    var orbitAgeText: String? {
        let epochs = parsedTles.compactMap { $0.orbit?.epoch }.sorted()
        guard !epochs.isEmpty else { return nil }
        let days = max(0, Int(Date().timeIntervalSince(epochs[epochs.count / 2]) / 86400))
        return days > 14 ? "Orbits \(days) days old: refresh them" : "Orbits \(days) days old"
    }

    private static let celestrakGroups: [(constellation: String, group: String)] = [
        ("GALILEO", "galileo"), ("GPS", "gps-ops"), ("GLONASS", "glo-ops"), ("BEIDOU", "beidou")
    ]
    private static let cacheKey = "TRISAT_CACHED_TLES_V3"
    private static let cacheDateKey = "TRISAT_TLE_LAST_DATE_V3"

    init() {
        // The V2 cache could hold satellites of the old made-up catalogue
        UserDefaults.standard.removeObject(forKey: "TRISAT_CACHED_TLES_V2")
        UserDefaults.standard.removeObject(forKey: "TRISAT_TLE_LAST_DATE_V2")
        if let data = UserDefaults.standard.data(forKey: Self.cacheKey),
           let cached = try? JSONDecoder().decode([TleData].self, from: data), !cached.isEmpty {
            lastDownloadDate = UserDefaults.standard.object(forKey: Self.cacheDateKey) as? Date
            apply(cached, status: "TLE orbits loaded (\(cached.count) satellites)")
        }
    }

    /// A constellation that cannot be downloaded keeps the orbits it had.
    func fetchAllTleOrbits() async {
        guard !isDownloading else { return }
        isDownloading = true
        defer { isDownloading = false }
        downloadStatusText = "Fetching Galileo, GPS, GLONASS & BeiDou TLEs..."

        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 6.0
        config.timeoutIntervalForResource = 10.0
        let session = URLSession(configuration: config)

        var tles: [TleData] = []
        var failed: [String] = []
        for (constellation, group) in Self.celestrakGroups {
            var fresh: [TleData] = []
            if let url = URL(string: "https://celestrak.org/NORAD/elements/gp.php?GROUP=\(group)&FORMAT=tle"),
               let (data, response) = try? await session.data(from: url), (response as? HTTPURLResponse)?.statusCode == 200 {
                fresh = Self.parse(String(decoding: data, as: UTF8.self), constellation: constellation)
            }
            if fresh.isEmpty {
                failed.append(constellation)
                tles += parsedTles.filter { $0.constellation == constellation }
            } else {
                tles += fresh
            }
        }

        if failed.count == Self.celestrakGroups.count {
            downloadStatusText = tles.isEmpty ? "Download failed. " + Self.noDataText : "Download failed: the previous orbits are kept"
            return
        }
        lastDownloadDate = Date()
        apply(tles, status: failed.isEmpty ? "TLE orbits loaded (\(tles.count) satellites)"
                                           : "TLE orbits loaded (\(tles.count) satellites). Not downloaded: \(failed.joined(separator: ", "))")
        if let encoded = try? JSONEncoder().encode(tles) {
            UserDefaults.standard.set(encoded, forKey: Self.cacheKey)
            UserDefaults.standard.set(lastDownloadDate, forKey: Self.cacheDateKey)
        }
    }

    private func apply(_ tles: [TleData], status: String) {
        parsedTles = tles
        totalTleCount = tles.count
        galileoCount = tles.filter { $0.constellation == "GALILEO" }.count
        gpsCount = tles.filter { $0.constellation == "GPS" }.count
        glonassCount = tles.filter { $0.constellation == "GLONASS" }.count
        beidouCount = tles.filter { $0.constellation == "BEIDOU" }.count
        downloadStatusText = status
    }

    /// Groups of name, line 1 and line 2. Sets with a wrong checksum are left out.
    static func parse(_ text: String, constellation: String) -> [TleData] {
        let lines = text.components(separatedBy: .newlines).map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        guard lines.count >= 3 else { return [] }
        return (2..<lines.count).compactMap { i in
            guard lines[i - 1].hasPrefix("1 "), lines[i].hasPrefix("2 ") else { return nil }
            let tle = TleData(name: lines[i - 2], constellation: constellation, line1: lines[i - 1], line2: lines[i])
            return tle.orbit == nil ? nil : tle
        }
    }
}

/// The number a receiver gives to a satellite, from its name in the CelesTrak element sets.
/// The same tables are in `GnssSatelliteNumbers.kt`, `GnssSatelliteNumbers.cs` and `trisat_web/src/core/orbitMath.ts`.
nonisolated enum GnssSatelliteNumbers {
    /// Galileo SV ID by GSAT number. European GNSS Service Centre, constellation information, 2026-12-22.
    private static let galileo: [Int: Int] = [
        101: 11, 102: 12, 103: 19, 104: 20, 201: 18, 202: 14, 203: 26, 204: 22, 205: 24, 206: 30, 207: 7, 208: 8,
        209: 9, 210: 1, 211: 2, 212: 3, 213: 4, 214: 5, 215: 21, 216: 25, 217: 27, 218: 31, 219: 36, 220: 13,
        221: 15, 222: 33, 223: 34, 224: 10, 225: 29, 226: 23, 227: 6, 232: 16, 233: 28, 234: 32
    ]

    /// Galileo satellites in orbit but out of service on that date ("NOT USABLE").
    static let galileoOutOfService: Set<Int> = [1, 9, 14, 18, 22]

    /// GLONASS orbital slot by satellite number. In December 2026 a ZED-F9P reported these slots within 1 degree of the
    /// predicted satellite (1 and 13 within 5 degrees); 3 and 18 were not heard and come from the spacing inside the plane.
    /// Spares without a slot (720 and 733 on 2026-12-22) are left out: they have no number.
    private static let glonass: [Int: Int] = [
        730: 1, 747: 2, 744: 3, 759: 4, 756: 5, 704: 6, 745: 7, 703: 8, 702: 9, 723: 10, 705: 11, 758: 12,
        721: 13, 752: 14, 757: 15, 761: 16, 751: 17, 754: 18, 707: 19, 708: 20, 755: 21, 706: 22, 760: 24
    ]

    /// Nil when the name gives no number: a number is never made up from the order in the file.
    static func number(name: String, constellation: String) -> Int? {
        switch constellation.uppercased() {
        case "GALILEO": return digits(#"GSAT(\d{4})"#, name).flatMap { galileo[$0] }
        case "GPS": return digits(#"PRN\s*(\d{1,2})"#, name)
        case "GLONASS": return digits(#"\((\d{3})K?\)"#, name).flatMap { glonass[$0] }
        case "BEIDOU": return digits(#"\(C(\d{1,2})\)"#, name)
        default: return nil
        }
    }

    private static func digits(_ pattern: String, _ text: String) -> Int? {
        guard let regex = try? NSRegularExpression(pattern: pattern, options: .caseInsensitive),
              let m = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
              let r = Range(m.range(at: 1), in: text) else { return nil }
        return Int(text[r])
    }
}
