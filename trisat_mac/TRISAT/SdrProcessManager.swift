#if os(macOS)
import Foundation
import AppKit
import Combine

/// Manages external TRISAT Python processes (TRISAT-SDR Dual-HackRF receiver & Septentrio SBF Replay + OSNMAlib)
/// natively from the macOS desktop cockpit, streaming stdout/stderr in real time.
class SdrProcessManager: ObservableObject {
    @Published var repoRootPath: String = ""
    @Published var pythonExecutable: String = "python3"

    // TRISAT-SDR Dual HackRF
    @Published var isSdrRunning: Bool = false
    @Published var sdrStatusText: String = "STOPPED"
    @Published var sdrBand1: String = "GAL_E1"
    @Published var sdrBand2: String = "GAL_E6"
    @Published var sdrWebPort: String = "8085"
    @Published var sdrSingleMode: Bool = false
    @Published var sdrEmitLegacySimulation: Bool = false

    // Septentrio SBF Replay
    @Published var isSbfRunning: Bool = false
    @Published var sbfStatusText: String = "STOPPED"
    @Published var sbfFilePath: String = ""
    @Published var merkleTreeXmlPath: String = ""
    @Published var publicKeyXmlPath: String = ""
    @Published var osnmaLibPath: String = ""
    @Published var sbfReplayPort: String = "8090"

    // Live Process Console Output
    @Published var consoleLines: [String] = []

    let sdrBands: [String] = ["GAL_E1", "GAL_E6", "GAL_E5A", "GAL_E5B", "GAL_E5_ALTBOC", "GPS_L1"]

    private var sdrProcess: Process?
    private var sbfProcess: Process?

    init() {
        discoverRepoRoot()
        discoverPython()
    }

    deinit {
        stopAll()
    }

    func discoverRepoRoot() {
        // 1. Current working directory or parent chain
        var current = URL(fileURLWithPath: FileManager.default.currentDirectoryPath)
        for _ in 0..<8 {
            let testScript = current.appendingPathComponent("trisat_sdr/main.py")
            if FileManager.default.fileExists(atPath: testScript.path) {
                self.repoRootPath = current.path
                return
            }
            current = current.deletingLastPathComponent()
        }

        // 2. Known default clone paths
        let home = FileManager.default.homeDirectoryForCurrentUser
        let candidate = home.appendingPathComponent("GitHub/TRISAT")
        if FileManager.default.fileExists(atPath: candidate.appendingPathComponent("trisat_sdr/main.py").path) {
            self.repoRootPath = candidate.path
            return
        }

        self.repoRootPath = FileManager.default.currentDirectoryPath
    }

    func discoverPython() {
        let candidates = [
            "/opt/homebrew/bin/python3",
            "/usr/local/bin/python3",
            "/opt/local/bin/python3",
            "/usr/bin/python3"
        ]
        for path in candidates {
            if FileManager.default.isExecutableFile(atPath: path) {
                self.pythonExecutable = path
                return
            }
        }
        self.pythonExecutable = "python3"
    }

    func appendConsole(_ line: String) {
        DispatchQueue.main.async {
            if self.consoleLines.count > 600 {
                self.consoleLines.removeFirst(100)
            }
            self.consoleLines.append(line)
        }
    }

    func clearConsole() {
        consoleLines.removeAll()
    }

    func toggleSdrProcess() {
        if isSdrRunning {
            stopSdr()
        } else {
            startSdr()
        }
    }

    func startSdr() {
        guard !isSdrRunning else { return }
        let scriptPath = (repoRootPath as NSString).appendingPathComponent("trisat_sdr/main.py")
        guard FileManager.default.fileExists(atPath: scriptPath) else {
            appendConsole("[ERROR] trisat_sdr/main.py not found under \(repoRootPath)")
            return
        }

        var args = [
            "-u",
            scriptPath,
            "--band1", sdrBand1,
            "--band2", sdrBand2,
            "--web-port", sdrWebPort
        ]
        if sdrSingleMode { args.append("--single-sdr") }
        if sdrEmitLegacySimulation { args.append("--emit-legacy-simulation") }

        let proc = Process()
        let executable = pythonExecutable.hasPrefix("/") ? pythonExecutable : "/usr/bin/env"
        proc.executableURL = URL(fileURLWithPath: executable)
        if !pythonExecutable.hasPrefix("/") {
            args.insert(pythonExecutable, at: 0)
        }
        proc.arguments = args
        proc.currentDirectoryURL = URL(fileURLWithPath: repoRootPath)

        let pipe = Pipe()
        proc.standardOutput = pipe
        proc.standardError = pipe

        pipe.fileHandleForReading.readabilityHandler = { [weak self] handle in
            let data = handle.availableData
            guard !data.isEmpty else { handle.readabilityHandler = nil; return }
            if let text = String(data: data, encoding: .utf8) {
                let lines = text.split(whereSeparator: \.isNewline)
                for l in lines {
                    self?.appendConsole("[TRISAT-SDR] \(l)")
                }
            }
        }

        proc.terminationHandler = { [weak self] p in
            DispatchQueue.main.async {
                guard self?.sdrProcess === p else { return } // stopped by the user; another one may be running already
                self?.isSdrRunning = false
                self?.sdrStatusText = "STOPPED (Code \(p.terminationStatus))"
                self?.appendConsole("[TRISAT-SDR] Process terminated (exit code \(p.terminationStatus))")
                self?.sdrProcess = nil
            }
        }

        do {
            try proc.run()
            self.sdrProcess = proc
            self.isSdrRunning = true
            self.sdrStatusText = "RUNNING (PID \(proc.processIdentifier))"
            appendConsole("[TRISAT-SDR] Launched Dual-HackRF Engine (PID \(proc.processIdentifier)) on :\(sdrWebPort)...")
        } catch {
            appendConsole("[ERROR] Failed to start TRISAT-SDR: \(error.localizedDescription)")
            sdrStatusText = "ERROR"
        }
    }

