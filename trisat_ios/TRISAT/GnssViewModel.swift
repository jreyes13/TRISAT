import Foundation
import CoreLocation
import Combine

/// Interactive RF & Cryptographic Threat Simulation Modes
enum SimulatedThreatMode: String, CaseIterable, Identifiable {
    case nominal = "Nominal"
    case jamming = "Jamming"
    case spoofing = "Spoofing"
    case meaconing = "Meaconing"
    case osnmaFailure = "OSNMA Fail"

    var id: String { rawValue }

    var iconName: String {
        switch self {
        case .nominal: return "checkmark.shield.fill"
        case .jamming: return "wifi.exclamationmark"
        case .spoofing: return "exclamationmark.triangle.fill"
        case .meaconing: return "clock.badge.exclamationmark.fill"
        case .osnmaFailure: return "key.slash.fill"
        }
    }

    var badgeText: String {
        switch self {
        case .nominal: return "NO SIMULATION"
        case .jamming: return "SIMULATED JAMMING"
        case .spoofing: return "SIMULATED SPOOFING"
        case .meaconing: return "SIMULATED MEACONING"
        case .osnmaFailure: return "SIMULATED OSNMA FAILURE"
        }
    }

    var summaryDescription: String {
        switch self {
        case .nominal:
            return "No simulated attack. The cards below say what TRISAT checks with the data it receives, and what it does not check."
        case .jamming:
            return "Simulation. Broadband L1/E1/E6 noise floor injection (+18 dB AGC saturation): C/N0 drops by ~22 dB-Hz across visible satellites, degrading 3D fix geometry."
        case .spoofing:
            return "Simulation. Coherent false-signal injection: unnaturally uniform high C/N0 (50–52 dB-Hz), synthetic azimuth clustering, and ±48.5 m $GPGST pseudorange residual divergence."
        case .meaconing:
            return "Simulation. Delayed RF rebroadcast attack (+420 ns clock bias): spatial skyplot displacement, abnormal DGPS age drift, and pseudorange rate jump."
        case .osnmaFailure:
            return "Simulation. Galileo E1-B I/NAV navigation data manipulation with forged 40-bit OSNMA MACK tag: caught immediately by HMAC-SHA-256 ADKD=0/4 verification."
        }
    }
}

@MainActor
class GnssViewModel: ObservableObject {
    private let repository: GnssRepository
    let bluetoothManager: BluetoothManager
    let tleDownloader = TleDownloader()
    private var cancellables = Set<AnyCancellable>()
    private var trackingTimer: Timer?
    private var trackingTickCount: Int = 0

    // Device Physical Location (Default: User's Actual Current Location via CoreLocation)
    @Published var locationText: String = "Acquiring Device Coordinates..."
    @Published var accuracyText: String = "Searching Location Services..."
    @Published var currentCoordinate: CLLocationCoordinate2D = CLLocationCoordinate2D(latitude: 40.416775, longitude: -3.703790)
    @Published var hasAcquiredRealLocation: Bool = false
    @Published var messages: [GalileoINavMessage] = []

    // Mode: 0 = Internal GNSS (Real Location & Satellite Tracking), 1 = External BLE / USB / SDR Bridge, 2 = CelesTrak TLE Orbit Simulation
    @Published var selectedMode: Int = 0 {
        didSet {
            guard selectedMode != oldValue else { return }
            clearPrecisionMetrics()
            clearNavFix()
            // A device that does not move may take long to report its place again
            if selectedMode == 0, let loc = repository.lastLocation { publishDeviceFix(loc) }
        }
    }
    @Published var timeOffsetHours: Double = 0.0

    // Constellation Filters (All 4 Active by Default)
    @Published var isGalileoEnabled: Bool = true
    @Published var isGpsEnabled: Bool = true
    @Published var isGlonassEnabled: Bool = true
    @Published var isBeidouEnabled: Bool = true

    // Interactive Threat Simulation Mode
    @Published var simulatedThreatMode: SimulatedThreatMode = .nominal {
        didSet { if simulatedThreatMode != oldValue { clearPrecisionMetrics() } }
    }

    // Assisted OSNMA Client State (Open-Source HTTP JSON API)
    private let assistedOsnmaClient = AssistedOsnmaClient()
    private var networkClockOffsetSeconds: TimeInterval = 0.0
    @Published var assistedOsnmaUrl: String = "http://127.0.0.1:8095"
    @Published var isAssistedOsnmaConnected: Bool = false
    @Published var assistedOsnmaStatusText: String = "Disconnected"
    @Published var assistedGstBanner: String = "Independent GST: Unsynced"
    @Published var assistedBitwiseBanner: String = "Bitwise Cross-Check: Standby"
    @Published var assistedOsnmaMaterial: AssistedOsnmaMaterial? = nil
    @Published var assistedOsnmaAuthStatus: OsnmaAuthStatus = .notAvailable
    @Published var isTimeSpoofingSuspected: Bool = false
    /// Latest difference between the Galileo time received and the clock of this device; nil until a page carries it.
    @Published var gstClockDifferenceSeconds: Double?
    @Published var bitwiseMatchedCount: Int = 0
    @Published var bitwiseMismatchCount: Int = 0
    @Published var lastBitwiseReason: String? = nil

    // Live OSNMA verification on this device (trust anchor: local key XML files only)
    private(set) var osnmaVerifier = OsnmaLiveVerifier()
    private let pvtSolver = GalileoPvtSolver()

    /// Weak-signal mode: the authenticated position accepts E1 signals down to 30 dB-Hz instead of 35.
    /// Off by default; weaker signals are more often reflected, so the fix is less accurate.
    @Published var acceptWeakSignals: Bool = UserDefaults.standard.bool(forKey: GnssViewModel.weakSignalsKey) {
        didSet {
            guard acceptWeakSignals != oldValue else { return }
            UserDefaults.standard.set(acceptWeakSignals, forKey: GnssViewModel.weakSignalsKey)
            applyCnoThreshold()
            lastLoggedAuthPvtReason = nil
            logSystem("[AUTH-PVT] Minimum E1 C/N0 for the authenticated position: \(pvtSolver.minCnoDbHz) dB-Hz"
                      + (acceptWeakSignals ? " (weak-signal mode)" : ""))
        }
    }
    private static let weakSignalsKey = "authPvtAcceptWeakSignals"
    var authPvtMinCnoDbHz: Int { pvtSolver.minCnoDbHz }

    private func applyCnoThreshold() {
        pvtSolver.minCnoDbHz = acceptWeakSignals ? GalileoPvtSolver.weakSignalMinCnoDbHz : GalileoPvtSolver.defaultMinCnoDbHz
    }
    @Published var osnmaLiveSummary = OsnmaLiveSummary()
    @Published var osnmaLiveEvents: [OsnmaLiveEvent] = []
    @Published var euspaAnchors: EuspaTrustAnchors? = nil
    @Published var euspaKeyStatusText: String = "No public key loaded: live OSNMA authentication is off."
    // Galileo position computed only from OSNMA-authenticated ephemerides (pseudoranges from UBX-RXM-RAWX)
    @Published var authenticatedFix: AuthenticatedPositionFix? = nil
    @Published var authPvtStatusText: String = "Waiting for OSNMA-authenticated ephemerides and UBX-RXM-RAWX pseudoranges."
    /// First fix computed from authenticated navigation data, green or not.
    @Published var firstAuthenticatedFixAt: Date? = nil
    /// First green fix (PositionTrust.isAdmissible): the session's first authenticated position.
    @Published var firstAdmissibleFixAt: Date? = nil
    /// First and latest Galileo E1-B page given to the OSNMA verifier (start lights: wait time and signal).
    @Published var firstOsnmaPageAt: Date? = nil
    @Published var lastOsnmaPageAt: Date? = nil
    /// Latest GGA with a fix from the external receiver, and the Galileo satellites of its latest GSA.
    @Published var lastReceiverFixAt: Date? = nil
    @Published var receiverGalileoSvidsInFix: Set<Int> = []
    @Published var rawxEpochCount: Int = 0
    /// Lines dropped because their NMEA checksum did not match (audit F25), whatever transport carried them.
    @Published var rejectedTransportCount: Int = 0
    // Per-session text log in the TRISAT for Windows format (read by the web Log Analyzer)
    let sessionLog: SessionLogWriter
    private var clockEvidence = ClockEvidence()
    private var lastLoggedOsnmaStatus: String?
    private var lastLoggedAuthPvtReason: String?
    private var authFixCount = 0
    private var receiverReference: (latDeg: Double, lonDeg: Double, heightM: Double)? = nil

