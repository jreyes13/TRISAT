import Combine
import Darwin
import Foundation
import Network

/// What is on the other end of a serial port: it decides which messages are asked for when the port opens.
enum ReceiverKind: String, CaseIterable, Identifiable {
    case ublox = "u-blox"
    case sxblue = "Geneq SXblue"
    case listenOnly = "Other (listen only)"

    var id: String { rawValue }

    static func guess(path: String) -> ReceiverKind {
        let lower = path.lowercased()
        return lower.contains("usbmodem") ? .ublox : lower.contains("sxblue") ? .sxblue : .listenOnly
    }

    /// Asks for NMEA and, on u-blox, I/NAV pages and pseudoranges. Nothing is saved in the receiver's memory.
    var startCommands: [[UInt8]] {
        switch self {
        case .ublox:
            return [0x00, 0x02, 0x03, 0x04, 0x07].map { UbxMessages.frame(msgClass: 0x06, msgId: 0x01, payload: [0xF0, $0, 1]) }
                + UbxMessages.enableOsnmaStream
        case .sxblue:
            return [Array("\r\n$JASC,GPGGA,1\r\n".utf8)]
        case .listenOnly:
            return []
        }
    }
}

/// A source of receiver data feeding one `ReceiverSession`.
protocol ReceiverLink: AnyObject {
    /// Nil while the link works.
    var failure: String? { get }
    func close()
}

/// A serial port of its own, apart from the one the main screens use.
final class SerialReceiverLink: ReceiverLink {
    let path: String
    private(set) var failure: String?
    private var source: DispatchSourceRead?

    init(path: String, baud: Int, kind: ReceiverKind, session: ReceiverSession, onFailure: @escaping () -> Void) throws {
        self.path = path
        let fd = open(path, O_RDWR | O_NOCTTY | O_NONBLOCK)
        guard fd >= 0 else { throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO) }
        guard ioctl(fd, TIOCEXCL) == 0 else { // nobody else may open it meanwhile
            let code = errno
            Darwin.close(fd)
            throw POSIXError(POSIXErrorCode(rawValue: code) ?? .EIO)
        }
        var options = termios()
        tcgetattr(fd, &options)
        cfmakeraw(&options)
        cfsetspeed(&options, speed_t(baud))
        options.c_cflag |= UInt(CLOCAL | CREAD)
        guard tcsetattr(fd, TCSANOW, &options) == 0 else {
            let code = errno
            Darwin.close(fd)
            throw POSIXError(POSIXErrorCode(rawValue: code) ?? .EIO)
        }
        for command in kind.startCommands { _ = command.withUnsafeBytes { Darwin.write(fd, $0.baseAddress, command.count) } }

        let source = DispatchSource.makeReadSource(fileDescriptor: fd, queue: .main)
        self.source = source
        var framer = SerialStreamFramer()
        source.setEventHandler { [weak self, weak session] in
            MainActor.assumeIsolated {
                var buffer = [UInt8](repeating: 0, count: 16_384)
                let count = read(fd, &buffer, buffer.count)
                if count > 0 {
                    guard let session else { return }
                    for frame in framer.feed(Data(buffer[0..<count])) { session.ingest(frame: frame) }
                } else if count == 0 || (errno != EAGAIN && errno != EINTR) {
                    self?.failure = "The port was closed: the receiver was unplugged or stopped."
                    self?.close()
                    onFailure()
                }
            }
        }
        source.setCancelHandler { Darwin.close(fd) }
        source.resume()
    }

    func close() {
        source?.cancel()
        source = nil
    }
}

extension ReceiverSession {
    func ingest(frame: SerialStreamFramer.Frame, at date: Date = Date()) {
        switch frame {
        case .text(let line):
            ingest(line: line, at: date)
        case .ubx(UbxGalileoSfrbx.msgClass, UbxGalileoSfrbx.msgId, let payload):
            if let page = UbxGalileoSfrbx.message(from: payload, receivedAt: date) { ingest(page: page) }
        case .ubx(UbxRawxParser.msgClass, UbxRawxParser.msgId, let payload):
            if let epoch = UbxRawxParser.parsePayload(payload, receivedAt: date) { ingest(rawx: epoch) }
        case .ubx:
            break
        }
    }
}

/// Text sentences on a UDP port of their own: the SXblue bridge, or any device that sends NMEA over the network.
final class UdpReceiverLink: ReceiverLink {
    private(set) var failure: String?
    private let listener: NWListener
    private var connections: [NWConnection] = []

