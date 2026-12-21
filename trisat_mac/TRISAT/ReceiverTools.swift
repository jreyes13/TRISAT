import Foundation

/// Hardware commands that only the Mac app offers. They act on the receiver of the main screens.
extension MacSerialPortManager {
    /// Back to factory settings, then NMEA, I/NAV pages and pseudoranges at 1 Hz, **saved in the receiver's flash**.
    /// Same steps as `trisat_hw/zed_f9p/f9p_factory_reset.py`.
    static let zedF9pFactoryReset: [[UInt8]] = {
        func cfg(_ id: UInt8, _ payload: [UInt8]) -> [UInt8] { UbxMessages.frame(msgClass: 0x06, msgId: id, payload: payload) }
        func uart(_ port: UInt8) -> [UInt8] { // 115200 8N1, UBX and NMEA
            cfg(0x00, [port, 0, 0, 0, 0xD0, 0x08, 0, 0, 0x00, 0xC2, 0x01, 0x00, 0x07, 0, 0x03, 0, 0, 0, 0, 0])
        }
        let messages: [(UInt8, UInt8)] = [(0xF0, 0x00), (0xF0, 0x04), (0xF0, 0x03), (0xF0, 0x02), (0xF0, 0x05), (0xF0, 0x07), (0x02, 0x13), (0x02, 0x15)]
        return [cfg(0x09, [0xFF, 0xFF, 0, 0, 0, 0, 0, 0, 0xFF, 0xFF, 0, 0, 0x07]), uart(1), uart(2)]
            + messages.map { cfg(0x01, [$0.0, $0.1, 1, 1, 1, 1, 1, 0]) }
            + [cfg(0x08, [0xE8, 0x03, 0x01, 0x00, 0x01, 0x00]), cfg(0x09, [0, 0, 0, 0, 0xFF, 0xFF, 0, 0, 0, 0, 0, 0, 0x07])]
    }()

    /// NMEA and the Galileo page messages of an SXblue, **saved in the receiver** (`$JSAVE`).
    static let sxBlueWakeUp: [[UInt8]] = ["$JASC,GPGGA,1", "$JASC,GPGSV,1", "$JASC,GLGSV,1", "$JASC,GAGSV,1", "$JASC,GBGSV,1", "$JASC,GNGSA,1",
                                          "$JASC,GNRMC,1", "$JBIN,94,1", "$JBIN,95,1", "$JSAVE"].map { Array(($0 + "\r\n").utf8) }

    func run(_ commands: [[UInt8]], pauseAfterFirst: Double, label: String) {
        guard isConnected else {
            logText = "Connect a receiver first."
            return
        }
        logText = "\(label): sending…"
        Task {
            for (index, command) in commands.enumerated() {
                guard send(command) else {
                    logText = "\(label): stopped at step \(index + 1) of \(commands.count), the receiver did not take the command."
                    return
                }
                try? await Task.sleep(for: .seconds(index == 0 ? pauseAfterFirst : 0.08))
            }
            logText = "\(label): \(commands.count) commands sent. The receiver's replies are not checked."
        }
    }
}