    func stopSdr() {
        guard let proc = sdrProcess, proc.isRunning else {
            isSdrRunning = false
            sdrStatusText = "STOPPED"
            return
        }
        appendConsole("[TRISAT-SDR] Stopping SDR engine...")
        proc.terminate()
        sdrProcess = nil
        isSdrRunning = false
        sdrStatusText = "STOPPED"
    }

    func toggleSbfProcess() {
        if isSbfRunning {
            stopSbf()
        } else {
            startSbf()
        }
    }

    func startSbf() {
        guard !isSbfRunning else { return }
        guard FileManager.default.fileExists(atPath: sbfFilePath) else {
            appendConsole("[ERROR] Septentrio SBF recording not found: \(sbfFilePath)")
            return
        }

        var args = [
            "-u",
            "-m", "trisat_sdr.replay_sbf",
            sbfFilePath,
            "--port", sbfReplayPort
        ]

        if !merkleTreeXmlPath.isEmpty && !publicKeyXmlPath.isEmpty {
            args.append(contentsOf: ["--merkle-tree", merkleTreeXmlPath, "--public-key", publicKeyXmlPath])
        }

        let proc = Process()
        let executable = pythonExecutable.hasPrefix("/") ? pythonExecutable : "/usr/bin/env"
        proc.executableURL = URL(fileURLWithPath: executable)
        if !pythonExecutable.hasPrefix("/") {
            args.insert(pythonExecutable, at: 0)
        }
        proc.arguments = args
        proc.currentDirectoryURL = URL(fileURLWithPath: repoRootPath)

        if !osnmaLibPath.isEmpty {
            var env = ProcessInfo.processInfo.environment
            env["PYTHONPATH"] = osnmaLibPath
            proc.environment = env
        }

        let pipe = Pipe()
        proc.standardOutput = pipe
        proc.standardError = pipe

        pipe.fileHandleForReading.readabilityHandler = { [weak self] handle in
            let data = handle.availableData
            guard !data.isEmpty else { handle.readabilityHandler = nil; return }
            if let text = String(data: data, encoding: .utf8) {
                let lines = text.split(whereSeparator: \.isNewline)
                for l in lines {
                    self?.appendConsole("[SBF-REPLAY] \(l)")
                }
            }
        }

        proc.terminationHandler = { [weak self] p in
            DispatchQueue.main.async {
                guard self?.sbfProcess === p else { return } // stopped by the user; another one may be running already
                self?.isSbfRunning = false
                self?.sbfStatusText = "STOPPED (Code \(p.terminationStatus))"
                self?.appendConsole("[SBF-REPLAY] Process terminated (exit code \(p.terminationStatus))")
                self?.sbfProcess = nil
            }
        }

        do {
            try proc.run()
            self.sbfProcess = proc
            self.isSbfRunning = true
            self.sbfStatusText = "RUNNING (PID \(proc.processIdentifier))"
            appendConsole("[SBF-REPLAY] Launched Septentrio SBF Replay (PID \(proc.processIdentifier)) on :\(sbfReplayPort)...")
        } catch {
            appendConsole("[ERROR] Failed to start SBF Replay: \(error.localizedDescription)")
            sbfStatusText = "ERROR"
        }
    }

    func stopSbf() {
        guard let proc = sbfProcess, proc.isRunning else {
            isSbfRunning = false
            sbfStatusText = "STOPPED"
            return
        }
        appendConsole("[SBF-REPLAY] Stopping SBF replay engine...")
        proc.terminate()
        sbfProcess = nil
        isSbfRunning = false
        sbfStatusText = "STOPPED"
    }

    func stopAll() {
        stopSdr()
        stopSbf()
    }

    func openSdrWeb() {
        if let url = URL(string: "http://127.0.0.1:\(sdrWebPort)") {
            NSWorkspace.shared.open(url)
        }
    }

    func openSbfViewer() {
        if let url = URL(string: "http://127.0.0.1:\(sbfReplayPort)") {
            NSWorkspace.shared.open(url)
        }
    }

    // MARK: - Native macOS File Panels
    func browseRepoRoot() {
        let panel = NSOpenPanel()
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.allowsMultipleSelection = false
        panel.prompt = "Select Repository Root"
        if panel.runModal() == .OK, let url = panel.url {
            self.repoRootPath = url.path
        }
    }

    func browseSbfFile() {
        let panel = NSOpenPanel()
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.allowsMultipleSelection = false
        panel.prompt = "Select .sbf Recording"
        if panel.runModal() == .OK, let url = panel.url {
            self.sbfFilePath = url.path
        }
    }

    func browseMerkleXml() {
        let panel = NSOpenPanel()
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.prompt = "Select MerkleTree.xml"
        if panel.runModal() == .OK, let url = panel.url {
            self.merkleTreeXmlPath = url.path
        }
    }

    func browsePublicKeyXml() {
        let panel = NSOpenPanel()
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.prompt = "Select PublicKey.xml"
        if panel.runModal() == .OK, let url = panel.url {
            self.publicKeyXmlPath = url.path
        }
    }

    func browseOsnmaLibFolder() {
        let panel = NSOpenPanel()
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.prompt = "Select OSNMAlib Folder"
        if panel.runModal() == .OK, let url = panel.url {
            self.osnmaLibPath = url.path
        }
    }
}
#endif
