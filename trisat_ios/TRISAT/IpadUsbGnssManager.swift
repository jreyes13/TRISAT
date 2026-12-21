import Foundation
import Combine

/// Direct USB-C link to a u-blox receiver (ZED-F9P, NEO-M8, ...) on M-series iPads, through the
/// TRISATUbloxDriver DriverKit extension embedded in the app (`trisat_ios/TRISATUbloxDriver`).
///
/// The driver copies the receiver's byte stream into a ring buffer that this class maps read-only and
/// polls 20 times a second; `SerialStreamFramer` splits it into NMEA lines and UBX messages.
/// The driver reads the receiver only while this class asks for data: it pauses in the background.
/// UBX-RXM-SFRBX pages go to live OSNMA and UBX-RXM-RAWX epochs to the OSNMA-authenticated position,
/// exactly as on the macOS serial port. The first time, the user must allow the driver in
/// Settings › General › Drivers (or Settings › Privacy & Security › Drivers).
final class IpadUsbGnssManager: ObservableObject {
    enum LinkState: Equatable {
        case unsupported(String)
        case waitingForDriver
        case connected
    }

    @Published private(set) var state: LinkState = .waitingForDriver
    @Published private(set) var statusText: String = "Waiting for a u-blox receiver on USB-C…"
    @Published private(set) var productId: Int? = nil
    @Published private(set) var bytesReceived: UInt64 = 0
    @Published private(set) var receiverFirmware: String = ""
    @Published private(set) var galileoPages: Int = 0
    @Published private(set) var galileoCrcOkPages: Int = 0
    @Published private(set) var galileoOsnmaPages: Int = 0
    @Published private(set) var rawxEpochs: Int = 0
    @Published private(set) var droppedBytes: UInt64 = 0
    @Published private(set) var lastWriteError: String? = nil

    var onDiagnostics: ((String) -> Void)?
    var onConnected: (() -> Void)?
    var onDisconnected: (() -> Void)?
    var onLineReceived: ((String) -> Void)?
    var onInavFrameReceived: ((GalileoINavMessage) -> Void)?
    /// RAWX epoch and the hex of its complete UBX frame (written to the session log).
    var onRawxReceived: ((RawxEpoch, String) -> Void)?

    var isConnected: Bool { state == .connected }

    /// Mirrors `TrisatUbloxShared.h`.
    private enum Shared {
        static let serviceName = "TRISATUbloxDriver"
        static let methodWrite: UInt32 = 0
        static let methodStatus: UInt32 = 1
        static let methodSetStreaming: UInt32 = 2
        static let memoryRing: UInt32 = 0
        static let ringMagic: UInt32 = 0x5452_4955
        static let headerSize = 64
        static let maxWrite = 4096
    }

    private var framer = SerialStreamFramer()
    private var discoveryTimer: Timer?
    private var readTimer: Timer?
    private var readCount: UInt64 = 0
    private var lastDataAt: Date = .distantPast
    private var started = false

    #if os(iOS) && !targetEnvironment(simulator)
    private var connection: io_connect_t = 0
    private var ringAddress: mach_vm_address_t = 0
    private var ringSize: mach_vm_size_t = 0
    private var ringCapacity: UInt64 = 0
    #endif

    init() {
        #if !os(iOS)
        state = .unsupported("Direct USB through DriverKit is the iPad path; on the Mac use the USB serial port list.")
        statusText = "Not used on this platform."
        #elseif targetEnvironment(simulator)
        state = .unsupported("The iOS Simulator has no USB: run TRISAT on an M-series iPad.")
        statusText = "USB-C receivers need a physical M-series iPad."
        #elseif TRISAT_NO_USB_DRIVER
        // TestFlight configuration: the DriverKit extension is left out until Apple grants the USB entitlement.
        state = .unsupported("This build does not include the USB-C driver. Connect the receiver through the ESP32 bridge over Bluetooth or Wi-Fi.")
        statusText = "USB-C driver not included in this build."
        #endif
    }

