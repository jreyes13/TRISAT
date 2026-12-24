import Foundation
import CryptoKit

// Live Galileo OSNMA verifier: Swift port of trisat_win/Trisat.Core/Engines/OsnmaLiveVerifier.cs
// (Galileo OSNMA SIS ICD v1.1 and Receiver Guidelines v1.3).
//
//   1. Places each E1-B page in GST from the in-band time words (WT0/WT5/WT6) and its arrival time.
//   2. Assembles 30 s subframes per satellite (15 pages: 120-bit HKROOT + 480-bit MACK) and keeps the latest
//      CRC-valid navigation words (WT1..6, WT10).
//   3. Reassembles DSM-KROOT and verifies its ECDSA P-256 signature and P_DK padding with the public key
//      loaded from the local XML files. That key is the only trust anchor.
//   4. Verifies each disclosed TESLA key against the KROOT (or the last verified key).
//   5. Verifies ADKD=0 and ADKD=4 tags of subframe S with the key disclosed in S+30, over the navigation data
//      received before S, and keeps the ephemeris an authenticated ADKD=0 tag covered.
//   6. Verifies ADKD=12 (slow MAC) tags of subframe S, over the same data as ADKD=0, with the key disclosed
//      ten subframes later (S+330). That key is still secret long after the data was broadcast, so a replay of
//      the signal delayed by up to about five minutes cannot forge these tags.
//   7. Uses subframes with missing pages (docs/OSNMA_PROFILE.md, "Incomplete subframes"): a TESLA key put together
//      with pages of several satellites counts only if it hashes to the verified chain, and a tag that does not
//      match in such a subframe is inconclusive, never an alarm.
//
// Not implemented: MACSEQ/MAC look-up table checks, CMAC-AES, DSM-PKR.
// Without a verified KROOT, tags are only checked for HMAC consistency and are never reported as authenticated.

// MARK: - Bit and hex helpers

enum OsnmaBits {
    static func get(_ data: [UInt8], _ index: Int) -> Int {
        Int((data[index >> 3] >> UInt8(7 - (index & 7))) & 1)
    }

    static func read(_ data: [UInt8], _ offset: Int, _ length: Int) -> UInt64 {
        var value: UInt64 = 0
        for i in 0..<length {
            value = (value << 1) | UInt64(get(data, offset + i))
        }
        return value
    }

    static func copy(_ src: [UInt8], _ srcOffset: Int, _ dst: inout [UInt8], _ dstOffset: Int, _ length: Int) {
        for i in 0..<length {
            let idx = dstOffset + i
            let mask = UInt8(0x80) >> UInt8(idx & 7)
            if get(src, srcOffset + i) != 0 {
                dst[idx >> 3] |= mask
            } else {
                dst[idx >> 3] &= ~mask
            }
        }
    }
}

enum OsnmaHex {
    static func decode(_ hex: String) -> [UInt8]? {
        let clean = hex.filter { !$0.isWhitespace }
        guard clean.count % 2 == 0 else { return nil }
        var out: [UInt8] = []
        out.reserveCapacity(clean.count / 2)
        var idx = clean.startIndex
        while idx < clean.endIndex {
            let next = clean.index(idx, offsetBy: 2)
            guard let byte = UInt8(clean[idx..<next], radix: 16) else { return nil }
            out.append(byte)
            idx = next
        }
        return out
    }

    static func encode<S: Sequence>(_ bytes: S) -> String where S.Element == UInt8 {
        bytes.map { String(format: "%02X", $0) }.joined()
    }
}

/// Appends bits MSB first; the output is zero-padded to a byte boundary.
struct OsnmaBitWriter {
    private(set) var bytes: [UInt8] = []
    private var bitCount = 0

    mutating func write(_ value: UInt64, _ bits: Int) {
        for i in stride(from: bits - 1, through: 0, by: -1) {
            writeBit(Int((value >> UInt64(i)) & 1))
        }
    }

    mutating func writeBits(from src: [UInt8], _ fromBit: Int, _ len: Int) {
        for i in 0..<len {
            writeBit(OsnmaBits.get(src, fromBit + i))
        }
    }

    private mutating func writeBit(_ bit: Int) {
        if (bitCount & 7) == 0 { bytes.append(0) }
        if bit != 0 { bytes[bytes.count - 1] |= UInt8(0x80) >> UInt8(bitCount & 7) }
        bitCount += 1
    }
}

// MARK: - Models

enum OsnmaNmasStatus: Int {
    case reserved = 0, test = 1, operational = 2, dontUse = 3

    var label: String {
        switch self {
        case .reserved: return "RESERVED"
        case .test: return "TEST"
        case .operational: return "OPERATIONAL"
        case .dontUse: return "DONT_USE"
        }
    }
}

/// 8-bit NMA header (first byte of every HKROOT message).
struct OsnmaNmaHeader: Equatable {
    let rawByte: UInt8
    let nmas: OsnmaNmasStatus
    let chainId: Int
    let cpks: Int

    init(rawByte: UInt8) {
        self.rawByte = rawByte
        self.nmas = OsnmaNmasStatus(rawValue: Int((rawByte >> 6) & 0x03)) ?? .reserved
        self.chainId = Int((rawByte >> 4) & 0x03)
        self.cpks = Int((rawByte >> 1) & 0x07)
    }

    var summary: String { "\(nmas.label) (CID=\(chainId), CPKS=\(cpks))" }
}

enum OsnmaLiveEventKind: String {
    /// `osnmaDontUse`: NMA status "Don't use", everything authenticated until now stopped counting.
    case krootVerified, krootRejected, osnmaDontUse, teslaKeyVerified, teslaKeyRejected
    case tagAuthenticated, tagFailed, tagInconclusive, tagDummy
    case tagConsistentUnauthenticated, tagInconsistentUnauthenticated
    case ephemerisAuthenticated
}

struct OsnmaLiveEvent: Identifiable {
    let id = UUID()
    let date: Date
    let kind: OsnmaLiveEventKind
    let message: String
}

struct OsnmaLiveSummary {
    var status: OsnmaAuthStatus = .notAvailable
    var detailText: String = "Awaiting Galileo I/NAV telemetry."
    var hasTrustedPublicKey = false
    var hasVerifiedKroot = false
    var nmaHeader: OsnmaNmaHeader? = nil
    var assembledSubframes = 0
    var verifiedTeslaKeys = 0
    var rejectedTeslaKeys = 0
    var verifiedTags = 0
    /// ADKD=12 (slow MAC) tags verified with the verified TESLA chain.
    var verifiedSlowMacTags = 0
    /// Satellites with an ADKD=12 tag verified in the last 10 minutes.
    var slowMacSvids: [Int] = []
    var failedTags = 0
    var inconclusiveTags = 0
    var consistentUnauthenticatedTags = 0
    var inconsistentUnauthenticatedTags = 0
    var activeOsnmaSatellites = 0
    var authenticatedSvids: [Int] = []
    /// Satellites whose OSNMA field arrived in the last 30 s (`OsnmaLiveVerifier.signalTimeout`).
    var receivingSvids: [Int] = []
    /// Satellites whose OSNMA-authenticated ephemeris is still valid (healthy, within 4 h of toe), so the authenticated
    /// position may use them even when their last verified tag is older than the 5 minutes of `authenticatedSvids`.
    var ephemerisSvids: [Int] = []
    /// Satellites whose navigation data the authenticated position may use: lights, locks and counts use this set.
    var usableSvids: [Int] { Array(Set(authenticatedSvids + ephemerisSvids)).sorted() }
    /// Share of the DSM-KROOT bytes received so far (100 once verified), for the start lights.
    var krootPercent = 0
}

// MARK: - Verifier

