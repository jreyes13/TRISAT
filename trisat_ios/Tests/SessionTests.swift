import XCTest
@testable import TRISAT

/// Transport, session log and replay, through the app's own view model where a user would go through it.
final class SessionTests: XCTestCase {
    private var directory = URL(fileURLWithPath: "/")

    override func setUp() async throws { directory = try Fixtures.temporaryDirectory() }
    override func tearDown() async throws { try? FileManager.default.removeItem(at: directory) }

    private func text(_ log: SessionLogWriter) throws -> String {
        log.close()
        return try String(contentsOf: log.fileURL, encoding: .utf8)
    }

    private func viewModel() throws -> GnssViewModel {
        let vm = GnssViewModel(sessionLog: SessionLogWriter(directory: directory, appLabel: "TRISAT Test"))
        XCTAssertTrue(vm.loadEuspaKeys(merkleTreeXml: try Fixtures.data(Fixtures.merkleXml), publicKeyXml: try Fixtures.data(Fixtures.keyXml), persist: false))
        return vm
    }

    // MARK: Transport (audit F25)

    func testFramerTakesOnlyCompleteAndCorrectFrames() {
        let line = nmea("GNGGA,120000.00,3000.0,N,04000.0,E,1,08,1.0,100.0,M,0.0,M,,")
        let ubx = UbxMessages.frame(msgClass: 0x02, msgId: 0x15, payload: [1, 2, 3])
        var badUbx = ubx
        badUbx[7] ^= 1
        let stream = Array((line + "\r\n").utf8) + ubx + badUbx + Array((line.replacingOccurrences(of: "1,08", with: "1,09") + "\r\n").utf8) + Array((line + "\r\n").utf8)
        func summary(_ frames: [SerialStreamFramer.Frame]) -> [String] {
            frames.map { if case .text(let t) = $0 { return t } else { return "ubx" } }
        }
        var whole = SerialStreamFramer()
        XCTAssertEqual(summary(whole.feed(Data(stream))), [line, "ubx", line])
        var bytewise = SerialStreamFramer()
        XCTAssertEqual(summary(stream.flatMap { bytewise.feed(Data([$0])) }), [line, "ubx", line])
        var partial = SerialStreamFramer()
        XCTAssertTrue(partial.feed(Data(ubx.dropLast())).isEmpty)
        XCTAssertNil(UbxFrameDecoder.parse(Array(ubx.dropLast())))
        XCTAssertNil(UbxFrameDecoder.parse(badUbx))
        XCTAssertNotNil(UbxFrameDecoder.parse(ubx))
    }

    func testRelaySentenceNeedsItsChecksumAndAllItsMeasurements() throws {
        let c = try XCTUnwrap(PvtCase.all().first { $0.name == "control_e1" })
        let hex = OsnmaHex.encode(c.rawxPayload)
        let good = nmea("PTRSRAWX," + hex)
        XCTAssertEqual(UbxRawxParser.parseRelaySentence(good, receivedAt: Date())?.measurements.count, c.ranges.count)
        XCTAssertNil(UbxRawxParser.parseRelaySentence(String(good.dropLast(3)), receivedAt: Date()), "no checksum")
        XCTAssertNil(UbxRawxParser.parseRelaySentence(good.replacingOccurrences(of: hex, with: hex.dropLast(2) + "F0"), receivedAt: Date()), "wrong checksum")
        XCTAssertNil(UbxRawxParser.parseRelaySentence(nmea("PTRSRAWX," + hex.dropLast(64)), receivedAt: Date()), "one measurement short")
    }

