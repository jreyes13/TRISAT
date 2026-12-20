import Foundation

/// One position for the cockpit, GPX recording and go-to guidance, from the active source only
/// (device location in mode 0, the receiver's NMEA in modes 1 and 2). Not authenticated: OSNMA trust is
/// attached separately. Same fields as Android `LocationData` (speed, track, MSL and ellipsoid altitude).
struct NavFix: Equatable {
    let time: Date
    let latitude: Double
    let longitude: Double
    /// Altitude above mean sea level, when the source gives it (CoreLocation, NMEA GGA).
    let mslAltitudeM: Double?
    /// Height above the WGS-84 ellipsoid, when known.
    let ellipsoidAltitudeM: Double?
    let speedMps: Double?
    let courseDeg: Double?
    let horizontalAccuracyM: Double?
    let verticalAccuracyM: Double?
    let satellitesInFix: Int?
    let sourceLabel: String
    let isSimulated: Bool
}

/// Great-circle navigation on a sphere of mean Earth radius (same formulas as Android `NavMath.kt`).
enum NavMath {
    static let earthRadiusM = 6_371_008.8
    static let minMovingSpeedMps = 1.0

    private static func rad(_ d: Double) -> Double { d * .pi / 180 }
    private static func deg(_ r: Double) -> Double { r * 180 / .pi }

    static func distanceM(_ lat1: Double, _ lon1: Double, _ lat2: Double, _ lon2: Double) -> Double {
        let dLat = rad(lat2 - lat1), dLon = rad(lon2 - lon1)
        let a = sin(dLat / 2) * sin(dLat / 2) + cos(rad(lat1)) * cos(rad(lat2)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * earthRadiusM * atan2(sqrt(a), sqrt(max(0, 1 - a)))
    }

    /// Initial true bearing from point 1 to point 2, 0..<360.
    static func bearingDeg(_ lat1: Double, _ lon1: Double, _ lat2: Double, _ lon2: Double) -> Double {
        let p1 = rad(lat1), p2 = rad(lat2), dl = rad(lon2 - lon1)
        let y = sin(dl) * cos(p2)
        let x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return normalize360(deg(atan2(y, x)))
    }

    /// Distance off the leg start → target; positive when the point is right of the leg.
    static func crossTrackM(_ startLat: Double, _ startLon: Double, _ endLat: Double, _ endLon: Double,
                            _ lat: Double, _ lon: Double) -> Double {
        let d13 = distanceM(startLat, startLon, lat, lon) / earthRadiusM
        let t13 = rad(bearingDeg(startLat, startLon, lat, lon))
        let t12 = rad(bearingDeg(startLat, startLon, endLat, endLon))
        return asin(sin(d13) * sin(t13 - t12)) * earthRadiusM
    }

    /// Angle above (+) or below (−) the horizontal to a point `heightDiffM` higher, `distanceM` away.
    static func verticalAngleDeg(_ distanceM: Double, _ heightDiffM: Double) -> Double {
        deg(atan2(heightDiffM, max(distanceM, 0.001)))
    }

    static func slantRangeM(_ distanceM: Double, _ heightDiffM: Double) -> Double {
        (distanceM * distanceM + heightDiffM * heightDiffM).squareRoot()
    }

    static func normalize360(_ d: Double) -> Double {
        let r = d.truncatingRemainder(dividingBy: 360)
        return r < 0 ? r + 360 : r
    }

    /// Target bearing relative to the reference direction, −180..180 (negative: turn left).
    static func relativeDeg(_ target: Double, _ reference: Double) -> Double {
        let r = normalize360(target - reference)
        return r > 180 ? r - 360 : r
    }

    static func etaSeconds(_ distanceM: Double, _ speedMps: Double?) -> Double? {
        guard let s = speedMps, s >= minMovingSpeedMps else { return nil }
        return distanceM / s
    }

    static func isMoving(_ speedMps: Double?) -> Bool { (speedMps ?? 0) >= minMovingSpeedMps }

    /// Pressure altitude in the standard atmosphere (1013.25 hPa): not QNH, not true altitude.
    static func pressureAltitudeM(hPa: Double) -> Double {
        44_330 * (1 - pow(hPa / 1013.25, 0.190263))
    }
}

enum SpeedUnit: String, CaseIterable {
    case kmh = "km/h", kt = "kt", mph = "mph", ms = "m/s"
    var perMps: Double {
        switch self {
        case .kmh: return 3.6
        case .kt: return 1.943844
        case .mph: return 2.236936
        case .ms: return 1
        }
    }
    var next: SpeedUnit { let all = Self.allCases; return all[(all.firstIndex(of: self)! + 1) % all.count] }
}

enum AltitudeUnit: String, CaseIterable {
    case m = "m", ft = "ft"
    var perMeter: Double { self == .m ? 1 : 3.280840 }
    var next: AltitudeUnit { self == .m ? .ft : .m }
}

enum DistanceFormat {
    /// Nautical miles with knots, statute miles with mph, otherwise km / m.
    static func format(_ meters: Double, unit: SpeedUnit) -> String {
        switch unit {
        case .kt: return String(format: "%.1f NM", meters / 1852)
        case .mph: return meters < 1609.344 ? String(format: "%.0f ft", meters * 3.28084) : String(format: "%.1f mi", meters / 1609.344)
        default: return meters < 1000 ? String(format: "%.0f m", meters) : String(format: "%.2f km", meters / 1000)
        }
    }

