import SwiftUI

/// Several receivers side by side: what each one receives, and how far apart their positions of the same instant are.
struct ReceiversView: View {
    @ObservedObject var hub: ReceiverHub
    @ObservedObject var serial: MacSerialPortManager
    @State private var path = ""
    @State private var kind = ReceiverKind.ublox
    @State private var baud = 115_200
    @State private var udpPort = "9091"
    @State private var confirmsReset = false
    @State private var confirmsSxBlue = false

    /// `cu.` devices only: the `tty.` twin of each one waits for a carrier signal.
    private var ports: [MacSerialPortInfo] {
        serial.availablePorts.filter { !$0.isBluetooth && $0.path.contains("/cu.") && $0.path != "/dev/\(serial.connectedPortName)" }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text("Receivers")
                    .font(.tHeadline)
                Text("The main receiver feeds the other screens. Each receiver added here has its own OSNMA verifier. Distances use only positions of the same instant, and include the real distance between the antennas. Two receivers that agree do not prove that a position is genuine.")
                    .font(.tCaption)
                    .foregroundColor(.secondary)
                addCard
                if let error = hub.errorText {
                    Label(error, systemImage: "exclamationmark.triangle.fill")
                        .font(.tCaption)
                        .foregroundColor(.orange)
                }
                if hub.entries.isEmpty {
                    Text("No receivers. Connect one over USB, or add a port above.")
                        .font(.tCaption)
                        .foregroundColor(.secondary)
                } else {
                    HStack {
                        Picker("Reference", selection: $hub.referenceID) {
                            ForEach(hub.entries) { Text($0.session.name).tag(Optional($0.id)) }
                        }
                        .fixedSize()
                        Button("Restart comparison") { hub.restartComparison() }
                    }
                    ForEach(hub.entries) { entry in
                        ReceiverCard(session: entry.session, isMain: hub.isMain(entry.id), isReference: entry.id == hub.referenceID,
                                     offset: hub.receiverOffsets[entry.id], authenticatedOffset: hub.authenticatedOffsets[entry.id]) { hub.remove(entry.id) }
                    }
                }
                toolsCard
            }
            .padding(16)
        }
        .onAppear { serial.refreshPorts() }
    }

    private func listen() {
        guard let port = UInt16(udpPort), port > 1023 else {
            hub.errorText = "Write a port from 1024 to 65535."
            return
        }
        hub.openUdp(port: port)
        if hub.errorText == nil { udpPort = "\(port &+ 1)" } // ready for the next receiver
    }

    private var addCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Picker("Serial port", selection: $path) {
                    Text("Choose a port").tag("")
                    ForEach(ports) { Text($0.path).tag($0.path) }
                }
                Picker("Receiver", selection: $kind) { ForEach(ReceiverKind.allCases) { Text($0.rawValue).tag($0) } }
                Picker("Speed", selection: $baud) { ForEach([9_600, 19_200, 38_400, 57_600, 115_200, 230_400], id: \.self) { Text(verbatim: "\($0)").tag($0) } }
                Button("Add") { hub.openSerial(path: path, baud: baud, kind: kind) }
                    .disabled(path.isEmpty)
                Button { serial.refreshPorts() } label: { Image(systemName: "arrow.clockwise") }
                    .help("Look for ports again")
            }
            .onChange(of: path) { _, new in kind = ReceiverKind.guess(path: new) }
            HStack {
                Text("UDP port")
                TextField("9091", text: $udpPort)
                    .frame(width: 70)
                Button("Listen", action: listen)
                Text("For the SXblue over USB: trisat_hw/sxblue/run_bridge.sh --udp-port 9091")
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
                    .textSelection(.enabled)
            }
        }
        .padding(12)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(12)
    }

    private var toolsCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            Label("Tools for the main receiver", systemImage: "wrench.and.screwdriver")
                .font(.tSubheadline)
                .bold()
            HStack {
                Button("Restore ZED-F9P factory settings…", role: .destructive) { confirmsReset = true }
                Button("Set up SXblue messages…") { confirmsSxBlue = true }
            }
            .disabled(!serial.isConnected)
            Text(serial.isConnected ? serial.logText : "Connect a receiver over USB to use them.")
                .font(.tCaption2)
                .foregroundColor(.secondary)
        }
        .padding(12)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(12)
        .confirmationDialog("Restore the ZED-F9P's factory settings?", isPresented: $confirmsReset) {
            Button("Erase its configuration", role: .destructive) {
                serial.run(MacSerialPortManager.zedF9pFactoryReset, pauseAfterFirst: 1.5, label: "ZED-F9P factory settings")
            }
        } message: {
            Text("The configuration saved in the receiver is erased and replaced with the one TRISAT needs. This cannot be undone.")
        }
        .confirmationDialog("Change the messages of the SXblue?", isPresented: $confirmsSxBlue) {
            Button("Change and save in the receiver") {
                serial.run(MacSerialPortManager.sxBlueWakeUp, pauseAfterFirst: 0.08, label: "SXblue messages")
            }
        } message: {
            Text("NMEA and Galileo page messages are switched on and saved in the receiver's memory.")
        }
    }
}