    func testViewModelDropsSentencesWithABadChecksum() throws {
        let vm = try viewModel()
        vm.selectedMode = 2
        let good = nmea("GNGST,120000.00,1.0,1.0,1.0,0.0,1.0,1.0,2.0")
        vm.processIncomingNmea(good)
        vm.processIncomingNmea(good.replacingOccurrences(of: "2.0*", with: "9.0*"))
        XCTAssertEqual(vm.rejectedTransportCount, 1)
        let log = try text(vm.sessionLog)
        XCTAssertTrue(log.contains("[RX] \(good)"))
        XCTAssertTrue(log.contains("[RX-DROPPED] bad checksum"))
        XCTAssertFalse(log.contains("[RX] $GNGST,120000.00,1.0,1.0,1.0,0.0,1.0,1.0,9.0"))
    }

    /// The position of one source is never shown as the one of the next. In a replay the log's earlier clock would also
    /// keep a live position "recent" forever, next to the OSNMA result of the log.
    func testAPositionDoesNotOutliveItsSource() throws {
        let vm = try viewModel()
        let gga = nmea("GNGGA,120000.00,4025.0065,N,00342.2274,W,1,08,0.90,667.0,M,48.0,M,,")
        vm.selectedMode = 2
        vm.processIncomingNmea(gga)
        XCTAssertNotNil(vm.currentFix(now: vm.currentTime))
        // Real element sets, at a time when they give a full sky
        vm.tleDownloader.parsedTles = try Fixtures.lines("tle/tle_set.csv").dropFirst().map {
            let f = $0.components(separatedBy: ",")
            return TleData(name: f[2], constellation: f[0], line1: f[3], line2: f[4])
        }
        let millis = try XCTUnwrap(Double(try Fixtures.lines("tle/tle_cases.csv")[1].components(separatedBy: ",")[1]))
        let start = Date(timeIntervalSince1970: millis / 1000)
        XCTAssertFalse(Sgp4OrbitPropagator.propagateToSkyplot(tles: vm.tleDownloader.parsedTles, at: start, observerLocation: vm.currentCoordinate).isEmpty)
        vm.beginReplay(fileName: "old.log", at: start)
        XCTAssertNil(vm.navFix)
        vm.updateSatellites()
        XCTAssertTrue(vm.displayedSatellites.isEmpty, "a replay never shows a predicted sky")
        vm.replayNmea(gga, at: vm.currentTime)
        XCTAssertNotNil(vm.navFix)
        vm.endReplay()
        XCTAssertNil(vm.navFix)
        vm.processIncomingNmea(gga)
        vm.selectedMode = 1
        XCTAssertNil(vm.navFix)
    }

    func testStoppingTheSimulatorEndsTheSimulatedLabel() throws {
        let vm = try viewModel()
        let bridge = GnssTelemetryBridge(viewModel: vm)
        vm.selectedMode = 2
        vm.isSimulatedTelemetry = true
        bridge.stopTrisatSdrEngine()
        XCTAssertEqual(vm.selectedMode, 0)
        XCTAssertFalse(vm.isSimulatedTelemetry)
    }

    // MARK: Session log

    /// Audit F30: two runs in the same second never share a file.
    func testTwoRunsInTheSameSecond() throws {
        let start = Date()
        let a = SessionLogWriter(directory: directory, start: start), b = SessionLogWriter(directory: directory, start: start.addingTimeInterval(0.2))
        a.write("SYS", "from a")
        b.write("SYS", "from b")
        XCTAssertNotEqual(a.fileURL, b.fileURL)
        XCTAssertNotEqual(a.sessionId, b.sessionId)
        let (ta, tb) = (try text(a), try text(b))
        XCTAssertTrue(ta.contains("from a") && !ta.contains("from b") && ta.contains("session \(a.sessionId) · format 2"))
        XCTAssertTrue(tb.contains("from b") && !tb.contains("from a"))
        let old = SessionLogParser.parse(ta + tb)
        XCTAssertTrue(old.mixesSessions)
    }