    static func eta(_ seconds: Double?) -> String {
        guard let s = seconds, s.isFinite else { return "--:--" }
        let total = Int(s.rounded())
        let h = total / 3600, m = (total % 3600) / 60, sec = total % 60
        return h > 0 ? String(format: "%d h %02d min", h, m) : String(format: "%d:%02d", m, sec)
    }
}

/// A point of interest, stored as a GPX waypoint.
struct Poi: Identifiable, Equatable, Hashable {
    let name: String
    let latitude: Double
    let longitude: Double
    /// Altitude above mean sea level, optional (needed for the vertical angle).
    let altitudeM: Double?
    var id: String { "\(name)@\(latitude),\(longitude)" }
}

/// OSNMA state of a recorded point, written as `trisat:osnma`.
enum PointTrust: String {
    case authenticated, caution, alert
    case notAuthenticated = "not-authenticated"
    case simulated
}

struct TrackPoint {
    let time: Date
    let latitude: Double
    let longitude: Double
    let altitudeM: Double?
    let altitudeIsMsl: Bool
    let speedMps: Double?
    let courseDeg: Double?
    let horizontalAccuracyM: Double?
    let trust: PointTrust
    /// Horizontal distance to the fresh OSNMA-authenticated Galileo fix, when there is one.
    let authenticatedOffsetM: Double?
}

/// GPX 1.1 writer and waypoint reader (same output as Android `Gpx.kt`).
enum Gpx {
    static let trisatNamespace = "https://trisat.jreyes13.net/gpx/1"
    static let trackEnd = "    </trkseg>\n  </trk>\n</gpx>\n"

    private static let isoFormatter: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()

    static func escape(_ s: String) -> String {
        s.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;").replacingOccurrences(of: "\"", with: "&quot;")
            .replacingOccurrences(of: "'", with: "&apos;")
    }