    // Differential & NMEA Telemetry Metrics
    @Published var fixTypeDesc: String = "3D Autonomous GNSS"
    @Published var numSatellitesInFix: Int = 0
    // "--" until the receiver sends them (GSA, GGA, GST) or, for the DOP, until it is computed from the predicted sky
    @Published var hdopValue: String = "--"
    @Published var pdopValue: String = "--"
    @Published var vdopValue: String = "--"
    @Published var dgpsAge: String = "N/A"
    @Published var dgpsStationId: String = "N/A"
    @Published var gstRmsError: String = "--"
    @Published var gstLatLonErr: String = "--"
    /// The DOP values shown were computed from the predicted sky, not sent by a receiver.
    private var isDopPredicted = false

    // Unified Authoritative Tracking Channel Table (Key: "Galileo_2", "GPS_8", etc.)
    @Published var displayedSatellites: [SatelliteInfo] = []

    // Live Unfiltered Satellites from External Bridge / Hardware
    var liveBridgeSatellites: [SatelliteInfo] = []
    @Published var isSimulatedTelemetry = false
    /// Where the predicted sky of mode 2 is seen from, when it is not the current position (`trisat_mac`).
    @Published var predictedSkyObserver: CLLocationCoordinate2D?

    /// Cockpit position from the active source (device location in mode 0, receiver NMEA in modes 1-2).
    @Published private(set) var navFix: NavFix? = nil
    let navigation = NavigationController()
    private var lastRmc: (speedMps: Double, courseDeg: Double?, at: Date)?
    private var lastGstAccuracy: (h: Double, v: Double?, at: Date)?

    private func publishNavFix(_ fix: NavFix) {
        navFix = fix
        navigation.onFix(fix, trust: positionTrust(now: currentTime), authFix: authenticatedFix, now: currentTime)
    }

    private func publishDeviceFix(_ loc: CLLocation) {
        // CoreLocation: altitude is above mean sea level, ellipsoidalAltitude above WGS-84
        let hasAlt = loc.verticalAccuracy >= 0
        publishNavFix(NavFix(
            time: loc.timestamp, latitude: loc.coordinate.latitude, longitude: loc.coordinate.longitude,
            mslAltitudeM: hasAlt ? loc.altitude : nil,
            ellipsoidAltitudeM: hasAlt ? loc.ellipsoidalAltitude : nil,
            speedMps: loc.speed >= 0 ? loc.speed : nil,
            courseDeg: loc.course >= 0 ? loc.course : nil,
            horizontalAccuracyM: loc.horizontalAccuracy >= 0 ? loc.horizontalAccuracy : nil,
            verticalAccuracyM: hasAlt ? loc.verticalAccuracy : nil,
            satellitesInFix: nil, sourceLabel: "Device location", isSimulated: false))
    }

    /// Forgets the position of the previous source, so it is not taken for one of the next: a replayed log has an earlier
    /// clock, for which a live position never gets old.
    private func clearNavFix() {
        navFix = nil
        lastRmc = nil
    }

    // MARK: Session log replay state

    /// Log time of the line being replayed; nil while the app shows live data.
    private(set) var replayClock: Date?
    /// True while a session log is replayed (`SessionLogReplayer`): live inputs are ignored and the UI says REPLAY.
    @Published private(set) var isReplayActive = false
    @Published private(set) var replayFileName: String?
    private var liveClockOffsetSeconds: TimeInterval = 0
    /// The clock every time check uses: the log's time during a replay, the device clock otherwise.
    var currentTime: Date { replayClock ?? Date() }
    private(set) lazy var logReplayer = SessionLogReplayer(viewModel: self)
    var sessionLogURL: URL { sessionLog.fileURL }

    /// The sky comes from the element sets (TLE), not from a receiver or the simulator.
    var isPredictedSky: Bool {
        !isReplayActive && (selectedMode == 0 || (selectedMode == 2 && liveBridgeSatellites.isEmpty && !isSimulatedTelemetry))
    }

    /// Badge of the DOP card: where the values come from and how good the geometry is.
    var dopQualityLabel: String {
        if simulatedThreatMode == .jamming || simulatedThreatMode == .spoofing { return "DEGRADED GEOMETRY" }
        if simulatedThreatMode != .nominal || (isSimulatedTelemetry && !isReplayActive) { return "SIMULATED" }
        guard let pdop = Double(pdopValue), pdop > 0 else { return "NO DATA" }
        let quality = pdop <= 2 ? "EXCELLENT" : pdop <= 5 ? "GOOD" : pdop <= PositionTrust.maxPdop ? "MODERATE" : "POOR"
        return isDopPredicted ? "PREDICTED · \(quality)" : quality
    }

    /// Forgets the DOP and error values of the previous source, so they are not taken for those of the next one.
    private func clearPrecisionMetrics() {
        hdopValue = "--"
        vdopValue = "--"
        pdopValue = "--"
        gstRmsError = "--"
        gstLatLonErr = "--"
        dgpsAge = "N/A"
        dgpsStationId = "N/A"
        lastGstAccuracy = nil
        isDopPredicted = false
    }

    var skySourceLabel: String {
        if isReplayActive { return "REPLAYED LOG" }
        if isPredictedSky { return tleDownloader.parsedTles.isEmpty ? "NO TLE DATA" : "PREDICTED SKY" }
        if selectedMode == 2 && isSimulatedTelemetry {
            return "SIMULATED SKY"
        }
        return liveBridgeSatellites.isEmpty ? "NO SATELLITE TELEMETRY" : "EXTERNAL TELEMETRY"
    }
    private var satelliteStore: [String: (info: SatelliteInfo, lastSeen: Date)] = [:]
    var hasExternalHardwareFix: Bool = false

    /// True if an external hardware receiver (Bluetooth / UDP) or In-Phone Simulator is actively streaming telemetry
    var isTelemetryActive: Bool {
        if selectedMode == 0 {
            // Mode 0: Internal GPS + Keplerian TLE propagator (no external telemetry)
            return false
        }
        if selectedMode == 1 {
            return bluetoothManager.isConnected || !liveBridgeSatellites.isEmpty || hasExternalHardwareFix
        }
        if selectedMode == 2 {
            return true
        }
        return false
    }

    var numDualFrequencySatellites: Int {
        displayedSatellites.filter { $0.isDualFrequency }.count
    }

    var isDualFrequencyActive: Bool {
        numDualFrequencySatellites > 0
    }

    // Defaults are created inside the initializer: default-argument expressions run outside the
    // main actor, and both types are main-actor isolated (SWIFT_DEFAULT_ACTOR_ISOLATION = MainActor).
    init(repository: GnssRepository? = nil, bluetoothManager: BluetoothManager? = nil, sessionLog: SessionLogWriter? = nil) {
        self.sessionLog = sessionLog ?? SessionLogWriter(appLabel: "TRISAT \(SessionLogWriter.platformLabel)")
        self.repository = repository ?? GnssRepository()
        self.bluetoothManager = bluetoothManager ?? BluetoothManager()
        applyCnoThreshold()
        logSystem(self.sessionLog.isActive
            ? "[LOG] Session log: \(self.sessionLog.fileURL.path)"
            : "[LOG] Session log disabled: \(self.sessionLog.lastError ?? "unknown error")")
        if acceptWeakSignals {
            logSystem("[AUTH-PVT] Weak-signal mode on: minimum E1 C/N0 \(pvtSolver.minCnoDbHz) dB-Hz")
        }
        setupBindings()
        startTrackingEngine()
        updateSatellites()
        restoreEuspaKeys()
    }

    /// Audit F18: the quality of the device clock, next to the data it stamps. Not during a replay.
    private func logClock() {
        guard !isReplayActive, let line = clockEvidence.next() else { return }
        sessionLog.write("CLOCK", line)
    }