    /// Audit F31: a log that cannot be opened says so, and works again once the cause is gone.
    func testOpenFailureIsShownAndCanBeRetried() throws {
        let blocked = directory.appendingPathComponent("Logs")
        try Data().write(to: blocked) // a file where the folder should be
        let log = SessionLogWriter(directory: blocked)
        XCTAssertFalse(log.isActive)
        XCTAssertNotNil(log.lastError)
        XCTAssertTrue(log.statusText.hasPrefix("STOPPED"))
        XCTAssertFalse(log.startNewFile())
        try FileManager.default.removeItem(at: blocked)
        XCTAssertTrue(log.startNewFile())
        XCTAssertTrue(log.statusText.hasPrefix("Recording to"))
        log.write("SYS", "after")
        XCTAssertTrue(try text(log).contains("[SYS] after"))
    }

    /// Audit F31 with a real full disk: `TRISAT_FULL_DISK` names a folder on a small volume made for the test
    /// (steps in trisat_ios/Tests/README.md).
    func testFullDisk() throws {
        guard let path = ProcessInfo.processInfo.environment["TRISAT_FULL_DISK"] else { throw XCTSkip("TRISAT_FULL_DISK not set") }
        let volume = URL(fileURLWithPath: path)
        let size = try XCTUnwrap(volume.resourceValues(forKeys: [.volumeTotalCapacityKey]).volumeTotalCapacity)
        try XCTSkipUnless(size < 64 << 20, "refusing to fill a volume of \(size) bytes")
        let log = SessionLogWriter(directory: volume.appendingPathComponent("Logs"))
        let line = String(repeating: "x", count: 1000)
        for _ in 0..<200 where log.lastError == nil {
            for _ in 0..<500 { log.write("SYS", line) }
            Thread.sleep(forTimeInterval: 0.05) // lines are written on another queue
        }
        XCTAssertNotNil(log.lastError)
        XCTAssertFalse(log.isActive)
        XCTAssertTrue(log.statusText.hasPrefix("STOPPED at"), log.statusText)
        XCTAssertTrue(log.statusText.contains("is incomplete"))
        print("Full disk: \(log.statusText)")
        try FileManager.default.removeItem(at: log.fileURL) // room again
        XCTAssertTrue(log.startNewFile())
        log.write("SYS", "after the disk had room again")
        XCTAssertTrue(try text(log).contains("after the disk had room again"))
    }

    /// Audit F32: a log over the replay budget is refused before it is read.
    func testOversizedLogIsRefused() throws {
        let big = directory.appendingPathComponent("big.log")
        FileManager.default.createFile(atPath: big.path, contents: nil)
        let handle = try FileHandle(forWritingTo: big)
        try handle.truncate(atOffset: UInt64(SessionLogReplayer.maxReplayBytes) + 1) // sparse
        try handle.close()
        let vm = try viewModel()
        vm.logReplayer.load(url: big)
        XCTAssertEqual(vm.logReplayer.state, .idle)
        XCTAssertTrue(try XCTUnwrap(vm.logReplayer.errorText).contains("larger than 64 MiB"))
    }

    /// Audit F33: the replay ends with the log, not with its last measurement; lines without a valid time do not count.
    func testTrailingSilence() {
        let page = "2026-12-18T10:00:00.000Z [RX] $GNGGA,1"
        XCTAssertEqual(SessionLogParser.parse(page).trailingSilence, 0)
        let log = SessionLogParser.parse(page + "\n2026-12-18T10:05:01.000Z [SYS] still running\n2026-99-99T10:09:00.000Z [SYS] no valid time")
        XCTAssertEqual(log.trailingSilence, 301, accuracy: 0.001)
        XCTAssertEqual(log.duration, 301, accuracy: 0.001)
    }