    deinit {
        discoveryTimer?.invalidate()
        readTimer?.invalidate()
    }

    /// Starts looking for the driver (every 2 s while no receiver is attached).
    func start() {
        guard !started else { return }
        #if TRISAT_NO_USB_DRIVER
        return
        #else
        started = true
        #if os(iOS) && !targetEnvironment(simulator)
        tryConnect()
        startDiscoveryTimer()
        #endif
        #endif
    }

    /// Stops the USB timers while the app is in the background and asks the driver to stop reading the receiver.
    func suspendForBackground() {
        #if os(iOS) && !targetEnvironment(simulator)
        if state == .connected { setDriverStreaming(false) }
        #endif
        discoveryTimer?.invalidate()
        discoveryTimer = nil
        readTimer?.invalidate()
        readTimer = nil
    }

    /// Restarts the USB timers. A receiver unplugged in the meantime is detected at once.
    func resumeFromBackground() {
        #if os(iOS) && !targetEnvironment(simulator)
        guard started, discoveryTimer == nil else { return }
        if state == .connected {
            lastDataAt = Date()
            checkAlive()
        }
        if state == .connected {
            // Bytes read before the pause would be timestamped now: drop them and start from fresh data.
            skipToNewestData()
            setDriverStreaming(true)
            startReadTimer()
        } else {
            tryConnect()
        }
        startDiscoveryTimer()
        #endif
    }

    /// Re-sends the commands that enable UBX-RXM-SFRBX and UBX-RXM-RAWX on the USB port, and polls MON-VER.
    func configureForOsnma() {
        var ok = true
        for command in UbxMessages.enableOsnmaStream + [UbxMessages.pollMonVer] {
            ok = write(command) && ok
        }
        statusText = ok
            ? "Receiver configured: UBX-RXM-SFRBX + UBX-RXM-RAWX enabled on USB."
            : "Could not configure the receiver: \(lastWriteError ?? "write failed")"
    }

    /// Restricts the receiver to Galileo (UBX-CFG-GNSS), like the macOS "Galileo Only" button.
    func configureGalileoOnly() {
        let blocks: [[UInt8]] = [
            [0, 8, 16, 0, 0x00, 0x00, 0x01, 0x01],  // GPS disabled
            [1, 1, 3, 0, 0x00, 0x00, 0x00, 0x01],   // SBAS disabled
            [2, 10, 18, 0, 0x01, 0x00, 0x21, 0x01], // Galileo E1 + E5b enabled
            [3, 2, 5, 0, 0x00, 0x00, 0x11, 0x01],   // BeiDou disabled
            [5, 0, 4, 0, 0x00, 0x00, 0x05, 0x01],   // QZSS disabled
            [6, 8, 12, 0, 0x00, 0x00, 0x01, 0x01],  // GLONASS disabled
        ]
        var payload: [UInt8] = [0x00, 0x00, 0xFF, UInt8(blocks.count)]
        for block in blocks { payload.append(contentsOf: block) }
        statusText = write(UbxMessages.frame(msgClass: 0x06, msgId: 0x3E, payload: payload))
            ? "Receiver set to Galileo only (UBX-CFG-GNSS)."
            : "Could not send UBX-CFG-GNSS: \(lastWriteError ?? "write failed")"
    }

