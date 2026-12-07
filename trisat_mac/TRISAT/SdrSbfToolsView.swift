#if os(macOS)
import SwiftUI

struct SdrSbfToolsView: View {
    @ObservedObject var sdrManager: SdrProcessManager
    @Environment(\.horizontalSizeClass) var horizontalSizeClass

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                // Header Banner
                HStack {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("SDR & SBF Tools")
                            .font(.title2)
                            .bold()
                        Text("Dual-HackRF Multi-Band SDR Receiver (:8085) & Septentrio SBF Replay (:8090)")
                            .font(.caption)
                            .foregroundColor(.secondary)
                    }
                    Spacer()
                }
                .padding(.horizontal)
                .padding(.top, 8)

                // Card 1: Repository Root & Python Environment
                repoAndEnvCard
                    .padding(.horizontal)

                // Card 2: Dual-HackRF & SBF Replay Controls
                HStack(alignment: .top, spacing: 16) {
                    sdrDualHackRfCard
                    sbfReplayCard
                }
                .padding(.horizontal)

                // Card 3: Live Process Console Output
                consoleOutputCard
                    .padding(.horizontal)
            }
            .padding(.bottom, 24)
        }
    }

    // MARK: - Card 1: Repo & Python Paths
    private var repoAndEnvCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Image(systemName: "folder.badge.gearshape")
                    .foregroundColor(.cyan)
                Text("TRISAT SDR & SBF ENVIRONMENT")
                    .font(.caption)
                    .fontWeight(.bold)
                    .foregroundColor(.secondary)
            }

            HStack(spacing: 12) {
                Text("Repo Root:")
                    .font(.caption)
                    .foregroundColor(.secondary)
                    .frame(width: 75, alignment: .leading)
                TextField("TRISAT repository root", text: $sdrManager.repoRootPath)
                    .textFieldStyle(RoundedBorderTextFieldStyle())
                    .font(.system(size: 11, design: .monospaced))
                Button("Browse...") {
                    sdrManager.browseRepoRoot()
                }
                .buttonStyle(.bordered)
                .controlSize(.small)

                Divider().frame(height: 18)

                Text("Python:")
                    .font(.caption)
                    .foregroundColor(.secondary)
                TextField("Python path", text: $sdrManager.pythonExecutable)
                    .textFieldStyle(RoundedBorderTextFieldStyle())
                    .frame(width: 150)
                    .font(.system(size: 11, design: .monospaced))
            }
        }
        .padding(14)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(12)
    }

    // MARK: - Card 2A: TRISAT-SDR Dual-HackRF Engine
    private var sdrDualHackRfCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Image(systemName: "waveform.badge.magnifyingglass")
                    .foregroundColor(.cyan)
                Text("TRISAT-SDR DUAL-HACKRF ENGINE")
                    .font(.subheadline)
                    .fontWeight(.bold)
                    .foregroundColor(.cyan)
                Spacer()
                Text(sdrManager.sdrStatusText)
                    .font(.system(size: 10, weight: .bold, design: .monospaced))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 3)
                    .background(sdrManager.isSdrRunning ? Color.green.opacity(0.2) : Color.gray.opacity(0.2))
                    .foregroundColor(sdrManager.isSdrRunning ? .green : .secondary)
                    .cornerRadius(6)
            }

            Grid(alignment: .leading, horizontalSpacing: 10, verticalSpacing: 8) {
                GridRow {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Primary SDR (#0 Master)")
                            .font(.system(size: 10))
                            .foregroundColor(.secondary)
                        Picker("", selection: $sdrManager.sdrBand1) {
                            ForEach(sdrManager.sdrBands, id: \.self) { band in
                                Text(band).tag(band)
                            }
                        }
                        .labelsHidden()
                        .pickerStyle(.menu)
                    }

                    VStack(alignment: .leading, spacing: 3) {
                        Text("Secondary SDR (#1 Slave)")
                            .font(.system(size: 10))
                            .foregroundColor(.secondary)
                        Picker("", selection: $sdrManager.sdrBand2) {
                            ForEach(sdrManager.sdrBands, id: \.self) { band in
                                Text(band).tag(band)
                            }
                        }
                        .labelsHidden()
                        .pickerStyle(.menu)
                    }

                    VStack(alignment: .leading, spacing: 3) {
                        Text("Web Port")
                            .font(.system(size: 10))
                            .foregroundColor(.secondary)
                        TextField("8085", text: $sdrManager.sdrWebPort)
                            .textFieldStyle(RoundedBorderTextFieldStyle())
                            .frame(width: 65)
                            .font(.system(size: 11, design: .monospaced))
                    }
                }
            }

            VStack(alignment: .leading, spacing: 6) {
                Toggle("Single-SDR Mode (Disable Secondary)", isOn: $sdrManager.sdrSingleMode)
                    .font(.caption)
                Toggle("Emit Legacy Simulated NMEA Stream", isOn: $sdrManager.sdrEmitLegacySimulation)
                    .font(.caption)
            }

            HStack(spacing: 10) {
                Button(action: { sdrManager.toggleSdrProcess() }) {
                    HStack {
                        Image(systemName: sdrManager.isSdrRunning ? "stop.fill" : "play.fill")
                        Text(sdrManager.isSdrRunning ? "Stop Dual-HackRF SDR" : "Start Dual-HackRF SDR")
                    }
                    .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(sdrManager.isSdrRunning ? .red : .cyan)

                Button(action: { sdrManager.openSdrWeb() }) {
                    HStack {
                        Image(systemName: "safari")
                        Text("Open Web UI (:8085)")
                    }
                }
                .buttonStyle(.bordered)
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(12)
    }

    // MARK: - Card 2B: Septentrio SBF Replay
    private var sbfReplayCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Image(systemName: "waveform.path.badge.plus")
                    .foregroundColor(.yellow)
                Text("SEPTENTRIO SBF REPLAY & OFFLINE OSNMA")
                    .font(.subheadline)
                    .fontWeight(.bold)
                    .foregroundColor(.yellow)
                Spacer()
                Text(sdrManager.sbfStatusText)
                    .font(.system(size: 10, weight: .bold, design: .monospaced))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 3)
                    .background(sdrManager.isSbfRunning ? Color.yellow.opacity(0.2) : Color.gray.opacity(0.2))
                    .foregroundColor(sdrManager.isSbfRunning ? .yellow : .secondary)
                    .cornerRadius(6)
            }

            VStack(spacing: 6) {
                filePickerRow(label: "Recording (.sbf):", text: $sdrManager.sbfFilePath) {
                    sdrManager.browseSbfFile()
                }
                filePickerRow(label: "MerkleTree.xml:", text: $sdrManager.merkleTreeXmlPath) {
                    sdrManager.browseMerkleXml()
                }
                filePickerRow(label: "PublicKey.xml:", text: $sdrManager.publicKeyXmlPath) {
                    sdrManager.browsePublicKeyXml()
                }

                HStack(spacing: 8) {
                    Text("OSNMAlib:")
                        .font(.system(size: 11))
                        .foregroundColor(.secondary)
                        .frame(width: 95, alignment: .leading)
                    TextField("Optional OSNMAlib folder", text: $sdrManager.osnmaLibPath)
                        .textFieldStyle(RoundedBorderTextFieldStyle())
                        .font(.system(size: 10, design: .monospaced))
                    Button("...") { sdrManager.browseOsnmaLibFolder() }
                        .buttonStyle(.bordered)
                        .controlSize(.mini)

                    Text("Port:")
                        .font(.system(size: 11))
                        .foregroundColor(.secondary)
                    TextField("8090", text: $sdrManager.sbfReplayPort)
                        .textFieldStyle(RoundedBorderTextFieldStyle())
                        .frame(width: 55)
                        .font(.system(size: 10, design: .monospaced))
                }
            }

            HStack(spacing: 10) {
                Button(action: { sdrManager.toggleSbfProcess() }) {
                    HStack {
                        Image(systemName: sdrManager.isSbfRunning ? "stop.fill" : "play.fill")
                        Text(sdrManager.isSbfRunning ? "Stop SBF Replay" : "Start SBF Replay Engine")
                    }
                    .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(sdrManager.isSbfRunning ? .red : .yellow)

                Button(action: { sdrManager.openSbfViewer() }) {
                    HStack {
                        Image(systemName: "safari")
                        Text("Open SBF Viewer (:8090)")
                    }
                }
                .buttonStyle(.bordered)
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(12)
    }

    private func filePickerRow(label: String, text: Binding<String>, action: @escaping () -> Void) -> some View {
        HStack(spacing: 8) {
            Text(label)
                .font(.system(size: 11))
                .foregroundColor(.secondary)
                .frame(width: 95, alignment: .leading)
            TextField(label, text: text)
                .textFieldStyle(RoundedBorderTextFieldStyle())
                .font(.system(size: 10, design: .monospaced))
            Button("...") { action() }
                .buttonStyle(.bordered)
                .controlSize(.mini)
        }
    }

    // MARK: - Card 3: Live Process Console
    private var consoleOutputCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Image(systemName: "terminal.fill")
                    .foregroundColor(.cyan)
                Text("SDR / SBF PROCESS CONSOLE OUTPUT")
                    .font(.caption)
                    .fontWeight(.bold)
                    .foregroundColor(.secondary)
                Spacer()
                Text("\(sdrManager.consoleLines.count) LINES")
                    .font(.system(size: 10, weight: .bold, design: .monospaced))
                    .foregroundColor(.secondary)
                Button("Clear") {
                    sdrManager.clearConsole()
                }
                .buttonStyle(.bordered)
                .controlSize(.mini)
            }

            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 2) {
                        if sdrManager.consoleLines.isEmpty {
                            Text("Ready. Start TRISAT-SDR or SBF Replay to inspect real-time process stdout/stderr.")
                                .font(.system(size: 11, design: .monospaced))
                                .foregroundColor(.secondary)
                                .padding(.vertical, 8)
                        } else {
                            ForEach(Array(sdrManager.consoleLines.enumerated()), id: \.offset) { idx, line in
                                Text(line)
                                    .font(.system(size: 11, design: .monospaced))
                                    .foregroundColor(line.contains("[ERROR]") ? .red : line.contains("TRISAT-SDR") ? .cyan : .yellow)
                                    .id(idx)
                            }
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(8)
                }
                .frame(minHeight: 180, maxHeight: 320)
                .background(Color.black.opacity(0.4))
                .cornerRadius(8)
                .overlay(
                    RoundedRectangle(cornerRadius: 8)
                        .stroke(Color.gray.opacity(0.2), lineWidth: 1)
                )
                .onChange(of: sdrManager.consoleLines.count) { _, newCount in
                    if newCount > 0 {
                        proxy.scrollTo(newCount - 1, anchor: .bottom)
                    }
                }
            }
        }
        .padding(14)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(12)
    }
}
#endif
