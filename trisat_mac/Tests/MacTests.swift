import Combine
import Darwin
import Network
import XCTest
@testable import TRISAT

/// What only the Mac app has: receivers side by side, and the analysis of whole logs. The shared engine has its own
/// tests in `trisat_ios/Tests`.
final class MacTests: XCTestCase {
    private static let repository = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    private var directory = URL(fileURLWithPath: "/")

    override func setUp() async throws {
        directory = FileManager.default.temporaryDirectory.appendingPathComponent("trisat-mac-tests-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    override func tearDown() async throws { try? FileManager.default.removeItem(at: directory) }

    private func data(_ path: String) throws -> Data { try Data(contentsOf: Self.repository.appendingPathComponent("testdata/" + path)) }

    private func anchors() throws -> EuspaTrustAnchors {
        try EuspaOsnmaXmlLoader.load(merkleTreeXml: data("osnma/OSNMA_MerkleTree_20251210100000_newPKID_2.xml"),
                                     publicKeyXml: data("osnma/OSNMA_PublicKey_20251210100000_newPKID_2.xml"))
    }

    private func nmea(_ body: String) -> String { "$\(body)*" + String(format: "%02X", body.utf8.reduce(UInt8(0)) { $0 ^ $1 }) }

    private func gga(_ utc: String, minutes: Double, height: Double = 100) -> String {
        nmea("GNGGA,\(utc),40" + String(format: "%08.5f", minutes) + ",N,00342.00000,W,1,10,0.8,\(height),M,50.0,M,,")
    }

    private func wait(_ seconds: Double = 5, until condition: () -> Bool) async throws {
        let end = Date().addingTimeInterval(seconds)
        while !condition(), Date() < end { try await Task.sleep(for: .milliseconds(20)) }
        XCTAssertTrue(condition())
    }

    // MARK: Receivers side by side

    /// Pseudo-terminals stand in for two USB receivers. Binary bytes that a terminal would change (CR, XON, XOFF) must arrive intact.
    func testTwoSerialReceiversAtOnce() async throws {
        func terminal() throws -> (fd: Int32, path: String) {
            let fd = posix_openpt(O_RDWR | O_NOCTTY)
            guard fd >= 0, grantpt(fd) == 0, unlockpt(fd) == 0, let name = ptsname(fd) else { throw POSIXError(.EIO) }
            return (fd, String(cString: name))
        }
        func send(_ bytes: [UInt8], _ fd: Int32) { XCTAssertEqual(Darwin.write(fd, bytes, bytes.count), bytes.count) }

        let (a, b) = (try terminal(), try terminal())
        defer { Darwin.close(b.fd) }
        let hub = ReceiverHub()
        hub.openSerial(path: a.path, baud: 115_200, kind: .ublox)
        hub.openSerial(path: b.path, baud: 115_200, kind: .listenOnly)
        XCTAssertNil(hub.errorText)
        XCTAssertEqual(hub.entries.count, 2)
        let (first, second) = (hub.entries[0].session, hub.entries[1].session)

        // Only the u-blox gets commands, and none of them saves anything (UBX-CFG-CFG is 06 09)
        var buffer = [UInt8](repeating: 0, count: 4096)
        let count = Darwin.read(a.fd, &buffer, buffer.count)
        XCTAssertEqual(Array(buffer[0..<max(0, count)]), ReceiverKind.ublox.startCommands.flatMap { $0 })
        XCTAssertFalse(ReceiverKind.ublox.startCommands.contains { $0[2] == 0x06 && $0[3] == 0x09 })

        var payload = [UInt8](repeating: 0, count: 16 + 32)
        payload[11] = 1
        payload.replaceSubrange(20..<26, with: [0x0D, 0x11, 0x13, 0x0A, 0x04, 0x7F])
        send(UbxMessages.frame(msgClass: 0x02, msgId: 0x15, payload: payload), a.fd)
        for second in 0..<3 {
            send(Array((gga("12000\(second).00", minutes: 0) + "\r\n").utf8), a.fd)
            send(Array((gga("12000\(second).00", minutes: 0.001, height: 103) + "\r\n").utf8), b.fd)
        }
        try await wait { first.nmeaLines == 3 && second.nmeaLines == 3 && first.rawxEpochs == 1 }
        let offset = try XCTUnwrap(hub.receiverOffsets[second.id])
        XCTAssertEqual(offset.count, 3)
        XCTAssertEqual(offset.north, 1.85, accuracy: 0.01) // 0.001' of latitude
        XCTAssertEqual(offset.east, 0, accuracy: 0.01)
        XCTAssertEqual(try XCTUnwrap(offset.up), 3, accuracy: 0.01)
        XCTAssertNil(hub.receiverOffsets[first.id])

        // The same port cannot be opened twice, and unplugging one receiver leaves the other working
        hub.openSerial(path: b.path, baud: 115_200, kind: .listenOnly)
        XCTAssertNotNil(hub.errorText)
        XCTAssertEqual(hub.entries.count, 2)
        Darwin.close(a.fd)
        try await wait { hub.entries.count == 1 }
        send(Array((gga("120004.00", minutes: 0) + "\r\n").utf8), b.fd)
        try await wait { second.nmeaLines == 4 }
        hub.removeAll()
        XCTAssertTrue(hub.entries.isEmpty)
    }

    func testPositionsOfDifferentInstantsAreNotCompared() {
        let hub = ReceiverHub()
        let a = ReceiverSession(name: "a", anchors: nil), b = ReceiverSession(name: "b", anchors: nil)
        hub.add(a, link: nil)
        hub.add(b, link: nil)
        a.ingest(line: gga("120000.00", minutes: 0))
        b.ingest(line: gga("120001.00", minutes: 0.001))
        XCTAssertTrue(hub.receiverOffsets.isEmpty)
        b.ingest(line: gga("120000.00", minutes: 0.001)) // late, but of the same instant
        XCTAssertEqual(hub.receiverOffsets[b.id]?.count, 1)
        a.ingest(line: gga("120001.00", minutes: 0)) // the reference may be the late one
        XCTAssertEqual(hub.receiverOffsets[b.id]?.count, 2)
        a.ingest(line: gga("120002.00", minutes: 0).replacingOccurrences(of: ",1,10,", with: ",1,11,"))
        XCTAssertEqual(a.rejectedLines, 1)
    }

    func testUdpReceiver() async throws {
        let session = ReceiverSession(name: "udp", anchors: nil)
        let port = UInt16.random(in: 42_000...60_000)
        let link = try UdpReceiverLink(port: port, session: session) {}
        defer { link.close() }
        let sender = NWConnection(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: port)!, using: .udp)
        sender.start(queue: .main)
        defer { sender.cancel() }
        try await wait(10) {
            if session.nmeaLines == 0 { sender.send(content: Data((self.gga("120000.00", minutes: 0) + "\r\n").utf8), completion: .idempotent) }
            return session.nmeaLines > 0
        }
        XCTAssertNotNil(session.receiverPosition)
        XCTAssertNil(session.authenticatedFix)
    }

    // MARK: The USB receiver of the main screens

    /// The session log of a USB receiver keeps the whole pseudorange frame, so it can be replayed.
    func testUsbPseudorangesAreLoggedWhole() throws {
        let log = SessionLogWriter(directory: directory)
        let ble = BluetoothManager()
        let model = GnssViewModel(bluetoothManager: ble, sessionLog: log)
        let serial = MacSerialPortManager()
        serial.attach(viewModel: model, bluetoothManager: ble, telemetryBridge: GnssTelemetryBridge(viewModel: model, bluetoothManager: ble))
        model.selectedMode = 1
        var payload = [UInt8](repeating: 0, count: 16 + 32)
        payload[11] = 1
        let hex = OsnmaHex.encode(UbxMessages.frame(msgClass: 0x02, msgId: 0x15, payload: payload))
        serial.onRawxReceived?(try XCTUnwrap(UbxRawxParser.parseLogHex(hex, at: Date())), hex)
        log.close()
        let parsed = SessionLogParser.parse(try String(contentsOf: log.fileURL, encoding: .utf8))
        XCTAssertEqual(parsed.rawxKinds, ["frame": 1])
    }

    /// Invariant 1: the USB receiver selects its mode when it appears, and never takes it back from the user.
    func testUsbReceiverDoesNotTakeTheModeBack() async throws {
        let ble = BluetoothManager()
        let model = GnssViewModel(bluetoothManager: ble, sessionLog: SessionLogWriter(directory: directory))
        let serial = MacSerialPortManager()
        let bridge = GnssTelemetryBridge(viewModel: model, bluetoothManager: ble)
        serial.attach(viewModel: model, bluetoothManager: ble, telemetryBridge: bridge)
        serial.onLineReceived?(gga("120000.00", minutes: 0))
        try await wait { model.selectedMode == 1 }
        model.selectedMode = 0
        for i in 1..<5 { serial.onLineReceived?(gga("12000\(i).00", minutes: 0)) }
        try await Task.sleep(for: .milliseconds(200))
        XCTAssertEqual(model.selectedMode, 0)
        XCTAssertFalse(model.hasExternalHardwareFix)
    }

    func testFactoryResetFramesAreValid() {
        for frame in MacSerialPortManager.zedF9pFactoryReset {
            XCTAssertEqual(UbxFrameDecoder.parse(frame)?.msgClass, 0x06)
        }
    }

    // MARK: Whole logs

    /// The analysis of a log gives, fix by fix, what the app's own replay gives. The log is made from the phone capture
    /// and calculated pseudoranges in `testdata`; `TRISAT_FIELD_LOG` names a real one to compare as well.
    func testReportMatchesTheReplayOfTheApp() throws {
        let iso = ISO8601DateFormatter()
        iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        var text = "# TRISAT Test session log · started now · format 2\n", last = Date()
        for line in String(decoding: try data("osnma/s22_zedf9p_e1b_inav_slowmac.csv"), as: UTF8.self).split(whereSeparator: \.isNewline) where !line.hasPrefix("#") {
            let f = line.split(separator: ",").map(String.init)
            last = try XCTUnwrap(Double(f[0]).map { Date(timeIntervalSince1970: $0 / 1000) } ?? iso.date(from: f[0]))
            text += "\(iso.string(from: last)) [INAV] E\(f[1]) GAL_E1 WT0 CRC OK \(f[2])\n"
        }
        for line in String(decoding: try data("pvt/pvt_cases.csv"), as: UTF8.self).split(whereSeparator: \.isNewline).filter({ !$0.hasPrefix("#") }).dropFirst() {
            let f = line.split(separator: ",").map(String.init)
            let ranges = f[7].split(separator: "+").map { $0.split(separator: ":") }
            last.addTimeInterval(1)
            text += "\(iso.string(from: last)) [RAWX] PHONE WN \(f[5]) TOW \(f[4]) · " + ranges.map { "E\($0[0]) sig 0 \($0[1]) m 40 dB-Hz sigma 0.5 m" }.joined(separator: " · ") + "\n"
        }
        let made = directory.appendingPathComponent("made.log")
        try text.write(to: made, atomically: true, encoding: .utf8)
        XCTAssertGreaterThan(try compare(made).fixes, 0)

        guard let path = ProcessInfo.processInfo.environment["TRISAT_FIELD_LOG"] else { return }
        for file in path.split(separator: ":") {
            let report = try compare(URL(fileURLWithPath: String(file)))
            print("FIELD \(report.file): \(report.fixes) fixes, \(report.admissibleFixes) admissible, \(report.verifiedTags) tags, \(report.failedTags) failed")
        }
    }

    private func compare(_ url: URL) throws -> SessionReport {
        let report = try SessionReport.make(url: url, anchors: anchors())
        let log = SessionLogParser.parse(String(decoding: try Data(contentsOf: url), as: UTF8.self))
        let model = GnssViewModel(sessionLog: SessionLogWriter(directory: directory))
        XCTAssertTrue(model.loadEuspaKeys(merkleTreeXml: try data("osnma/OSNMA_MerkleTree_20251210100000_newPKID_2.xml"),
                                          publicKeyXml: try data("osnma/OSNMA_PublicKey_20251210100000_newPKID_2.xml"), persist: false))
        var fixes: [AuthenticatedPositionFix] = []
        let watch = model.$authenticatedFix.dropFirst().compactMap { $0 }.sink { fixes.append($0) }
        defer { watch.cancel() }
        model.beginReplay(fileName: url.lastPathComponent, at: try XCTUnwrap(log.start))
        for (i, entry) in log.entries.enumerated() {
            autoreleasepool {
                switch entry.payload {
                case .nmea(let line): model.replayNmea(line, at: entry.time)
                case .inav(let svid, let band, let wordType, let hex): model.replayInavPage(svid: svid, band: band, wordType: wordType, hex: hex, at: entry.time)
                case .rawx(let hex): model.replayRawx(hex: hex, at: entry.time)
                case .phone(let phone): model.replayPhoneRawx(phone, at: entry.time)
                }
            }
            if i % 500 == 0 { RunLoop.main.run(until: Date()) }
        }
        XCTAssertEqual(report.fixes, fixes.count)
        XCTAssertEqual(report.admissibleFixes, fixes.filter(PositionTrust.isAdmissible).count)
        XCTAssertEqual(report.lastFix, fixes.last.map { SessionLogWriter.fixLine($0) })
        XCTAssertEqual(report.verifiedTags, model.osnmaLiveSummary.verifiedTags)
        XCTAssertEqual(report.failedTags, model.osnmaLiveSummary.failedTags)
        let admissible = fixes.filter(PositionTrust.isAdmissible)
        if !admissible.isEmpty { // the made log has cases at different places, so only a loose bound holds for the mean
            let latitudes = admissible.map(\.latitudeDeg), longitudes = admissible.map(\.longitudeDeg)
            XCTAssertTrue((latitudes.min()! - 0.001...latitudes.max()! + 0.001).contains(try XCTUnwrap(report.meanLatitude)))
            XCTAssertTrue((longitudes.min()! - 0.001...longitudes.max()! + 0.001).contains(try XCTUnwrap(report.meanLongitude)))
        }
        XCTAssertEqual(report.secondsToFirstAdmissibleFix, model.firstAdmissibleFixAt?.timeIntervalSince(try XCTUnwrap(log.start)))
        return report
    }
}
