import SwiftUI
import UniformTypeIdentifiers

// Views for live OSNMA authentication on the device: EUSPA trust anchors (Settings), the OSNMA-authenticated
// Galileo position (Dashboard) and the verification event log (Threat Analysis).

/// Settings card: loads the EUSPA Merkle Tree / Public Key XML files that arm live OSNMA authentication.
struct OsnmaTrustAnchorsCard: View {
    @ObservedObject var viewModel: GnssViewModel
    @State private var showImporter = false
    @State private var importMessage: String? = nil
    @State private var isDownloading = false

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: viewModel.euspaAnchors == nil ? "key.slash" : "checkmark.seal.fill")
                    .foregroundColor(viewModel.euspaAnchors == nil ? .orange : .green)
                Text("OSNMA Trust Anchors (public key)")
                    .font(.tSubheadline)
                    .fontWeight(.bold)
                Spacer()
                Text(viewModel.euspaAnchors.map { "KEYS LOADED · PKID \($0.publicKeyId)" } ?? "KEYS MISSING")
                    .font(.scaled(size: 9.5, weight: .bold))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background((viewModel.euspaAnchors == nil ? Color.orange : Color.green).opacity(0.18))
                    .foregroundColor(viewModel.euspaAnchors == nil ? .orange : .green)
                    .cornerRadius(6)
            }

            Text("Live authentication uses only the Public Key and Merkle Tree files stored on this device. Download them from the TRISAT mirror (accepted only if they match the Merkle root built into this app), or get them from the Galileo Service Centre (GSC) and select both files at once.")
                .font(.tCaption2)
                .foregroundColor(.secondary)
                .fixedSize(horizontal: false, vertical: true)

            HStack(alignment: .top, spacing: 8) {
                Image(systemName: viewModel.euspaAnchors == nil ? "exclamationmark.triangle.fill" : "lock.shield.fill")
                    .foregroundColor(viewModel.euspaAnchors == nil ? .orange : .green)
                    .font(.caption)
                VStack(alignment: .leading, spacing: 2) {
                    Text(viewModel.euspaAnchors == nil
                         ? "No public key loaded — live OSNMA is inactive"
                         : "Public key active & saved on this device (auto-restored on launch)")
                        .font(.tCaption)
                        .fontWeight(.semibold)
                        .foregroundColor(viewModel.euspaAnchors == nil ? .orange : .green)
                    Text(viewModel.euspaKeyStatusText)
                        .font(.scaled(size: 10.5, design: .monospaced))
                        .foregroundColor(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(8)
            .background((viewModel.euspaAnchors == nil ? Color.orange : Color.green).opacity(0.10))
            .overlay(
                RoundedRectangle(cornerRadius: 8)
                    .stroke((viewModel.euspaAnchors == nil ? Color.orange : Color.green).opacity(0.35), lineWidth: 1)
            )
            .cornerRadius(8)

            if let msg = importMessage {
                Text(msg)
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
            }

            if viewModel.euspaAnchors == nil {
                Button {
                    Task { await downloadFromMirror() }
                } label: {
                    HStack(spacing: 6) {
                        if isDownloading {
                            ProgressView().controlSize(.small)
                        } else {
                            Image(systemName: "icloud.and.arrow.down")
                        }
                        Text("Download from trisat.jreyes13.net")
                    }
                }
                .buttonStyle(.borderedProminent)
                .tint(.green)
                .disabled(isDownloading)
            } else {
                Button {
                    Task { await downloadFromMirror() }
                } label: {
                    HStack(spacing: 6) {
                        if isDownloading {
                            ProgressView().controlSize(.small)
                        } else {
                            Image(systemName: "arrow.clockwise")
                        }
                        Text("Re-download / update from trisat.jreyes13.net")
                    }
                }
                .buttonStyle(.bordered)
                .tint(.green)
                .disabled(isDownloading)
            }

            HStack(spacing: 10) {
                Button("Select key files (XML)") { showImporter = true }
                    .buttonStyle(.bordered)
                    .tint(.cyan)
                if viewModel.euspaAnchors != nil {
                    Button("Forget keys", role: .destructive) { viewModel.clearEuspaKeys() }
                        .buttonStyle(.bordered)
                }
            }

            Divider()

            Toggle(isOn: $viewModel.acceptWeakSignals) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Accept weaker signals (30 dB-Hz)")
                        .font(.tCaption)
                        .fontWeight(.semibold)
                    Text("The authenticated position normally uses only Galileo signals of at least 35 dB-Hz on E1. With a partly obstructed sky, 30 dB-Hz lets it reach 4 satellites sooner, but weak signals are more often reflected and the position is less accurate: a position that uses a signal below 35 dB-Hz is shown as approximate (amber), never green. The navigation data stays OSNMA-authenticated either way.")
                        .font(.tCaption2)
                        .foregroundColor(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .tint(.orange)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(14)
        .fileImporter(isPresented: $showImporter, allowedContentTypes: [.xml, .data], allowsMultipleSelection: true) { result in
            handleImport(result)
        }
    }

    private func downloadFromMirror() async {
        isDownloading = true
        importMessage = "Downloading the key files..."
        defer { isDownloading = false }
        do {
            let files = try await EuspaKeyDownloader.fetch()
            let ok = viewModel.loadEuspaKeys(merkleTreeXml: files.merkleTreeXml, publicKeyXml: files.publicKeyXml)
            importMessage = ok
                ? "Downloaded and verified against the built-in Merkle root (PKID \(files.anchors.publicKeyId))."
                : nil
        } catch {
            importMessage = "Download refused: \(error.localizedDescription)"
        }
    }

    private func handleImport(_ result: Result<[URL], Error>) {
        guard case .success(let urls) = result, !urls.isEmpty else {
            if case .failure(let error) = result { importMessage = "Could not open the files: \(error.localizedDescription)" }
            return
        }
        var merkle: Data? = nil
        var publicKey: Data? = nil
        for url in urls {
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            guard let data = try? Data(contentsOf: url) else { continue }
            // The Merkle Tree file lists <TreeNode> elements; the Public Key file does not
            if String(decoding: data, as: UTF8.self).contains("TreeNode") {
                merkle = data
            } else {
                publicKey = data
            }
        }
        if merkle == nil && publicKey == nil {
            importMessage = "No readable file was selected."
            return
        }
        let ok = viewModel.loadEuspaKeys(merkleTreeXml: merkle, publicKeyXml: publicKey)
        importMessage = ok
            ? "Files: \(merkle != nil ? "Merkle Tree" : "-") · \(publicKey != nil ? "Public Key" : "-")"
            : nil
    }
}

/// Dashboard card: Galileo position computed only from OSNMA-authenticated navigation data.
struct AuthenticatedPositionCard: View {
    @ObservedObject var viewModel: GnssViewModel

    private var badge: (text: String, color: Color) {
        guard let fix = viewModel.authenticatedFix else {
            return viewModel.euspaAnchors == nil ? ("NO PUBLIC KEY", .gray) : ("NO AUTHENTICATED FIX", .gray)
        }
        if fix.consistency == .failed { return ("RESIDUAL CHECK FAILED", .orange) }
        if viewModel.currentTime.timeIntervalSince(fix.receivedAt) > 10 { return ("STALE", .orange) }
        if fix.consistency == .ambiguous { return ("AUTHENTICATED NAV DATA · AMBIGUOUS", .orange) }
        if fix.consistency == .notTestable { return ("AUTHENTICATED NAV DATA · NO REDUNDANCY CHECK", .green) }
        if PositionTrust.redundancyText(fix) == PositionTrust.limitedCheck { return ("AUTHENTICATED NAV DATA · LIMITED RANGE CHECK", .green) }
        return ("AUTHENTICATED NAV DATA", .green)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Image(systemName: "lock.shield.fill")
                    .foregroundColor(badge.color)
                Text("OSNMA-Authenticated Position (Galileo)")
                    .font(.tSubheadline)
                    .fontWeight(.bold)
                Spacer()
                Text(badge.text)
                    .font(.scaled(size: 9.5, weight: .bold))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(badge.color.opacity(0.18))
                    .foregroundColor(badge.color)
                    .cornerRadius(6)
            }

            if let fix = viewModel.authenticatedFix {
                Text(String(format: "%.7f°, %.7f° · h %.1f m (ellipsoid)", fix.latitudeDeg, fix.longitudeDeg, fix.heightM))
                    .font(.styled(.body, design: .monospaced))
                    .fontWeight(.semibold)
                Text(detailLine(fix))
                    .font(.tCaption)
                    .foregroundColor(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if let anchors = viewModel.euspaAnchors {
                HStack(spacing: 4) {
                    Image(systemName: "checkmark.seal.fill")
                        .foregroundColor(.green)
                    Text("Public key loaded (PKID \(anchors.publicKeyId)\(anchors.merkleVerified ? ", Merkle verified" : ""))")
                        .foregroundColor(.green)
                }
                .font(.tCaption2)
            }

            Text(viewModel.authPvtStatusText)
                .font(.tCaption2)
                .foregroundColor(.secondary)
                .fixedSize(horizontal: false, vertical: true)

            if let first = viewModel.firstAuthenticatedFixAt {
                let green = viewModel.firstAdmissibleFixAt.map { $0.formatted(date: .omitted, time: .standard) } ?? "not yet"
                Text("First fix: \(first.formatted(date: .omitted, time: .standard)) · first authenticated (green): \(green) · RAWX epochs: \(viewModel.rawxEpochCount)")
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
            }

            Text("OSNMA authenticates the navigation data (orbits, clocks, health). The pseudoranges are receiver measurements and are not cryptographically protected.")
                .font(.scaled(size: 9.5))
                .foregroundColor(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(12)
    }

    private func detailLine(_ fix: AuthenticatedPositionFix) -> String {
        let svs = fix.usedSvids.map { String(format: "E%02d", $0) }.joined(separator: ",")
        var line = "SVs \(svs) · \(fix.modeLabel) · PDOP \(String(format: "%.1f", fix.pdop)) · RMS \(String(format: "%.1f", fix.residualRmsM)) m"
        if let h = fix.horizontalOffsetToReceiverM, let v = fix.verticalOffsetToReceiverM {
            line += String(format: " · vs receiver: %.1f m horizontal, %+.1f m vertical", h, v)
        }
        line += " · min C/N0 \(viewModel.authPvtMinCnoDbHz) dB-Hz" + (viewModel.acceptWeakSignals ? " (weak-signal mode)" : "")
        if !fix.excludedSvids.isEmpty {
            line += " · excluded " + fix.excludedSvids.map { String(format: "E%02d", $0) }.joined(separator: ",")
        }
        return line
    }
}

/// Threat Analysis card: the latest live OSNMA verification events (KROOT, TESLA keys, tags, ephemerides).
struct OsnmaLiveEventsCard: View {
    @ObservedObject var viewModel: GnssViewModel

    private func color(_ kind: OsnmaLiveEventKind) -> Color {
        switch kind {
        case .krootVerified, .teslaKeyVerified, .tagAuthenticated, .ephemerisAuthenticated: return .green
        case .krootRejected, .osnmaDontUse, .teslaKeyRejected, .tagFailed: return .red
        case .tagInconclusive, .tagConsistentUnauthenticated: return .orange
        case .tagDummy: return .secondary
        case .tagInconsistentUnauthenticated: return .red
        }
    }

    var body: some View {
        let summary = viewModel.osnmaLiveSummary
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Image(systemName: "list.bullet.rectangle")
                    .foregroundColor(.cyan)
                Text("Live OSNMA Verification (on device)")
                    .font(.tSubheadline)
                    .fontWeight(.bold)
            }
            Text("KROOT \(summary.hasVerifiedKroot ? "verified" : "not verified") · subframes \(summary.assembledSubframes) · TESLA keys \(summary.verifiedTeslaKeys) ok / \(summary.rejectedTeslaKeys) rejected · tags \(summary.verifiedTags) ok (\(summary.verifiedSlowMacTags) delayed ADKD 12) / \(summary.failedTags) failed / \(summary.inconclusiveTags) inconclusive")
                .font(.scaled(size: 11, design: .monospaced))
                .foregroundColor(summary.failedTags > 0 ? .red : .secondary)
                .fixedSize(horizontal: false, vertical: true)

            let recent = Array(viewModel.osnmaLiveEvents.suffix(12).reversed())
            if recent.isEmpty {
                Text(summary.hasTrustedPublicKey
                     ? "No verification events yet (a DSM-KROOT takes a few minutes to assemble)."
                     : "No public key loaded: load them in Settings to authenticate on this device.")
                    .font(.tCaption2)
                    .foregroundColor(.secondary)
            } else {
                ForEach(recent) { event in
                    Text("\(event.date.formatted(date: .omitted, time: .standard))  \(event.message)")
                        .font(.scaled(size: 10, design: .monospaced))
                        .foregroundColor(color(event.kind))
                        .lineLimit(2)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(Color.gray.opacity(0.08))
        .cornerRadius(12)
    }
}