final class OsnmaLiveVerifier {
    static let subframeSeconds: Int64 = 30
    private static let mackBits = 480
    private static let pagesPerSubframe = 15
    private static let mackPageBits = 32
    /// An incomplete subframe is used this long after its end, so its last pages can still arrive.
    private static let incompleteSettleSeconds: Int64 = 4
    /// Page slots of the E1-B words in the 30 s subframe (Galileo OS SIS ICD, nominal I/NAV layout). WT0, WT5 and WT6
    /// carry their own time.
    private static let nominalSlots: [Int: [Int]] = [
        1: [10], 2: [0], 3: [11], 4: [1], 7: [3], 8: [4], 9: [3], 10: [4], 16: [7, 14], 17: [5], 18: [5], 19: [6], 20: [6],
    ]
    private static let authenticationValidity: TimeInterval = 300
    /// A satellite counts as receiving OSNMA while its last OSNMA field is newer than this.
    static let signalTimeout: TimeInterval = 30
    /// ADKD=12 tags of subframe S use the TESLA key disclosed in S + 330 s (ten subframes after ADKD=0).
    static let slowMacKeyDelaySeconds: Int64 = 11 * subframeSeconds
    private static let slowMacValidity: TimeInterval = 600
    private static let navWordHistorySeconds: Int64 = 15 * 60
    /// OSNMA loose time synchronisation: the subframe must end within this of the independent clock.
    static let maxTeslaSyncOffsetSeconds: Double = 30
    private static let maxQueuedEvents = 10_000

    /// Device clock correction (seconds) from an independent source; 0 trusts the device clock.
    var networkClockOffsetSeconds: TimeInterval = 0

    // Trust anchors (local XML only)
    private(set) var merkleRootHex: String?
    private(set) var publicKeyId: Int?
    private(set) var publicKeyCompressedHex: String?

    // Verified TESLA chain parameters
    private var hasVerifiedKroot = false
    private var kroot: [UInt8] = []
    private var alpha: [UInt8] = []
    private var wnKroot = 0
    private var tow0Kroot = 0
    private var keySizeBits = 128
    private var tagSizeBits = 40
    private var macFunction = 0
    private var dsmKrootHex: String?
    /// Verified DSM-KROOT of the next chain, not in force yet (chain renewal).
    private var nextDsmKroot: [UInt8]?
    private var latestSubframeStart: Int64?
    private var lastSettledHeader: UInt8?
    private var latestNmaHeader: OsnmaNmaHeader?
    private var lastVerifiedKeyStart: Int64?
    private var lastVerifiedKey: [UInt8]?
    /// Last key put together from several satellites that did not verify, not to hash it again with every page.
    private var lastUnusableKey: [UInt8]?
    private var latestPageStart: Int64?

    // Broadcast (unverified) DSM-KROOT parameters for the consistency check only
    private var bcastKeySizeBits = 128
    private var bcastTagSizeBits = 40
    private var bcastMacFunction = 0

    private var arrivalToGstOffsetSeconds: Double?

    private struct SubframeKey: Hashable { let svid: Int; let start: Int64 }
    private struct NavKey: Hashable { let svid: Int; let wordType: Int }

    private final class SubframeBuffer {
        let svid: Int
        let start: Int64
        var pages: [ParsedGalileoINavPage?] = Array(repeating: nil, count: 15)
        var processed = false
        /// Its tags were taken although pages are missing.
        var incompleteProcessed = false
        private var inTime = [Bool](repeating: false, count: 15)
        /// Its DSM-KROOT bytes were taken (when it completed, or once the satellite moved on to a later subframe).
        var dsmCollected = false
        /// Page slots that received two different pages, the later one without a time word: one of them was
        /// delivered late and placed by its arrival time, so the slot's content is uncertain.
        private(set) var conflicted = Set<Int>()
        private(set) var receivedCount = 0
        init(svid: Int, start: Int64) { self.svid = svid; self.start = start }
        var isComplete: Bool { receivedCount == 15 }
        /// `placedByTimeWord`: the page's own GST gave its position, so it is certainly in the right slot.
        func set(_ index: Int, _ page: ParsedGalileoINavPage, placedByTimeWord: Bool, inTime timely: Bool) {
            if let old = pages[index] {
                if placedByTimeWord { conflicted.remove(index) } else if old != page { conflicted.insert(index) }
            } else {
                receivedCount += 1
            }
            pages[index] = page
            inTime[index] = timely
        }
        /// The 5 OSNMA bytes of a slot whose content is certain, or nil.
        func osnma(_ index: Int) -> [UInt8]? {
            guard !conflicted.contains(index), let hex = pages[index]?.osnma40Hex,
                  let bytes = OsnmaHex.decode(hex), bytes.count == 5 else { return nil }
            return bytes
        }
        /// The 32 MACK bits of a slot that is certain and arrived in time, or nil.
        func timelyMack(_ index: Int) -> [UInt8]? { inTime[index] ? osnma(index).map { Array($0[1...]) } : nil }
    }

    private struct MackTag { let index: Int; let tag: UInt64; let prnD: Int; let adkd: Int; let cop: Int }

    /// The bytes of one DSM-KROOT received so far (up to 16 blocks of 13 bytes), from any satellite and subframe.
    private struct DsmBytes {
        private(set) var data = [UInt8](repeating: 0, count: 16 * 13)
        private var have = [Bool](repeating: false, count: 16 * 13)

        /// Stores one byte; a different value replaces only that byte. A page delivered late (USB bursts) can be
        /// placed in the wrong page slot, so dropping every byte on a mismatch would lose minutes of reception;
        /// the wrong byte is corrected when the page is broadcast again, and a new DSM-KROOT replaces its bytes the
        /// same way. Only a DSM-KROOT whose ECDSA signature verifies is ever used.
        mutating func put(_ index: Int, _ value: UInt8) -> Bool {
            if have[index] && data[index] == value { return false }
            data[index] = value
            have[index] = true
            return true
        }

        func has(_ range: Range<Int>) -> Bool { have[range].allSatisfy { $0 } }

        func count(_ range: Range<Int>) -> Int { have[range].filter { $0 }.count }
    }

    private final class PendingTags {
        let prnA: Int
        let subframeStart: Int64
        let nmas: Int
        /// Nil when its pages did not arrive.
        let tag0: UInt64?
        let cop0: Int
        let tags: [MackTag]
        let timeOk: Bool
        /// Some of its pages are missing: a mismatch is not evidence of tampering.
        let incomplete: Bool
        /// CTR of the tags already verified.
        var authenticatedTags = Set<Int>()
        var authenticationDone = false
        var consistencyDone = false
        var slowAuthenticationDone = false
        var slowConsistencyDone = false
        init(prnA: Int, subframeStart: Int64, nmas: Int, tag0: UInt64?, cop0: Int, tags: [MackTag], timeOk: Bool,
             incomplete: Bool = false) {
            self.prnA = prnA; self.subframeStart = subframeStart; self.nmas = nmas
            self.tag0 = tag0; self.cop0 = cop0; self.tags = tags; self.timeOk = timeOk
            self.incomplete = incomplete
        }
    }

    private final class Tracker {
        let svid: Int
        var hasOsnmaSignal = false
        var lastOsnma: Date?
        var authenticatedTags = 0
        var failedTags = 0
        var lastAuthenticated: Date?
        var lastSlowMac: Date?
        init(svid: Int) { self.svid = svid }
    }

    private var subframes: [SubframeKey: SubframeBuffer] = [:]
    private var dsmKroots: [Int: DsmBytes] = [:]
    private var navWords: [NavKey: [(start: Int64, data: [UInt8])]] = [:]
    private var disclosedKeys: [Int64: [[UInt8]]] = [:]
    private var verifiedKeys: [Int64: [UInt8]] = [:]
    private var pendingTags: [Int64: [PendingTags]] = [:]
    private var satellites: [Int: Tracker] = [:]
    private var authenticatedEphemerides: [Int: AuthenticatedEphemeris] = [:]
    private var events: [OsnmaLiveEvent] = []
    private var lastRejectedDsmKrootHex: String?