    /// Re-enables GPS, Galileo, BeiDou and GLONASS (UBX-CFG-GNSS).
    func configureAllConstellations() {
        let blocks: [[UInt8]] = [
            [0, 8, 16, 0, 0x01, 0x00, 0x01, 0x01],
            [1, 1, 3, 0, 0x01, 0x00, 0x01, 0x01],
            [2, 8, 16, 0, 0x01, 0x00, 0x21, 0x01],
            [3, 2, 8, 0, 0x01, 0x00, 0x11, 0x01],
            [5, 0, 3, 0, 0x01, 0x00, 0x05, 0x01],
            [6, 8, 12, 0, 0x01, 0x00, 0x01, 0x01],
        ]
        var payload: [UInt8] = [0x00, 0x00, 0xFF, UInt8(blocks.count)]
        for block in blocks { payload.append(contentsOf: block) }
        statusText = write(UbxMessages.frame(msgClass: 0x06, msgId: 0x3E, payload: payload))
            ? "Receiver set to GPS + Galileo + BeiDou + GLONASS."
            : "Could not send UBX-CFG-GNSS: \(lastWriteError ?? "write failed")"
    }

    // MARK: - Stream decoding (platform independent)

    private func consume(_ bytes: [UInt8]) {
        bytesReceived &+= UInt64(bytes.count)
        lastDataAt = Date()
        for frame in framer.feed(Data(bytes)) {
            switch frame {
            case .text(let line):
                if line.hasPrefix("$") { onLineReceived?(line) }
            case .ubx(let msgClass, let msgId, let payload):
                handleUbx(msgClass: msgClass, msgId: msgId, payload: payload)
            }
        }
    }

    private func handleUbx(msgClass: UInt8, msgId: UInt8, payload: [UInt8]) {
        if msgClass == 0x0A && msgId == 0x04 {
            receiverFirmware = UbxMessages.monVerSummary(payload)
            return
        }
        if msgClass == UbxRawxParser.msgClass && msgId == UbxRawxParser.msgId {
            if let epoch = UbxRawxParser.parsePayload(payload, receivedAt: Date()) {
                rawxEpochs += 1
                let hex = UbxMessages.frame(msgClass: msgClass, msgId: msgId, payload: payload)
                    .map { String(format: "%02X", $0) }.joined()
                onRawxReceived?(epoch, hex)
            }
            return
        }
        if msgClass == UbxGalileoSfrbx.msgClass && msgId == UbxGalileoSfrbx.msgId,
           let msg = UbxGalileoSfrbx.message(from: payload) {
            let isE5b = msg.band.contains("E5")
            let parsed = GalileoINavBitParser.parseUbxSfrbx228(svid: msg.svid, data: msg.data)
            let crcOk = parsed?.crcValid ?? false
            let osnmaNonZero = crcOk && !isE5b && (parsed?.hasNonZeroOsnma ?? false)
            if !isE5b {
                galileoPages += 1
                if crcOk { galileoCrcOkPages += 1 }
                if osnmaNonZero { galileoOsnmaPages += 1 }
            }
            onInavFrameReceived?(msg)
            // Terminal line only: deliberately not a $GALINAV sentence, so it is not parsed twice.
            let osnmaText = (crcOk && !isE5b) ? (osnmaNonZero ? (parsed?.osnma40Hex ?? "--") : "ZERO") : "--"
            onLineReceived?(String(format: "[UBX-RXM-SFRBX] E%02d %@ WT %d CRC %@ OSNMA %@",
                                   msg.svid, msg.band, msg.submessageId, crcOk ? "OK" : "FAIL", osnmaText))
        }
    }

    // MARK: - DriverKit link (M-series iPad only)

