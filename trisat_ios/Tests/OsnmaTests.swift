import XCTest
@testable import TRISAT

final class OsnmaTests: XCTestCase {
    func testSlowMacCapture() throws {
        let verifier = try Fixtures.verifierAfterSlowMac()
        let last = try XCTUnwrap(Fixtures.phoneCapture(Fixtures.slowMac).last?.at)
        let s = verifier.summary(hasAnyInavMessages: true, now: last)
        XCTAssertTrue(s.hasVerifiedKroot)
        XCTAssertEqual([s.verifiedTags, s.verifiedSlowMacTags, s.failedTags], [97, 17, 0])
        XCTAssertEqual(verifier.currentAuthenticatedEphemerides().count, 6)
    }

    func testDummyTagsAreNotTampering() throws {
        let verifier = OsnmaLiveVerifier()
        verifier.applyTrustAnchors(try Fixtures.anchors())
        let pages = try Fixtures.phoneCapture("osnma/s22_zedf9p_inav_e18_dummy_tags.csv")
        for p in pages { verifier.ingest(page: p.page, receivedAt: p.at) }
        let s = verifier.summary(hasAnyInavMessages: true, now: pages[pages.count - 1].at)
        XCTAssertEqual([s.verifiedTags, s.failedTags], [51, 0])
        XCTAssertNil(verifier.currentAuthenticatedEphemerides()[18])
    }

    /// u-blox SFRBX words; the PC clock ran 7.7 s ahead. A changed ephemeris word must fail its tag.
    func testSfrbxCaptureAndTamperedEphemeris() throws {
        for tampered in [false, true] {
            let verifier = OsnmaLiveVerifier()
            verifier.networkClockOffsetSeconds = -7.7
            verifier.applyTrustAnchors(try Fixtures.anchors())
            var last = Date()
            for line in try Fixtures.lines("osnma/zedf9p_e1b_sfrbx_live.csv") {
                let f = line.split(separator: ",").map(String.init)
                last = Date(timeIntervalSince1970: Double(f[0])! / 1000)
                var page = try XCTUnwrap(GalileoINavBitParser.parseUbxSfrbx228(svid: Int(f[1])!, data: Data(XCTUnwrap(OsnmaHex.decode(f[2])))))
                if tampered && page.wordType == 1 {
                    var data = page.data128
                    data[5] ^= 0x10
                    page = ParsedGalileoINavPage(svid: page.svid, wordType: 1, data128: data, hkrootHex: page.hkrootHex, mackHex: page.mackHex,
                                                 osnma40Hex: page.osnma40Hex, crcValid: page.crcValid, decodedGst: page.decodedGst, decodedTowOnly: page.decodedTowOnly)
                }
                verifier.ingest(page: page, receivedAt: last)
            }
            let s = verifier.summary(hasAnyInavMessages: true, now: last)
            if tampered {
                XCTAssertGreaterThan(s.failedTags, 0)
                XCTAssertTrue(verifier.currentAuthenticatedEphemerides().isEmpty)
            } else {
                XCTAssertEqual(s.verifiedTags, 31)
                XCTAssertEqual(s.failedTags, 0)
                XCTAssertGreaterThanOrEqual(verifier.currentAuthenticatedEphemerides().count, 4)
            }
        }
    }