    /// Audit F28: the same lines and the same counts as the Android test.
    func testEveryRawxFormIsToldApart() throws {
        let c = try XCTUnwrap(PvtCase.all().first { $0.name == "control_e1" })
        let payload = OsnmaHex.encode(c.rawxPayload), frame = OsnmaHex.encode(UbxMessages.frame(msgClass: 0x02, msgId: 0x15, payload: c.rawxPayload))
        let log = SessionLogParser.parse("""
        # TRISAT Test session log · started 2026-12-18 18:42:11 local (+01:00) · timestamps below are UTC · session 0123abcd · format 3
        2026-12-18T17:42:24.000Z [CLOCK] source SNTP (time.example) · offset +0.012 s · uncertainty 0.020 s · monotonic 5.000 s · JUMP +3.000 s
        2026-12-18T17:42:25.000Z [RAWX] \(frame)
        2026-12-18T17:42:26.000Z [RAWX] \(payload)
        2026-12-18T17:42:27.000Z [RAWX] PHONE WN 2449 TOW 495763.0 · E36 sig 0 24449938.460 m 36.2 dB-Hz sigma 3.9 m
        2026-12-18T17:42:28.000Z [RAWX] WN 2449 TOW 495765.000 · 7 measurements
        2026-12-18T17:42:29.000Z [RAWX] SUMMARY WN 2449 TOW 495766.000 · 7 measurements
        2026-12-18T17:42:30.000Z [RAWX] B562FFFF
        """)
        XCTAssertEqual(log.rawxKinds, ["frame": 1, "payload": 1, "phone": 1, "summary": 2, "unreadable": 1])
        XCTAssertEqual(log.rawxEpochs, 3)
        XCTAssertTrue(log.isNewerFormat)
        XCTAssertEqual(log.clockNote, "The replay runs on the log's own clock, which it cannot check. Recorded: source SNTP (time.example) · offset +0.012 s · uncertainty 0.020 s. The clock was moved 1 time(s) during the session.")
        XCTAssertTrue(SessionLogParser.parse("2026-12-18T17:42:25.000Z [SYS] old").clockNote.hasSuffix("The log does not say how good that clock was."))
    }

    /// Audit F18: one line at the start, one a minute, one at once when the clock is moved.
    func testClockLines() throws {
        var clock = ClockEvidence()
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        XCTAssertEqual(clock.next(wall: t0, monotonic: 100), "source device clock · offset unknown · uncertainty unknown · monotonic 100.000 s · keys checked against the device clock")
        XCTAssertNil(clock.next(wall: t0.addingTimeInterval(59), monotonic: 159))
        XCTAssertNotNil(clock.next(wall: t0.addingTimeInterval(60), monotonic: 160))
        XCTAssertTrue(try XCTUnwrap(clock.next(wall: t0.addingTimeInterval(64), monotonic: 161)).hasSuffix("· JUMP +3.000 s"))
        XCTAssertNil(clock.next(wall: t0.addingTimeInterval(65), monotonic: 162))
    }

    // MARK: Record and replay

