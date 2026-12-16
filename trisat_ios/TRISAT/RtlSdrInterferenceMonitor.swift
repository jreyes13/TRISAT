import Foundation
import Combine
import Network
import Accelerate

/// RF interference monitor for the Galileo E1 / GPS L1 band using an RTL-SDR through an rtl_tcp server.
///
/// On an M-series iPad the RTL-SDR is driven by the open-source RTLBridge app (USBDriverKit port of
/// librtlsdr, Apache-2.0), which serves rtl_tcp on 127.0.0.1:1234 while it runs in the background. On a
/// Mac or PC any `rtl_tcp -a 0.0.0.0` server works. TRISAT tunes it to 1575.42 MHz with a fixed gain
/// (AGC off, so power changes are visible), and once per second measures:
/// - wideband power relative to a baseline learned while the band was assumed clean,
/// - narrowband peaks (spectral peak-to-median ratio, after removing the RTL-SDR DC spike),
/// - ADC clipping (samples at 0 or 255).
/// The dB values are uncalibrated and relative to the learned baseline; the thresholds are heuristics.
/// The RTL-SDR does not decode Galileo: the authenticated position comes from the u-blox receiver.
final class RtlSdrInterferenceMonitor: ObservableObject {
    enum Level: String {
        case off = "OFF"
        case learning = "LEARNING BASELINE"
        case clean = "CLEAN"
        case elevated = "ELEVATED"
        case interference = "INTERFERENCE"
    }

    struct Settings: Equatable {
        var host: String = "127.0.0.1"
        var port: UInt16 = 1234
        var centerHz: UInt32 = 1_575_420_000
        var sampleRate: UInt32 = 2_048_000
        /// Tenths of a dB (rtl_tcp convention); the server picks the nearest tuner gain.
        var gainTenthsDb: UInt32 = 400
        var biasTee: Bool = false
        var ppm: Int32 = 0
    }

    @Published var settings = Settings()
    @Published private(set) var isConnected = false
    @Published private(set) var statusText = "RTL-SDR not connected."
    @Published private(set) var tunerName = ""
    @Published private(set) var level: Level = .off
    @Published private(set) var powerDb: Double? = nil
    @Published private(set) var baselineDb: Double? = nil
    @Published private(set) var riseDb: Double? = nil
    @Published private(set) var peakToMedianDb: Double? = nil
    @Published private(set) var narrowbandExcessDb: Double? = nil
    @Published private(set) var clippingPercent: Double? = nil
    /// Averaged power spectrum (dB, relative, DC-centred), for display.
    @Published private(set) var spectrumDb: [Float] = []
    @Published private(set) var samplesPerSecond: Double = 0
    @Published private(set) var levelDetail = ""

    /// SYS lines for the session log (state changes only).
    var onLog: ((String) -> Void)?

    // Heuristic thresholds (dB / percent).
    static let elevatedRiseDb = 3.0
    static let interferenceRiseDb = 6.0
    static let elevatedNarrowbandDb = 6.0
    static let interferenceNarrowbandDb = 12.0
    static let elevatedClippingPercent = 0.5
    static let interferenceClippingPercent = 2.0
    static let baselineSeconds = 20

    private var client: RtlTcpClient?
    private var learningPower: [Double] = []
    private var learningPeak: [Double] = []
    private var baselinePeakDb: Double? = nil
    private var lastLoggedLevel: Level = .off

    deinit {
        client?.stop()
    }

    func connect() {
        disconnect(quiet: true)
        let c = RtlTcpClient(settings: settings)
        c.onStatus = { [weak self] text, connected in
            DispatchQueue.main.async {
                guard let self else { return }
                self.statusText = text
                if self.isConnected != connected {
                    self.isConnected = connected
                    if connected {
                        self.level = .learning
                        self.onLog?("[RF] RTL-SDR connected via rtl_tcp \(self.settings.host):\(self.settings.port), \(String(format: "%.2f", Double(self.settings.centerHz) / 1e6)) MHz, gain \(Double(self.settings.gainTenthsDb) / 10) dB, AGC off")
                    } else {
                        self.level = .off
                        self.onLog?("[RF] RTL-SDR disconnected: \(text)")
                    }
                }
            }
        }
        c.onTuner = { [weak self] name in
            DispatchQueue.main.async { self?.tunerName = name }
        }
        c.onMeasurement = { [weak self] m in
            DispatchQueue.main.async { self?.apply(m) }
        }
        client = c
        resetBaseline()
        statusText = "Connecting to rtl_tcp at \(settings.host):\(settings.port)…"
        c.start()
    }