    private var assembledSubframes = 0
    private var verifiedTeslaKeys = 0
    private var rejectedTeslaKeys = 0
    private var verifiedTags = 0
    private var verifiedSlowMacTags = 0
    private var failedTags = 0
    private var inconclusiveTags = 0
    private var consistentUnauthenticatedTags = 0
    private var inconsistentUnauthenticatedTags = 0

    // MARK: Trust anchors

    /// Arms verification with the public key (and Merkle root) read from the local XML files.
    func applyTrustAnchors(_ anchors: EuspaTrustAnchors, now: Date = Date()) {
        merkleRootHex = anchors.merkleRootHex
        publicKeyId = anchors.publicKeyId
        publicKeyCompressedHex = anchors.publicKeyCompressedHex.uppercased()
        // Over-the-air DSM-KROOT blocks may already be complete
        for dsmId in dsmKroots.keys.sorted() {
            tryActivateDsmKroot(dsmId, now)
        }
    }

    var hasTrustedPublicKey: Bool { publicKeyCompressedHex != nil }

    // MARK: Events and results

    /// Returns and clears the verification events recorded since the last call.
    func drainEvents() -> [OsnmaLiveEvent] {
        let drained = events
        events.removeAll()
        return drained
    }

    func currentAuthenticatedEphemerides() -> [Int: AuthenticatedEphemeris] {
        authenticatedEphemerides
    }

    func reset() {
        subframes.removeAll()
        dsmKroots.removeAll()
        navWords.removeAll()
        disclosedKeys.removeAll()
        verifiedKeys.removeAll()
        pendingTags.removeAll()
        satellites.removeAll()
        authenticatedEphemerides.removeAll()
        events.removeAll()
        assembledSubframes = 0
        verifiedTeslaKeys = 0
        rejectedTeslaKeys = 0
        verifiedTags = 0
        verifiedSlowMacTags = 0
        failedTags = 0
        inconclusiveTags = 0
        consistentUnauthenticatedTags = 0
        inconsistentUnauthenticatedTags = 0
        lastVerifiedKeyStart = nil
        lastVerifiedKey = nil
        lastUnusableKey = nil
        latestPageStart = nil
        arrivalToGstOffsetSeconds = nil
        nextDsmKroot = nil
        latestSubframeStart = nil
        lastSettledHeader = nil
    }

    /// A satellite counts as authenticated while it has an ADKD=0 tag verified in the last 5 minutes.
    func summary(hasAnyInavMessages: Bool, now: Date = Date()) -> OsnmaLiveSummary {
        var s = OsnmaLiveSummary()
        let authSvids = satellites.values
            .filter { $0.authenticatedTags > 0 && ($0.lastAuthenticated.map { now.timeIntervalSince($0) <= Self.authenticationValidity } ?? false) }
            .map { $0.svid }
            .sorted()
        let active = satellites.values.filter { $0.hasOsnmaSignal }.count

        s.hasTrustedPublicKey = publicKeyCompressedHex != nil
        s.hasVerifiedKroot = hasVerifiedKroot
        s.nmaHeader = latestNmaHeader
        s.assembledSubframes = assembledSubframes
        s.verifiedTeslaKeys = verifiedTeslaKeys
        s.rejectedTeslaKeys = rejectedTeslaKeys
        s.verifiedTags = verifiedTags
        s.verifiedSlowMacTags = verifiedSlowMacTags
        s.slowMacSvids = satellites.values
            .filter { $0.lastSlowMac.map { now.timeIntervalSince($0) <= Self.slowMacValidity } ?? false }
            .map { $0.svid }
            .sorted()
        s.failedTags = failedTags
        s.inconclusiveTags = inconclusiveTags
        s.consistentUnauthenticatedTags = consistentUnauthenticatedTags
        s.inconsistentUnauthenticatedTags = inconsistentUnauthenticatedTags
        s.activeOsnmaSatellites = active
        s.authenticatedSvids = authSvids
        s.receivingSvids = satellites.values
            .filter { $0.hasOsnmaSignal && ($0.lastOsnma.map { now.timeIntervalSince($0) <= Self.signalTimeout } ?? false) }
            .map { $0.svid }
            .sorted()
        let tow = Double(GstTime.fromUtc(now).towSeconds)
        s.ephemerisSvids = authenticatedEphemerides
            .filter { $0.value.ephemeris.isHealthy &&
                abs(GalileoPvtSolver.wrapWeek(tow - $0.value.ephemeris.toe)) <= GalileoPvtSolver.maxEphemerisAgeSeconds }
            .map { $0.key }
            .sorted()
        s.krootPercent = hasVerifiedKroot ? 100 : (dsmKroots.values.map { krootPercent($0) }.max() ?? 0)

        if failedTags > 0 {
            s.status = .tamperDetected
            s.detailText = "OSNMA integrity alert: \(failedTags) tag failure(s) across \(active) Galileo SV(s)."
        } else if verifiedTags > 0 && !authSvids.isEmpty {
            s.status = .authenticated
            let list = authSvids.map { String(format: "E%02d", $0) }.joined(separator: ",")
            s.detailText = "Live OSNMA authenticated (ECDSA P-256 + TESLA, local public key): \(verifiedTags) tag(s) and \(verifiedTeslaKeys) TESLA key(s) verified · authenticated SVs \(list)."
        } else if hasAnyInavMessages || active > 0 {
            s.status = .unverified
            let anchor: String
            if hasVerifiedKroot {
                anchor = "KROOT verified · \(verifiedTeslaKeys) TESLA key(s) verified · awaiting tags with complete navigation data"
            } else if publicKeyCompressedHex != nil {
                anchor = "Public key loaded · assembling DSM-KROOT"
            } else {
                anchor = "Load the public key files in Settings for live authentication"
            }
            let total = consistentUnauthenticatedTags + inconsistentUnauthenticatedTags
            let consistency = total > 0
                ? " · \(consistentUnauthenticatedTags)/\(total) tag(s) HMAC-consistent with broadcast keys (not authenticated)"
                : ""
            s.detailText = "Galileo I/NAV received (\(active) SV(s) with OSNMA bits, \(assembledSubframes) subframe(s) assembled). \(anchor)\(consistency)."
        } else {
            s.status = .notAvailable
            s.detailText = "Awaiting Galileo I/NAV telemetry from USB, Bluetooth or UDP."
        }
        return s
    }

    private func krootPercent(_ dsm: DsmBytes) -> Int {
        guard dsm.has(0..<1) else { return 0 } // The first byte gives the length
        let size = Self.decodeNbDk(Int((dsm.data[0] >> 4) & 0x0F)) * 13
        return size == 0 ? 0 : dsm.count(0..<min(size, dsm.data.count)) * 100 / size
    }

    // MARK: Page ingestion