    /// Records a session with the app's own view model from the slow-MAC capture and synthetic ranges, then replays the
    /// file it wrote: both must reach the same authenticated position (audit F12, F28, F34).
    func testRecordAndReplayGiveTheSamePosition() throws {
        let cases = try Dictionary(uniqueKeysWithValues: PvtCase.all().map { ($0.name, $0) })
        let pages = try Fixtures.phoneCapture(Fixtures.slowMac)
        let last = pages[pages.count - 1].at
        let amber = try XCTUnwrap(cases["limit10_above"]), green = try XCTUnwrap(cases["control_e1"])

        // The three forms an epoch takes, as in logs from Windows, iPad/Mac over Wi-Fi and Android
        func rawx(_ c: PvtCase, _ form: Int) -> String {
            switch form {
            case 0: return OsnmaHex.encode(UbxMessages.frame(msgClass: 0x02, msgId: 0x15, payload: c.rawxPayload))
            case 1: return OsnmaHex.encode(c.rawxPayload)
            default: return String(format: "PHONE WN %d TOW %.3f · ", c.week, c.tow)
                + c.ranges.map { String(format: "E%02d sig 0 %.3f m 40.0 dB-Hz sigma 0.6 m", $0.svid, $0.range) }.joined(separator: ", ")
            }
        }
        let iso = ISO8601DateFormatter()
        iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        func androidLog(_ form: Int) -> String {
            (["# TRISAT Android session log · started 2026-12-17 10:00:00 local (+01:00) · timestamps below are UTC · session 0123abcd · format 2"]
                + pages.map { "\(iso.string(from: $0.at)) [INAV] E\(String(format: "%02d", $0.page.svid)) GAL_E1 WT\($0.page.wordType) CRC OK \($0.hex)" }
                + ["\(iso.string(from: last.addingTimeInterval(1))) [RAWX] \(rawx(amber, form))",
                   "\(iso.string(from: last.addingTimeInterval(2))) [RAWX] \(rawx(green, form))"]).joined(separator: "\n")
        }

        // An Android log on this app: the pages (29 bytes) authenticate and every form of epoch gives the position
        for form in 0..<3 {
            let vm = try viewModel()
            let log = SessionLogParser.parse(androidLog(form))
            XCTAssertEqual([log.galileoPages, log.rawxEpochs], [pages.count, 2])
            vm.beginReplay(fileName: "android.log", at: try XCTUnwrap(log.start))
            play(log, vm)
            let fix = try XCTUnwrap(vm.authenticatedFix, "form \(form): \(vm.authPvtStatusText)")
            XCTAssertEqual(fix.usedSvids, green.used)
            XCTAssertEqual(try XCTUnwrap(vm.firstAuthenticatedFixAt).timeIntervalSince(last), 1, accuracy: 0.01)
            XCTAssertEqual(try XCTUnwrap(vm.firstAdmissibleFixAt).timeIntervalSince(last), 2, accuracy: 0.01)
            XCTAssertEqual(vm.positionTrust(now: vm.currentTime).level, .authenticated)
            vm.endReplay()
            XCTAssertNil(vm.authenticatedFix)
            let own = try text(vm.sessionLog)
            for category in ["[INAV]", "[RAWX]", "[AUTH-PVT]", "[CLOCK]"] { XCTAssertFalse(own.contains(category), "replayed data must not be recorded: \(category)") }
        }

        // This app's own recording: pages and epochs come in through the live path with the capture's arrival times
        let live = try viewModel()
        live.selectedMode = 2
        for p in pages {
            live.handleInavMessage(GalileoINavMessage(svid: p.page.svid, submessageId: p.page.wordType, data: Data(try XCTUnwrap(OsnmaHex.decode(p.hex))),
                                                      status: 0, timestamp: p.at, band: "E1-B"))
        }
        for (i, c) in [amber, green].enumerated() {
            let at = last.addingTimeInterval(Double(i + 1))
            live.handleRawxEpoch(try XCTUnwrap(UbxRawxParser.parsePayload(c.rawxPayload, receivedAt: at)), rawHex: OsnmaHex.encode(c.rawxPayload))
        }
        let recorded = try text(live.sessionLog)
        XCTAssertTrue(recorded.contains("[CLOCK] source device clock"))
        let log = SessionLogParser.parse(recorded)
        XCTAssertEqual([log.galileoPages, log.rawxEpochs, log.formatVersion], [pages.count, 2, 2])
        // ... replayed by the app's own replayer, from the file it wrote
        let again = try viewModel()
        let replayer = again.logReplayer
        replayer.load(url: live.sessionLog.fileURL)
        wait(10) { replayer.state != .loading }
        XCTAssertEqual(replayer.state, .ready, replayer.errorText ?? "")
        replayer.speed = 1e8 // the capture is days older than the recording's own [SYS] lines
        replayer.play()
        XCTAssertTrue(again.isReplayActive)
        wait(30) { replayer.state == .finished }
        XCTAssertEqual(replayer.state, .finished)
        let fix = try XCTUnwrap(again.authenticatedFix, again.authPvtStatusText)
        XCTAssertEqual(fix.usedSvids, green.used)
        XCTAssertEqual(SessionLogWriter.fixLine(fix), SessionLogWriter.fixLine(try XCTUnwrap(live.authenticatedFix)))
    }