    /// Writes a `[SYS]` line to the session log.
    func logSystem(_ line: String) {
        sessionLog.write("SYS", line)
    }

    // MARK: - Live OSNMA (local public keys) and OSNMA-authenticated position

    /// Loads the Merkle Tree / Public Key XML files. The public key must be a leaf of the Merkle tree when both
    /// are given. On success the files are kept on the device and reloaded at the next start.
    @discardableResult
    func loadEuspaKeys(merkleTreeXml: Data?, publicKeyXml: Data?, persist: Bool = true) -> Bool {
        do {
            let anchors = try EuspaOsnmaXmlLoader.load(merkleTreeXml: merkleTreeXml, publicKeyXml: publicKeyXml)
            osnmaVerifier.applyTrustAnchors(anchors)
            euspaAnchors = anchors
            euspaKeyStatusText = "Loaded: \(anchors.summary)"
            logSystem("[KEYS] Trust anchors loaded: \(anchors.summary)")
            if persist {
                EuspaKeyFileStore.save(merkleTreeXml: merkleTreeXml, publicKeyXml: publicKeyXml)
            }
            refreshOsnmaLive()
            return true
        } catch {
            euspaKeyStatusText = "Rejected: \(error.localizedDescription)"
            logSystem("[KEYS] Trust anchors rejected: \(error.localizedDescription)")
            return false
        }
    }

    /// Forgets the public keys and the live OSNMA session (verified KROOT, keys, tags, authenticated ephemerides).
    func clearEuspaKeys() {
        EuspaKeyFileStore.clear()
        osnmaVerifier = OsnmaLiveVerifier()
        euspaAnchors = nil
        euspaKeyStatusText = "No public key loaded: live OSNMA authentication is off."
        authenticatedFix = nil
        firstAuthenticatedFixAt = nil
        firstAdmissibleFixAt = nil
        firstOsnmaPageAt = nil
        lastOsnmaPageAt = nil
        osnmaLiveEvents.removeAll()
        refreshOsnmaLive()
    }

    private func restoreEuspaKeys() {
        let saved = EuspaKeyFileStore.loadSaved()
        guard saved.merkleTreeXml != nil || saved.publicKeyXml != nil else { return }
        if loadEuspaKeys(merkleTreeXml: saved.merkleTreeXml, publicKeyXml: saved.publicKeyXml, persist: false) {
            euspaKeyStatusText = "Restored: \(euspaAnchors?.summary ?? "")"
        }
    }

    private func refreshOsnmaLive() {
        let newEvents = osnmaVerifier.drainEvents()
        if !newEvents.isEmpty {
            for e in newEvents {
                sessionLog.write("OSNMA", "\(SessionLogWriter.logEventKind(e.kind)): \(e.message)", at: e.date)
            }
            osnmaLiveEvents.append(contentsOf: newEvents)
            if osnmaLiveEvents.count > 300 {
                osnmaLiveEvents.removeFirst(osnmaLiveEvents.count - 300)
            }
        }
        osnmaLiveSummary = osnmaVerifier.summary(hasAnyInavMessages: !messages.isEmpty, now: currentTime)
        let statusText = SessionLogWriter.statusLabel(osnmaLiveSummary.status)
        if statusText != lastLoggedOsnmaStatus {
            lastLoggedOsnmaStatus = statusText
            sessionLog.write("OSNMA-STATUS", "\(statusText) · \(osnmaLiveSummary.detailText)")
        }
    }

    /// Solves a Galileo position from the OSNMA-authenticated ephemerides and one UBX-RXM-RAWX epoch.
    /// Every epoch is logged raw (`[RAWX]`, hex of the frame or relayed payload) so fixes can be recomputed offline.
    func handleRawxEpoch(_ epoch: RawxEpoch, rawHex: String? = nil) {
        guard selectedMode == 1 || selectedMode == 2 else { return }
        rawxEpochCount += 1
        logClock()
        sessionLog.write("RAWX", rawHex ?? String(format: "SUMMARY WN %d TOW %.3f · %d measurements", epoch.week, epoch.rcvTowSeconds, epoch.measurements.count),
                         at: epoch.receivedAt)
        let authenticated = osnmaVerifier.currentAuthenticatedEphemerides()
        guard !authenticated.isEmpty else {
            authPvtStatusText = euspaAnchors == nil
                ? "Load the public key files in Settings: without them no ephemeris can be authenticated."
                : "Pseudoranges received; no OSNMA-authenticated ephemeris yet (needs a verified DSM-KROOT and ADKD=0 tags)."
            logAuthPvtNoFix("no OSNMA-authenticated ephemeris", ephemerides: 0, at: epoch.receivedAt)
            return
        }
        let result = pvtSolver.solve(epoch: epoch, authenticated: authenticated, receiverReference: receiverReference)
        if let fix = result.fix {
            authenticatedFix = fix
            if firstAuthenticatedFixAt == nil { firstAuthenticatedFixAt = fix.receivedAt }
            authPvtStatusText = "\(fix.usedSvids.count) authenticated SVs · \(fix.modeLabel) · \(fix.consistencyLabel)"
            lastLoggedAuthPvtReason = nil
            if authFixCount == 0 {
                sessionLog.write("AUTH-PVT", "FIRST fix from authenticated navigation data (minimum E1 C/N0 \(pvtSolver.minCnoDbHz) dB-Hz)", at: epoch.receivedAt)
            }
            if firstAdmissibleFixAt == nil && PositionTrust.isAdmissible(fix) {
                firstAdmissibleFixAt = fix.receivedAt
                sessionLog.write("AUTH-PVT", "FIRST authenticated Galileo fix of the session (minimum E1 C/N0 \(pvtSolver.minCnoDbHz) dB-Hz)", at: epoch.receivedAt)
            }
            authFixCount += 1
            sessionLog.write("AUTH-PVT", SessionLogWriter.fixLine(fix), at: epoch.receivedAt)
        } else {
            authPvtStatusText = "No authenticated fix: \(result.reason)"
            logAuthPvtNoFix(result.reason, ephemerides: authenticated.count, at: epoch.receivedAt)
            if let last = authenticatedFix, currentTime.timeIntervalSince(last.receivedAt) > 30 {
                authenticatedFix = nil
            }
        }
    }
    
    /// Logs a missing authenticated fix only when its reason changes, as on Windows.
    private func logAuthPvtNoFix(_ reason: String, ephemerides: Int, at date: Date) {
        guard reason != lastLoggedAuthPvtReason else { return }
        lastLoggedAuthPvtReason = reason
        sessionLog.write("AUTH-PVT", "NO FIX · \(reason) · authenticated ephemerides \(ephemerides)", at: date)
    }

    func start() {
        repository.requestPermissions()
        repository.startLocationUpdates()
        updateSatellites()
    }
    
    func stop() {
        repository.stopLocationUpdates()
        trackingTimer?.invalidate()
        trackingTimer = nil
    }

    private var suspended = false

    /// Stops location and the 1 Hz engine while the app is in the background. With a Bluetooth receiver connected the
    /// engine keeps running, because iPadOS lets that link work in the background.
    func suspendForBackground(keepTracking: Bool) {
        guard !suspended else { return }
        suspended = true
        repository.stopLocationUpdates()
        if !keepTracking {
            trackingTimer?.invalidate()
            trackingTimer = nil
        }
        logSystem("[POWER] App in the background: location off" + (keepTracking ? "; Bluetooth receiver still active" : ", timers stopped"))
    }

    func resumeFromBackground() {
        guard suspended else { return }
        suspended = false
        logSystem("[POWER] App in the foreground: location and timers on")
        repository.startLocationUpdates()
        if trackingTimer == nil { startTrackingEngine() }
        updateSatellites()
    }

    // MARK: - GNSS Tracking Channel Engine (Smooth, realistic, anti-flicker satellite dynamics)