    /// The ZED-F9P capture without the pages for which lost(svid, page slot) is true; those of early(...)
    /// also arrive one page before. Its signed DSM-KROOT comes first, in the pages of a satellite that is not in it.
    private func replayLosing(clockOffset: TimeInterval = -7.7, tampered: Bool = false, early: (Int, Int) -> Bool = { _, _ in false },
                              lost: (Int, Int) -> Bool) throws -> (summary: OsnmaLiveSummary, verifier: OsnmaLiveVerifier) {
        let pages = try Fixtures.lines("osnma/zedf9p_e1b_sfrbx_live.csv").map { line in
            let f = line.split(separator: ",").map(String.init)
            return (at: Date(timeIntervalSince1970: Double(f[0])! / 1000),
                    page: try XCTUnwrap(GalileoINavBitParser.parseUbxSfrbx228(svid: Int(f[1])!, data: Data(XCTUnwrap(OsnmaHex.decode(f[2]))))))
        }
        let placing = OsnmaLiveVerifier() // gives the time of every page of the full capture
        let starts = pages.map { placing.ingest(page: $0.page, receivedAt: $0.at) }
        let verifier = OsnmaLiveVerifier()
        verifier.networkClockOffsetSeconds = clockOffset
        verifier.applyTrustAnchors(try Fixtures.anchors())
        var ids: [String: UInt8] = [:]
        var hkroot: [Int: [Int: UInt8]] = [:] // block (DSM_ID and DSM_BID), page slot
        let placed = zip(pages, starts).compactMap { p, start in start.map { (p.page.svid, $0 / 30, Int($0 % 30 / 2), OsnmaHex.decode(p.page.osnma40Hex ?? "")?.first ?? 0) } }
        for (svid, subframe, slot, byte) in placed where slot == 1 && byte >> 4 <= 11 { ids["\(svid) \(subframe)"] = byte }
        for (svid, subframe, slot, byte) in placed { if let id = ids["\(svid) \(subframe)"] { hkroot[Int(id), default: [:]][slot] = byte } }
        let first = try XCTUnwrap(starts.compactMap { $0 }.first), firstAt = try XCTUnwrap(zip(pages, starts).first { $0.1 != nil }).0.at
        for (i, block) in hkroot.keys.sorted().enumerated() {
            for slot in 0..<15 {
                let start = (first / 30 - 12 + Int64(i)) * 30 + Int64(2 * slot)
                let byte = slot == 0 ? 0x92 : try XCTUnwrap(hkroot[block]?[slot])
                verifier.ingest(page: ParsedGalileoINavPage(
                    svid: 36, wordType: 0, data128: [UInt8](repeating: 0, count: 16), hkrootHex: OsnmaHex.encode([byte]), mackHex: "00000000",
                    osnma40Hex: OsnmaHex.encode([byte]) + "00000000", crcValid: true, decodedGst: GstTime.fromTotalSeconds(start + 1), decodedTowOnly: nil),
                    receivedAt: firstAt.addingTimeInterval(Double(start - first)))
            }
        }
        let assembledBefore = verifier.summary(hasAnyInavMessages: true, now: firstAt).assembledSubframes
        for (p, start) in zip(pages, starts) {
            var page = p.page
            let slot = start.map { Int($0 % 30 / 2) } ?? -1
            if slot >= 0 && lost(page.svid, slot) { continue }
            if tampered && page.svid == 3 && page.wordType == 1 {
                var data = page.data128
                data[6] ^= 0x01
                page = ParsedGalileoINavPage(svid: page.svid, wordType: 1, data128: data, hkrootHex: page.hkrootHex, mackHex: page.mackHex,
                                             osnma40Hex: page.osnma40Hex, crcValid: page.crcValid, decodedGst: page.decodedGst, decodedTowOnly: page.decodedTowOnly)
            }
            if early(page.svid, slot) { verifier.ingest(page: page, receivedAt: p.at.addingTimeInterval(-2)) }
            verifier.ingest(page: page, receivedAt: p.at)
        }
        var summary = verifier.summary(hasAnyInavMessages: true, now: pages[pages.count - 1].at)
        summary.assembledSubframes -= assembledBefore
        XCTAssertTrue(summary.hasVerifiedKroot)
        return (summary, verifier)
    }

    /// Both slots carry part of the key and no ephemeris word: each satellite loses one, so none is ever complete.
    private func slot13Or14(_ svid: Int, _ slot: Int) -> Bool { slot == 13 + ([3, 5, 13, 15, 23, 27].firstIndex(of: svid) ?? 0) % 2 }

    func testIncompleteSubframesAuthenticateWithPiecesOfSeveralSatellites() throws {
        let s = try replayLosing(lost: slot13Or14).summary
        XCTAssertEqual(s.assembledSubframes, 0)
        XCTAssertGreaterThan(s.verifiedTeslaKeys, 0)
        XCTAssertGreaterThan(s.verifiedTags, 0)
        XCTAssertEqual([s.failedTags, s.rejectedTeslaKeys], [0, 0])
        // The same key page missing on every satellite: no key at all
        let none = try replayLosing { _, slot in slot == 12 }.summary
        XCTAssertEqual([none.verifiedTeslaKeys, none.verifiedTags, none.failedTags, none.rejectedTeslaKeys], [0, 0, 0, 0])
    }

    func testIncompleteSubframesNeverAuthenticateTamperedOrLateData() throws {
        let (s, verifier) = try replayLosing(tampered: true, lost: slot13Or14)
        XCTAssertGreaterThan(s.verifiedTags, 0)
        XCTAssertNil(verifier.currentAuthenticatedEphemerides()[3])
        XCTAssertGreaterThan(s.inconclusiveTags, 0)
        XCTAssertEqual(s.failedTags, 0)
        // With complete subframes the same change is a failure
        XCTAssertGreaterThan(try replayLosing(tampered: true) { _, _ in false }.summary.failedTags, 0)
        let late = try replayLosing(clockOffset: 600, lost: slot13Or14).summary
        XCTAssertEqual([late.verifiedTeslaKeys, late.verifiedTags], [0, 0])
    }