    init(port: UInt16, session: ReceiverSession, onFailure: @escaping () -> Void) throws {
        guard let endpoint = NWEndpoint.Port(rawValue: port) else { throw POSIXError(.EINVAL) }
        listener = try NWListener(using: .udp, on: endpoint)
        listener.stateUpdateHandler = { [weak self] state in
            MainActor.assumeIsolated {
                guard case .failed(let error) = state else { return }
                self?.failure = "UDP port \(port): \(error.localizedDescription)"
                self?.close()
                onFailure()
            }
        }
        listener.newConnectionHandler = { [weak self, weak session] connection in
            MainActor.assumeIsolated {
                guard let self, let session else { return connection.cancel() }
                if self.connections.count >= 16 { self.connections.removeFirst().cancel() }
                self.connections.append(connection)
                connection.start(queue: .main)
                self.receive(connection, session)
            }
        }
        listener.start(queue: .main)
    }

    private func receive(_ connection: NWConnection, _ session: ReceiverSession) {
        connection.receiveMessage { [weak self, weak session] data, _, _, error in
            MainActor.assumeIsolated {
                guard let self, let session else { return }
                if let data {
                    for line in String(decoding: data, as: UTF8.self).split(whereSeparator: \.isNewline) { session.ingest(line: String(line)) }
                }
                if error == nil {
                    self.receive(connection, session)
                } else {
                    connection.cancel()
                    self.connections.removeAll { $0 === connection }
                }
            }
        }
    }

    func close() {
        listener.cancel()
        connections.forEach { $0.cancel() }
        connections.removeAll()
    }
}

/// How far a receiver is from the reference one, measured only between positions of the same instant.
struct ReceiverOffset: Equatable {
    private(set) var count = 0
    private(set) var east = 0.0
    private(set) var north = 0.0
    private(set) var up: Double?
    private(set) var sumHorizontal = 0.0
    private(set) var maxHorizontal = 0.0
    var horizontal: Double { (east * east + north * north).squareRoot() }
    var meanHorizontal: Double { count == 0 ? 0 : sumHorizontal / Double(count) }

    mutating func add(reference: (lat: Double, lon: Double, height: Double?), other: (lat: Double, lon: Double, height: Double?)) {
        // Without both heights the comparison is horizontal: both points at the same height
        let h0 = reference.height ?? other.height ?? 0
        let h1 = reference.height == nil || other.height == nil ? h0 : other.height!
        let enu = Geodesy.ecefToEnu(Geodesy.llhToEcef(reference.lat, reference.lon, h0), Geodesy.llhToEcef(other.lat, other.lon, h1),
                                    reference.lat * .pi / 180, reference.lon * .pi / 180)
        (east, north) = (enu[0], enu[1])
        up = reference.height == nil || other.height == nil ? nil : enu[2]
        count += 1
        sumHorizontal += horizontal
        maxHorizontal = max(maxHorizontal, horizontal)
    }
}

/// Several receivers at once. The first is the one the main screens use; the others have a port of their own.
final class ReceiverHub: ObservableObject {
    struct Entry: Identifiable {
        let session: ReceiverSession
        let link: ReceiverLink?
        var id: UUID { session.id }
    }

    @Published private(set) var entries: [Entry] = []
    @Published private(set) var receiverOffsets: [UUID: ReceiverOffset] = [:]
    @Published private(set) var authenticatedOffsets: [UUID: ReceiverOffset] = [:]
    @Published var referenceID: UUID? { didSet { if referenceID != oldValue { restartComparison() } } }
    @Published var errorText: String?

    var onLog: ((String) -> Void)?
    private weak var serial: MacSerialPortManager?
    private var mainID: UUID?
    private var cancellable: AnyCancellable?
    private typealias Point = (lat: Double, lon: Double, height: Double?)
    private var receiverPoints: [Int: [UUID: Point]] = [:]
    private var authenticatedPoints: [Int: [UUID: Point]] = [:]

    // MARK: Receivers

    /// Also reads the receiver of the main screens, through taps after their own handlers.
    func follow(_ manager: MacSerialPortManager) {
        serial = manager
        let (line, page, rawx) = (manager.onLineReceived, manager.onInavFrameReceived, manager.onRawxReceived)
        manager.onLineReceived = { [weak self] in line?($0); self?.mainSession?.ingest(line: $0) }
        manager.onInavFrameReceived = { [weak self] in page?($0); self?.mainSession?.ingest(page: $0) }
        manager.onRawxReceived = { [weak self] in rawx?($0, $1); self?.mainSession?.ingest(rawx: $0) }
        cancellable = manager.$isConnected.removeDuplicates().receive(on: DispatchQueue.main).sink { [weak self, weak manager] connected in
            guard let self, let manager else { return }
            if let id = self.mainID { self.remove(id) }
            guard connected else { return }
            let session = ReceiverSession(name: "\(manager.connectedPortName) (main receiver)", anchors: Self.savedAnchors())
            self.mainID = session.id
            self.add(session, link: nil, first: true)
        }
    }