    private func startTrackingEngine() {
        trackingTimer?.invalidate()
        // 1 Hz tracking epoch: smoothly propagates satellites and maintains realistic RF dynamics
        trackingTimer = Timer.scheduledTimer(withTimeInterval: 1.0, repeats: true) { [weak self] _ in
            DispatchQueue.main.async {
                guard let self = self else { return }
                self.trackingTickCount += 1

                // In Hardware/UDP modes, prune tracking channels not seen in last 25 seconds
                if self.selectedMode == 1 || self.selectedMode == 2 {
                    let activeThreshold = self.currentTime.addingTimeInterval(-25.0)
                    let hadSatellites = !self.satelliteStore.isEmpty
                    self.satelliteStore = self.satelliteStore.filter { $0.value.lastSeen > activeThreshold }
                    if hadSatellites && self.satelliteStore.isEmpty { self.clearPrecisionMetrics() }
                    self.liveBridgeSatellites = self.satelliteStore.values.map { $0.info }
                    if self.liveBridgeSatellites.isEmpty {
                        self.hasExternalHardwareFix = false
                    }
                }

                self.updateSatellites()
            }
        }
    }

    func resetHardwareTelemetry() {
        clearPrecisionMetrics()
        satelliteStore.removeAll()
        isSimulatedTelemetry = false
        liveBridgeSatellites.removeAll()
        hasExternalHardwareFix = false
        gstClockDifferenceSeconds = nil
        displayedSatellites.removeAll()
        updateSatellites()
    }

    /// Single authoritative updater for all satellites in the skyplot and SNR bar charts
    func updateSatellites() {
        let coord = currentCoordinate

        let baseSats: [SatelliteInfo]
        if selectedMode == 1 {
            // Mode 1: External Hardware (Bluetooth / USB Serial)
            // NEVER fall back to synthetic Keplerian TLE orbits if disconnected!
            if !liveBridgeSatellites.isEmpty {
                baseSats = liveBridgeSatellites
            } else {
                baseSats = []
            }
        } else if selectedMode == 2 {
            // Mode 2: UDP Telemetry / In-Device Simulator
            if !liveBridgeSatellites.isEmpty {
                baseSats = liveBridgeSatellites
            } else if isReplayActive {
                baseSats = [] // the log has none now: a predicted sky would pass for a replayed one
            } else {
                baseSats = Sgp4OrbitPropagator.propagateToSkyplot(
                    tles: tleDownloader.parsedTles,
                    at: currentTime.addingTimeInterval(timeOffsetHours * 3600),
                    observerLocation: predictedSkyObserver ?? coord
                )
            }
        } else {
            // Mode 0: Internal GNSS — Propagate real Keplerian orbits over user's actual physical coordinates
            baseSats = Sgp4OrbitPropagator.propagateToSkyplot(
                tles: tleDownloader.parsedTles,
                at: currentTime,
                observerLocation: coord
            )
        }

        // Apply 4-Constellation Filters
        let filteredSats = baseSats.filter { sat in
            switch sat.constellation {
            case .galileo: return isGalileoEnabled
            case .gps: return isGpsEnabled
            case .glonass: return isGlonassEnabled
            case .beidou: return isBeidouEnabled
            }
        }

        // Add subtle, realistic receiver tracking variation (±0.3 dB-Hz jitter) so satellites look tracked and alive
        let jitteredSats: [SatelliteInfo] = filteredSats.enumerated().map { idx, sat in
            let jitter = ((idx + trackingTickCount) % 3 == 0) ? 1 : (((idx + trackingTickCount) % 5 == 0) ? -1 : 0)
            let useJitter = selectedMode == 0 || liveBridgeSatellites.isEmpty || isSimulatedTelemetry
            let currentCno = useJitter && sat.cno > 0 ? max(20, min(50, sat.cno + jitter)) : sat.cno
            let currentCnoSecondary = useJitter && sat.cnoSecondary > 0 ? max(20, min(50, sat.cnoSecondary + jitter)) : sat.cnoSecondary
            return SatelliteInfo(
                id: sat.id,
                svid: sat.svid,
                elevation: sat.elevation,
                azimuth: sat.azimuth,
                cno: currentCno,
                cnoSecondary: currentCnoSecondary,
                isGalileo: sat.isGalileo,
                constellation: sat.constellation,
                usedInFix: sat.usedInFix,
                hasInav: sat.hasInav,
                trackedBands: sat.trackedBands
            )
        }

        // Apply Interactive Threat Simulation transformation on satellites
        let transformedSats: [SatelliteInfo] = jitteredSats.enumerated().map { idx, sat in
            switch simulatedThreatMode {
            case .nominal:
                return sat
            case .jamming:
                let jammedCno = max(9, sat.cno - 22 + ((idx % 3) - 1))
                let jammedCnoSecondary = sat.cnoSecondary > 0 ? max(9, sat.cnoSecondary - 22 + ((idx % 3) - 1)) : 0
                return SatelliteInfo(
                    id: sat.id,
                    svid: sat.svid,
                    elevation: sat.elevation,
                    azimuth: sat.azimuth,
                    cno: jammedCno,
                    cnoSecondary: jammedCnoSecondary,
                    isGalileo: sat.isGalileo,
                    constellation: sat.constellation,
                    usedInFix: jammedCno >= 24,
                    hasInav: sat.hasInav && jammedCno >= 25,
                    trackedBands: sat.trackedBands
                )
            case .spoofing:
                let spoofedCno = 51 + (idx % 2)
                let spoofedCnoSecondary = sat.cnoSecondary > 0 ? (50 + ((idx + 1) % 2)) : 0
                let pulledAz = fmod(sat.azimuth * 0.45 + 45.0 * 0.55 + Double(idx * 6), 360.0)
                let pulledEl = min(82.0, max(18.0, sat.elevation * 0.6 + 52.0 * 0.4))
                return SatelliteInfo(
                    id: sat.id,
                    svid: sat.svid,
                    elevation: pulledEl,
                    azimuth: pulledAz,
                    cno: spoofedCno,
                    cnoSecondary: spoofedCnoSecondary,
                    isGalileo: sat.isGalileo,
                    constellation: sat.constellation,
                    usedInFix: true,
                    hasInav: sat.hasInav,
                    trackedBands: sat.trackedBands
                )
            case .meaconing:
                let meaconCno = min(50, max(22, sat.cno + 4 - (idx % 5)))
                let meaconCnoSecondary = sat.cnoSecondary > 0 ? min(50, max(22, sat.cnoSecondary + 4 - ((idx + 2) % 5))) : 0
                let shiftedAz = fmod(sat.azimuth + 25.0, 360.0)
                let shiftedEl = max(10.0, min(85.0, sat.elevation - 6.0))
                return SatelliteInfo(
                    id: sat.id,
                    svid: sat.svid,
                    elevation: shiftedEl,
                    azimuth: shiftedAz,
                    cno: meaconCno,
                    cnoSecondary: meaconCnoSecondary,
                    isGalileo: sat.isGalileo,
                    constellation: sat.constellation,
                    usedInFix: meaconCno >= 26,
                    hasInav: sat.hasInav,
                    trackedBands: sat.trackedBands
                )
            case .osnmaFailure:
                return sat
            }
        }

        displayedSatellites = transformedSats.sorted {
            if $0.constellation != $1.constellation {
                return $0.constellation.rawValue < $1.constellation.rawValue
            }
            return $0.svid < $1.svid
        }

        updateMetricsForCurrentState(satellites: displayedSatellites)
    }