    func disconnect(quiet: Bool = false) {
        client?.stop()
        client = nil
        if isConnected && !quiet { onLog?("[RF] RTL-SDR disconnected by the user") }
        isConnected = false
        level = .off
        if !quiet { statusText = "RTL-SDR not connected." }
    }

    private var reconnectOnResume = false

    /// Closes the 4 MB/s sample stream while the app is in the background.
    func suspendForBackground() {
        guard client != nil else { return }
        reconnectOnResume = true
        disconnect(quiet: true)
        statusText = "RTL-SDR paused while TRISAT is in the background."
    }

    func resumeFromBackground() {
        guard reconnectOnResume else { return }
        reconnectOnResume = false
        connect()
    }

    /// Forgets the baseline and learns it again (only while the band is known to be clean).
    func resetBaseline() {
        learningPower.removeAll()
        learningPeak.removeAll()
        baselineDb = nil
        baselinePeakDb = nil
        riseDb = nil
        narrowbandExcessDb = nil
        if isConnected { level = .learning }
    }

    private func apply(_ m: RtlTcpClient.Measurement) {
        guard isConnected else { return }
        powerDb = m.powerDb
        peakToMedianDb = m.peakToMedianDb
        clippingPercent = m.clippingPercent
        spectrumDb = m.spectrumDb
        samplesPerSecond = m.samplesPerSecond

        if baselineDb == nil {
            learningPower.append(m.powerDb)
            learningPeak.append(m.peakToMedianDb)
            level = .learning
            levelDetail = "Learning the clean-band baseline: \(learningPower.count)/\(Self.baselineSeconds) s. Keep known interference sources off."
            if learningPower.count >= Self.baselineSeconds {
                baselineDb = Self.median(learningPower)
                baselinePeakDb = Self.median(learningPeak)
                onLog?(String(format: "[RF] Baseline learned: power %.1f dB (relative), peak-to-median %.1f dB", baselineDb ?? 0, baselinePeakDb ?? 0))
            }
            return
        }
        guard let base = baselineDb, let basePeak = baselinePeakDb else { return }
        let rise = m.powerDb - base
        let narrow = m.peakToMedianDb - basePeak
        riseDb = rise
        narrowbandExcessDb = narrow

        let newLevel: Level
        if rise >= Self.interferenceRiseDb || narrow >= Self.interferenceNarrowbandDb || m.clippingPercent >= Self.interferenceClippingPercent {
            newLevel = .interference
        } else if rise >= Self.elevatedRiseDb || narrow >= Self.elevatedNarrowbandDb || m.clippingPercent >= Self.elevatedClippingPercent {
            newLevel = .elevated
        } else {
            newLevel = .clean
        }
        level = newLevel
        levelDetail = String(format: "Wideband %+.1f dB vs baseline · narrowband peak %+.1f dB · clipping %.2f %%", rise, narrow, m.clippingPercent)
        if newLevel != lastLoggedLevel {
            lastLoggedLevel = newLevel
            let word = newLevel == .interference ? "Interference alert" : (newLevel == .elevated ? "RF level elevated" : "RF band clean")
            onLog?("[RF] \(word): \(levelDetail)")
        }
    }

    private static func median(_ values: [Double]) -> Double {
        let sorted = values.sorted()
        guard !sorted.isEmpty else { return 0 }
        return sorted.count % 2 == 1 ? sorted[sorted.count / 2] : (sorted[sorted.count / 2 - 1] + sorted[sorted.count / 2]) / 2
    }
}