    /// Ingests a decoded Galileo E1-B nominal page received at `receivedAt`. Returns the GST page start used, or nil
    /// while no time word has been seen yet.
    @discardableResult
    func ingest(page: ParsedGalileoINavPage, receivedAt: Date = Date()) -> Int64? {
        guard (1...36).contains(page.svid) else { return nil }
        guard let pageStart = resolvePageStart(page, receivedAt) else { return nil }

        let tracker = trackerFor(page.svid)
        guard page.crcValid else { return pageStart }

        storeNavWord(page.svid, page.wordType, page.data128, pageStart)
        guard page.hasNonZeroOsnma else { return pageStart }
        tracker.hasOsnmaSignal = true
        tracker.lastOsnma = receivedAt

        let sfStart = pageStart - Self.mod(pageStart, Self.subframeSeconds)
        let pageIdx = Int(Self.mod(pageStart, Self.subframeSeconds) / 2)
        // A page delivered late could fill the slot of a lost one, and its OSNMA bits would then look like tampering
        let placedByTimeWord = page.decodedGst != nil || page.decodedTowOnly != nil
        if !placedByTimeWord, let slots = Self.nominalSlots[page.wordType], !slots.contains(pageIdx) { return pageStart }

        let key = SubframeKey(svid: page.svid, start: sfStart)
        let buf: SubframeBuffer
        if let existing = subframes[key] {
            buf = existing
        } else {
            buf = SubframeBuffer(svid: page.svid, start: sfStart)
            subframes[key] = buf
        }
        // The time rule of a whole subframe for one page: never looser, since the page ends before its subframe does
        buf.set(pageIdx, page, placedByTimeWord: placedByTimeWord, inTime: isSubframeTimeAcceptable(pageStart + 2, receivedAt))
        if pageIdx == 0, let osnma = OsnmaHex.decode(page.osnma40Hex), osnma.count == 5 {
            latestNmaHeader = OsnmaNmaHeader(rawByte: osnma[0])
        }
        if latestSubframeStart.map({ sfStart > $0 }) ?? true {
            latestSubframeStart = sfStart
            if let next = nextDsmKroot, sfStart > Self.dsmKrootGst(next) { activateDsmKroot(next, receivedAt) }
        }
        // DSM-KROOT bytes are taken from settled subframes only: a late page can still correct its slot until then
        if buf.isComplete && !buf.dsmCollected {
            buf.dsmCollected = true
            collectDsmKrootBytes(buf, receivedAt)
        }
        for (k, older) in subframes where k.svid == page.svid && k.start < sfStart && !older.dsmCollected {
            older.dsmCollected = true
            collectDsmKrootBytes(older, receivedAt)
        }

        if buf.isComplete && !buf.processed {
            buf.processed = true
            assembledSubframes += 1
            processCompletedSubframe(buf, receivedAt)
        }
        if latestPageStart.map({ pageStart > $0 }) ?? true {
            latestPageStart = pageStart
            let settled = pageStart - Self.subframeSeconds - Self.incompleteSettleSeconds
            for other in subframes.values.filter({ $0.start <= settled && !$0.incompleteProcessed && !$0.isComplete })
                .sorted(by: { ($0.start, $0.svid) < ($1.start, $1.svid) }) {
                other.incompleteProcessed = true
                processIncompleteSubframe(other, receivedAt)
            }
        }
        if !buf.processed { tryAssembledKey(sfStart, newPage: pageIdx, receivedAt) }
        prune(sfStart)
        return pageStart
    }

    private func resolvePageStart(_ page: ParsedGalileoINavPage, _ receivedAt: Date) -> Int64? {
        let receivedSec = receivedAt.timeIntervalSince1970
        var fromWord: Int64? = nil
        if page.crcValid {
            if let gst = page.decodedGst {
                fromWord = Self.timeWordToPageStart(gst.totalSeconds)
            } else if let towOnly = page.decodedTowOnly, let offset = arrivalToGstOffsetSeconds {
                // WT6 carries TOW only: take the week from the current estimate (nearest candidate)
                let estimate = receivedSec + offset
                let week = Int64(floor(estimate / Double(GstTime.secondsPerWeek)))
                var best = Int64.max
                for w in (week - 1)...(week + 1) {
                    let candidate = Self.timeWordToPageStart(w * Int64(GstTime.secondsPerWeek) + Int64(towOnly))
                    if abs(Double(candidate) - estimate) < abs(Double(best) - estimate) {
                        best = candidate
                    }
                }
                fromWord = best
            }
        }
        if let start = fromWord {
            arrivalToGstOffsetSeconds = Double(start) - receivedSec
            return start
        }
        guard let offset = arrivalToGstOffsetSeconds else { return nil }
        return Int64(((receivedSec + offset) / 2.0).rounded(.toNearestOrAwayFromZero)) * 2
    }

    /// The TOW in WT0/WT5/WT6 is the GST at the page start + 1 s (odd on live signals).
    private static func timeWordToPageStart(_ t: Int64) -> Int64 {
        mod(t, 2) == 1 ? t - 1 : t
    }

    private func storeNavWord(_ svid: Int, _ wordType: Int, _ data128: [UInt8], _ pageStart: Int64) {
        guard (1...6).contains(wordType) || wordType == 10 else { return }
        let key = NavKey(svid: svid, wordType: wordType)
        var list = navWords[key] ?? []
        if let last = list.last, last.start == pageStart {
            list[list.count - 1] = (pageStart, data128)
        } else {
            list.append((pageStart, data128))
        }
        // ADKD=12 tags need the words of ten subframes ago
        while list.count > 40 || (list.first.map { $0.start < pageStart - Self.navWordHistorySeconds } ?? false) { list.removeFirst() }
        navWords[key] = list
    }

    private func latestNavWord(before cutoff: Int64, svid: Int, wordType: Int) -> (start: Int64, data: [UInt8])? {
        guard let list = navWords[NavKey(svid: svid, wordType: wordType)] else { return nil }
        return list.last(where: { $0.start < cutoff })
    }

    /// Navigation data bits covered by an ADKD=0 or ADKD=4 tag.
    private static func navDataBits(adkd: Int) -> Int { adkd == 4 ? 141 : 549 }

    /// ADKD=0: WT1[6..125] WT2[6..125] WT3[6..127] WT4[6..125] WT5[6..72]; ADKD=4: WT6[6..104] WT10[86..127].
    /// `fresh` is false when a word is older than the preceding subframe(s).
    private func appendNavData(_ w: inout OsnmaBitWriter, prnD: Int, adkd: Int, sfStart: Int64) -> (ok: Bool, fresh: Bool) {
        let segments: [(wt: Int, from: Int, len: Int, maxAge: Int64)]
        switch adkd {
        case 0, 12: segments = [(1, 6, 120, 30), (2, 6, 120, 30), (3, 6, 122, 30), (4, 6, 120, 30), (5, 6, 67, 30)]
        case 4: segments = [(6, 6, 99, 30), (10, 86, 42, 60)]
        default: return (false, false)
        }
        var fresh = true
        for seg in segments {
            guard let word = latestNavWord(before: sfStart, svid: prnD, wordType: seg.wt) else { return (false, fresh) }
            if word.start < sfStart - seg.maxAge { fresh = false }
            w.writeBits(from: word.data, seg.from, seg.len)
        }
        return (true, fresh)
    }

    // MARK: Subframe processing

    /// HKROOT is one byte per page: NMA header, DSM_ID | BID, then 13 bytes of the DSM block. Once a subframe is settled,
    /// any CRC-valid page in it whose subframe also has the DSM_ID | BID page gives its byte, so the DSM-KROOT does not
    /// need complete subframes. Slots that received two different pages are skipped. The ECDSA signature still decides.
    private func collectDsmKrootBytes(_ sf: SubframeBuffer, _ now: Date) {
        func hkrootByte(_ i: Int) -> UInt8? {
            guard !sf.conflicted.contains(i), let p = sf.pages[i], let osnma = OsnmaHex.decode(p.osnma40Hex),
                  osnma.count == 5 else { return nil }
            return osnma[0]
        }
        // Phones lose pages, so complete subframes can be rare: the same "Don't use" header in two settled subframes in a
        // row (any satellites) is enough. One alone could be a late page placed in the wrong slot.
        if let header = hkrootByte(0) {
            if OsnmaNmaHeader(rawByte: header).nmas == .dontUse && header == lastSettledHeader { discardAuthentication(now) }
            lastSettledHeader = header
        }
        guard let ids = hkrootByte(1) else { return }
        let dsmId = Int(ids >> 4)
        guard dsmId <= 11 else { return } // DSM_ID 0..11 carry DSM-KROOT, 12..15 DSM-PKR
        let blockStart = Int(ids & 0x0F) * 13
        var dsm = dsmKroots[dsmId] ?? DsmBytes()
        var changed = false
        for i in 2...14 {
            if let byte = hkrootByte(i), dsm.put(blockStart + i - 2, byte) { changed = true }
        }
        guard changed else { return }
        dsmKroots[dsmId] = dsm
        if dsm.has(0..<3) { readBroadcastKrootParameters(dsm.data) }
        tryActivateDsmKroot(dsmId, now)
    }