    private func updateMetricsForCurrentState(satellites: [SatelliteInfo]) {
        let usedCount = satellites.filter { $0.usedInFix }.count
        numSatellitesInFix = usedCount

        switch simulatedThreatMode {
        case .nominal:
            if selectedMode == 0 {
                fixTypeDesc = hasAcquiredRealLocation ? "3D Device Position Fix (CoreLocation)" : "Acquiring 3D GNSS Fix..."
            } else if isPredictedSky && !hasExternalHardwareFix {
                fixTypeDesc = "CelesTrak SGP4 Orbit Simulation"
            }
            if isPredictedSky && !hasExternalHardwareFix {
                // Geometry of the satellites a receiver would use here; nothing was measured, so there is no error to show
                clearPrecisionMetrics()
                if let dop = Sgp4OrbitPropagator.dop(satellites.filter { $0.usedInFix }) {
                    hdopValue = String(format: "%.2f", dop.hdop)
                    vdopValue = String(format: "%.2f", dop.vdop)
                    pdopValue = String(format: "%.2f", dop.pdop)
                    isDopPredicted = true
                }
            } else if isDopPredicted {
                clearPrecisionMetrics()
            }
        case .jamming:
            fixTypeDesc = "SIMULATED — RF JAMMING (+18 dB Noise)"
            hdopValue = "4.85"
            vdopValue = "6.40"
            pdopValue = "8.03"
            gstRmsError = "19.40 m RMS (AGC Saturated)"
            gstLatLonErr = "Lat: ±14.2m | Lon: ±13.1m | Alt: ±28.5m"
        case .spoofing:
            fixTypeDesc = "SIMULATED — COHERENT SPOOFING"
            hdopValue = "3.20"
            vdopValue = "4.50"
            pdopValue = "5.52"
            gstRmsError = "48.50 m RMS (Outlier Rejected)"
            gstLatLonErr = "Lat: ±36.4m | Lon: ±32.1m | Alt: ±64.0m"
        case .meaconing:
            fixTypeDesc = "SIMULATED — MEACONING DELAY (+420 ns)"
            hdopValue = "2.45"
            vdopValue = "3.10"
            pdopValue = "3.95"
            dgpsAge = "14.8s (Replay Lag)"
            gstRmsError = "14.20 m RMS (Clock Jump +420ns)"
            gstLatLonErr = "Lat: ±9.8m | Lon: ±10.2m | Alt: ±18.4m"
        case .osnmaFailure:
            fixTypeDesc = "SIMULATED — OSNMA MAC FAILURE"
            hdopValue = "0.78"
            vdopValue = "1.12"
            pdopValue = "1.36"
            gstRmsError = "±0.35 m (I/NAV Forged Tag)"
        }
    }

    func averageCno(for constellation: GnssConstellation) -> String {
        let sats = displayedSatellites.filter { $0.constellation == constellation }
        guard !sats.isEmpty else { return "-- dB-Hz" }
        let avg = Double(sats.map { $0.cno }.reduce(0, +)) / Double(sats.count)
        return String(format: isPredictedSky ? "est. %.0f dB-Hz" : "%.1f dB-Hz", avg)
    }
    
    // MARK: - CoreLocation & Hardware Telemetry Bindings

    private func setupBindings() {
        // ALWAYS use user's real physical coordinates from CoreLocation whenever received
        repository.$lastLocation
            .compactMap { $0 }
            .receive(on: DispatchQueue.main)
            .sink { [weak self] loc in
                guard let self = self, !self.isReplayActive else { return }
                let lat = loc.coordinate.latitude
                let lon = loc.coordinate.longitude

                let latDir = lat >= 0 ? "N" : "S"
                let lonDir = lon >= 0 ? "E" : "W"

                self.hasAcquiredRealLocation = true
                self.currentCoordinate = loc.coordinate
                self.locationText = String(format: "%.6f° %@, %.6f° %@", abs(lat), latDir, abs(lon), lonDir)
                self.accuracyText = String(format: "Acc: ±%.1f m | Alt: %.1f m (Live Location)", loc.horizontalAccuracy, loc.altitude)
                if self.selectedMode == 0 {
                    self.publishDeviceFix(loc)
                }
                self.updateSatellites()
            }
            .store(in: &cancellables)
        
        repository.$capturedMessages
            .filter { !$0.isEmpty }
            .receive(on: DispatchQueue.main)
            .assign(to: &$messages)

        tleDownloader.$parsedTles
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in
                self?.updateSatellites()
            }
            .store(in: &cancellables)

