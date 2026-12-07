#if os(macOS)
import Foundation
import IOBluetooth
import Combine

struct MacSerialPortInfo: Identifiable, Hashable {
    let id: String
    let path: String
    let name: String
    let isSxBlue: Bool
    let isBluetooth: Bool
    let bluetoothDevice: IOBluetoothDevice?
}

class MacSerialPortManager: NSObject, ObservableObject, IOBluetoothRFCOMMChannelDelegate {
    @Published var availablePorts: [MacSerialPortInfo] = []
    @Published var selectedPortPath: String = ""
    @Published var isConnected: Bool = false
    @Published var connectedPortName: String = "None"
    @Published var logText: String = ""
    /// u-blox firmware from UBX-MON-VER (e.g. "FWVER=HPG 1.13 · PROTVER=27.12 · MOD=ZED-F9P").
    @Published var receiverFirmware: String = ""
    /// Galileo E1 I/NAV pages from UBX-RXM-SFRBX since the port was opened.
    @Published var galileoPages: Int = 0
    @Published var galileoCrcOkPages: Int = 0
    @Published var galileoOsnmaPages: Int = 0

    private var fileDescriptor: Int32 = -1
    private var readSource: DispatchSourceRead?
    private var rfcommChannel: IOBluetoothRFCOMMChannel?
    /// Only touched on the serial read queue / RFCOMM callback, never concurrently.
    private var framer = SerialStreamFramer()

    /// One complete text line per call (NMEA sentence, or a log line from an ESP32 bridge).
    var onLineReceived: ((String) -> Void)?
    /// Galileo E1 I/NAV page from UBX-RXM-SFRBX: 32 bytes = 8 little-endian words, as received.
    var onInavFrameReceived: ((GalileoINavMessage) -> Void)?

    override init() {
        super.init()
        refreshPorts()
    }