    private func processCompletedSubframe(_ sf: SubframeBuffer, _ now: Date) {
        var hkroot = [UInt8](repeating: 0, count: 15)
        var mack = [UInt8](repeating: 0, count: 60)
        for i in 0..<15 {
            guard let p = sf.pages[i], let osnma = OsnmaHex.decode(p.osnma40Hex), osnma.count == 5 else { return }
            hkroot[i] = osnma[0]
            for j in 0..<4 { mack[i * 4 + j] = osnma[1 + j] }
        }

        let nmaHeader = OsnmaNmaHeader(rawByte: hkroot[0])
        latestNmaHeader = nmaHeader

        // NMAS "don't use" or reserved: the MACK must not be used. "Don't use" is acted on before a signature confirms
        // it: after a key revocation the confirmation needs a key this receiver may not have, and believing it can only
        // take trust away.
        if nmaHeader.nmas == .dontUse { discardAuthentication(now) }
        if nmaHeader.nmas == .dontUse || nmaHeader.nmas == .reserved { return }

        guard let layout = mackLayout else { return }
        var disclosed = [UInt8](repeating: 0, count: layout.lk / 8)
        OsnmaBits.copy(mack, layout.nt * (layout.lt + 16), &disclosed, 0, layout.lk)
        if disclosed.allSatisfy({ $0 == 0 }) { return }
        let parsed = Self.parseMack(mack, layout.nt, layout.lt) { _ in true }

        let s = sf.start
        var keys = disclosedKeys[s] ?? []
        if !keys.contains(disclosed) { keys.append(disclosed) }
        disclosedKeys[s] = keys

        // Loose time synchronisation (OSNMA SIS ICD v1.1 Section 6.6)
        let timeOk = isSubframeTimeAcceptable(s + Self.subframeSeconds, now)
        if hasVerifiedKroot && timeOk && verifiedKeys[s] == nil {
            _ = tryVerifyDisclosedKey(s, disclosed, now)
        }

        let entry = PendingTags(prnA: sf.svid, subframeStart: s, nmas: nmaHeader.nmas.rawValue,
                                tag0: parsed.tag0, cop0: parsed.cop0, tags: parsed.tags, timeOk: timeOk)
        var list = pendingTags[s] ?? []
        // A late page can complete a subframe already used as incomplete: its verified tags are not counted twice
        if let i = list.firstIndex(where: { $0.prnA == sf.svid }) { entry.authenticatedTags = list.remove(at: i).authenticatedTags }
        list.append(entry)
        pendingTags[s] = list
        processPendingTagsAround(s, now)
    }

    /// Tags that wait for the key disclosed in `s` (ADKD 0/4 and ADKD 12), and those sent in it.
    private func processPendingTagsAround(_ s: Int64, _ now: Date) {
        processPendingTags(s - Self.subframeSeconds, now)
        processPendingTags(s, now)
        processPendingTags(s - Self.slowMacKeyDelaySeconds, now)
    }

    private func isSubframeTimeAcceptable(_ subframeEndGst: Int64, _ now: Date) -> Bool {
        let networkGst = GstTime.fromUtc(now.addingTimeInterval(networkClockOffsetSeconds)).totalSeconds
        return abs(Double(subframeEndGst - networkGst)) <= Self.maxTeslaSyncOffsetSeconds
    }

    private func readBroadcastKrootParameters(_ block0: [UInt8]) {
        bcastMacFunction = Int(block0[1] & 0x03)
        let ks = Self.decodeKeySizeBits(Int((block0[2] >> 4) & 0x0F))
        let ts = Self.decodeTagSizeBits(Int(block0[2] & 0x0F))
        if ks > 0 { bcastKeySizeBits = ks }
        if ts > 0 { bcastTagSizeBits = ts }
    }

    private func tryActivateDsmKroot(_ dsmId: Int, _ now: Date) {
        guard publicKeyCompressedHex != nil, let received = dsmKroots[dsmId], received.has(0..<1) else { return }
        let expected = Self.decodeNbDk(Int((received.data[0] >> 4) & 0x0F))
        guard expected > 0, received.has(0..<(expected * 13)) else { return }
        let assembled = Array(received.data.prefix(expected * 13))
        if hasVerifiedKroot && OsnmaHex.encode(assembled) == dsmKrootHex || assembled == nextDsmKroot { return }
        _ = tryVerifyAndActivateDsmKroot(assembled, now)
    }

    /// Number of tags, tag bits and key bits: from the verified KROOT, or from the broadcast one before that.
    private var mackLayout: (nt: Int, lt: Int, lk: Int)? {
        let lt = hasVerifiedKroot ? tagSizeBits : bcastTagSizeBits
        let lk = hasVerifiedKroot ? keySizeBits : bcastKeySizeBits
        guard lt > 0, lt <= 64, lk > 0, lk % 8 == 0 else { return nil }
        let nt = (Self.mackBits - lk) / (lt + 16)
        return nt >= 1 && nt * (lt + 16) + lk <= Self.mackBits ? (nt, lt, lk) : nil
    }

    /// MACK = Tag0 (lt) | MACSEQ (12) | COP (4) | (nt-1) x [Tag (lt) | PRN_D (8) | ADKD (4) | COP (4)] | Key (lk) | pad.
    /// `has` says whether the pages of the tag with that index arrived.
    private static func parseMack(_ mack: [UInt8], _ nt: Int, _ lt: Int, has: (Int) -> Bool) -> (tag0: UInt64?, cop0: Int, tags: [MackTag]) {
        let tags = (0..<nt).dropFirst().filter(has).map { i -> MackTag in
            let info = Int(OsnmaBits.read(mack, i * (lt + 16) + lt, 16))
            return MackTag(index: i, tag: OsnmaBits.read(mack, i * (lt + 16), lt), prnD: (info >> 8) & 0xFF,
                           adkd: (info >> 4) & 0x0F, cop: info & 0x0F)
        }
        return (has(0) ? OsnmaBits.read(mack, 0, lt) : nil, Int(OsnmaBits.read(mack, lt + 12, 4)), tags)
    }

    // MARK: Subframes with missing pages

    /// The different NMA statuses received in a subframe, from any satellite.
    private func statuses(in sfStart: Int64) -> Set<OsnmaNmasStatus> {
        Set(subframes.values.filter { $0.start == sfStart }.compactMap { $0.osnma(0).map { OsnmaNmaHeader(rawByte: $0[0]).nmas } })
    }

    private static func allowMack(_ statuses: Set<OsnmaNmasStatus>) -> Bool {
        !statuses.isEmpty && !statuses.contains(.dontUse) && !statuses.contains(.reserved)
    }

    /// Every satellite discloses the same key in a subframe, so its pieces can come from different ones (the most
    /// repeated value of each page). Used only if it hashes to the verified chain; otherwise nothing is reported, since
    /// a piece in the wrong slot gives a wrong key without any tampering.
    /// `newPage`: page slot that has just arrived; nothing to do if it carries no part of the key.
    private func tryAssembledKey(_ sfStart: Int64, newPage: Int?, _ now: Date) {
        guard hasVerifiedKroot, verifiedKeys[sfStart] == nil, let layout = mackLayout else { return }
        let keyFrom = layout.nt * (layout.lt + 16)
        let keyPages = (keyFrom / Self.mackPageBits)...((keyFrom + layout.lk - 1) / Self.mackPageBits)
        if let newPage, !keyPages.contains(newPage) { return }
        // The OSNMA status must be known, from this subframe or the one before, and allow using the MACK
        var status = statuses(in: sfStart)
        if status.isEmpty { status = statuses(in: sfStart - Self.subframeSeconds) }
        guard Self.allowMack(status) else { return }

        let sources = subframes.values.filter { $0.start == sfStart }
        var w = OsnmaBitWriter()
        for i in keyPages {
            // Only the key bits are compared: the rest of the first and last page is different on each satellite
            let from = max(keyFrom - i * Self.mackPageBits, 0)
            let length = min(keyFrom + layout.lk - i * Self.mackPageBits, Self.mackPageBits) - from
            var pieces: [UInt64: Int] = [:]
            for mack in sources.compactMap({ $0.timelyMack(i) }) { pieces[OsnmaBits.read(mack, from, length), default: 0] += 1 }
            guard let piece = pieces.max(by: { $0.value < $1.value })?.key else { return }
            w.write(piece, length)
        }
        if w.bytes == lastUnusableKey { return }
        if tryVerifyDisclosedKey(sfStart, w.bytes, now, assembled: true) {
            processPendingTagsAround(sfStart, now)
        } else {
            lastUnusableKey = w.bytes
        }
    }

