import SwiftUI

extension RtlSdrInterferenceMonitor.Level {
    var color: Color {
        switch self {
        case .off: return .gray
        case .learning: return .blue
        case .clean: return .green
        case .elevated: return .orange
        case .interference: return .red
        }
    }
}

/// Live E1/L1 interference card (Threat Analysis): level, spectrum and the measured values.
struct RfInterferenceCard: View {
    @ObservedObject var monitor: RtlSdrInterferenceMonitor

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: "dot.radiowaves.left.and.right")
                    .foregroundColor(monitor.level.color)
                Text("RF Interference Monitor (RTL-SDR · 1575.42 MHz)")
                    .font(.tSubheadline)
                    .fontWeight(.bold)
                Spacer()
                Text(monitor.level.rawValue)
                    .font(.scaled(size: 9, weight: .bold))
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(monitor.level.color.opacity(0.15))
                    .foregroundColor(monitor.level.color)
                    .cornerRadius(6)
            }

            if monitor.isConnected {
                SpectrumShape(values: monitor.spectrumDb)
                    .stroke(monitor.level.color, lineWidth: 1.2)
                    .frame(height: 70)
                    .background(Color.gray.opacity(0.06))
                    .cornerRadius(6)
                Text(monitor.levelDetail)
                    .font(.tCaption)
                    .foregroundColor(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                Text("Relative, uncalibrated dB against the baseline learned at connection. The RTL-SDR only watches the RF band: it never authenticates anything, and the position comes from the GNSS receiver.")
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                Text(monitor.statusText)
                    .font(.tCaption)
                    .foregroundColor(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(12)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(12)
    }
}

/// Connection settings for the rtl_tcp server (Settings › Bluetooth / External).
struct RfInterferenceSettingsSection: View {
    @ObservedObject var monitor: RtlSdrInterferenceMonitor
    @State private var portText = "1234"
    @State private var gainText = "40.0"

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: "dot.radiowaves.left.and.right")
                    .foregroundColor(.purple)
                VStack(alignment: .leading, spacing: 2) {
                    Text("RTL-SDR Interference Monitor (rtl_tcp)")
                        .font(.tSubheadline)
                        .fontWeight(.bold)
                    Text("Works in any mode, with or without the u-blox. On iPad: run RTLBridge with its rtl_tcp server on, then connect to 127.0.0.1:1234")
                        .font(.tCaption2)
                        .foregroundColor(.secondary)
                }
                Spacer()
                Text(monitor.isConnected ? "STREAMING" : "OFF")
                    .font(.scaled(size: 9, weight: .bold))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 3)
                    .background(monitor.isConnected ? Color.green.opacity(0.2) : Color.secondary.opacity(0.15))
                    .foregroundColor(monitor.isConnected ? .green : .secondary)
                    .cornerRadius(6)
            }

            HStack(spacing: 8) {
                TextField("Host", text: $monitor.settings.host)
                    .textFieldStyle(.roundedBorder)
                    .font(.tCaption)
                    .autocorrectionDisabled()
                    #if os(iOS)
                    .textInputAutocapitalization(.never)
                    .keyboardType(.URL)
                    #endif
                TextField("Port", text: $portText)
                    .textFieldStyle(.roundedBorder)
                    .font(.tCaption)
                    .frame(width: 70)
                TextField("Gain dB", text: $gainText)
                    .textFieldStyle(.roundedBorder)
                    .font(.tCaption)
                    .frame(width: 70)
            }
            Toggle("Bias tee (powers an active antenna; leave off if the antenna is already powered by the u-blox receiver through a splitter)", isOn: $monitor.settings.biasTee)
                .font(.tCaption2)

            HStack(spacing: 8) {
                if monitor.isConnected {
                    Button("Disconnect") { monitor.disconnect() }
                        .buttonStyle(.bordered)
                        .tint(.red)
                    Button("Re-learn baseline") { monitor.resetBaseline() }
                        .buttonStyle(.bordered)
                } else {
                    Button("Connect") {
                        if let port = UInt16(portText) { monitor.settings.port = port }
                        if let gain = Double(gainText.replacingOccurrences(of: ",", with: ".")), gain >= 0, gain <= 60 {
                            monitor.settings.gainTenthsDb = UInt32((gain * 10).rounded())
                        }
                        monitor.connect()
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.purple)
                }
            }
            .font(.tCaption)

            Text(monitor.statusText + (monitor.tunerName.isEmpty ? "" : " · Tuner: \(monitor.tunerName)"))
                .font(.tCaption2)
                .foregroundColor(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}

/// Polyline of the averaged spectrum, scaled to its own min/max.
struct SpectrumShape: Shape {
    let values: [Float]

    func path(in rect: CGRect) -> Path {
        var path = Path()
        guard values.count > 1, let lo = values.min(), let hi = values.max() else { return path }
        let span = max(hi - lo, 1)
        for (i, v) in values.enumerated() {
            let x = rect.minX + rect.width * CGFloat(i) / CGFloat(values.count - 1)
            let y = rect.maxY - rect.height * CGFloat((v - lo) / span)
            if i == 0 { path.move(to: CGPoint(x: x, y: y)) } else { path.addLine(to: CGPoint(x: x, y: y)) }
        }
        return path
    }
}