    private var mainSession: ReceiverSession? { entries.first { $0.id == mainID }?.session }
    func isMain(_ id: UUID) -> Bool { id == mainID }

    func openSerial(path: String, baud: Int, kind: ReceiverKind) {
        let mainPath = serial?.isConnected == true ? "/dev/\(serial?.connectedPortName ?? "")" : ""
        guard path != mainPath else {
            errorText = "\(path) is already the main receiver."
            return
        }
        guard !entries.contains(where: { ($0.link as? SerialReceiverLink)?.path == path }) else {
            errorText = "\(path) is already open."
            return
        }
        let session = ReceiverSession(name: (path as NSString).lastPathComponent, anchors: Self.savedAnchors())
        do {
            let link = try SerialReceiverLink(path: path, baud: baud, kind: kind, session: session) { [weak self] in self?.linkFailed(session.id) }
            serial?.reservedPaths.insert(path)
            add(session, link: link)
        } catch {
            errorText = "\(path): \(error.localizedDescription)"
        }
    }

    func openUdp(port: UInt16) {
        guard port != 9090 else {
            errorText = "Port 9090 belongs to the UDP mode of the main screens: choose another one."
            return
        }
        let session = ReceiverSession(name: "UDP :\(port)", anchors: Self.savedAnchors())
        do {
            add(session, link: try UdpReceiverLink(port: port, session: session) { [weak self] in self?.linkFailed(session.id) })
        } catch {
            errorText = "UDP port \(port): \(error.localizedDescription)"
        }
    }

    func add(_ session: ReceiverSession, link: ReceiverLink?, first: Bool = false) {
        errorText = nil
        let id = session.id
        session.onReceiverPosition = { [weak self] key, p in
            self?.compare(key, id, (p.latitude, p.longitude, p.height), \.receiverPoints, \.receiverOffsets)
        }
        session.onAuthenticatedFix = { [weak self] key, fix in
            self?.compare(key, id, (fix.latitudeDeg, fix.longitudeDeg, fix.heightM), \.authenticatedPoints, \.authenticatedOffsets)
        }
        entries.insert(Entry(session: session, link: link), at: first ? 0 : entries.count)
        if referenceID == nil || first { referenceID = id }
        onLog?("[RECEIVERS] \(session.name) added to the comparison")
    }

    func remove(_ id: UUID) {
        guard let index = entries.firstIndex(where: { $0.id == id }) else { return }
        let entry = entries.remove(at: index)
        entry.link?.close()
        if let link = entry.link as? SerialReceiverLink { serial?.reservedPaths.remove(link.path) }
        if id == mainID { mainID = nil }
        receiverOffsets[id] = nil
        authenticatedOffsets[id] = nil
        if referenceID == id { referenceID = entries.first?.id }
        onLog?("[RECEIVERS] \(entry.session.name) removed from the comparison")
    }

    func removeAll() {
        for entry in entries where entry.link != nil { remove(entry.id) }
    }

    private func linkFailed(_ id: UUID) {
        guard let entry = entries.first(where: { $0.id == id }) else { return }
        let reason = entry.link?.failure ?? "the connection ended"
        remove(id)
        errorText = "\(entry.session.name): \(reason)"
    }

    private static func savedAnchors() -> EuspaTrustAnchors? {
        let saved = EuspaKeyFileStore.loadSaved()
        guard saved.merkleTreeXml != nil || saved.publicKeyXml != nil else { return nil }
        return try? EuspaOsnmaXmlLoader.load(merkleTreeXml: saved.merkleTreeXml, publicKeyXml: saved.publicKeyXml)
    }

    // MARK: Comparison

    func restartComparison() {
        receiverPoints.removeAll()
        authenticatedPoints.removeAll()
        receiverOffsets.removeAll()
        authenticatedOffsets.removeAll()
    }

    private func compare(_ key: Int, _ id: UUID, _ point: Point, _ points: ReferenceWritableKeyPath<ReceiverHub, [Int: [UUID: Point]]>,
                         _ offsets: ReferenceWritableKeyPath<ReceiverHub, [UUID: ReceiverOffset]>) {
        guard self[keyPath: points][key]?[id] == nil, let referenceID else { return }
        self[keyPath: points][key, default: [:]][id] = point
        let sameInstant = self[keyPath: points][key]!
        if let reference = sameInstant[referenceID] {
            for (other, p) in id == referenceID ? sameInstant.filter({ $0.key != id }) : [id: point] {
                self[keyPath: offsets][other, default: ReceiverOffset()].add(reference: reference, other: p)
            }
        }
        // A few seconds are enough for the slower link; the order of arrival is not the order of the keys at midnight
        if self[keyPath: points].count > 64 { self[keyPath: points] = [key: sameInstant] }
    }
}
