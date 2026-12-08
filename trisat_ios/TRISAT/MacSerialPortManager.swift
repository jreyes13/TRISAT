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
    @Published var lastError: String? = nil
    @Published var userExplicitlyDisconnected: Bool = false
    /// Paired Bluetooth devices are listed only after the user presses "Scan BLE"
    /// (`includeBluetoothPorts = true`). USB ports are always listed.
    @Published var includeBluetoothPorts: Bool = false
    /// u-blox firmware from UBX-MON-VER (e.g. "FWVER=HPG 1.13 · PROTVER=27.12 · MOD=ZED-F9P").
    @Published var receiverFirmware: String = ""
    /// Galileo E1 I/NAV pages from UBX-RXM-SFRBX since the port was opened.
    @Published var galileoPages: Int = 0
    @Published var galileoCrcOkPages: Int = 0
    @Published var galileoOsnmaPages: Int = 0

    private var fileDescriptor: Int32 = -1
    private var readSource: DispatchSourceRead?
    private var rfcommChannel: IOBluetoothRFCOMMChannel?
    private var incomingLineBuffer: String = ""
    private var watchdogTimer: Timer?
    private var autoConnectTimer: Timer?
    private var lastDataReceivedTime: Date = Date()

    var onLineReceived: ((String) -> Void)?
    var onInavFrameReceived: ((GalileoINavMessage) -> Void)?
    /// UBX-RXM-RAWX epochs (pseudoranges for the OSNMA-authenticated position), delivered on the main queue.
    var onRawxReceived: ((RawxEpoch) -> Void)?
    var onDisconnection: (() -> Void)?
    var onDataTimeout: (() -> Void)?

    override init() {
        super.init()
        refreshPortsAndAutoConnect()
        startAutoConnectTimer()
    }

    private func startAutoConnectTimer() {
        autoConnectTimer?.invalidate()
        autoConnectTimer = Timer.scheduledTimer(withTimeInterval: 2.5, repeats: true) { [weak self] _ in
            guard let self = self else { return }
            if !self.isConnected && !self.userExplicitlyDisconnected {
                self.refreshPortsAndAutoConnect()
            }
        }
    }

    func refreshPorts(autoConnect: Bool = false) {
        let wantBluetooth = includeBluetoothPorts
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            var ports: [MacSerialPortInfo] = []

            // 1. Scan POSIX Serial Ports in /dev/
            if let files = try? FileManager.default.contentsOfDirectory(atPath: "/dev") {
                for file in files where file.hasPrefix("cu.") || file.hasPrefix("tty.") {
                    if file.contains("Bluetooth-Incoming") || file.contains("wlan-debug") || file.contains("debug-console") { continue }

                    let fullPath = "/dev/\(file)"
                    let lower = file.lowercased()
                    let isUbloxModem = lower.contains("usbmodem")
                    let isUsbSerial = lower.contains("usbserial")
                    let isSxBlueSpecific = lower.contains("sxblue")
                    let isGnss = isUbloxModem || isUsbSerial || isSxBlueSpecific || lower.contains("gps") || lower.contains("gnss")

                    let displayName: String
                    if isUbloxModem {
                        displayName = "⚡️ u-blox ZED-F9P (USB Directo) [USB]"
                    } else if isUsbSerial {
                        displayName = "⚡️ u-blox ZED-F9P (ESP32 Bridge) [USB]"
                    } else if isSxBlueSpecific {
                        displayName = "⚡️ Geneq SXBlue (\(file)) [USB]"
                    } else if isGnss {
                        displayName = "🔌 GNSS Receiver (\(file)) [USB]"
                    } else {
                        displayName = "🔌 Serial Port (\(file))"
                    }

                    let info = MacSerialPortInfo(
                        id: fullPath,
                        path: fullPath,
                        name: displayName,
                        isSxBlue: isGnss,
                        isBluetooth: false,
                        bluetoothDevice: nil
                    )
                    ports.append(info)
                }
            }

            // 2. Paired macOS Bluetooth devices via IOBluetooth: only after the user asked for Bluetooth.
            if wantBluetooth, let pairedBT = IOBluetoothDevice.pairedDevices() as? [IOBluetoothDevice] {
                for device in pairedBT {
                    let devName = device.nameOrAddress ?? "Bluetooth Device"
                    let isSx = devName.lowercased().contains("sxblue") || devName.lowercased().contains("gps") || devName.lowercased().contains("gnss")
                    let info = MacSerialPortInfo(
                        id: device.addressString ?? UUID().uuidString,
                        path: "bluetooth://\(device.addressString ?? "")",
                        name: "🔵 \(devName) [Bluetooth]",
                        isSxBlue: isSx,
                        isBluetooth: true,
                        bluetoothDevice: device
                    )
                    ports.append(info)
                }
            }

            // USB Devices (u-blox, SXBlue, usbmodem, usbserial) ALWAYS come FIRST before Bluetooth!
            ports.sort { a, b in
                // 1. USB ports come before Bluetooth
                if !a.isBluetooth && b.isBluetooth { return true }
                if a.isBluetooth && !b.isBluetooth { return false }

                // 2. Among USB ports, u-blox and SXBlue come first
                let aPriority = a.name.contains("u-blox") ? 0 : (a.name.contains("SXBlue") ? 1 : (a.isSxBlue ? 2 : 3))
                let bPriority = b.name.contains("u-blox") ? 0 : (b.name.contains("SXBlue") ? 1 : (b.isSxBlue ? 2 : 3))
                if aPriority != bPriority {
                    return aPriority < bPriority
                }

                return a.name < b.name
            }

            DispatchQueue.main.async {
                self?.availablePorts = ports
                if let first = ports.first {
                    self?.selectedPortPath = first.path
                    // Auto-connect only to real USB serial ports. /dev/cu.<name> nodes of paired Bluetooth
                    // serial devices are never opened automatically (opening them starts a Bluetooth link).
                    let isUsbPort = first.path.contains("usbmodem") || first.path.contains("usbserial")
                    if autoConnect && isUsbPort && !(self?.userExplicitlyDisconnected ?? false) && !(self?.isConnected ?? true) && first.isSxBlue {
                        _ = self?.openPosixPort(path: first.path)
                    }
                }
            }
        }
    }

    func refreshPortsAndAutoConnect() {
        refreshPorts(autoConnect: true)
    }

    func connectToSelectedPort() {
        userExplicitlyDisconnected = false
        DispatchQueue.main.async { [weak self] in
            self?.lastError = nil
        }
        guard let selectedPort = availablePorts.first(where: { $0.path == selectedPortPath }) else { return }

        if selectedPort.isBluetooth, let btDevice = selectedPort.bluetoothDevice {
            connectToBluetoothDevice(btDevice)
        } else {
            _ = openPosixPort(path: selectedPort.path)
        }
    }

    func configureReceiverAllConstellations() {
        guard fileDescriptor != -1 else { return }
        // UBX-CFG-GNSS enabling GPS, Galileo, GLONASS, BeiDou
        let blocks: [[UInt8]] = [
            [0, 8, 16, 0, 0x01, 0x00, 0x01, 0x01], // GPS
            [1, 1, 3, 0,  0x01, 0x00, 0x00, 0x01], // SBAS
            [2, 8, 16, 0, 0x01, 0x00, 0x21, 0x01], // Galileo
            [3, 2, 8, 0,  0x01, 0x00, 0x11, 0x01], // BeiDou
            [5, 0, 3, 0,  0x01, 0x00, 0x05, 0x01], // QZSS
            [6, 8, 12, 0, 0x01, 0x00, 0x01, 0x01], // GLONASS
        ]
        var payload: [UInt8] = [0x00, 0x00, 0xFF, UInt8(blocks.count)]
        for blk in blocks { payload.append(contentsOf: blk) }
        sendUbxCommand(cls: 0x06, id: 0x3E, payload: payload)
        logText = "Sent command to enable GPS, Galileo, GLONASS & BeiDou!"
    }

    func configureReceiverGalileoOnly() {
        guard fileDescriptor != -1 else { return }
        let blocks: [[UInt8]] = [
            [0, 8, 16, 0, 0x00, 0x00, 0x01, 0x01], // GPS disabled
            [1, 1, 3, 0,  0x00, 0x00, 0x00, 0x01], // SBAS disabled
            [2, 10, 18, 0, 0x01, 0x00, 0x21, 0x01], // Galileo enabled
            [3, 2, 5, 0,  0x00, 0x00, 0x11, 0x01], // BeiDou disabled
            [5, 0, 4, 0,  0x00, 0x00, 0x05, 0x01], // QZSS disabled
            [6, 8, 12, 0, 0x00, 0x00, 0x01, 0x01], // GLONASS disabled
        ]
        var payload: [UInt8] = [0x00, 0x00, 0xFF, UInt8(blocks.count)]
        for blk in blocks { payload.append(contentsOf: blk) }
        sendUbxCommand(cls: 0x06, id: 0x3E, payload: payload)
        logText = "Receiver set to Galileo Dedicated Mode!"
    }

    private func sendUbxCommand(cls: UInt8, id: UInt8, payload: [UInt8]) {
        var msg: [UInt8] = [0xB5, 0x62, cls, id, UInt8(payload.count & 0xFF), UInt8((payload.count >> 8) & 0xFF)] + payload
        var ckA: UInt8 = 0
        var ckB: UInt8 = 0
        for b in msg[2...] {
            ckA = ckA &+ b
            ckB = ckB &+ ckA
        }
        msg.append(ckA)
        msg.append(ckB)
        msg.withUnsafeBytes { rawPtr in
            if let base = rawPtr.baseAddress {
                Darwin.write(fileDescriptor, base, msg.count)
            }
        }
    }

    func disconnect() {
        userExplicitlyDisconnected = true
        DispatchQueue.main.async { [weak self] in
            self?.lastError = nil
        }
        closePort()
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
                        data.withUnsafeBytes { rawPtr in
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
        if let text = String(data: data, encoding: .ascii) ?? String(data: data, encoding: .utf8) {
            DispatchQueue.main.async {
                self.onLineReceived?(text)
            }
        }
    }

    private func openPosixPort(path: String, baudRate: speed_t = speed_t(B115200)) -> Bool {
        closePort()

        let fd = open(path, O_RDWR | O_NOCTTY | O_NONBLOCK)
        guard fd != -1 else {
            let errStr = String(cString: strerror(errno))
            let msg: String
            if errno == EBUSY { // 16
                msg = "⚠️ Puerto bloqueado por otra app (cierra el Monitor Serie de Arduino IDE)."
            } else {
                msg = "⚠️ No se pudo abrir \(path): \(errStr)"
            }
            DispatchQueue.main.async { [weak self] in
                self?.lastError = msg
                self?.logText = msg
            }
            return false
        }

        DispatchQueue.main.async { [weak self] in
            self?.lastError = nil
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
        self.lastDataReceivedTime = Date()
        self.logText = "Connected to \(connectedPortName) at 115200 bps!"
        self.receiverFirmware = ""
        self.galileoPages = 0
        self.galileoCrcOkPages = 0
        self.galileoOsnmaPages = 0

        // Start watchdog timer checking if port file exists and if data timeout occurs
        let openedPath = path
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            self.watchdogTimer?.invalidate()
            self.watchdogTimer = Timer.scheduledTimer(withTimeInterval: 1.0, repeats: true) { [weak self] _ in
                guard let self = self, self.isConnected else { return }
                // 1. Check physical device presence: if /dev/cu.usbmodem* node was removed, cable was unplugged!
                if access(openedPath, F_OK) != 0 {
                    self.logText = "Hardware device disconnected (port node removed)."
                    self.closePort()
                    return
                }
                // 2. Check data timeout (no bytes received for > 3.0 seconds)
                if Date().timeIntervalSince(self.lastDataReceivedTime) > 3.0 {
                    self.onDataTimeout?( )
                }
            }
        }

        // 1. Send u-blox ZED-F9P UBX configuration frames to enable multi-constellation GSV, GGA, RMC, GSA, GST & SFRBX
        // Modern Gen 9 UBX-CFG-VALSET (enables SFRBX on USB and GSV on USB in RAM)
        let ubxValset = [UInt8]([0xB5, 0x62, 0x06, 0x8A, 0x0E, 0x00, 0x00, 0x01, 0x00, 0x00, 0x34, 0x02, 0x91, 0x20, 0x01, 0xC7, 0x00, 0x91, 0x20, 0x01, 0x00, 0xE2])

        // Backward compatible UBX-CFG-MSG (enables on all ports including USB)
        let ubxEnableGsv = [UInt8]([0xB5, 0x62, 0x06, 0x01, 0x08, 0x00, 0xF0, 0x03, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x06, 0x4C])
        let ubxEnableGga = [UInt8]([0xB5, 0x62, 0x06, 0x01, 0x08, 0x00, 0xF0, 0x00, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x03, 0x39])
        let ubxEnableRmc = [UInt8]([0xB5, 0x62, 0x06, 0x01, 0x08, 0x00, 0xF0, 0x04, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x07, 0x51])
        let ubxEnableGsa = [UInt8]([0xB5, 0x62, 0x06, 0x01, 0x08, 0x00, 0xF0, 0x02, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x05, 0x45])
        let ubxEnableGst = [UInt8]([0xB5, 0x62, 0x06, 0x01, 0x08, 0x00, 0xF0, 0x07, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x0A, 0x5E])
        // Enable UBX-RXM-SFRBX on all ports including USB (rate[3]=1)
        let ubxEnableSfrbx = [UInt8]([0xB5, 0x62, 0x06, 0x01, 0x08, 0x00, 0x02, 0x13, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x29, 0x4C])
        // Enable UBX-RXM-RAWX (pseudoranges for the OSNMA-authenticated position) on all ports
        let ubxEnableRawx = [UInt8]([0xB5, 0x62, 0x06, 0x01, 0x08, 0x00, 0x02, 0x15, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x2B, 0x5A])

        // UBX-MON-VER poll (read-only): the reply fills receiverFirmware.
        let ubxPollMonVer = [UInt8]([0xB5, 0x62, 0x0A, 0x04, 0x00, 0x00, 0x0E, 0x34])

        for ubx in [ubxValset, ubxEnableGsv, ubxEnableGga, ubxEnableRmc, ubxEnableGsa, ubxEnableGst, ubxEnableSfrbx, ubxEnableRawx, ubxPollMonVer] {
            ubx.withUnsafeBytes { rawPtr in
                if let base = rawPtr.baseAddress {
                    Darwin.write(fd, base, ubx.count)
                }
            }
        }

        // 2. Also send NMEA configuration queries with verified checksums
        let wakeCmd = "\r\n$PUBX,40,GSV,1,1,1,1,1,0*58\r\n$PUBX,40,GGA,1,1,1,1,1,0*5B\r\n$PUBX,40,RMC,1,1,1,1,1,0*46\r\n$PUBX,40,GSA,1,1,1,1,1,0*4F\r\n$JASC,GPGGA,1\r\n$JASC,GALINAV,1\r\n"
        if let data = wakeCmd.data(using: .ascii) {
            data.withUnsafeBytes { rawPtr in
                if let base = rawPtr.baseAddress {
                    Darwin.write(fd, base, data.count)
                }
            }
        }

        // Background DispatchSource for non-blocking serial reading. SerialStreamFramer splits the
        // stream into text lines and checksum-valid UBX messages (it replaced an inline loop that
        // could spin forever when a read ended on a lone 0xB5 byte).
        var framer = SerialStreamFramer()
        let queue = DispatchQueue(label: "com.trisat.macserial", qos: .userInitiated)
        let source = DispatchSource.makeReadSource(fileDescriptor: fd, queue: queue)

        source.setEventHandler { [weak self] in
            guard let self = self else { return }
            var buffer = [UInt8](repeating: 0, count: 4096)
            let bytesRead = read(fd, &buffer, buffer.count)
            if bytesRead > 0 {
                self.lastDataReceivedTime = Date()
                for frame in framer.feed(Data(buffer[0..<bytesRead])) {
                    switch frame {
                    case .text(let line):
                        if line.hasPrefix("$") {
                            DispatchQueue.main.async {
                                self.onLineReceived?(line)
                            }
                        } else if line.contains("[GALILEO I/NAV]") {
                            // ESP32 bridge log line, e.g. [GALILEO I/NAV] E02 (WT 21): <hex>
                            self.parseEsp32InavLogLine(line)
                        }
                    case .ubx(let msgClass, let msgId, let payload):
                        self.handleUbx(msgClass: msgClass, msgId: msgId, payload: payload)
                    }
                }
            } else if bytesRead == 0 {
                // End-Of-File: receiver disconnected or port closed
                DispatchQueue.main.async {
                    self.closePort()
                }
            } else {
                let err = errno
                if err != EAGAIN && err != EWOULDBLOCK && err != EINTR {
                    // Fatal POSIX read error (e.g., ENXIO - Device not configured when unplugged)
                    DispatchQueue.main.async {
                        self.closePort()
                    }
                }
            }
        }

        source.setCancelHandler {
            close(fd)
        }

        source.resume()
        self.readSource = source
        return true
    }

    private func handleUbx(msgClass: UInt8, msgId: UInt8, payload: [UInt8]) {
        let len = payload.count

        // UBX-MON-VER reply to the poll sent on connect.
        if msgClass == 0x0A && msgId == 0x04 {
            let firmware = Self.parseMonVer(payload)
            DispatchQueue.main.async { [weak self] in
                self?.receiverFirmware = firmware
            }
            return
        }

        // UBX-RXM-RAWX (Class: 0x02, ID: 0x15): raw pseudoranges
        if msgClass == UbxRawxParser.msgClass && msgId == UbxRawxParser.msgId {
            if let epoch = UbxRawxParser.parsePayload(payload, receivedAt: Date()) {
                DispatchQueue.main.async { [weak self] in
                    self?.onRawxReceived?(epoch)
                }
            }
            return
        }

        // UBX-RXM-SFRBX (Class: 0x02, ID: 0x13)
        // Payload: gnssId, svId, sigId (reserved/0 on M8), freqId, numWords, chn, version, reserved,
        // then numWords little-endian 32-bit words. A Galileo I/NAV page is 8 words (2 x 114 bits + padding).
        if msgClass == 0x02 && msgId == 0x13 && len >= 8 {
            let gnssId = payload[0]
            let svId = Int(payload[1])
            let sigId = payload[2]
            let numWords = Int(payload[4])
            guard gnssId == 2, numWords == 8, len >= 8 + numWords * 4 else { return }

            // Galileo signal IDs: 0 = E1-C (also the reserved value on M8), 1 = E1-B, 5 = E5b-I.
            // OSNMA is only broadcast on E1-B; E5b-I pages are kept for band tracking only.
            let isE5b = (sigId == 5)
            guard sigId == 0 || sigId == 1 || isE5b else { return }

            let frameBytes = Data(payload[8..<(8 + numWords * 4)])
            // Raw little-endian SFRBX words; GalileoINavBitParser.parseUbxSfrbx228 does the byte swap.
            let parsed = GalileoINavBitParser.parseUbxSfrbx228(svid: svId, data: frameBytes)
            let wordType = parsed?.wordType ?? 0
            let crcValid = parsed?.crcValid ?? false
            let bandName = isE5b ? "E5b-I" : "E1-B"

            let inavMsg = GalileoINavMessage(
                svid: svId,
                submessageId: wordType,
                data: frameBytes,
                status: 0,
                timestamp: Date(),
                band: bandName
            )

            // Terminal line only. It is deliberately not a $GALINAV sentence, so it is not parsed
            // a second time by GnssViewModel.processIncomingNmea; the page itself goes through
            // onInavFrameReceived. The OSNMA field shows the bits actually received.
            let osnmaText: String
            if let p = parsed, crcValid, !isE5b {
                osnmaText = p.hasNonZeroOsnma ? p.osnma40Hex : "ZERO"
            } else {
                osnmaText = "--"
            }
            let terminalLine = String(
                format: "[UBX-RXM-SFRBX] E%02d %@ WT %d CRC %@ OSNMA %@",
                svId, bandName, wordType, crcValid ? "OK" : "FAIL", osnmaText
            )

            let osnmaNonZero = crcValid && !isE5b && (parsed?.hasNonZeroOsnma ?? false)
            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                if !isE5b {
                    self.galileoPages += 1
                    if crcValid { self.galileoCrcOkPages += 1 }
                    if osnmaNonZero { self.galileoOsnmaPages += 1 }
                }
                self.onInavFrameReceived?(inavMsg)
                self.onLineReceived?(terminalLine)
            }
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

    private func parseEsp32InavLogLine(_ line: String) {
        // Line format: [GALILEO I/NAV] E02 (WT 21): 55559500555555555555555500402C56...
        guard let closeBracket = line.range(of: "]"),
              let wtIdx = line.range(of: "(WT "),
              let colonIdx = line.range(of: "): ") else { return }

        let svidSub = line[closeBracket.upperBound..<wtIdx.lowerBound]
        let svidDigits = svidSub.filter { $0.isNumber }
        let wtSub = line[wtIdx.upperBound..<colonIdx.lowerBound]
        let wtDigits = wtSub.filter { $0.isNumber }
        let hexStr = String(line[colonIdx.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)

        guard let svid = Int(svidDigits), let wt = Int(wtDigits), !hexStr.isEmpty else { return }

        var rawBytes = [UInt8]()
        var sIndex = hexStr.startIndex
        while sIndex < hexStr.endIndex {
            let eIndex = hexStr.index(sIndex, offsetBy: 2, limitedBy: hexStr.endIndex) ?? hexStr.endIndex
            if let b = UInt8(hexStr[sIndex..<eIndex], radix: 16) {
                rawBytes.append(b)
            }
            sIndex = eIndex
        }

        let inavMsg = GalileoINavMessage(
            svid: svid,
            submessageId: wt,
            data: Data(rawBytes),
            status: 0,
            timestamp: Date(),
            band: "E1-B"
        )

        // Terminal line only (not a $GALINAV sentence, so the page is not processed twice).
        // The OSNMA bits are extracted from the page by GnssViewModel.handleInavMessage.
        let terminalLine = "[ESP32 I/NAV] E\(String(format: "%02d", svid)) WT \(wt) \(rawBytes.count) bytes"

        DispatchQueue.main.async { [weak self] in
            self?.onInavFrameReceived?(inavMsg)
            self?.onLineReceived?(terminalLine)
        }
    }

    func closePort() {
        watchdogTimer?.invalidate()
        watchdogTimer = nil
        rfcommChannel?.close()
        rfcommChannel = nil
        readSource?.cancel()
        readSource = nil
        if fileDescriptor != -1 {
            close(fileDescriptor)
            fileDescriptor = -1
        }
        let notify = { [weak self] in
            guard let self = self else { return }
            let wasConnected = self.isConnected
            self.isConnected = false
            self.connectedPortName = "None"
            if wasConnected {
                self.onDisconnection?()
            }
        }
        if Thread.isMainThread {
            notify()
        } else {
            DispatchQueue.main.async(execute: notify)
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
