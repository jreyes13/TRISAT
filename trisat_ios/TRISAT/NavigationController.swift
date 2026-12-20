import Foundation
import Combine
import CoreLocation
#if os(iOS)
import CoreMotion
#endif

/// Cockpit state: preferences, points of interest, go-to target, GPX route recording and the recent trail.
/// Fed by `GnssViewModel.navFix`; the session log is separate. Same behaviour as Android `NavigationController.kt`.
final class NavigationController: ObservableObject {
    struct Preferences: Equatable {
        var speedUnit: SpeedUnit = .kmh
        var altitudeUnit: AltitudeUnit = .m
        var mapTiles = true
        var levelPitchDeg = 0.0
        var levelRollDeg = 0.0
    }

    struct ActiveTarget: Equatable {
        let poi: Poi
        let legStartLat: Double?
        let legStartLon: Double?
    }

    struct RecordingState: Equatable {
        let fileName: String
        let startedAt: Date
        var points: Int
        var distanceM: Double
    }

    struct RouteFile: Identifiable, Equatable {
        let url: URL
        let sizeBytes: Int
        let modified: Date
        var id: URL { url }
        var name: String { url.lastPathComponent }
    }

    struct TrailPoint: Equatable {
        let latitude: Double
        let longitude: Double
        let trust: PointTrust
    }

    @Published var preferences = Preferences() { didSet { savePreferences() } }
    @Published private(set) var pois: [Poi] = []
    @Published private(set) var target: ActiveTarget?
    @Published private(set) var recording: RecordingState?
    @Published private(set) var routes: [RouteFile] = []
    @Published private(set) var trail: [TrailPoint] = []
    @Published private(set) var verticalSpeedMps: Double?
    @Published private(set) var lastError: String?

    let sensors = OrientationSensors()
    let appVersion: String

    private let defaults = UserDefaults.standard
    private var writer: FileHandle?
    private var lastPointAt: Date?
    private var lastRecorded: (lat: Double, lon: Double)?
    private var altitudeHistory: [(Date, Double)] = []
    private static let trailMax = 20_000
    private static let trailWindow: TimeInterval = 30 * 60
    private var trailTimes: [Date] = []