    static func header(version: String) -> String {
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" creator="TRISAT \(escape(version))" xmlns="http://www.topografix.com/GPX/1/1" xmlns:trisat="\(trisatNamespace)">

        """
    }

    static func trackStart(name: String, start: Date) -> String {
        "  <metadata><time>\(isoFormatter.string(from: start))</time></metadata>\n  <trk>\n    <name>\(escape(name))</name>\n    <trkseg>\n"
    }

    static func trackPoint(_ p: TrackPoint) -> String {
        var s = String(format: "      <trkpt lat=\"%.7f\" lon=\"%.7f\">", p.latitude, p.longitude)
        if let a = p.altitudeM { s += String(format: "<ele>%.1f</ele>", a) }
        s += "<time>\(isoFormatter.string(from: p.time))</time><extensions><trisat:osnma>\(p.trust.rawValue)</trisat:osnma>"
        if let o = p.authenticatedOffsetM { s += String(format: "<trisat:authOffsetM>%.1f</trisat:authOffsetM>", o) }
        if p.altitudeM != nil { s += "<trisat:altRef>\(p.altitudeIsMsl ? "msl" : "ellipsoid")</trisat:altRef>" }
        if let v = p.speedMps { s += String(format: "<trisat:speedMps>%.2f</trisat:speedMps>", v) }
        if let c = p.courseDeg { s += String(format: "<trisat:courseDeg>%.1f</trisat:courseDeg>", c) }
        if let h = p.horizontalAccuracyM { s += String(format: "<trisat:hAccM>%.1f</trisat:hAccM>", h) }
        return s + "</extensions></trkpt>\n"
    }

    static func waypoints(_ pois: [Poi], version: String) -> String {
        var s = header(version: version)
        for p in pois {
            s += String(format: "  <wpt lat=\"%.7f\" lon=\"%.7f\">", p.latitude, p.longitude)
            if let a = p.altitudeM { s += String(format: "<ele>%.1f</ele>", a) }
            s += "<name>\(escape(p.name))</name></wpt>\n"
        }
        return s + "</gpx>\n"
    }

    enum ReadError: Error { case doctypeRefused, invalidXml }

    /// Reads `wpt` and `rtept` points. Documents with a DTD are refused (no entity expansion).
    static func readWaypoints(_ data: Data) throws -> [Poi] {
        let head = String(decoding: data.prefix(4096), as: UTF8.self)
        if head.range(of: "<!DOCTYPE", options: .caseInsensitive) != nil || head.contains("<!ENTITY") {
            throw ReadError.doctypeRefused
        }
        let reader = WaypointReader()
        let parser = XMLParser(data: data)
        parser.shouldResolveExternalEntities = false
        parser.delegate = reader
        guard parser.parse() else { throw ReadError.invalidXml }
        return reader.pois
    }

    private final class WaypointReader: NSObject, XMLParserDelegate {
        var pois: [Poi] = []
        private var lat: Double?, lon: Double?, ele: Double?, name: String?
        private var inPoint = false
        private var text = ""

        func parser(_ parser: XMLParser, didStartElement element: String, namespaceURI: String?,
                    qualifiedName: String?, attributes: [String: String] = [:]) {
            let local = element.split(separator: ":").last.map(String.init) ?? element
            if local == "wpt" || local == "rtept" {
                inPoint = true
                lat = attributes["lat"].flatMap(Double.init)
                lon = attributes["lon"].flatMap(Double.init)
                ele = nil; name = nil
            }
            text = ""
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) { text += string }

        func parser(_ parser: XMLParser, didEndElement element: String, namespaceURI: String?, qualifiedName: String?) {
            let local = element.split(separator: ":").last.map(String.init) ?? element
            guard inPoint else { return }
            switch local {
            case "ele": ele = Double(text.trimmingCharacters(in: .whitespacesAndNewlines))
            case "name": name = text.trimmingCharacters(in: .whitespacesAndNewlines)
            case "wpt", "rtept":
                inPoint = false
                if let lat, let lon, (-90...90).contains(lat), (-180...180).contains(lon) {
                    let n = (name?.isEmpty == false) ? name! : "WPT \(pois.count + 1)"
                    pois.append(Poi(name: n, latitude: lat, longitude: lon, altitudeM: ele))
                }
            default: break
            }
        }
    }
}

/// Accepts "lat, lon" in the first field, or one value per field. Nil when out of range.
func parseCoordinates(_ latText: String, _ lonText: String) -> (Double, Double)? {
    let clean = { (s: String) in s.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: "°", with: "") }
    var latS = clean(latText), lonS = clean(lonText)
    if lonS.isEmpty {
        let parts = latS.split(whereSeparator: { $0 == "," || $0 == ";" || $0 == " " }).filter { !$0.isEmpty }
        guard parts.count == 2 else { return nil }
        latS = String(parts[0]); lonS = String(parts[1])
    }
    guard let lat = Double(latS), let lon = Double(lonS), (-90...90).contains(lat), (-180...180).contains(lon) else { return nil }
    return (lat, lon)
}