        bluetoothManager.objectWillChange
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in
                self?.objectWillChange.send()
            }
            .store(in: &cancellables)

        bluetoothManager.$isConnected
            .receive(on: DispatchQueue.main)
            .sink { [weak self] connected in
                guard let self = self else { return }
                if connected {
                    // Activate Bluetooth mode automatically upon initial hardware connection
                    if self.selectedMode == 0 {
                        self.selectedMode = 1
                    }
                } else if self.selectedMode == 1 {
                    self.resetHardwareTelemetry()
                }
            }
            .store(in: &cancellables)

        bluetoothManager.onNmeaLineReceived = { [weak self] line in
            guard let self = self else { return }
            // Ingest telemetry in Bluetooth mode (Mode 1) or UDP/Simulator mode (Mode 2), never during a replay
            if (self.selectedMode == 1 || self.selectedMode == 2) && !self.isReplayActive {
                self.processIncomingNmea(line)
            }
        }

        bluetoothManager.onInavFrameReceived = { [weak self] msg in
            guard let self = self else { return }
            if (self.selectedMode == 1 || self.selectedMode == 2) && !self.isReplayActive {
                self.handleInavMessage(msg)
            }
        }

        // Leaving the UDP mode ends a replay
        $selectedMode
            .receive(on: DispatchQueue.main)
            .sink { [weak self] mode in
                guard let self, mode != 2, self.isReplayActive else { return }
                self.logReplayer.stop()
            }
            .store(in: &cancellables)

        Publishers.CombineLatest4($selectedMode, $timeOffsetHours, $isGalileoEnabled, $isGpsEnabled)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _, _, _, _ in
                self?.updateSatellites()
            }
            .store(in: &cancellables)

        Publishers.CombineLatest3($isGlonassEnabled, $isBeidouEnabled, $simulatedThreatMode)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _, _, _ in
                self?.updateSatellites()
            }
            .store(in: &cancellables)
    }

    // MARK: - Unified NMEA & Telemetry Parser Engine

    func processIncomingNmea(_ line: String) {
        let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        // Audit F25: the bridges only carry text, so a $ sentence whose checksum does not match is never used.
        // Sentences without a checksum still pass here, as in the serial framer (in-app simulator, some vendors).
        guard SerialStreamFramer.lineIsValid(trimmed) else {
            rejectedTransportCount += 1
            if rejectedTransportCount <= 5 || rejectedTransportCount.isMultiple(of: 100) {
                sessionLog.write("RX-DROPPED", "bad checksum · \(trimmed.prefix(24)) · \(rejectedTransportCount) dropped so far")
            }
            return
        }

        // Galileo pseudoranges relayed by TRISAT for Windows over Wi-Fi ($PTRSRAWX, UBX-RXM-RAWX payload)
        if trimmed.hasPrefix(UbxRawxParser.relaySentencePrefix) {
            if let epoch = UbxRawxParser.parseRelaySentence(trimmed, receivedAt: currentTime) {
                let hex = trimmed.dropFirst(UbxRawxParser.relaySentencePrefix.count).prefix { $0 != "*" }
                handleRawxEpoch(epoch, rawHex: String(hex))
            }
            return
        }
        sessionLog.write("RX", trimmed)

        if trimmed.contains("$GPGGA") || trimmed.contains("$GNGGA") {
            parseGgaSentence(trimmed)
        }
        if trimmed.hasPrefix("$") && trimmed.count > 6 && trimmed.dropFirst(3).hasPrefix("RMC") {
            parseRmcSentence(trimmed)
        }
        if trimmed.contains("$GPGST") || trimmed.contains("$GNGST") {
            parseGstSentence(trimmed)
        }
        if trimmed.contains("$GPGSA") || trimmed.contains("$GNGSA") {
            parseGsaSentence(trimmed)
        }
        if trimmed.contains("GSV") {
            parseGsvLine(trimmed)
        }
        if trimmed.contains("$GALINAV") || trimmed.contains("$RAWNAV") {
            parseGalinavSentence(trimmed)
        }
    }

    func parseGgaSentence(_ line: String) {
        let parts = line.components(separatedBy: ",")
        guard parts.count >= 10 else { return }
        if isDopPredicted { clearPrecisionMetrics() }

        let fixQuality = parts[6]
        let numSats = Int(parts[7]) ?? 0
        let hdop = parts[8]
        let alt = parts[9]

        if numSats > 0 {
            self.numSatellitesInFix = numSats
        }
        if !hdop.isEmpty && hdop != "--" {
            self.hdopValue = hdop
        }
        if fixQuality != "0" && !fixQuality.isEmpty {
            self.hasExternalHardwareFix = true
        }

        if let lat = parseNmeaCoord(parts[2], dir: parts[3]),
           let lon = parseNmeaCoord(parts[4], dir: parts[5]) {
            self.hasExternalHardwareFix = true
            if fixQuality != "0" && !fixQuality.isEmpty { lastReceiverFixAt = currentTime }
            // Receiver's own fix (ellipsoidal height = MSL altitude + geoid separation): starting point and
            // comparison reference for the OSNMA-authenticated position
            if let altM = Double(alt) {
                let geoidSep = parts.count > 11 ? (Double(parts[11]) ?? 0) : 0
                self.receiverReference = (lat, lon, altM + geoidSep)
            }

            if simulatedThreatMode == .nominal && (selectedMode == 1 || selectedMode == 2) {
                if selectedMode == 1 || !self.fixTypeDesc.contains("DUAL-SDR") {
                    self.fixTypeDesc = {
                        switch fixQuality {
                        case "1": return "GPS Autonomous"
                        case "2": return "DGPS Differential (SXblue)"
                        case "4": return "RTK Fixed (Centimeter)"
                        case "5": return "RTK Float"
                        default: return "Fix Mode \(fixQuality)"
                        }
                    }()
                }
                self.currentCoordinate = CLLocationCoordinate2D(latitude: lat, longitude: lon)
                let latDir = lat >= 0 ? "N" : "S"
                let lonDir = lon >= 0 ? "E" : "W"
                self.locationText = String(format: "%.6f° %@, %.6f° %@", abs(lat), latDir, abs(lon), lonDir)
                if selectedMode == 1 || !self.accuracyText.contains("DUAL-SDR") {
                    self.accuracyText = "Fix: \(fixTypeDesc) | Sats: \(numSats) | HDOP: \(hdopValue) | Alt: \(alt)m"
                }
                if fixQuality != "0" && !fixQuality.isEmpty {
                    // NMEA GGA altitude is above mean sea level; + geoid separation = ellipsoidal height
                    let msl = Double(alt)
                    let sep = parts.count > 11 ? Double(parts[11]) : nil
                    let now = currentTime
                    let rmc = lastRmc.flatMap { now.timeIntervalSince($0.at) <= 3 ? $0 : nil }
                    let gst = lastGstAccuracy.flatMap { now.timeIntervalSince($0.at) <= 3 ? $0 : nil }
                    publishNavFix(NavFix(
                        time: now, latitude: lat, longitude: lon, mslAltitudeM: msl,
                        ellipsoidAltitudeM: msl.flatMap { m in sep.map { m + $0 } },
                        speedMps: rmc?.speedMps, courseDeg: rmc?.courseDeg,
                        horizontalAccuracyM: gst?.h, verticalAccuracyM: gst?.v,
                        satellitesInFix: numSats > 0 ? numSats : nil,
                        sourceLabel: selectedMode == 1 ? "External receiver" : "UDP receiver",
                        isSimulated: isSimulatedTelemetry))
                }
            }
        }
    }

    func parseGstSentence(_ line: String) {
        guard simulatedThreatMode == .nominal else { return }
        let parts = line.components(separatedBy: ",")
        if parts.count >= 8 {
            let rms = parts[2] // field 3 is the semi-major axis of the error ellipse
            let latErr = parts[6]
            let lonErr = parts[7].components(separatedBy: "*")[0]

            if let rmsVal = Double(rms) {
                self.gstRmsError = String(format: "±%.2f m", rmsVal)
            }
            if let latE = Double(latErr), let lonE = Double(lonErr) {
                self.gstLatLonErr = String(format: "Lat ±%.2fm, Lon ±%.2fm", latE, lonE)
                let altE = parts.count > 8 ? Double(parts[8].components(separatedBy: "*")[0]) : nil
                lastGstAccuracy = ((latE * latE + lonE * lonE).squareRoot(), altE, currentTime)
            }
        }
    }

    /// RMC: status A = valid; speed over ground in knots (field 7), true course (field 8).
    func parseRmcSentence(_ line: String) {
        let parts = line.components(separatedBy: "*")[0].components(separatedBy: ",")
        guard parts.count >= 9, parts[2] == "A", let knots = Double(parts[7]) else {
            lastRmc = nil
            return
        }
        lastRmc = (knots * 0.514444, Double(parts[8]), currentTime)
    }

    func parseGsaSentence(_ line: String) {
        guard simulatedThreatMode == .nominal else { return }
        if isDopPredicted { clearPrecisionMetrics() }
        let parts = line.components(separatedBy: ",")
        if parts.count >= 17 {
            let pdop = parts[15]
            let hdop = parts[16]
            let vdop = parts.count >= 18 ? parts[17].components(separatedBy: "*")[0] : "--"

            self.pdopValue = pdop.isEmpty ? "--" : pdop
            self.hdopValue = hdop.isEmpty ? "--" : hdop
            self.vdopValue = vdop.isEmpty ? "--" : vdop
        }
        // NMEA 4.11 system ID 3 = Galileo: the satellites the receiver uses in its own fix
        if parts.count >= 19, parts[18].components(separatedBy: "*")[0] == "3" {
            receiverGalileoSvidsInFix = Set(parts[3...14].compactMap { Int($0) })
        }
    }

    func clearMessages() {
        DispatchQueue.main.async {
            self.messages.removeAll()
            self.repository.clearMessages()
        }
    }

    func connectAssistedOsnma() {
        guard AssistedOsnmaFeature.enabled else { return }
        let targetUrl = assistedOsnmaUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !targetUrl.isEmpty else { return }
        DispatchQueue.main.async {
            self.assistedOsnmaStatusText = "Connecting..."
        }
        Task {
            do {
                let gst = try await assistedOsnmaClient.fetchGst(baseUrl: targetUrl)
                let mat = try await assistedOsnmaClient.fetchAssistMaterial(baseUrl: targetUrl)
                let formatter = ISO8601DateFormatter()
                formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
                if let remoteDate = formatter.date(from: gst.utcIso) ?? ISO8601DateFormatter().date(from: gst.utcIso) {
                    self.networkClockOffsetSeconds = remoteDate.timeIntervalSince(Date())
                }
                await MainActor.run {
                    self.isAssistedOsnmaConnected = true
                    self.assistedOsnmaMaterial = mat
                    self.assistedOsnmaStatusText = "Connected (\(targetUrl))"
                    self.assistedGstBanner = "GST WN \(gst.weekNumber) · TOW \(gst.towSeconds)s (\(gst.clockSource))"
                    self.assistedBitwiseBanner = "Bitwise 40-bit OSNMA armed · 0 matched · 0 mismatch"
                }
            } catch {
                await MainActor.run {
                    self.isAssistedOsnmaConnected = false
                    self.assistedOsnmaStatusText = "Connection failed"
                }
            }
        }
    }

    func disconnectAssistedOsnma() {
        DispatchQueue.main.async {
            self.isAssistedOsnmaConnected = false
            self.assistedOsnmaStatusText = "Disconnected"
            self.assistedBitwiseBanner = "Bitwise Cross-Check: Standby"
        }
    }

    func handleInavMessage(_ msg: GalileoINavMessage) {
        logClock()
        var enriched = msg
        if !msg.isSimulated {
            let parsed: ParsedGalileoINavPage?
            if msg.data.count >= 32 {
                parsed = GalileoINavBitParser.parseUbxSfrbx228(svid: msg.svid, data: msg.data)
            } else if msg.data.count >= 30 {
                parsed = GalileoINavBitParser.parseFull240Bit(svid: msg.svid, data: msg.data)
            } else if msg.data.count == 29 { // a replayed TRISAT for Android log
                parsed = GalileoINavBitParser.parseAndroid228(svid: msg.svid, data: msg.data)
            } else {
                parsed = nil
            }
            if let p = parsed, p.crcValid {
                enriched.crcValid = true
                // Trust the word type read from the CRC-checked page, not the one a bridge wrote in the sentence.
                enriched.submessageId = p.wordType
                // OSNMA is only broadcast on E1-B; the E5b-I field is not OSNMA and must not be cross-checked.
                if p.hasNonZeroOsnma && !msg.band.contains("E5") {
                    enriched.osnma40Hex = p.osnma40Hex
                }
                if let gst = p.decodedGst {
                    enriched.gstWeek = gst.weekNumber
                    enriched.gstTow = gst.towSeconds
                    let netGst = GstTime.fromUtc(currentTime.addingTimeInterval(networkClockOffsetSeconds))
                    let drift = abs(Double(gst.totalSeconds - netGst.totalSeconds))
                    DispatchQueue.main.async {
                        self.isTimeSpoofingSuspected = drift > 5.0
                        self.gstClockDifferenceSeconds = drift
                        self.assistedGstBanner = String(format: "GST %@ | Δt(RX-Net): %.1fs%@", gst.formatted, drift, drift > 5.0 ? " [TIME-SPOOFING ALERT]" : " [SYNC OK]")
                    }
                }
            }
            // Live OSNMA verification (E1-B pages only; E5b-I carries no OSNMA)
            if let p = parsed, !msg.band.contains("E5") {
                osnmaVerifier.networkClockOffsetSeconds = networkClockOffsetSeconds
                osnmaVerifier.ingest(page: p, receivedAt: msg.timestamp)
                if firstOsnmaPageAt == nil { firstOsnmaPageAt = msg.timestamp }
                lastOsnmaPageAt = msg.timestamp
                refreshOsnmaLive()
            }
        }

        let finalMsg = enriched
        sessionLog.write(finalMsg.isSimulated ? "INAV-SIMULATED" : "INAV", SessionLogWriter.inavLine(finalMsg), at: finalMsg.timestamp)
        DispatchQueue.main.async {
            if self.messages.count >= 80 {
                self.messages.removeFirst()
            }
            self.messages.append(finalMsg)
            self.repository.appendRealInavMessage(finalMsg)

            if !finalMsg.isSimulated && self.assistedOsnmaAuthStatus == .notAvailable {
                self.assistedOsnmaAuthStatus = .unverified
            }

            // Trigger 2-second Assisted OSNMA Bitwise cross-check when connected
            // Never during a replay: the Assisted OSNMA reference is for live data only
            if self.isAssistedOsnmaConnected, !finalMsg.isSimulated, !self.isReplayActive,
               let osnmaHex = finalMsg.osnma40Hex, osnmaHex.count == 10 {
                let targetUrl = self.assistedOsnmaUrl
                let gstSec: Int64
                if let wn = finalMsg.gstWeek, let tow = finalMsg.gstTow {
                    gstSec = GstTime(weekNumber: wn, towSeconds: tow).totalSeconds
                } else {
                    gstSec = GstTime.fromUtc(Date().addingTimeInterval(self.networkClockOffsetSeconds)).totalSeconds
                }
                Task {
                    if let res = try? await self.assistedOsnmaClient.checkBitwise(
                        baseUrl: targetUrl,
                        svid: finalMsg.svid,
                        gstSeconds: gstSec,
                        osnma40Hex: osnmaHex
                    ), res.hasReference {
                        await MainActor.run {
                            if res.matched {
                                self.bitwiseMatchedCount += 1
                                if self.bitwiseMismatchCount == 0 && self.assistedOsnmaAuthStatus != .authenticated {
                                    self.assistedOsnmaAuthStatus = .bitwiseVerified
                                }
                            } else {
                                self.bitwiseMismatchCount += 1
                                self.assistedOsnmaAuthStatus = .tamperDetected
                            }
                            self.lastBitwiseReason = res.reason
                            self.assistedBitwiseBanner = "Bitwise 40-bit OSNMA: \(self.bitwiseMatchedCount) matched · \(self.bitwiseMismatchCount) mismatch"
                        }
                    }
                }
            }

            // Associate detected carrier band (E1-B vs E5b-I) with satellite in satelliteStore
            let key = "Galileo_\(finalMsg.svid)"
            let bandPrefix = finalMsg.band.contains("E5") ? "E5b" : "E1"
            if let existing = self.satelliteStore[key] {
                var bands = existing.info.trackedBands
                if !bands.contains(bandPrefix) {
                    bands.append(bandPrefix)
                    bands.sort()
                    let updatedSat = SatelliteInfo(
                        id: existing.info.id,
                        svid: existing.info.svid,
                        elevation: existing.info.elevation,
                        azimuth: existing.info.azimuth,
                        cno: existing.info.cno,
                        cnoSecondary: existing.info.cnoSecondary,
                        isGalileo: existing.info.isGalileo,
                        constellation: existing.info.constellation,
                        usedInFix: existing.info.usedInFix,
                        hasInav: true,
                        trackedBands: bands
                    )
                    self.satelliteStore[key] = (info: updatedSat, lastSeen: existing.lastSeen)
                }
            }
        }
    }

    func parseGalinavSentence(_ line: String) {
        let parts = line.components(separatedBy: ",")
        guard parts.count >= 4,
              let svid = Int(parts[1]), (1...36).contains(svid),
              let wt = Int(parts[2]),
              let payload = GalileoINavMessage.decodeHexPayload(parts[3].components(separatedBy: "*")[0])
        else { return }
        var osnmaHex: String? = nil
        if parts.count >= 5 {
            let candidate = parts[4].components(separatedBy: "*")[0].trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
            if candidate.count == 10 {
                osnmaHex = candidate
            }
        }
        let inavMsg = GalileoINavMessage(
            svid: svid,
            submessageId: wt,
            data: payload,
            status: 0,
            timestamp: currentTime,
            band: "E1-B",
            osnma40Hex: osnmaHex
        )
        self.handleInavMessage(inavMsg)
    }

    func parseGsvLine(_ text: String) {
        let parts = text.components(separatedBy: ",")
        guard parts.count >= 8 else { return }

        let constKind: GnssConstellation
        if text.contains("$GAGSV") { constKind = .galileo }
        else if text.contains("$GPGSV") { constKind = .gps }
        else if text.contains("$GLGSV") { constKind = .glonass }
        else if text.contains("$GBGSV") || text.contains("$BDGSV") { constKind = .beidou }
        else if text.contains("$GQGSV") || text.contains("$QZGSV") { constKind = .gps }
        else { constKind = .gps }

        // Extract NMEA 4.11 Signal ID if present (trailing token before checksum)
        var detectedBand: String = {
            switch constKind {
            case .galileo: return "E1"
            case .gps: return "L1"
            case .glonass: return "G1"
            case .beidou: return "B1"
            }
        }()

        let cleanLast = parts.last?.components(separatedBy: "*").first?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let tokensAfterHeader = parts.count - 4
        if tokensAfterHeader % 4 == 1 && !cleanLast.isEmpty {
            switch constKind {
            case .galileo:
                // u-blox Signal ID: 7 = E1 (E1-B/C), 2 = E5b, 1/3 = E5a, 8 = E6
                if cleanLast == "7" || cleanLast == "1" { detectedBand = "E1" }
                else if cleanLast == "2" { detectedBand = "E5b" }
                else if cleanLast == "3" { detectedBand = "E5a" }
                else if cleanLast == "8" { detectedBand = "E6" }
            case .gps:
                // u-blox Signal ID: 1 = L1 C/A, 5/6 = L2C, 7/8 = L5
                if cleanLast == "1" { detectedBand = "L1" }
                else if cleanLast == "6" || cleanLast == "5" { detectedBand = "L2" }
                else if cleanLast == "7" || cleanLast == "8" { detectedBand = "L5" }
            case .glonass:
                // u-blox Signal ID: 1 = G1 (L1OF), 3 = G2 (L2OF)
                if cleanLast == "1" { detectedBand = "G1" }
                else if cleanLast == "3" { detectedBand = "G2" }
            case .beidou:
                if cleanLast == "1" { detectedBand = "B1" }
                else if cleanLast == "3" || cleanLast == "7" { detectedBand = "B2" }
            }
        }

        let now = currentTime
        var idx = 4
        while idx + 3 < parts.count {
            let svidStr = parts[idx].trimmingCharacters(in: .whitespacesAndNewlines)
            let elevStr = parts[idx+1].trimmingCharacters(in: .whitespacesAndNewlines)
            let azimStr = parts[idx+2].trimmingCharacters(in: .whitespacesAndNewlines)
            let cnoStr = parts[idx+3].components(separatedBy: "*")[0].trimmingCharacters(in: .whitespacesAndNewlines)

            if let svid = Int(svidStr), svid > 0 {
                let key = "\(constKind.rawValue)_\(svid)"
                let elev = (Double(elevStr) != nil && Double(elevStr)! > 0) ? Double(elevStr)! : (satelliteStore[key]?.info.elevation ?? 20.0)
                let azim = (Double(azimStr) != nil && Double(azimStr)! > 0) ? Double(azimStr)! : (satelliteStore[key]?.info.azimuth ?? Double((svid * 29) % 360))
                let cno = Int(cnoStr) ?? 0

                let isSecondarySignal = (detectedBand == "E5b" || detectedBand == "E5a" || detectedBand == "E6" || detectedBand == "L2" || detectedBand == "L5" || detectedBand == "G2" || detectedBand == "B2")

                let existingSat = satelliteStore[key]?.info
                var primaryCno = existingSat?.cno ?? 0
                var secondaryCno = existingSat?.cnoSecondary ?? 0

                if isSecondarySignal {
                    secondaryCno = cno
                    if primaryCno == 0 { primaryCno = cno }
                } else {
                    primaryCno = cno
                }

                var bands = existingSat?.trackedBands ?? []
                if !bands.contains(detectedBand) {
                    bands.append(detectedBand)
                }
                bands.sort()

                let sat = SatelliteInfo(
                    id: key,
                    svid: svid,
                    elevation: elev,
                    azimuth: azim,
                    cno: max(primaryCno, secondaryCno),
                    cnoSecondary: secondaryCno,
                    isGalileo: constKind == .galileo,
                    constellation: constKind,
                    usedInFix: (primaryCno > 15 || secondaryCno > 15),
                    hasInav: constKind == .galileo,
                    trackedBands: bands
                )
                satelliteStore[key] = (info: sat, lastSeen: now)
            }
            idx += 4
        }

        // Retain active tracking channels for at least 25s to prevent dropouts during multi-constellation cycles
        let activeThreshold = currentTime.addingTimeInterval(-25.0)
        satelliteStore = satelliteStore.filter { $0.value.lastSeen > activeThreshold }
        liveBridgeSatellites = satelliteStore.values.map { $0.info }
        if !liveBridgeSatellites.isEmpty {
            hasExternalHardwareFix = true
            updateSatellites()
        }
    }

    private func parseNmeaCoord(_ rawVal: String, dir: String) -> Double? {
        guard let num = Double(rawVal), num > 0 else { return nil }
        let deg = floor(num / 100.0)
        let min = num - (deg * 100.0)
        var decimal = deg + (min / 60.0)
        if dir == "S" || dir == "W" { decimal = -decimal }
        return decimal
    }
}