private struct ReceiverCard: View {
    @ObservedObject var session: ReceiverSession
    let isMain: Bool
    let isReference: Bool
    let offset: ReceiverOffset?
    let authenticatedOffset: ReceiverOffset?
    let onRemove: () -> Void

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            content(now: context.date)
        }
        .padding(12)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(12)
    }

    private func content(now: Date) -> some View {
        let summary = session.summary(now: now)
        let age = session.lastDataAt.map { now.timeIntervalSince($0) }
        return VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(session.name)
                    .font(.tSubheadline)
                    .bold()
                if isReference { Text("REFERENCE").font(.tCaption2).foregroundColor(.cyan) }
                Spacer()
                Text(age.map { $0 <= 5 ? "RECEIVING" : "NO DATA for \(Int($0)) s" } ?? "NO DATA YET")
                    .font(.tCaption2)
                    .bold()
                    .foregroundColor((age ?? .infinity) <= 5 ? .green : .orange)
                if !isMain { Button("Remove", action: onRemove) }
            }
            Grid(alignment: .leading, horizontalSpacing: 16, verticalSpacing: 4) {
                row("Receiver's position", position(now: now))
                row("From authenticated data", authenticated(now: now))
                row("OSNMA", "\(session.hasTrustAnchors ? (summary.hasVerifiedKroot ? "DSM-KROOT verified" : "DSM-KROOT \(summary.krootPercent) %") : "no public key loaded") · \(summary.verifiedTags) tags verified · \(summary.failedTags) failed")
                row("Received", "\(session.nmeaLines) NMEA · \(session.pages) Galileo pages (\(session.crcOkPages) CRC OK) · \(session.rawxEpochs) pseudorange epochs · \(session.rejectedLines) bad checksums")
                if !isReference {
                    row("To reference, receivers", text(offset))
                    row("To reference, authenticated data", text(authenticatedOffset))
                }
            }
            .font(.tCaption)
        }
    }

    private func row(_ title: String, _ value: String) -> some View {
        GridRow {
            Text(title).foregroundColor(.secondary)
            Text(value).textSelection(.enabled).monospacedDigit()
        }
    }

    private func position(now: Date) -> String {
        guard let p = session.receiverPosition, now.timeIntervalSince(p.at) <= 10 else { return "none now" }
        return String(format: "%.7f, %.7f", p.latitude, p.longitude) + (p.height.map { String(format: " · %.1f m", $0) } ?? "") + " · \(p.satellites) satellites · not authenticated"
    }

    private func authenticated(now: Date) -> String {
        guard let fix = session.authenticatedFix, now.timeIntervalSince(fix.receivedAt) <= 10 else { return session.statusText }
        let text = String(format: "%.7f, %.7f · %.1f m", fix.latitudeDeg, fix.longitudeDeg, fix.heightM)
        return text + " · \(session.statusText)" + (PositionTrust.isAdmissible(fix) ? "" : " · not reliable enough to count")
    }

    private func text(_ offset: ReceiverOffset?) -> String {
        guard let o = offset, o.count > 0 else { return "no positions of the same instant yet" }
        return String(format: "%.2f m (E %+.2f, N %+.2f%@) · mean %.2f m · largest %.2f m · %d instants", o.horizontal, o.east, o.north,
                      o.up.map { String(format: ", up %+.2f", $0) } ?? "", o.meanHorizontal, o.maxHorizontal, o.count)
    }
}
