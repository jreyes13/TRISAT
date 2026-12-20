import Foundation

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

/// UBX commands and replies shared by the macOS serial port and the iPad USB (DriverKit) links.
enum UbxMessages {
    /// Complete UBX frame (sync, class, id, little-endian length, payload, Fletcher checksum).
    static func frame(msgClass: UInt8, msgId: UInt8, payload: [UInt8] = []) -> [UInt8] {
        var msg: [UInt8] = [0xB5, 0x62, msgClass, msgId, UInt8(payload.count & 0xFF), UInt8((payload.count >> 8) & 0xFF)] + payload
        var ckA: UInt8 = 0
        var ckB: UInt8 = 0
        for b in msg[2...] {
            ckA = ckA &+ b
            ckB = ckB &+ ckA
        }
        msg.append(ckA)
        msg.append(ckB)
        return msg
    }

    /// UBX-MON-VER poll (the reply carries the firmware version).
    static let pollMonVer = frame(msgClass: 0x0A, msgId: 0x04)

    /// Enables, on the port the command arrives on, the two messages live OSNMA and the
    /// OSNMA-authenticated position need: UBX-RXM-SFRBX (I/NAV pages) and UBX-RXM-RAWX
    /// (pseudoranges), once per navigation epoch. Same commands as `trisat_hw/zed_f9p/f9p_bridge.py`.
    static let enableOsnmaStream: [[UInt8]] = [
        frame(msgClass: 0x06, msgId: 0x01, payload: [0x02, 0x13, 0x01]),
        frame(msgClass: 0x06, msgId: 0x01, payload: [0x02, 0x15, 0x01]),
    ]

    /// Short firmware description from a UBX-MON-VER payload (FWVER / PROTVER / MOD extensions).
    static func monVerSummary(_ payload: [UInt8]) -> String {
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
}