    private var baseDir: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Navigation", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }
    var routesDir: URL {
        let dir = baseDir.appendingPathComponent("Routes", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }
    private var poiFile: URL { baseDir.appendingPathComponent("poi.gpx") }

    init() {
        appVersion = (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String) ?? "?"
        loadPreferences()
        loadPois()
        repairUnfinishedRoutes()
        refreshRoutes()
        if let id = defaults.string(forKey: "nav.activePoi"), let poi = pois.first(where: { $0.id == id }) {
            target = ActiveTarget(poi: poi, legStartLat: nil, legStartLon: nil)
        }
    }

    // MARK: - Fixes

    /// One point per 0.9 s at most. `trust` comes from `PositionTrust`; `authFix` is the fresh OSNMA fix, if any.
    func onFix(_ fix: NavFix, trust: PositionTrust, authFix: AuthenticatedPositionFix?, now: Date) {
        if let last = lastPointAt, fix.time.timeIntervalSince(last) < 0.9, fix.time >= last { return }
        lastPointAt = fix.time

        let pointTrust: PointTrust
        if fix.isSimulated { pointTrust = .simulated } else {
            switch trust.level {
            case .authenticated: pointTrust = .authenticated
            case .caution: pointTrust = .caution
            case .alert: pointTrust = .alert
            case .notAuthenticated: pointTrust = .notAuthenticated
            }
        }
        var authOffset: Double?
        if let a = authFix, now.timeIntervalSince(a.receivedAt) <= PositionTrust.maxAge {
            authOffset = NavMath.distanceM(fix.latitude, fix.longitude, a.latitudeDeg, a.longitudeDeg)
        }

        // Vertical speed from the GNSS altitude over the last 10 s
        if let alt = fix.mslAltitudeM ?? fix.ellipsoidAltitudeM {
            altitudeHistory.append((fix.time, alt))
            altitudeHistory.removeAll { fix.time.timeIntervalSince($0.0) > 10 }
            if let first = altitudeHistory.first, fix.time.timeIntervalSince(first.0) >= 4 {
                verticalSpeedMps = (alt - first.1) / fix.time.timeIntervalSince(first.0)
            }
        } else {
            verticalSpeedMps = nil
        }

        trail.append(TrailPoint(latitude: fix.latitude, longitude: fix.longitude, trust: pointTrust))
        trailTimes.append(fix.time)
        if recording == nil {
            while let t = trailTimes.first, fix.time.timeIntervalSince(t) > Self.trailWindow {
                trailTimes.removeFirst(); trail.removeFirst()
            }
        }
        if trail.count > Self.trailMax { trail.removeFirst(trail.count - Self.trailMax); trailTimes.removeFirst(trailTimes.count - Self.trailMax) }

        guard let writer, var rec = recording else { return }
        let point = TrackPoint(time: fix.time, latitude: fix.latitude, longitude: fix.longitude,
                               altitudeM: fix.mslAltitudeM ?? fix.ellipsoidAltitudeM,
                               altitudeIsMsl: fix.mslAltitudeM != nil, speedMps: fix.speedMps, courseDeg: fix.courseDeg,
                               horizontalAccuracyM: fix.horizontalAccuracyM, trust: pointTrust,
                               authenticatedOffsetM: authOffset)
        writer.write(Data(Gpx.trackPoint(point).utf8))
        if let prev = lastRecorded { rec.distanceM += NavMath.distanceM(prev.lat, prev.lon, fix.latitude, fix.longitude) }
        lastRecorded = (fix.latitude, fix.longitude)
        rec.points += 1
        recording = rec
    }

    // MARK: - GPX recording

    func startRecording() {
        guard recording == nil else { return }
        let start = Date()
        let f = DateFormatter()
        f.dateFormat = "yyyyMMdd_HHmmss"
        f.locale = Locale(identifier: "en_US_POSIX")
        let name = "\(f.string(from: start))_TRISAT.gpx"
        let url = routesDir.appendingPathComponent(name)
        let head = Gpx.header(version: appVersion) + Gpx.trackStart(name: "TRISAT \(name.dropLast(4))", start: start)
        guard FileManager.default.createFile(atPath: url.path, contents: Data(head.utf8)),
              let handle = try? FileHandle(forWritingTo: url) else {
            lastError = "Could not create the route file"
            return
        }
        handle.seekToEndOfFile()
        writer = handle
        lastRecorded = nil
        // Keep the trail of this recording only
        trail.removeAll(); trailTimes.removeAll()
        recording = RecordingState(fileName: name, startedAt: start, points: 0, distanceM: 0)
    }

    func stopRecording() {
        guard let writer else { return }
        writer.write(Data(Gpx.trackEnd.utf8))
        try? writer.close()
        self.writer = nil
        recording = nil
        refreshRoutes()
    }

    func refreshRoutes() {
        let keys: [URLResourceKey] = [.fileSizeKey, .contentModificationDateKey]
        let files = (try? FileManager.default.contentsOfDirectory(at: routesDir, includingPropertiesForKeys: keys)) ?? []
        routes = files.filter { $0.pathExtension == "gpx" }.map { url in
            let v = try? url.resourceValues(forKeys: Set(keys))
            return RouteFile(url: url, sizeBytes: v?.fileSize ?? 0, modified: v?.contentModificationDate ?? .distantPast)
        }.sorted { $0.modified > $1.modified }
    }

    func deleteRoute(_ route: RouteFile) {
        guard recording?.fileName != route.name else { return }
        try? FileManager.default.removeItem(at: route.url)
        refreshRoutes()
    }

    /// Closes route files left open when the app was killed while recording.
    private func repairUnfinishedRoutes() {
        let files = (try? FileManager.default.contentsOfDirectory(at: routesDir, includingPropertiesForKeys: nil)) ?? []
        for url in files where url.pathExtension == "gpx" {
            guard let handle = try? FileHandle(forUpdating: url) else { continue }
            let size = handle.seekToEndOfFile()
            handle.seek(toFileOffset: size > 64 ? size - 64 : 0)
            let tail = String(decoding: handle.readDataToEndOfFile(), as: UTF8.self)
            if !tail.contains("</gpx>") {
                handle.seekToEndOfFile()
                handle.write(Data(Gpx.trackEnd.utf8))
            }
            try? handle.close()
        }
    }

    // MARK: - Points of interest

    func addPoi(_ poi: Poi) {
        pois.removeAll { $0.id == poi.id }
        pois.append(poi)
        savePois()
    }

    func deletePoi(_ poi: Poi) {
        pois.removeAll { $0.id == poi.id }
        if target?.poi == poi { setTarget(nil, from: nil) }
        savePois()
    }

    /// The leg starts where the target is chosen (for the cross-track distance).
    func setTarget(_ poi: Poi?, from: NavFix?) {
        target = poi.map { ActiveTarget(poi: $0, legStartLat: from?.latitude, legStartLon: from?.longitude) }
        defaults.set(poi?.id, forKey: "nav.activePoi")
    }

    /// Returns how many points were added.
    func importPois(from url: URL) throws -> Int {
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        let imported = try Gpx.readWaypoints(Data(contentsOf: url))
        for p in imported { pois.removeAll { $0.id == p.id }; pois.append(p) }
        savePois()
        return imported.count
    }

    var poisGpx: String { Gpx.waypoints(pois, version: appVersion) }

    private func loadPois() {
        guard let data = try? Data(contentsOf: poiFile) else { return }
        pois = (try? Gpx.readWaypoints(data)) ?? []
    }

    private func savePois() {
        try? Data(poisGpx.utf8).write(to: poiFile, options: .atomic)
    }

    // MARK: - Preferences

    private func loadPreferences() {
        var p = Preferences()
        if let s = defaults.string(forKey: "nav.speedUnit"), let u = SpeedUnit(rawValue: s) { p.speedUnit = u }
        if let s = defaults.string(forKey: "nav.altitudeUnit"), let u = AltitudeUnit(rawValue: s) { p.altitudeUnit = u }
        if defaults.object(forKey: "nav.mapTiles") != nil { p.mapTiles = defaults.bool(forKey: "nav.mapTiles") }
        p.levelPitchDeg = defaults.double(forKey: "nav.levelPitch")
        p.levelRollDeg = defaults.double(forKey: "nav.levelRoll")
        preferences = p
    }

    private func savePreferences() {
        defaults.set(preferences.speedUnit.rawValue, forKey: "nav.speedUnit")
        defaults.set(preferences.altitudeUnit.rawValue, forKey: "nav.altitudeUnit")
        defaults.set(preferences.mapTiles, forKey: "nav.mapTiles")
        defaults.set(preferences.levelPitchDeg, forKey: "nav.levelPitch")
        defaults.set(preferences.levelRollDeg, forKey: "nav.levelRoll")
    }
}

/// Compass (CoreLocation heading), phone tilt (CoreMotion gravity) and barometer (CMAltimeter).
/// All phone sensors: never authenticated, and the compass is deflected by a car or aircraft.
/// On macOS none of them exist and the state stays empty.
final class OrientationSensors: NSObject, ObservableObject {
    struct State: Equatable {
        var hasCompass = false
        var magneticHeadingDeg: Double?
        var trueHeadingDeg: Double?
        var headingAccuracyDeg: Double?
        var upright = false
        var pitchDeg = 0.0
        var rollDeg = 0.0
        var hasTilt = false
        var hasBarometer = false
        var pressureHpa: Double?
        var pressureAltitudeM: Double? { pressureHpa.map { NavMath.pressureAltitudeM(hPa: $0) } }
    }