/// rtl_tcp client and once-per-second signal statistics. Runs on its own queue, off the main actor.
nonisolated final class RtlTcpClient: @unchecked Sendable {
    struct Measurement: Sendable {
        let powerDb: Double
        let peakToMedianDb: Double
        let clippingPercent: Double
        let spectrumDb: [Float]
        let samplesPerSecond: Double
    }

    var onStatus: (@Sendable (String, Bool) -> Void)?
    var onTuner: (@Sendable (String) -> Void)?
    var onMeasurement: (@Sendable (Measurement) -> Void)?

    private let settings: RtlSdrInterferenceMonitor.Settings
    private let queue = DispatchQueue(label: "trisat.rtl-tcp", qos: .userInitiated)
    private var connection: NWConnection?
    private var headerBuffer: [UInt8] = []
    private var headerDone = false
    private var stopped = false

    // Accumulators for the current one-second window.
    private static let fftSize = 1024
    private var windowStart = Date()
    private var sumPower: Double = 0
    private var sampleCount: Int = 0
    private var clippedBytes: Int = 0
    private var byteCount: Int = 0
    private var spectrumAccumulator = [Float](repeating: 0, count: fftSize)
    private var spectrumCount = 0
    private var pendingIq: [UInt8] = []
    private let dft: vDSP_DFT_Setup?
    private let window: [Float]

    init(settings: RtlSdrInterferenceMonitor.Settings) {
        self.settings = settings
        dft = vDSP_DFT_zop_CreateSetup(nil, vDSP_Length(Self.fftSize), .FORWARD)
        window = vDSP.window(ofType: Float.self, usingSequence: .hanningDenormalized, count: Self.fftSize, isHalfWindow: false)
    }

    deinit {
        if let dft { vDSP_DFT_DestroySetup(dft) }
    }

    func start() {
        let host = NWEndpoint.Host(settings.host)
        guard let port = NWEndpoint.Port(rawValue: settings.port) else {
            onStatus?("Invalid rtl_tcp port.", false)
            return
        }
        let conn = NWConnection(host: host, port: port, using: .tcp)
        connection = conn
        conn.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            switch state {
            case .ready:
                self.onStatus?("rtl_tcp connected; waiting for the dongle header…", true)
                self.sendConfiguration()
                self.receive()
            case .failed(let error):
                self.onStatus?("rtl_tcp connection failed: \(error.localizedDescription). Is RTLBridge (or rtl_tcp) running with the server on?", false)
            case .waiting(let error):
                self.onStatus?("Waiting for rtl_tcp at \(self.settings.host):\(self.settings.port): \(error.localizedDescription)", false)
            case .cancelled:
                if !self.stopped { self.onStatus?("rtl_tcp connection closed.", false) }
            default:
                break
            }
        }
        conn.start(queue: queue)
    }

    func stop() {
        queue.async { [weak self] in
            guard let self else { return }
            self.stopped = true
            self.connection?.cancel()
            self.connection = nil
        }
    }

    // rtl_tcp commands: 1 byte opcode + 4-byte big-endian parameter.
    private func command(_ op: UInt8, _ value: UInt32) {
        let bytes: [UInt8] = [op, UInt8(value >> 24 & 0xFF), UInt8(value >> 16 & 0xFF), UInt8(value >> 8 & 0xFF), UInt8(value & 0xFF)]
        connection?.send(content: Data(bytes), completion: .contentProcessed { _ in })
    }

    private func sendConfiguration() {
        command(0x02, settings.sampleRate)          // sample rate
        command(0x01, settings.centerHz)            // centre frequency
        command(0x05, UInt32(bitPattern: settings.ppm)) // frequency correction (ppm)
        command(0x08, 0)                            // RTL2832 digital AGC off
        command(0x03, 1)                            // tuner gain mode: manual
        command(0x04, settings.gainTenthsDb)        // tuner gain (tenths of dB)
        command(0x0E, settings.biasTee ? 1 : 0)     // bias tee (active antenna power)
    }

    private func receive() {
        connection?.receive(minimumIncompleteLength: 1, maximumLength: 256 * 1024) { [weak self] data, _, isComplete, error in
            guard let self else { return }
            if let data, !data.isEmpty {
                self.consume([UInt8](data))
            }
            if isComplete || error != nil {
                if !self.stopped {
                    self.onStatus?(error.map { "rtl_tcp stream ended: \($0.localizedDescription)" } ?? "rtl_tcp server closed the stream.", false)
                }
                return
            }
            self.receive()
        }
    }

    private func consume(_ bytes: [UInt8]) {
        var payload = bytes[...]
        if !headerDone {
            let need = 12 - headerBuffer.count
            headerBuffer.append(contentsOf: payload.prefix(need))
            payload = payload.dropFirst(need)
            guard headerBuffer.count == 12 else { return }
            headerDone = true
            if Array(headerBuffer[0..<4]) == Array("RTL0".utf8) {
                let tuner = UInt32(headerBuffer[4]) << 24 | UInt32(headerBuffer[5]) << 16 | UInt32(headerBuffer[6]) << 8 | UInt32(headerBuffer[7])
                let names: [UInt32: String] = [1: "E4000", 2: "FC0012", 3: "FC0013", 4: "FC2580", 5: "R820T/R820T2", 6: "R828D"]
                onTuner?(names[tuner] ?? "tuner type \(tuner)")
                onStatus?("Streaming 1575.42 MHz from the RTL-SDR (\(names[tuner] ?? "unknown tuner")).", true)
            } else {
                onStatus?("Connected, but the server did not send an rtl_tcp header.", true)
            }
        }
        guard !payload.isEmpty else { return }
        process(Array(payload))
    }

    private func process(_ raw: [UInt8]) {
        byteCount += raw.count
        for b in raw where b == 0 || b == 255 { clippedBytes += 1 }

        // I/Q interleaved unsigned bytes, offset 127.5.
        var iq = pendingIq + raw
        if iq.count % 2 == 1 {
            pendingIq = [iq.removeLast()]
        } else {
            pendingIq = []
        }
        let n = iq.count / 2
        guard n > 0 else { return }
        var floats = [Float](repeating: 0, count: iq.count)
        vDSP.convertElements(of: iq, to: &floats)
        vDSP.add(-127.5, floats, result: &floats)
        vDSP.multiply(1.0 / 127.5, floats, result: &floats)
        sumPower += Double(vDSP.sumOfSquares(floats))
        sampleCount += n

        // A few FFTs per chunk are enough for a stable one-second average.
        let fft = Self.fftSize
        var offset = 0
        var done = 0
        while offset + 2 * fft <= floats.count && done < 4 {
            accumulateSpectrum(floats, start: offset)
            offset += 2 * fft * 8
            done += 1
        }

        if Date().timeIntervalSince(windowStart) >= 1.0 {
            emit()
        }
    }

    private func accumulateSpectrum(_ floats: [Float], start: Int) {
        guard let dft else { return }
        let fft = Self.fftSize
        var re = [Float](repeating: 0, count: fft)
        var im = [Float](repeating: 0, count: fft)
        for k in 0..<fft {
            re[k] = floats[start + 2 * k] * window[k]
            im[k] = floats[start + 2 * k + 1] * window[k]
        }
        var outRe = [Float](repeating: 0, count: fft)
        var outIm = [Float](repeating: 0, count: fft)
        vDSP_DFT_Execute(dft, re, im, &outRe, &outIm)
        for k in 0..<fft {
            spectrumAccumulator[k] += outRe[k] * outRe[k] + outIm[k] * outIm[k]
        }
        spectrumCount += 1
    }

    private func emit() {
        let elapsed = Date().timeIntervalSince(windowStart)
        defer {
            windowStart = Date()
            sumPower = 0
            sampleCount = 0
            clippedBytes = 0
            byteCount = 0
            spectrumAccumulator = [Float](repeating: 0, count: Self.fftSize)
            spectrumCount = 0
        }
        guard sampleCount > 0, spectrumCount > 0 else { return }
        let power = 10 * log10(max(sumPower / Double(sampleCount), 1e-12))
        let fft = Self.fftSize
        // FFT-shift so the centre frequency is in the middle, then convert to dB.
        var shifted = [Float](repeating: 0, count: fft)
        for k in 0..<fft {
            shifted[(k + fft / 2) % fft] = max(spectrumAccumulator[k] / Float(spectrumCount), 1e-12)
        }
        let db = shifted.map { 10 * log10($0) }
        // Inner 80 % of the band, without the RTL-SDR DC spike (±3 bins around the centre).
        let lo = fft / 10, hi = fft - fft / 10, dc = fft / 2
        var inner: [Float] = []
        for k in lo..<hi where abs(k - dc) > 3 { inner.append(shifted[k]) }
        let sorted = inner.sorted()
        let median = sorted.isEmpty ? 1 : sorted[sorted.count / 2]
        let peak = sorted.last ?? median
        let peakToMedian = Double(10 * log10(peak / median))
        // 128 display points (max of each group of 8 bins).
        var display: [Float] = []
        stride(from: 0, to: fft, by: 8).forEach { s in display.append(db[s..<min(s + 8, fft)].max() ?? 0) }
        let m = Measurement(
            powerDb: power,
            peakToMedianDb: peakToMedian,
            clippingPercent: byteCount > 0 ? 100 * Double(clippedBytes) / Double(byteCount) : 0,
            spectrumDb: display,
            samplesPerSecond: Double(sampleCount) / max(elapsed, 0.001)
        )
        onMeasurement?(m)
    }
}