    /// Runs the main run loop, as the app does: the replay is driven by a timer on it.
    private func wait(_ seconds: TimeInterval, until done: () -> Bool) {
        let deadline = Date().addingTimeInterval(seconds)
        while !done(), Date() < deadline { RunLoop.main.run(until: Date().addingTimeInterval(0.02)) }
    }

    /// The quick time parser agrees with Foundation's, and refuses what it refuses.
    func testFastTimeAgreesWithTheFormatter() {
        let iso = ISO8601DateFormatter()
        iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        var t = Date(timeIntervalSince1970: 0.25)
        while t < Date(timeIntervalSince1970: 4_200_000_000) {
            let s = iso.string(from: t)
            XCTAssertEqual(SessionLogParser.fastTime(Substring(s))?.timeIntervalSince1970 ?? -1, iso.date(from: s)!.timeIntervalSince1970, accuracy: 1e-3, s)
            t.addTimeInterval(1_234_567.891)
        }
        for bad in ["2026-99-99T10:09:00.000Z", "2026-02-29T00:00:00.000Z", "2026-12-18T24:00:00.000Z", "2026-12-18T10:00:00Z", "2026-12-18 10:00:00.000Z", ""] {
            XCTAssertNil(SessionLogParser.fastTime(Substring(bad)), bad)
        }
        XCTAssertNotNil(SessionLogParser.fastTime("2028-02-29T00:00:00.000Z"))
    }

    /// Audit F32: memory for two imports in a row of the largest log a replay takes. `TRISAT_MEASURE_REPLAY=1` to run it.
    func testLargestReplayMemory() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["TRISAT_MEASURE_REPLAY"] != nil, "TRISAT_MEASURE_REPLAY not set")
        let pages = try Fixtures.phoneCapture(Fixtures.slowMac)
        let rawx = "B5620215" + String(repeating: "00", count: 4 + 16 + 32 * 30)
        let big = directory.appendingPathComponent("big.log")
        FileManager.default.createFile(atPath: big.path, contents: nil)
        let handle = try FileHandle(forWritingTo: big)
        let stamp = "2026-12-17T10:00:00.000Z"
        var block = ""
        for (i, p) in pages.enumerated() {
            block += "\(stamp) [INAV] E\(p.page.svid) GAL_E1 WT1 CRC OK \(p.hex)\n\(stamp) [RX] $GNGSV,4,1,13,02,65,315,44,05,40,120,40,08,30,060,38,11,25,200,35,1*6F\n"
            if i % 8 == 0 { block += "\(stamp) [RAWX] \(rawx)\n" }
        }
        let data = Data(block.utf8)
        for _ in 0..<(SessionLogReplayer.maxReplayBytes / data.count) { try handle.write(contentsOf: data) }
        try handle.close()
        func footprint() -> Int {
            var info = task_vm_info_data_t()
            var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
            _ = withUnsafeMutablePointer(to: &info) { $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) { task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count) } }
            return Int(info.phys_footprint) >> 20
        }
        let vm = try viewModel()
        print("Before: \(footprint()) MiB")
        for round in 1...2 {
            vm.logReplayer.load(url: big)
            var peak = 0
            wait(60) { peak = max(peak, footprint()); return vm.logReplayer.state != .loading }
            XCTAssertEqual(vm.logReplayer.state, .ready)
            print("Import \(round): \(vm.logReplayer.log?.entries.count ?? 0) entries, peak \(peak) MiB, kept \(footprint()) MiB")
        }
    }

    private func play(_ log: ParsedSessionLog, _ vm: GnssViewModel) {
        for e in log.entries {
            switch e.payload {
            case .nmea(let line): vm.replayNmea(line, at: e.time)
            case .inav(let svid, let band, let wt, let hex): vm.replayInavPage(svid: svid, band: band, wordType: wt, hex: hex, at: e.time)
            case .phone(let text): vm.replayPhoneRawx(text, at: e.time)
            case .rawx(let hex): vm.replayRawx(hex: hex, at: e.time)
            }
        }
    }
}