// MARK: - Session log replay

extension GnssViewModel {
    /// Starts a replay: a fresh OSNMA session with the loaded OSNMA keys, the log's clock, and the UDP mode.
    /// Live inputs are ignored and nothing is written to the session log until `endReplay()`.
    func beginReplay(fileName: String, at start: Date) {
        logSystem("[REPLAY] Replaying \(fileName) from \(start); replayed data is not written to this log")
        sessionLog.isSuspended = true
        liveClockOffsetSeconds = networkClockOffsetSeconds
        networkClockOffsetSeconds = 0
        replayClock = start
        replayFileName = fileName
        isReplayActive = true
        if selectedMode != 2 { selectedMode = 2 }
        resetSessionState(at: start)
    }

    /// Ends a replay and goes back to live data with a fresh OSNMA session.
    func endReplay() {
        guard isReplayActive else { return }
        replayClock = nil
        isReplayActive = false
        replayFileName = nil
        networkClockOffsetSeconds = liveClockOffsetSeconds
        resetSessionState(at: Date())
        sessionLog.isSuspended = false
        logSystem("[REPLAY] Replay stopped: live data from here on")
    }

    /// Moves the replay clock without data (gaps in the log, pause).
    func advanceReplayClock(to time: Date) {
        guard isReplayActive else { return }
        replayClock = time
    }