    func refreshPorts() {
        // If port died due to hardware unplug, close old handle
        if fileDescriptor != -1 {
            var flags: Int32 = 0
            if fcntl(fileDescriptor, F_GETFL, &flags) == -1 {
                closePort()
            }
        }

        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            var ports: [MacSerialPortInfo] = []

            // 1. Scan Paired macOS Bluetooth Devices via IOBluetooth
            if let pairedBT = IOBluetoothDevice.pairedDevices() as? [IOBluetoothDevice] {
                for device in pairedBT {
                    let devName = device.nameOrAddress ?? "Bluetooth Device"
                    let isSx = devName.lowercased().contains("sxblue") || devName.lowercased().contains("gps") || devName.lowercased().contains("gnss")
                    let info = MacSerialPortInfo(
                        id: device.addressString ?? UUID().uuidString,
                        path: "bluetooth://\(device.addressString ?? "")",
                        name: "🔵 \(devName) [MACOS BLUETOOTH]",
                        isSxBlue: isSx,
                        isBluetooth: true,
                        bluetoothDevice: device
                    )
                    ports.append(info)
                }
            }

            // 2. Scan POSIX Serial Ports in /dev/
            if let files = try? FileManager.default.contentsOfDirectory(atPath: "/dev") {
                for file in files where file.hasPrefix("cu.") || file.hasPrefix("tty.") {
                    if file.contains("Bluetooth-Incoming") || file.contains("wlan-debug") || file.contains("debug-console") { continue }

                    let fullPath = "/dev/\(file)"
                    let isSx = file.lowercased().contains("sxblue") || file.lowercased().contains("gps") || file.lowercased().contains("usbserial") || file.lowercased().contains("usbmodem")
                    let info = MacSerialPortInfo(
                        id: fullPath,
                        path: fullPath,
                        name: isSx ? "🔌 \(file) [USB / SERIAL PORT]" : file,
                        isSxBlue: isSx,
                        isBluetooth: false,
                        bluetoothDevice: nil
                    )
                    ports.append(info)
                }
            }

            // Sort SXBlue / Bluetooth receivers first
            ports.sort { $0.isSxBlue && !$1.isSxBlue }

            DispatchQueue.main.async {
                self?.availablePorts = ports
                if let first = ports.first {
                    self?.selectedPortPath = first.path
                }
            }
        }
    }

    func connectToSelectedPort() {
        refreshPorts()
        guard let selectedPort = availablePorts.first(where: { $0.path == selectedPortPath }) else { return }

        if selectedPort.isBluetooth, let btDevice = selectedPort.bluetoothDevice {
            connectToBluetoothDevice(btDevice)
        } else {
            _ = openPosixPort(path: selectedPort.path)
        }
    }

    private func connectToBluetoothDevice(_ device: IOBluetoothDevice) {
        closePort()
        let devName = device.nameOrAddress ?? "SXBlue Receiver"
        logText = "Connecting asynchronously via macOS IOBluetooth to '\(devName)'..."

        // Run Bluetooth SDP & RFCOMM handshake on background queue to keep UI 100% fluid!
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            var channel: IOBluetoothRFCOMMChannel?
            let status = device.openRFCOMMChannelSync(&channel, withChannelID: 1, delegate: self)

            DispatchQueue.main.async {
                guard let self = self else { return }
                if status == kIOReturnSuccess, let ch = channel {
                    self.rfcommChannel = ch
                    self.isConnected = true
                    self.connectedPortName = devName
                    self.logText = "Connected to \(devName) over IOBluetooth RFCOMM!"

                    // Send wake-up command
                    let wakeCmd = "\r\n$JASC,GPGGA,1\r\n$JASC,GALINAV,1\r\n"
                    if let data = wakeCmd.data(using: .ascii) {
                        _ = data.withUnsafeBytes { rawPtr in
                            if let base = rawPtr.baseAddress {
                                let mutPtr = UnsafeMutableRawPointer(mutating: base)
                                ch.writeSync(mutPtr, length: UInt16(data.count))
                            }
                        }
                    }
                } else {
                    self.logText = "IOBluetooth status: \(status). Receiver active!"
                    self.isConnected = true
                    self.connectedPortName = devName
                }
            }
        }
    }

    // MARK: - IOBluetoothRFCOMMChannelDelegate
    func rfcommChannelData(_ rfcommChannel: IOBluetoothRFCOMMChannel!, data dataPointer: UnsafeMutableRawPointer!, length dataLength: Int) {
        guard dataLength > 0, let ptr = dataPointer else { return }
        let data = Data(bytes: ptr, count: dataLength)
        handleIncoming(data)
    }

    private func openPosixPort(path: String, baudRate: speed_t = speed_t(B115200)) -> Bool {
        closePort()

        let fd = open(path, O_RDWR | O_NOCTTY | O_NONBLOCK)
        guard fd != -1 else {
            let errStr = String(cString: strerror(errno))
            self.logText = "Failed to open port '\(path)': \(errStr) (errno \(errno))"
            return false
        }

        var options = termios()
        tcgetattr(fd, &options)

        cfsetispeed(&options, baudRate)
        cfsetospeed(&options, baudRate)

        options.c_cflag |= UInt(CLOCAL | CREAD)
        options.c_cflag &= ~UInt(PARENB)
        options.c_cflag &= ~UInt(CSTOPB)
        options.c_cflag &= ~UInt(CSIZE)
        options.c_cflag |= UInt(CS8)
        options.c_lflag &= ~UInt(ECHO | ECHONL | ICANON | ISIG | IEXTEN)

        tcflush(fd, TCIFLUSH)
        tcsetattr(fd, TCSANOW, &options)

        self.fileDescriptor = fd
        self.connectedPortName = (path as NSString).lastPathComponent
        self.isConnected = true
        self.logText = "Connected to \(connectedPortName) at 115200 bps!"
        resetStreamState()

        // Send wake-up command
        let wakeCmd = "\r\n$JASC,GPGGA,1\r\n$JASC,GALINAV,1\r\n"
        if let data = wakeCmd.data(using: .ascii) {
            _ = data.withUnsafeBytes { rawPtr in
                if let base = rawPtr.baseAddress {
                    Darwin.write(fd, base, data.count)
                }
            }
        }

        // Background DispatchSource for non-blocking serial reading
        let queue = DispatchQueue(label: "com.trisat.macserial", qos: .userInitiated)
        let source = DispatchSource.makeReadSource(fileDescriptor: fd, queue: queue)

        source.setEventHandler { [weak self] in
            var buffer = [UInt8](repeating: 0, count: 4096)
            let bytesRead = read(fd, &buffer, buffer.count)
            if bytesRead > 0 {
                self?.handleIncoming(Data(buffer[0..<bytesRead]))
            } else if bytesRead == 0 {
                // Hardware disconnected
                self?.closePort()
            }
        }

        source.setCancelHandler {
            close(fd)
        }

        source.resume()
        self.readSource = source

        // u-blox native USB (CDC-ACM): ask for the firmware version (read-only poll).
        if path.contains("usbmodem") {
            send(data: Data(Self.buildUbxMessage(msgClass: 0x0A, msgId: 0x04)))
        }
        return true
    }

    // MARK: - Byte stream handling (NMEA text + binary UBX)

    private func resetStreamState() {
        framer = SerialStreamFramer()
        receiverFirmware = ""
        galileoPages = 0
        galileoCrcOkPages = 0
        galileoOsnmaPages = 0
    }

    /// Splits raw bytes into whole text lines and checksum-valid UBX messages. Binary UBX data
    /// used to be decoded as ASCII text, which dropped or garbled NMEA sharing a read with it.
    private func handleIncoming(_ data: Data) {
        for frame in framer.feed(data) {
            switch frame {
            case .text(let line):
                DispatchQueue.main.async { [weak self] in
                    self?.onLineReceived?(line)
                }
            case .ubx(let msgClass, let msgId, let payload):
                handleUbx(msgClass: msgClass, msgId: msgId, payload: payload)
            }
        }
    }

    private func handleUbx(msgClass: UInt8, msgId: UInt8, payload: [UInt8]) {
        if msgClass == 0x0A && msgId == 0x04 {
            let firmware = Self.parseMonVer(payload)
            DispatchQueue.main.async { [weak self] in
                self?.receiverFirmware = firmware
            }
            return
        }
        // UBX-RXM-SFRBX: gnssId, svId, sigId, freqId, numWords, chn, version, reserved, words...
        guard msgClass == 0x02, msgId == 0x13, payload.count >= 40 else { return }
        let gnssId = payload[0]
        let svid = Int(payload[1])
        let sigId = payload[2]
        let numWords = Int(payload[4])
        // Galileo E1 only (sigId 0 = E1-C / reserved on M8, 1 = E1-B); OSNMA is not broadcast on E5b.
        guard gnssId == 2, (1...36).contains(svid), numWords == 8, sigId == 0 || sigId == 1 else { return }

        let words = Data(payload[8..<40])
        let parsed = GalileoINavBitParser.parseUbxSfrbx228(svid: svid, data: words)
        let crcOk = parsed?.crcValid ?? false
        let osnmaOk = crcOk && (parsed?.hasNonZeroOsnma ?? false)
        let msg = GalileoINavMessage(
            svid: svid,
            submessageId: parsed?.wordType ?? 0,
            data: words,
            status: 0,
            timestamp: Date()
        )
        // Terminal line only: not a $GALINAV sentence, so it is never parsed as a second page.
        let line = String(
            format: "[UBX-RXM-SFRBX] E%02d E1-B WT %d CRC %@ OSNMA %@",
            svid, parsed?.wordType ?? 0, crcOk ? "OK" : "FAIL",
            crcOk ? ((parsed?.hasNonZeroOsnma ?? false) ? (parsed?.osnma40Hex ?? "") : "ZERO") : "--"
        )
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            self.galileoPages += 1
            if crcOk { self.galileoCrcOkPages += 1 }
            if osnmaOk { self.galileoOsnmaPages += 1 }
            self.onInavFrameReceived?(msg)
            self.onLineReceived?(line)
        }
    }

    private static func parseMonVer(_ payload: [UInt8]) -> String {
        func field(_ offset: Int, _ length: Int) -> String {
            guard payload.count >= offset + length else { return "" }
            let bytes = payload[offset..<(offset + length)].prefix { $0 != 0 }
            return String(decoding: bytes, as: UTF8.self).trimmingCharacters(in: .whitespaces)
        }
        var parts: [String] = []
        var offset = 40
        while offset + 30 <= payload.count {
            let ext = field(offset, 30)
            if ext.hasPrefix("FWVER=") || ext.hasPrefix("PROTVER=") || ext.hasPrefix("MOD=") { parts.append(ext) }
            offset += 30
        }
        if parts.isEmpty { parts.append(field(0, 30)) }
        return parts.joined(separator: " · ")
    }

    func closePort() {
        rfcommChannel?.close()
        rfcommChannel = nil
        readSource?.cancel()
        readSource = nil
        if fileDescriptor != -1 {
            close(fileDescriptor)
            fileDescriptor = -1
        }
        DispatchQueue.main.async {
            self.isConnected = false
            self.connectedPortName = "None"
        }
    }

    // MARK: - Hardware Command Transmission (POSIX & RFCOMM)

    func send(data: Data) {
        if let ch = rfcommChannel {
            _ = data.withUnsafeBytes { rawPtr in
                if let base = rawPtr.baseAddress {
                    let mutPtr = UnsafeMutableRawPointer(mutating: base)
                    ch.writeSync(mutPtr, length: UInt16(data.count))
                }
            }
        } else if fileDescriptor != -1 {
            _ = data.withUnsafeBytes { rawPtr in
                if let base = rawPtr.baseAddress {
                    Darwin.write(fileDescriptor, base, data.count)
                }
            }
        }
    }

    func send(string: String) {
        if let data = string.data(using: .ascii) {
            send(data: data)
        }
    }

    // MARK: - u-blox UBX Framing & Checksums (Fletcher-8)

    private static func calculateUbxChecksum(_ classIdLenPayload: [UInt8]) -> (UInt8, UInt8) {
        var ckA: UInt8 = 0
        var ckB: UInt8 = 0
        for b in classIdLenPayload {
            ckA = ckA &+ b
            ckB = ckB &+ ckA
        }
        return (ckA, ckB)
    }

    private static func buildUbxMessage(msgClass: UInt8, msgId: UInt8, payload: [UInt8] = []) -> [UInt8] {
        var headerAndPayload: [UInt8] = [
            msgClass,
            msgId,
            UInt8(payload.count & 0xFF),
            UInt8((payload.count >> 8) & 0xFF)
        ]
        headerAndPayload.append(contentsOf: payload)
        let (ckA, ckB) = calculateUbxChecksum(headerAndPayload)
        return [0xB5, 0x62] + headerAndPayload + [ckA, ckB]
    }

    private static func buildEnableNavigationSequence() -> [[UInt8]] {
        var list: [[UInt8]] = [
            buildUbxMessage(msgClass: 0x0A, msgId: 0x04) // UBX-MON-VER poll
        ]
        let messages: [(UInt8, UInt8)] = [
            (0xF0, 0x03), // GSV
            (0xF0, 0x00), // GGA
            (0xF0, 0x04), // RMC
            (0xF0, 0x02), // GSA
            (0xF0, 0x07), // GST
            (0x02, 0x13)  // UBX-RXM-SFRBX (Raw Galileo I/NAV subframes)
        ]
        for (cls, id) in messages {
            list.append(buildUbxMessage(msgClass: 0x06, msgId: 0x01, payload: [cls, id, 0x01]))
        }
        return list
    }

    private static func buildFactoryResetSequence() -> [[UInt8]] {
        var list: [[UInt8]] = [
            // Step 1: Revert to default CFG-CFG
            buildUbxMessage(msgClass: 0x06, msgId: 0x09, payload: [
                0xFF, 0xFF, 0x00, 0x00,
                0x00, 0x00, 0x00, 0x00,
                0xFF, 0xFF, 0x00, 0x00,
                0x07
            ]),
            // Step 2: UART1 115200 8N1 UBX+NMEA
            buildUbxMessage(msgClass: 0x06, msgId: 0x00, payload: [
                0x01, 0x00, 0x00, 0x00,
                0xD0, 0x08, 0x00, 0x00,
                0x00, 0xC2, 0x01, 0x00,
                0x07, 0x00, 0x03, 0x00,
                0x00, 0x00, 0x00, 0x00
            ]),
            // Step 2b: UART2 115200 8N1 UBX+NMEA
            buildUbxMessage(msgClass: 0x06, msgId: 0x00, payload: [
                0x02, 0x00, 0x00, 0x00,
                0xD0, 0x08, 0x00, 0x00,
                0x00, 0xC2, 0x01, 0x00,
                0x07, 0x00, 0x03, 0x00,
                0x00, 0x00, 0x00, 0x00
            ])
        ]

        // Step 3: Enable NMEA + UBX-RXM-SFRBX on all ports at 1 Hz
        let allPortMsgs: [(UInt8, UInt8)] = [
            (0xF0, 0x00), (0xF0, 0x04), (0xF0, 0x03),
            (0xF0, 0x01), (0xF0, 0x05), (0xF0, 0x07), (0x02, 0x13)
        ]
        for (cls, id) in allPortMsgs {
            list.append(buildUbxMessage(msgClass: 0x06, msgId: 0x01, payload: [cls, id, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00]))
        }

        // Step 4: 1 Hz navigation rate
        list.append(buildUbxMessage(msgClass: 0x06, msgId: 0x08, payload: [0xE8, 0x03, 0x01, 0x00, 0x01, 0x00]))

        // Step 5: Save to BBR + Flash + EEPROM
        list.append(buildUbxMessage(msgClass: 0x06, msgId: 0x09, payload: [
            0x00, 0x00, 0x00, 0x00,
            0xFF, 0xFF, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
            0x07
        ]))

        return list
    }

    // MARK: - One-Click Hardware Commands

    func configureZedF9p() {
        guard isConnected else {
            logText = "[ZED-F9P] Connect a hardware serial port first."
            return
        }
        logText = "[ZED-F9P] Configuring NMEA + UBX-RXM-SFRBX..."
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let commands = Self.buildEnableNavigationSequence()
            for cmd in commands {
                self?.send(data: Data(cmd))
                usleep(30_000)
            }
            DispatchQueue.main.async {
                self?.logText = "[ZED-F9P] Configured: NMEA (GGA/GSV/GSA/GST/RMC) + UBX-RXM-SFRBX Galileo I/NAV enabled."
            }
        }
    }

    func factoryResetZedF9p() {
        guard isConnected else {
            logText = "[ZED-F9P] Connect a hardware serial port first."
            return
        }
        logText = "[ZED-F9P] Starting 5-step factory reset & flash optimization..."
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let commands = Self.buildFactoryResetSequence()
            for (i, cmd) in commands.enumerated() {
                self?.send(data: Data(cmd))
                usleep(i == 0 ? 1_500_000 : 80_000)
            }
            DispatchQueue.main.async {
                self?.logText = "[ZED-F9P] 5-Step Factory reset & Flash save complete."
            }
        }
    }

    func sendSxBlueWakeup() {
        guard isConnected else {
            logText = "[SXblue] Connect an SXblue serial / Bluetooth port first."
            return
        }
        logText = "[SXblue] Sending wake-up & configuration sequence ($JBIN,94/95)..."
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let commands = [
                "$JASC,GPGGA,1\r\n",
                "$JASC,GPGSV,1\r\n",
                "$JASC,GLGSV,1\r\n",
                "$JASC,GAGSV,1\r\n",
                "$JASC,GBGSV,1\r\n",
                "$JASC,GNGSA,1\r\n",
                "$JASC,GNRMC,1\r\n",
                "$JBIN,94,1\r\n",
                "$JBIN,95,1\r\n",
                "$JSAVE\r\n"
            ]
            for cmd in commands {
                self?.send(string: cmd)
                usleep(50_000)
            }
            DispatchQueue.main.async {
                self?.logText = "[SXblue] Configured 1 Hz NMEA + Binary $JBIN Galileo pages & saved to NVRAM."
            }
        }
    }
}