    /// Slot 11 (word type 3, which has no time of its own) also delivered at the time of the lost slot 10.
    func testPageInTheSlotOfALostOneIsNoAlarm() throws {
        let s = try replayLosing(early: { $0 == 3 && $1 == 11 }) { $0 == 3 && $1 == 10 }.summary
        XCTAssertGreaterThan(s.verifiedTags, 0)
        XCTAssertEqual([s.failedTags, s.rejectedTeslaKeys], [0, 0])
    }

    /// Audit F19: "Don't use" (NMA header 0x92 changed to 0xD2 for the last 220 s) discards what was authenticated before.
    func testDontUseStatusDiscardsEverythingAuthenticatedBefore() throws {
        let verifier = OsnmaLiveVerifier()
        verifier.applyTrustAnchors(try Fixtures.anchors())
        let pages = try Fixtures.phoneCapture(Fixtures.slowMac)
        let last = pages[pages.count - 1].at
        var before = 0
        for p in pages {
            var page = p.page
            if p.at < last.addingTimeInterval(-220) {
                verifier.ingest(page: page, receivedAt: p.at)
                before = verifier.currentAuthenticatedEphemerides().count
                continue
            }
            if page.osnma40Hex.hasPrefix("92") {
                page = ParsedGalileoINavPage(svid: page.svid, wordType: page.wordType, data128: page.data128, hkrootHex: "D2", mackHex: page.mackHex,
                                             osnma40Hex: "D2" + page.osnma40Hex.dropFirst(2), crcValid: true, decodedGst: page.decodedGst, decodedTowOnly: page.decodedTowOnly)
            }
            verifier.ingest(page: page, receivedAt: p.at)
        }
        XCTAssertGreaterThanOrEqual(before, 4)
        XCTAssertTrue(verifier.currentAuthenticatedEphemerides().isEmpty)
        XCTAssertTrue(verifier.summary(hasAnyInavMessages: true, now: last).usableSvids.isEmpty)
        XCTAssertEqual(verifier.drainEvents().filter { $0.kind == .osnmaDontUse }.count, 1)
    }

    // MARK: Official vectors

    private struct Case: Sendable {
        let folder: String, tree: Int, pkid: Int, keys: Int, tags: Int
        var silent: ClosedRange<Int>? = nil
        var nextPkid: Int? = nil
        var name: String { "\(folder) tree \(tree) PKID \(pkid)" + (nextPkid.map { " then \($0)" } ?? "") }
    }

    /// The same cases and limits as trisat_web/tests/test_official_vectors.py (Receiver Guidelines v1.3, Annex B).
    private static let cases = [
        Case(folder: "configuration_1", tree: 1, pkid: 1, keys: 119, tags: 12_000),
        Case(folder: "configuration_2", tree: 2, pkid: 2, keys: 119, tags: 11_000),
        Case(folder: "eoc_step1", tree: 2, pkid: 7, keys: 119, tags: 13_000), // the next chain's KROOT arrives early
        Case(folder: "eoc_step2", tree: 2, pkid: 7, keys: 119, tags: 13_000), // the chain changes at 1800 s
        Case(folder: "crev_step1", tree: 2, pkid: 7, keys: 59, tags: 6_000, silent: 1830...3600),
        Case(folder: "crev_step2", tree: 2, pkid: 7, keys: 60, tags: 6_000, silent: 0...1800),
        Case(folder: "crev_step3", tree: 2, pkid: 7, keys: 119, tags: 13_000),
        Case(folder: "npk_step1", tree: 2, pkid: 7, keys: 119, tags: 12_000),
        Case(folder: "npk_step2", tree: 2, pkid: 7, keys: 119, tags: 13_000),
        Case(folder: "npk_step2", tree: 2, pkid: 8, keys: 73, tags: 8_000), // the new key signs from 1800 s only
        Case(folder: "npk_step2", tree: 2, pkid: 7, keys: 119, tags: 13_000, nextPkid: 8), // new key file loaded at 1800 s (F20)
        Case(folder: "npk_step3", tree: 2, pkid: 8, keys: 119, tags: 13_000),
        Case(folder: "pkrev_step1", tree: 2, pkid: 8, keys: 59, tags: 6_000, silent: 1830...3600),
        Case(folder: "nmt_step2", tree: 3, pkid: 1, keys: 73, tags: 8_000),
        Case(folder: "nmt_step3", tree: 3, pkid: 1, keys: 119, tags: 12_000),
        Case(folder: "oam_step1", tree: 3, pkid: 1, keys: 59, tags: 6_000, silent: 1830...3600),
        Case(folder: "oam_step2", tree: 3, pkid: 1, keys: 0, tags: 0, silent: 0...3600),
    ]
    private static let vectors = Fixtures.repository.appendingPathComponent("docs/EUSPA/test_vectors")