    func replayNmea(_ line: String, at time: Date) {
        guard isReplayActive else { return }
        replayClock = time
        if bluetoothManager.nmeaSentences.count >= 100 {
            bluetoothManager.nmeaSentences.removeFirst()
        }
        bluetoothManager.nmeaSentences.append(line)
        processIncomingNmea(line)
    }

    func replayInavPage(svid: Int, band: String, wordType: Int, hex: String, at time: Date) {
        guard isReplayActive, let data = GalileoINavMessage.decodeHexPayload(hex) else { return }
        replayClock = time
        handleInavMessage(GalileoINavMessage(svid: svid, submessageId: wordType, data: data, status: 0,
                                             timestamp: time, band: band))
    }

    /// `[RAWX]` lines hold either a complete UBX frame (USB) or the RAWX payload (Windows relay), in hex.
    /// Android's `PHONE WN ... TOW ... · E<sv> sig <id> <range> m <cno> dB-Hz sigma <m> m` epochs (audit F28).
    func replayPhoneRawx(_ text: String, at time: Date) {
        guard isReplayActive, let epoch = Self.parsePhoneRawx(text, at: time) else { return }
        replayClock = time
        handleRawxEpoch(epoch, rawHex: nil)
    }

    nonisolated static func parsePhoneRawx(_ text: String, at time: Date) -> RawxEpoch? {
        guard let head = text.range(of: #"^PHONE WN (\d+) TOW (-?[\d.]+)"#, options: .regularExpression) else { return nil }
        let fields = text[head].split(separator: " ")
        guard fields.count >= 5, let week = Int(fields[2]), let tow = Double(fields[4]) else { return nil }
        let pattern = try! NSRegularExpression(pattern: #"E(\d{1,2}) sig (\d+) (-?[\d.]+) m (-?[\d.]+) dB-Hz sigma (-?[\d.]+) m"#)
        let ns = text as NSString
        let measurements = pattern.matches(in: text, range: NSRange(location: 0, length: ns.length)).compactMap { m -> RawxMeasurement? in
            func g(_ i: Int) -> String { ns.substring(with: m.range(at: i)) }
            guard let sv = Int(g(1)), let sig = Int(g(2)), let range = Double(g(3)), let cno = Double(g(4)), let sigma = Double(g(5))
            else { return nil }
            return RawxMeasurement(gnssId: 2, svId: sv, sigId: sig, pseudorangeM: range, cnoDbHz: Int(cno.rounded()),
                                   pseudorangeStdevM: sigma, pseudorangeValid: true)
        }
        return RawxEpoch(rcvTowSeconds: tow, week: week, leapSeconds: 18, measurements: measurements, receivedAt: time)
    }

    func replayRawx(hex: String, at time: Date) {
        guard isReplayActive, let epoch = UbxRawxParser.parseLogHex(hex, at: time) else { return }
        replayClock = time
        handleRawxEpoch(epoch, rawHex: hex)
    }

    /// Forgets everything received so far (OSNMA keys and tags, fixes, satellites, messages); keeps the public keys.
    private func resetSessionState(at now: Date) {
        osnmaVerifier = OsnmaLiveVerifier()
        if let anchors = euspaAnchors {
            osnmaVerifier.applyTrustAnchors(anchors, now: now)
        }
        authenticatedFix = nil
        firstAuthenticatedFixAt = nil
        firstAdmissibleFixAt = nil
        firstOsnmaPageAt = nil
        lastOsnmaPageAt = nil
        clearNavFix()
        lastReceiverFixAt = nil
        receiverGalileoSvidsInFix = []
        receiverReference = nil
        authFixCount = 0
        rawxEpochCount = 0
        lastLoggedAuthPvtReason = nil
        lastLoggedOsnmaStatus = nil
        isTimeSpoofingSuspected = false
        bitwiseMatchedCount = 0
        bitwiseMismatchCount = 0
        osnmaLiveEvents.removeAll()
        messages.removeAll()
        repository.clearMessages()
        bluetoothManager.nmeaSentences.removeAll()
        resetHardwareTelemetry()
        refreshOsnmaLive()
    }
}