    @Published private(set) var state = State()
    private var users = 0
    #if os(iOS)
    private let locationManager = CLLocationManager()
    private let motion = CMMotionManager()
    private let altimeter = CMAltimeter()
    #endif

    override init() {
        super.init()
        #if os(iOS)
        locationManager.delegate = self
        locationManager.headingFilter = 1
        state.hasCompass = CLLocationManager.headingAvailable()
        state.hasTilt = motion.isDeviceMotionAvailable
        state.hasBarometer = CMAltimeter.isRelativeAltitudeAvailable()
        #endif
    }

    func acquire() {
        users += 1
        guard users == 1 else { return }
        #if os(iOS)
        if state.hasCompass { locationManager.startUpdatingHeading() }
        if state.hasTilt {
            motion.deviceMotionUpdateInterval = 1.0 / 20
            motion.startDeviceMotionUpdates(to: .main) { [weak self] m, _ in
                guard let self, let g = m?.gravity else { return }
                var s = self.state
                // Upright (phone in a holder facing you) when gravity lies mostly along the screen's long axis
                s.upright = abs(g.z) < 0.7
                if s.upright {
                    s.pitchDeg = atan2(g.z, -g.y) * 180 / .pi
                    s.rollDeg = atan2(g.x, -g.y) * 180 / .pi
                } else {
                    s.pitchDeg = atan2(-g.y, -g.z) * 180 / .pi
                    s.rollDeg = atan2(g.x, -g.z) * 180 / .pi
                }
                self.state = s
            }
        }
        if state.hasBarometer {
            altimeter.startRelativeAltitudeUpdates(to: .main) { [weak self] data, _ in
                guard let self, let kPa = data?.pressure.doubleValue else { return }
                self.state.pressureHpa = kPa * 10
            }
        }
        #endif
    }

    func release() {
        users = max(0, users - 1)
        guard users == 0 else { return }
        #if os(iOS)
        locationManager.stopUpdatingHeading()
        motion.stopDeviceMotionUpdates()
        altimeter.stopRelativeAltitudeUpdates()
        #endif
    }
}

#if os(iOS)
extension OrientationSensors: CLLocationManagerDelegate {
    func locationManager(_ manager: CLLocationManager, didUpdateHeading newHeading: CLHeading) {
        var s = state
        s.headingAccuracyDeg = newHeading.headingAccuracy >= 0 ? newHeading.headingAccuracy : nil
        guard newHeading.headingAccuracy >= 0 else {
            s.magneticHeadingDeg = nil; s.trueHeadingDeg = nil; state = s; return
        }
        s.magneticHeadingDeg = newHeading.magneticHeading
        s.trueHeadingDeg = newHeading.trueHeading >= 0 ? newHeading.trueHeading : nil
        state = s
    }

    func locationManagerShouldDisplayHeadingCalibration(_ manager: CLLocationManager) -> Bool { true }
}
#endif