    /// Queues the tags of a subframe with missing pages: those whose own pages arrived in time.
    private func processIncompleteSubframe(_ sf: SubframeBuffer, _ now: Date) {
        let status = sf.osnma(0).map { [OsnmaNmaHeader(rawByte: $0[0]).nmas] } ?? statuses(in: sf.start)
        guard status.count == 1, let nmas = status.first, Self.allowMack(status), let layout = mackLayout else { return }
        let pages = (0..<Self.pagesPerSubframe).map { sf.timelyMack($0) }
        let mack = pages.flatMap { $0 ?? [0, 0, 0, 0] }
        let parsed = Self.parseMack(mack, layout.nt, layout.lt) { tag in
            let first = tag * (layout.lt + 16)
            return (first / Self.mackPageBits...(first + layout.lt + 15) / Self.mackPageBits).allSatisfy { pages[$0] != nil }
        }
        if parsed.tag0 == nil && parsed.tags.isEmpty { return }
        pendingTags[sf.start, default: []].append(PendingTags(
            prnA: sf.svid, subframeStart: sf.start, nmas: nmas.rawValue, tag0: parsed.tag0, cop0: parsed.cop0,
            tags: parsed.tags, timeOk: true, incomplete: true))
        processPendingTags(sf.start, now)
    }

    // MARK: TESLA chain

    /// One TESLA step: K_{t-30} = trunc(SHA256(K_t || GST(t-30) || alpha)).
    static func teslaStep(_ key: [UInt8], gstTotal: Int64, alpha: [UInt8], keyBytes: Int) -> [UInt8] {
        let g = GstTime.fromTotalSeconds(gstTotal)
        let v: UInt32 = (UInt32(g.weekNumber & 0xFFF) << 20) | UInt32(g.towSeconds & 0xFFFFF)
        var input = key
        input.append(contentsOf: [UInt8(v >> 24), UInt8((v >> 16) & 0xFF), UInt8((v >> 8) & 0xFF), UInt8(v & 0xFF)])
        input.append(contentsOf: alpha)
        return Array(Array(SHA256.hash(data: input)).prefix(keyBytes))
    }

    /// `assembled`: put together from several satellites, so a mismatch is not evidence against the signal.
    private func tryVerifyDisclosedKey(_ keyStart: Int64, _ key: [UInt8], _ now: Date, assembled: Bool = false) -> Bool {
        guard hasVerifiedKroot, !kroot.isEmpty, !alpha.isEmpty else { return false }
        let keyBytes = keySizeBits / 8
        var ok = false
        if let lastStart = lastVerifiedKeyStart, let lastKey = lastVerifiedKey, keyStart >= lastStart,
           (keyStart - lastStart) / Self.subframeSeconds <= 240 {
            var cur = key
            var t = keyStart
            while t > lastStart {
                cur = Self.teslaStep(cur, gstTotal: t - Self.subframeSeconds, alpha: alpha, keyBytes: keyBytes)
                t -= Self.subframeSeconds
            }
            ok = cur == lastKey
        } else {
            // Hash down to the KROOT, which is the key of the subframe before WN_K/TOWH_K
            let krootGst = Int64(wnKroot) * Int64(GstTime.secondsPerWeek) + Int64(tow0Kroot) - Self.subframeSeconds
            let steps = (keyStart - krootGst) / Self.subframeSeconds
            if steps >= 0 && steps <= 5000 {
                var cur = key
                var t = keyStart
                for _ in 0..<steps {
                    cur = Self.teslaStep(cur, gstTotal: t - Self.subframeSeconds, alpha: alpha, keyBytes: keyBytes)
                    t -= Self.subframeSeconds
                }
                ok = cur == kroot
            }
        }

        if !ok && assembled { return false }
        let keyHex = OsnmaHex.encode(key)
        if !ok {
            rejectedTeslaKeys += 1
            record(.teslaKeyRejected, "TESLA key REJECTED (does not hash to the verified chain) · subframe \(Self.formatGst(keyStart)) · key \(keyHex)", now)
            return false
        }
        verifiedKeys[keyStart] = key
        verifiedTeslaKeys += 1
        record(.teslaKeyVerified, "TESLA key verified · subframe \(Self.formatGst(keyStart)) · key \(keyHex)", now)
        if lastVerifiedKeyStart == nil || keyStart > (lastVerifiedKeyStart ?? Int64.min) {
            lastVerifiedKeyStart = keyStart
            lastVerifiedKey = key
        }
        return true
    }

    private func onKrootActivated(sameChain: Bool, _ now: Date) {
        let krootGst = Int64(wnKroot) * Int64(GstTime.secondsPerWeek) + Int64(tow0Kroot) - Self.subframeSeconds
        if !sameChain {
            verifiedKeys.removeAll()
            // Keys disclosed before the new chain began belong to the old one
            disclosedKeys = disclosedKeys.filter { $0.key > krootGst }
        }
        lastVerifiedKeyStart = nil
        lastVerifiedKey = nil
        // Re-check keys and tags that arrived before the KROOT could be verified. Keys older than the KROOT
        // cannot be checked against it.
        for s in disclosedKeys.keys.sorted() where s >= krootGst && verifiedKeys[s] == nil {
            for key in disclosedKeys[s] ?? [] where tryVerifyDisclosedKey(s, key, now) {
                break
            }
        }
        lastUnusableKey = nil
        for s in Set(subframes.keys.map(\.start)).filter({ $0 >= krootGst }).sorted() { tryAssembledKey(s, newPage: nil, now) }
        for s in pendingTags.keys.sorted() {
            processPendingTags(s, now)
        }
    }

    // MARK: Tags

    /// Verifies the queued tags of subframe `sfStart`: Tag0, ADKD=0 and ADKD=4 with the key disclosed in
    /// sfStart + 30, ADKD=12 with the key disclosed in sfStart + `slowMacKeyDelaySeconds`.
    private func processPendingTags(_ sfStart: Int64, _ now: Date) {
        guard let entries = pendingTags[sfStart] else { return }
        for slow in [false, true] {
            let keyStart = sfStart + (slow ? Self.slowMacKeyDelaySeconds : Self.subframeSeconds)
            let verifiedKey = verifiedKeys[keyStart]
            let broadcastKey = disclosedKeys[keyStart]?.first
            if verifiedKey == nil && broadcastKey == nil { continue }

            for entry in entries {
                if slow && !entry.tags.contains(where: { $0.adkd == 12 }) { continue }
                let authDone = slow ? entry.slowAuthenticationDone : entry.authenticationDone
                let consDone = slow ? entry.slowConsistencyDone : entry.consistencyDone
                if let vk = verifiedKey, entry.timeOk, !authDone, macFunction == 0 {
                    if slow { entry.slowAuthenticationDone = true } else { entry.authenticationDone = true }
                    verifyTags(entry, vk, tagSizeBits, authenticated: true, slow: slow, now)
                } else if verifiedKey == nil, let bk = broadcastKey, !consDone, !entry.incomplete, bcastMacFunction == 0 {
                    if slow { entry.slowConsistencyDone = true } else { entry.consistencyDone = true }
                    verifyTags(entry, bk, bcastTagSizeBits, authenticated: false, slow: slow, now)
                }
            }
        }
    }