    #if os(iOS) && !targetEnvironment(simulator)
    private func startDiscoveryTimer() {
        discoveryTimer?.invalidate()
        discoveryTimer = Timer.scheduledTimer(withTimeInterval: 2.0, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                if self.state == .connected { self.checkAlive() } else { self.tryConnect() }
            }
        }
    }

    private func startReadTimer() {
        readTimer?.invalidate()
        readTimer = Timer.scheduledTimer(withTimeInterval: 0.05, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.drainRing() }
        }
    }

    private func tryConnect() {
        let service = IOServiceGetMatchingService(kIOMainPortDefault, IOServiceNameMatching(Shared.serviceName))
        guard service != IO_OBJECT_NULL else {
            if state != .waitingForDriver {
                state = .waitingForDriver
            }
            statusText = "Waiting for a u-blox receiver on USB-C. If it is plugged in, allow \"TRISAT\" in Settings › General › Drivers."
            return
        }
        defer { IOObjectRelease(service) }

        var conn: io_connect_t = 0
        var kr = IOServiceOpen(service, mach_task_self_, 0, &conn)
        guard kr == KERN_SUCCESS else {
            statusText = String(format: "Driver found but it refused the connection (0x%08x).", kr)
            return
        }
        var address: mach_vm_address_t = 0
        var size: mach_vm_size_t = 0
        kr = IOConnectMapMemory64(conn, Shared.memoryRing, mach_task_self_, &address, &size, IOOptionBits(kIOMapAnywhere))
        guard kr == KERN_SUCCESS, size > UInt64(Shared.headerSize),
              let base = UnsafeRawPointer(bitPattern: UInt(address)) else {
            statusText = String(format: "Could not map the driver's receive buffer (0x%08x).", kr)
            IOServiceClose(conn)
            return
        }
        let magic = base.load(fromByteOffset: 12, as: UInt32.self)
        let capacity = UInt64(base.load(fromByteOffset: 8, as: UInt32.self))
        guard magic == Shared.ringMagic, capacity > 0, UInt64(Shared.headerSize) + capacity <= size else {
            statusText = "The driver's receive buffer has an unexpected layout (driver and app versions differ?)."
            IOConnectUnmapMemory64(conn, Shared.memoryRing, mach_task_self_, address)
            IOServiceClose(conn)
            return
        }

        connection = conn
        ringAddress = address
        ringSize = size
        ringCapacity = capacity
        readCount = TrisatUbloxLoadWriteCount(base) // start with fresh data
        framer = SerialStreamFramer()
        setDriverStreaming(true)
        productId = Int(base.load(fromByteOffset: 36, as: UInt32.self))
        state = .connected
        statusText = String(format: "u-blox receiver connected over USB-C (PID 0x%04X).", productId ?? 0)
        lastDataAt = Date()

        startReadTimer()
        onConnected?()
        configureForOsnma()
    }

    private func drainRing() {
        guard connection != 0, let base = UnsafeRawPointer(bitPattern: UInt(ringAddress)) else { return }
        let write = TrisatUbloxLoadWriteCount(base)
        guard write != readCount else { return }
        if write < readCount {
            // The driver restarted (receiver re-plugged): start again from its current position.
            readCount = write
            framer = SerialStreamFramer()
            return
        }
        var pending = write - readCount
        // Keep a 16 KiB margin from the writer; older bytes may already be overwritten.
        let safe = ringCapacity > 16_384 ? ringCapacity - 16_384 : ringCapacity
        if pending > safe {
            droppedBytes &+= pending - safe
            readCount = write - safe
            pending = safe
            framer = SerialStreamFramer()
        }
        let data = base.advanced(by: Shared.headerSize)
        var bytes = [UInt8](repeating: 0, count: Int(pending))
        let offset = Int(readCount % ringCapacity)
        let first = min(Int(pending), Int(ringCapacity) - offset)
        bytes.withUnsafeMutableBytes { dst in
            dst.baseAddress!.copyMemory(from: data.advanced(by: offset), byteCount: first)
            if first < Int(pending) {
                dst.baseAddress!.advanced(by: first).copyMemory(from: data, byteCount: Int(pending) - first)
            }
        }
        readCount = write
        consume(bytes)
    }

    /// Skips what the driver stored while nothing was reading it.
    private func skipToNewestData() {
        guard connection != 0, let base = UnsafeRawPointer(bitPattern: UInt(ringAddress)) else { return }
        readCount = TrisatUbloxLoadWriteCount(base)
        framer = SerialStreamFramer()
    }

    /// Asks the driver to read (true) or pause (false) the receiver's bulk IN endpoint. A driver from before this
    /// call answers "unsupported" and keeps reading all the time, which still works.
    private func setDriverStreaming(_ on: Bool) {
        guard connection != 0 else { return }
        var input: [UInt64] = [on ? 1 : 0]
        let kr = IOConnectCallScalarMethod(connection, Shared.methodSetStreaming, &input, 1, nil, nil)
        if kr != KERN_SUCCESS {
            onDiagnostics?(String(format: "driver did not accept %@ (0x%08x)", on ? "start" : "pause", kr))
        }
    }

    /// Detects an unplugged receiver: the status call fails once the driver has stopped.
    private func checkAlive() {
        var output = [UInt64](repeating: 0, count: 4)
        var count: UInt32 = 4
        let kr = IOConnectCallScalarMethod(connection, Shared.methodStatus, nil, 0, &output, &count)
        if kr != KERN_SUCCESS {
            onDiagnostics?(driverDiagnostics)
            disconnect(reason: String(format: "USB receiver disconnected (status call 0x%08x).", kr))
            return
        }
        if Date().timeIntervalSince(lastDataAt) > 10 {
            statusText = "Connected over USB-C, but no data for \(Int(Date().timeIntervalSince(lastDataAt))) s."
        }
    }

    /// One-line summary of the driver's diagnostic fields in the ring header.
    var driverDiagnostics: String {
        guard connection != 0 || ringAddress != 0, let base = UnsafeRawPointer(bitPattern: UInt(ringAddress)) else {
            return "no ring mapped"
        }
        func u32(_ o: Int) -> UInt32 { base.load(fromByteOffset: o, as: UInt32.self) }
        return String(format: "driver: %@, bytes %llu, reads ok %llu / errors %llu, last read 0x%08x, last write 0x%08x, line state 0x%08x, IF %u IN 0x%02x OUT 0x%02x, last method %u info 0x%05x",
                      base.load(fromByteOffset: 55, as: UInt8.self) == 1 ? "reading" : "paused",
                      base.load(fromByteOffset: 0, as: UInt64.self),
                      base.load(fromByteOffset: 16, as: UInt64.self),
                      base.load(fromByteOffset: 24, as: UInt64.self),
                      u32(40), u32(44), u32(48),
                      UInt32(base.load(fromByteOffset: 54, as: UInt8.self)),
                      UInt32(base.load(fromByteOffset: 52, as: UInt8.self)),
                      UInt32(base.load(fromByteOffset: 53, as: UInt8.self)),
                      u32(56), u32(60))
    }

    private func disconnect(reason: String) {
        readTimer?.invalidate()
        readTimer = nil
        if connection != 0 {
            IOConnectUnmapMemory64(connection, Shared.memoryRing, mach_task_self_, ringAddress)
            IOServiceClose(connection)
        }
        connection = 0
        ringAddress = 0
        ringSize = 0
        state = .waitingForDriver
        statusText = reason
        onDisconnected?()
    }

    @discardableResult
    private func write(_ bytes: [UInt8]) -> Bool {
        guard connection != 0 else {
            lastWriteError = "no receiver connected"
            return false
        }
        guard !bytes.isEmpty, bytes.count <= Shared.maxWrite else {
            lastWriteError = "command too long"
            return false
        }
        let kr = bytes.withUnsafeBytes { raw in
            IOConnectCallStructMethod(connection, Shared.methodWrite, raw.baseAddress, raw.count, nil, nil)
        }
        if kr != KERN_SUCCESS {
            lastWriteError = String(format: "driver write failed (0x%08x)", kr)
            return false
        }
        lastWriteError = nil
        return true
    }
    #else
    var driverDiagnostics: String { "no USB driver on this platform" }

    @discardableResult
    private func write(_ bytes: [UInt8]) -> Bool {
        lastWriteError = "no USB link on this platform"
        return false
    }
    #endif
}