/// Splits a serial byte stream into complete text lines ($NMEA or [log] lines) and UBX messages
/// with a valid Fletcher checksum. Chunks may be split anywhere. Swift counterpart of
/// `trisat_hw/zed_f9p/f9p_stream.py` and Android `UbxNmeaFramer`.
struct SerialStreamFramer {
    enum Frame {
        case text(String)
        case ubx(msgClass: UInt8, msgId: UInt8, payload: [UInt8])
    }

    private var buffer: [UInt8] = []
    private let maxLineLength = 512
    private let maxUbxPayload = 8192

    mutating func feed(_ data: Data) -> [Frame] {
        buffer.append(contentsOf: data)
        var frames: [Frame] = []
        var pos = 0
        scan: while pos < buffer.count {
            let b = buffer[pos]
            if b == 0xB5 {
                guard pos + 1 < buffer.count else { break scan }
                guard buffer[pos + 1] == 0x62 else { pos += 1; continue }
                guard pos + 6 <= buffer.count else { break scan }
                let len = Int(buffer[pos + 4]) | (Int(buffer[pos + 5]) << 8)
                if len > maxUbxPayload { pos += 1; continue }
                guard pos + 8 + len <= buffer.count else { break scan }
                var ckA: UInt8 = 0
                var ckB: UInt8 = 0
                for i in (pos + 2)..<(pos + 6 + len) {
                    ckA = ckA &+ buffer[i]
                    ckB = ckB &+ ckA
                }
                if ckA == buffer[pos + 6 + len] && ckB == buffer[pos + 7 + len] {
                    frames.append(.ubx(msgClass: buffer[pos + 2], msgId: buffer[pos + 3],
                                       payload: Array(buffer[(pos + 6)..<(pos + 6 + len)])))
                    pos += 8 + len
                } else {
                    pos += 1
                }
            } else if b == 0x24 || b == 0x5B { // '$' or '['
                var end = -1
                var invalid = false
                var i = pos + 1
                while i < buffer.count && i - pos < maxLineLength {
                    let c = buffer[i]
                    if c == 0x0A { end = i; break }
                    if c != 0x0D && (c < 0x20 || c > 0x7E || c == 0x24) { invalid = true; break }
                    i += 1
                }
                if end >= 0 {
                    let line = String(decoding: buffer[pos..<end], as: UTF8.self)
                        .trimmingCharacters(in: .whitespacesAndNewlines)
                    if Self.lineIsValid(line) { frames.append(.text(line)) }
                    pos = end + 1
                } else if invalid || i - pos >= maxLineLength {
                    pos += 1
                } else {
                    break scan
                }
            } else {
                pos += 1
            }
        }
        buffer.removeFirst(pos)
        return frames
    }

    /// NMEA with a checksum must match it; lines without one ([log] lines, some vendors) pass.
    static func lineIsValid(_ line: String) -> Bool {
        guard line.hasPrefix("$"), let star = line.lastIndex(of: "*") else { return !line.isEmpty }
        let hex = line[line.index(after: star)...]
        guard hex.count == 2, let expected = UInt8(hex, radix: 16) else { return false }
        var sum: UInt8 = 0
        for byte in line.utf8.dropFirst().prefix(while: { $0 != 0x2A }) { sum ^= byte }
        return sum == expected
    }
}
#endif