    private static func anchors(_ tree: Int, _ pkid: Int) throws -> EuspaTrustAnchors {
        func xml(_ kind: String) throws -> Data {
            let dir = vectors.appendingPathComponent("cryptographic_material/Merkle_tree_\(tree)/\(kind)")
            let name = try XCTUnwrap(FileManager.default.contentsOfDirectory(atPath: dir.path).first { $0.hasSuffix("PKID_\(pkid).xml") })
            return try Data(contentsOf: dir.appendingPathComponent(name))
        }
        return try EuspaOsnmaXmlLoader.load(merkleTreeXml: xml("MerkleTree"), publicKeyXml: xml("PublicKey"))
    }

    private func skipWithoutVectors() throws {
        try XCTSkipUnless(FileManager.default.fileExists(atPath: Self.vectors.path), "official vectors not in docs/EUSPA/test_vectors")
    }

    /// Slow in a debug build: run this one with `swift test -c release`, or alone with `--filter`.
    func testOfficialVectors() throws {
        try skipWithoutVectors()
        for c in Self.cases { try run(c) }
    }

    /// PKID 9 (pkrev_step2, pkrev_step3, nmt_step1) is ECDSA P-521, which TRISAT does not implement: refused when loaded.
    func testP521KeyIsRefused() throws {
        try skipWithoutVectors()
        XCTAssertThrowsError(try Self.anchors(2, 9))
    }

    private func run(_ c: Case) throws {
        let dir = Self.vectors.appendingPathComponent("osnma_test_vectors/\(c.folder)")
        let file = try XCTUnwrap(FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil).first { $0.pathExtension == "csv" })
        let format = DateFormatter()
        format.locale = Locale(identifier: "en_US_POSIX")
        format.timeZone = TimeZone(identifier: "UTC")
        format.dateFormat = "dd_MMM_yyyy_'GST'_HH_mm_ss"
        // The file name gives the GST of the first page; reception is one second into each page, on a clock set to GST
        let start = try XCTUnwrap(format.date(from: file.deletingPathExtension().lastPathComponent)).addingTimeInterval(-17)
        let satellites = try String(contentsOf: file, encoding: .utf8).split(whereSeparator: \.isNewline).dropFirst().map { line in
            let f = line.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
            return (svid: Int(f[0])!, bits: try XCTUnwrap(OsnmaHex.decode(f[2])))
        }
        let verifier = OsnmaLiveVerifier()
        verifier.applyTrustAnchors(try Self.anchors(c.tree, c.pkid))
        var events: [OsnmaLiveEvent] = []
        for i in 0..<(satellites[0].bits.count / 30) {
            let at = start.addingTimeInterval(Double(2 * i))
            if i == 900, let next = c.nextPkid { verifier.applyTrustAnchors(try Self.anchors(c.tree, next), now: at) }
            for s in satellites {
                guard let page = GalileoINavBitParser.parseFull240Bit(svid: s.svid, data: Data(s.bits[(30 * i)..<(30 * i + 30)])) else { continue }
                XCTAssertTrue(page.crcValid, c.name)
                verifier.ingest(page: page, receivedAt: at)
            }
            let t = 2 * i + 2
            guard t % 30 == 0 else { continue }
            events += verifier.drainEvents()
            let count = verifier.summary(hasAnyInavMessages: true, now: at).authenticatedSvids.count
            if let silent = c.silent, silent.contains(t) {
                XCTAssertEqual(count, 0, "\(c.name) at \(t) s")
                XCTAssertTrue(verifier.currentAuthenticatedEphemerides().isEmpty, "\(c.name) at \(t) s")
            } else if c.folder.hasPrefix("eoc"), t >= 300 {
                XCTAssertGreaterThanOrEqual(count, 20, "\(c.name) at \(t) s: the chain renewal must not interrupt authentication")
            }
        }
        let s = verifier.summary(hasAnyInavMessages: true, now: start.addingTimeInterval(3600))
        XCTAssertEqual(s.failedTags, 0, c.name)
        XCTAssertEqual(events.filter { $0.kind == .teslaKeyRejected }.count, 0, c.name)
        XCTAssertEqual(s.verifiedTeslaKeys, c.keys, c.name)
        if c.tags == 0 { XCTAssertEqual(s.verifiedTags, 0, c.name) } else { XCTAssertGreaterThanOrEqual(s.verifiedTags, c.tags, c.name) }
        if let next = c.nextPkid { XCTAssertTrue(events.contains { $0.kind == .krootVerified && $0.message.contains("PKID \(next)") }, c.name) }
        print("\(c.name): \(s.verifiedTeslaKeys) keys, \(s.verifiedTags) tags, \(s.failedTags) failed")
    }
}