    private func verifyTags(_ entry: PendingTags, _ key: [UInt8], _ lt: Int, authenticated: Bool, slow: Bool, _ now: Date) {
        if slow {
            for t in entry.tags where t.adkd == 12 {
                verifyOneTag(entry, key, lt, t.tag, prnD: t.prnD, adkd: 12, cop: t.cop, ctr: t.index + 1, isTag0: false, authenticated: authenticated, now)
            }
            return
        }
        // Tag0 authenticates the transmitting satellite's own ADKD=0 data (CTR = 1)
        if let tag0 = entry.tag0 {
            verifyOneTag(entry, key, lt, tag0, prnD: entry.prnA, adkd: 0, cop: entry.cop0, ctr: 1, isTag0: true, authenticated: authenticated, now)
        }
        for t in entry.tags where t.adkd == 0 || t.adkd == 4 {
            // Reserved ADKD values are ignored
            verifyOneTag(entry, key, lt, t.tag, prnD: t.prnD, adkd: t.adkd, cop: t.cop, ctr: t.index + 1, isTag0: false, authenticated: authenticated, now)
        }
    }

    private func verifyOneTag(_ entry: PendingTags, _ key: [UInt8], _ lt: Int, _ expectedTag: UInt64,
                              prnD: Int, adkd: Int, cop: Int, ctr: Int, isTag0: Bool, authenticated: Bool, _ now: Date) {
        guard (1...36).contains(prnD), !(authenticated && entry.authenticatedTags.contains(ctr)) else { return }

        // m = [PRN_D (8)] || PRN_A (8) || GST_SF (32) || CTR (8) || NMAS (2) || NavData || zero padding
        var w = OsnmaBitWriter()
        if !isTag0 { w.write(UInt64(prnD), 8) }
        w.write(UInt64(entry.prnA), 8)
        let gst = GstTime.fromTotalSeconds(entry.subframeStart)
        w.write((UInt64(gst.weekNumber & 0xFFF) << 20) | UInt64(gst.towSeconds & 0xFFFFF), 32)
        w.write(UInt64(ctr), 8)
        w.write(UInt64(entry.nmas), 2)
        // COP = 0 marks a dummy tag: the satellite's navigation data is not authenticated and the tag is computed over
        // zeros (OSNMA SIS ICD v1.1 Sections 4.2.1.2 and 6.7), as with the out-of-service E18.
        let isDummy = cop == 0
        var fresh = true
        if isDummy {
            for _ in 0..<Self.navDataBits(adkd: adkd) { w.write(0, 1) }
        } else {
            let nav = appendNavData(&w, prnD: prnD, adkd: adkd, sfStart: entry.subframeStart)
            guard nav.ok else { return }
            fresh = nav.fresh
        }

        let mac = Array(HMAC<SHA256>.authenticationCode(for: w.bytes, using: SymmetricKey(data: key)))
        let match = OsnmaBits.read(mac, 0, lt) == expectedTag
        let label = String(format: "E%02d ADKD=%d %@ from E%02d · subframe %@",
                           prnD, adkd, isTag0 ? "Tag0" : "Tag\(ctr - 1)", entry.prnA, Self.formatGst(entry.subframeStart))

        if !authenticated {
            if match { consistentUnauthenticatedTags += 1 } else { inconsistentUnauthenticatedTags += 1 }
            record(match ? .tagConsistentUnauthenticated : .tagInconsistentUnauthenticated,
                   "Tag \(match ? "HMAC-consistent" : "HMAC-INCONSISTENT") with the broadcast key (NOT authenticated: no verified KROOT) · \(label)", now)
            return
        }
        if isDummy && match {
            record(.tagDummy, "Dummy tag, as intended (navigation data NOT authenticated) · \(label)", now)
            return
        }

        let tracker = trackerFor(prnD)
        if match {
            verifiedTags += 1
            entry.authenticatedTags.insert(ctr)
            if adkd == 12 {
                verifiedSlowMacTags += 1
                tracker.lastSlowMac = now
            }
            if adkd == 0 {
                tracker.authenticatedTags += 1
                tracker.lastAuthenticated = now
            }
            record(.tagAuthenticated, "Tag AUTHENTICATED · \(label)", now)
            if adkd == 0 { storeAuthenticatedEphemeris(prnD, entry.subframeStart, now) }
        } else if fresh && !entry.incomplete {
            failedTags += 1
            tracker.failedTags += 1
            record(.tagFailed, "Tag FAILED (possible tampering) · \(label)", now)
        } else {
            // Navigation data older than the tag's subframe can just be a data update; with missing pages, a page may be
            // in the wrong slot. Neither is evidence of tampering.
            inconclusiveTags += 1
            record(.tagInconclusive, "Tag inconclusive (\(fresh ? "subframe with missing pages" : "navigation data older than the tag's subframe")) · \(label)", now)
        }
    }

    // MARK: DSM-KROOT

    /// Verifies a complete DSM-KROOT (ECDSA P-256 signature and P_DK padding) against the local public key.
    private func tryVerifyAndActivateDsmKroot(_ dsm: [UInt8], _ now: Date) -> Bool {
        guard dsm.count >= 104, let pkHex = publicKeyCompressedHex else { return false }

        // Byte 0: NB_DK|PKID · 1: CIDKR|res|HF|MF · 2: KS|TS · 3: MACLT · 4-5: res|WN_K · 6: TOWH_K
        // 7..12: alpha · 13..: KROOT · then DS (64 bytes, r||s) · then P_DK
        let keyBits = Self.decodeKeySizeBits(Int((dsm[2] >> 4) & 0x0F))
        let tagBits = Self.decodeTagSizeBits(Int(dsm[2] & 0x0F))
        guard keyBits > 0, tagBits > 0 else { return false }
        let dsOffset = 13 + keyBits / 8
        let pdkOffset = dsOffset + 64
        guard pdkOffset <= dsm.count else { return false }

        let ds = Array(dsm[dsOffset..<pdkOffset])
        // Signed message M = NMA header (1 byte) || DSM-KROOT bytes 1 .. KROOT end
        var signedM = [UInt8](repeating: 0, count: dsOffset)
        signedM[0] = latestNmaHeader?.rawByte ?? 0x82
        for i in 1..<dsOffset { signedM[i] = dsm[i] }

        var sigOk = Self.verifyEcdsaP256(compressedKeyHex: pkHex, message: signedM, signature: ds)
        if !sigOk {
            // The header is part of the signed message: try the usual values when none has been seen yet
            for candidate: UInt8 in [0x82, 0x92, 0xA2, 0xB2, 0x42, 0x80, 0x84] where candidate != signedM[0] {
                var m = signedM
                m[0] = candidate
                if Self.verifyEcdsaP256(compressedKeyHex: pkHex, message: m, signature: ds) {
                    sigOk = true
                    signedM = m
                    latestNmaHeader = OsnmaNmaHeader(rawByte: candidate)
                    break
                }
            }
        }
        guard sigOk else {
            recordKrootRejection(dsm, "ECDSA P-256 signature does not verify with the local public key", now)
            return false
        }

        let pdkLen = dsm.count - pdkOffset
        if pdkLen > 0 {
            let expected = Array(SHA256.hash(data: signedM + ds))
            let n = min(pdkLen, expected.count)
            if Array(expected.prefix(n)) != Array(dsm[pdkOffset..<(pdkOffset + n)]) {
                recordKrootRejection(dsm, "P_DK padding mismatch", now)
                return false
            }
        }

        let start = Self.dsmKrootGst(dsm)
        if OsnmaNmaHeader(rawByte: signedM[0]).nmas == .dontUse {
            // The chain of this message is ready for when the status is operational again
            discardAuthentication(now)
        } else if !isSameChain(dsm) {
            if hasVerifiedKroot, let active = dsmKrootHex.flatMap({ OsnmaHex.decode($0) }), start < Self.dsmKrootGst(active) {
                recordKrootRejection(dsm, "it belongs to an earlier TESLA chain than the one in force", now)
                return false
            }
            if let latest = latestSubframeStart, latest <= start {
                // End of chain (Receiver Guidelines v1.3, Table 2): the current chain stays in use until the new one applies
                nextDsmKroot = dsm
                record(.krootVerified,
                       "DSM-KROOT of the next TESLA chain verified · in force from \(Self.formatGst(start + Self.subframeSeconds))", now)
                return true
            }
        }
        activateDsmKroot(dsm, now)
        return true
    }

    /// GST of the KROOT: the key of the subframe before WN_K/TOWH_K.
    private static func dsmKrootGst(_ dsm: [UInt8]) -> Int64 {
        ((Int64(dsm[4] & 0x0F) << 8) | Int64(dsm[5])) * Int64(GstTime.secondsPerWeek) + Int64(dsm[6]) * 3600 - subframeSeconds
    }

    private func isSameChain(_ dsm: [UInt8]) -> Bool {
        guard let old = dsmKrootHex.flatMap({ OsnmaHex.decode($0) }), old.count > 13 else { return false }
        return (old[1] >> 6) == (dsm[1] >> 6) && Array(old[7..<13]) == Array(dsm[7..<13])
    }

    /// NMA status "Don't use" (Receiver Guidelines v1.3, Table 3): the chain or key in use may be compromised, so the
    /// verified keys, the waiting tags and every authentication until now stop counting.
    private func discardAuthentication(_ now: Date) {
        verifiedKeys.removeAll()
        disclosedKeys.removeAll()
        pendingTags.removeAll()
        nextDsmKroot = nil
        let trusted = !authenticatedEphemerides.isEmpty || satellites.values.contains { $0.lastAuthenticated != nil || $0.lastSlowMac != nil }
        guard trusted else { return }
        authenticatedEphemerides.removeAll()
        for tracker in satellites.values {
            tracker.lastAuthenticated = nil
            tracker.lastSlowMac = nil
        }
        record(.osnmaDontUse, "Galileo broadcasts the OSNMA status \"Don't use\": earlier authentications are discarded", now)
    }

    /// Puts a DSM-KROOT whose signature and padding were verified in force.
    private func activateDsmKroot(_ dsm: [UInt8], _ now: Date) {
        let keyBits = Self.decodeKeySizeBits(Int((dsm[2] >> 4) & 0x0F))
        let tagBits = Self.decodeTagSizeBits(Int(dsm[2] & 0x0F))
        let wnK = (Int(dsm[4] & 0x0F) << 8) | Int(dsm[5])
        let towhK = Int(dsm[6])
        // The hourly DSM-KROOT of the same chain (CIDKR, alpha) keeps the keys already verified
        let sameChain = isSameChain(dsm)
        if dsm == nextDsmKroot { nextDsmKroot = nil }
        dsmKrootHex = OsnmaHex.encode(dsm)
        kroot = Array(dsm[13..<(13 + keyBits / 8)])
        alpha = Array(dsm[7..<13])
        wnKroot = wnK
        tow0Kroot = towhK * 3600
        keySizeBits = keyBits
        tagSizeBits = tagBits
        macFunction = Int(dsm[1] & 0x03)
        hasVerifiedKroot = true
        record(.krootVerified,
               "DSM-KROOT verified (ECDSA P-256 with local public key PKID \(publicKeyId.map { String($0) } ?? "--")) · KROOT \(OsnmaHex.encode(kroot)) · WN_K \(wnK) TOWH_K \(towhK) · key \(keyBits) b · tag \(tagBits) b",
               now)
        onKrootActivated(sameChain: sameChain, now)
    }

    static func verifyEcdsaP256(compressedKeyHex: String, message: [UInt8], signature: [UInt8]) -> Bool {
        guard signature.count == 64, let keyBytes = OsnmaHex.decode(compressedKeyHex),
              let key = try? P256.Signing.PublicKey(compressedRepresentation: keyBytes),
              let sig = try? P256.Signing.ECDSASignature(rawRepresentation: signature) else { return false }
        return key.isValidSignature(sig, for: message)
    }

    private func recordKrootRejection(_ dsm: [UInt8], _ reason: String, _ now: Date) {
        let hex = OsnmaHex.encode(dsm)
        if hex == lastRejectedDsmKrootHex { return }
        lastRejectedDsmKrootHex = hex
        record(.krootRejected, "DSM-KROOT REJECTED: \(reason)", now)
    }

    // MARK: Authenticated ephemeris

    /// Keeps the ephemeris decoded from exactly the words an authenticated ADKD=0 tag covered.
    private func storeAuthenticatedEphemeris(_ prnD: Int, _ sfStart: Int64, _ now: Date) {
        func word(_ wt: Int) -> [UInt8]? { latestNavWord(before: sfStart, svid: prnD, wordType: wt)?.data }
        guard let eph = GalileoEphemerisDecoder.decode(svid: prnD, wt1: word(1), wt2: word(2), wt3: word(3), wt4: word(4), wt5: word(5)) else { return }
        let existing = authenticatedEphemerides[prnD]
        if let e = existing, e.authenticatedSubframeGst > sfStart { return }
        let isNewSet = existing == nil || existing?.ephemeris.iodNav != eph.iodNav
        authenticatedEphemerides[prnD] = AuthenticatedEphemeris(ephemeris: eph, authenticatedSubframeGst: sfStart, authenticatedAt: now)
        if isNewSet {
            record(.ephemerisAuthenticated,
                   String(format: "Ephemeris AUTHENTICATED · E%02d IODnav %d toe %.0f s · healthy %@ · subframe %@",
                          prnD, eph.iodNav, eph.toe, eph.isHealthy ? "true" : "false", Self.formatGst(sfStart)),
                   now)
        }
    }

    // MARK: Helpers

    private func record(_ kind: OsnmaLiveEventKind, _ message: String, _ date: Date) {
        if events.count < Self.maxQueuedEvents {
            events.append(OsnmaLiveEvent(date: date, kind: kind, message: message))
        }
    }

    private func trackerFor(_ svid: Int) -> Tracker {
        if let t = satellites[svid] { return t }
        let t = Tracker(svid: svid)
        satellites[svid] = t
        return t
    }

    private func prune(_ currentSfStart: Int64) {
        subframes = subframes.filter { $0.key.start >= currentSfStart - 300 }
        // ADKD=12 tags wait eleven subframes for their key
        let threshold = currentSfStart - Self.slowMacKeyDelaySeconds - 2 * Self.subframeSeconds
        pendingTags = pendingTags.filter { $0.key >= threshold }
        disclosedKeys = disclosedKeys.filter { $0.key >= threshold }
        verifiedKeys = verifiedKeys.filter { $0.key >= threshold }
    }

    private static func formatGst(_ total: Int64) -> String {
        let g = GstTime.fromTotalSeconds(total)
        return "WN \(g.weekNumber) TOW \(g.towSeconds)"
    }

    private static func mod(_ value: Int64, _ m: Int64) -> Int64 {
        ((value % m) + m) % m
    }

    private static func decodeNbDk(_ code: Int) -> Int {
        (1...8).contains(code) ? code + 6 : 0
    }

    // OSNMA SIS ICD v1.1 Table 10 (KS) and Table 11 (TS)
    private static func decodeKeySizeBits(_ code: Int) -> Int {
        switch code {
        case 0: return 96
        case 1: return 104
        case 2: return 112
        case 3: return 120
        case 4: return 128
        case 5: return 160
        case 6: return 192
        case 7: return 224
        case 8: return 256
        default: return 0
        }
    }

    private static func decodeTagSizeBits(_ code: Int) -> Int {
        switch code {
        case 5: return 20
        case 6: return 24
        case 7: return 28
        case 8: return 32
        case 9: return 40
        default: return 0
        }
    }
}
