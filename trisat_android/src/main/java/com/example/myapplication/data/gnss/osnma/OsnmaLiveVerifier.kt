package com.example.myapplication.data.gnss.osnma

import com.example.myapplication.data.gnss.engine.GstTime
import com.example.myapplication.data.gnss.engine.ParsedGalileoINavPage
import java.util.Locale
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.floor

// Live Galileo OSNMA verifier: port of trisat_ios/TRISAT/OsnmaLiveVerifier.swift and
// trisat_win/Trisat.Core/Engines/OsnmaLiveVerifier.cs (OSNMA SIS ICD v1.1, Receiver Guidelines v1.3).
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
//   7. Phones lose pages, so incomplete subframes are used too: a key is put together with pages of any satellite (all
//      of them disclose the same one) and counts only if it hashes to the verified chain, and a tag is checked when its
//      own two or three pages arrived. Such a tag can authenticate; if it does not match it is inconclusive, never an
//      alarm, because a page placed by its arrival time may be in the wrong slot. Complete subframes raise the alarms.
//
// Not implemented (as on iPad and Windows): MACSEQ/MAC look-up table checks, CMAC-AES, DSM-PKR.
// Without a verified KROOT, tags are only checked for HMAC consistency and are never reported as authenticated.

enum class OsnmaNmaStatus(val label: String) {
    RESERVED("RESERVED"), TEST("TEST"), OPERATIONAL("OPERATIONAL"), DONT_USE("DONT_USE")
}

/** 8-bit NMA header (first byte of every HKROOT message). */
data class OsnmaNmaHeader(val rawByte: Int) {
    val nmas: OsnmaNmaStatus get() = OsnmaNmaStatus.entries[(rawByte shr 6) and 0x03]
    val chainId: Int get() = (rawByte shr 4) and 0x03
    val cpks: Int get() = (rawByte shr 1) and 0x07
    val summary: String get() = "${nmas.label} (CID=$chainId, CPKS=$cpks)"
}

/** [logName] is the event name used in the session logs of every TRISAT platform. */
enum class OsnmaLiveEventKind(val logName: String) {
    KROOT_VERIFIED("KrootVerified"),
    KROOT_REJECTED("KrootRejected"),
    /** NMA status "Don't use": everything authenticated until now stopped counting. */
    OSNMA_DONT_USE("OsnmaDontUse"),
    TESLA_KEY_VERIFIED("TeslaKeyVerified"),
    TESLA_KEY_REJECTED("TeslaKeyRejected"),
    TAG_AUTHENTICATED("TagAuthenticated"),
    TAG_FAILED("TagFailed"),
    TAG_INCONCLUSIVE("TagInconclusive"),
    TAG_DUMMY("TagDummy"),
    TAG_CONSISTENT_UNAUTHENTICATED("TagConsistentUnauthenticated"),
    TAG_INCONSISTENT_UNAUTHENTICATED("TagInconsistentUnauthenticated"),
    EPHEMERIS_AUTHENTICATED("EphemerisAuthenticated")
}

data class OsnmaLiveEvent(val atMillis: Long, val kind: OsnmaLiveEventKind, val message: String)

/** [logLabel] is the status text used in the session logs of every TRISAT platform. */
enum class OsnmaLiveStatus(val logLabel: String) {
    NOT_AVAILABLE("NO I/NAV DATA"),
    UNVERIFIED("I/NAV RECEIVED · UNVERIFIED"),
    AUTHENTICATED("AUTHENTICATED (LIVE)"),
    TAMPER_DETECTED("OSNMA TAMPER DETECTED")
}

data class OsnmaLiveSummary(
    val status: OsnmaLiveStatus = OsnmaLiveStatus.NOT_AVAILABLE,
    val detailText: String = "Awaiting Galileo I/NAV pages.",
    val hasTrustedPublicKey: Boolean = false,
    val hasVerifiedKroot: Boolean = false,
    val nmaHeader: OsnmaNmaHeader? = null,
    val assembledSubframes: Int = 0,
    val verifiedTeslaKeys: Int = 0,
    val rejectedTeslaKeys: Int = 0,
    val verifiedTags: Int = 0,
    val failedTags: Int = 0,
    val inconclusiveTags: Int = 0,
    val consistentUnauthenticatedTags: Int = 0,
    val inconsistentUnauthenticatedTags: Int = 0,
    val activeOsnmaSatellites: Int = 0,
    val authenticatedSvids: List<Int> = emptyList(),
    /** ADKD=12 (slow MAC) tags verified with the verified TESLA chain. */
    val verifiedSlowMacTags: Int = 0,
    /** Satellites with an ADKD=12 tag verified in the last 10 minutes: their data also passed the delayed check. */
    val slowMacSvids: List<Int> = emptyList(),
    /** Satellites that sent OSNMA bits in the last 30 s, authenticated or not. */
    val receivingSvids: List<Int> = emptyList(),
    /**
     * Satellites whose OSNMA-authenticated ephemeris is still valid (healthy, within 4 h of toe), so the authenticated
     * position may use them even when their last verified tag is older than the 5 minutes of [authenticatedSvids].
     */
    val ephemerisSvids: List<Int> = emptyList(),
    /** Share of the DSM-KROOT received so far, 0 to 100. 100 is not yet a verified signature. */
    val krootPercent: Int = 0
) {
    /** Satellites whose navigation data the authenticated position may use: lights, locks and counts use this set. */
    val usableSvids: List<Int> get() = (authenticatedSvids + ephemerisSvids).distinct()
}

/** Not thread-safe: the owner must serialise access (see [LiveOsnmaSession]). */
class OsnmaLiveVerifier(
    /**
     * Device clock correction in seconds. OSNMA needs a loosely synchronised clock that is independent of the
     * signal; 0 trusts the device clock.
     */
    private val clockOffsetSeconds: Double = 0.0
) {
    companion object {
        const val SUBFRAME_SECONDS = 30L
        private const val MACK_BITS = 480
        private const val PAGES_PER_SUBFRAME = 15
        /** MACK bits in each page. */
        private const val MACK_PAGE_BITS = 32
        /**
         * Page slots of the E1-B words in the 30 s subframe (Galileo OS SIS ICD, nominal I/NAV subframe layout; the same in
         * the logs of the S22 and the Pixel 6 and in the official vectors). WT0, WT5 and WT6 carry their own time.
         */
        private val NOMINAL_SLOTS = mapOf(
            1 to setOf(10), 2 to setOf(0), 3 to setOf(11), 4 to setOf(1), 7 to setOf(3), 8 to setOf(4), 9 to setOf(3),
            10 to setOf(4), 16 to setOf(7, 14), 17 to setOf(5), 18 to setOf(5), 19 to setOf(6), 20 to setOf(6)
        )
        /** An incomplete subframe is used this long after its end, so its last pages can still arrive. */
        private const val INCOMPLETE_SETTLE_SECONDS = 4L
        private const val AUTHENTICATION_VALIDITY_MS = 300_000L
        private const val MAX_QUEUED_EVENTS = 10_000

        /** Without pages for this long (one OSNMA subframe) the signal counts as lost. */
        const val SIGNAL_TIMEOUT_MS = 30_000L

        /** ADKD=12 tags of subframe S use the TESLA key disclosed in S + 330 s (ten subframes after ADKD=0). */
        const val SLOW_MAC_KEY_DELAY_SECONDS = 11 * SUBFRAME_SECONDS
        private const val SLOW_MAC_VALIDITY_MS = 10 * 60_000L
        private const val NAV_WORD_HISTORY_SECONDS = 15 * 60L
        private const val MAX_NAV_WORDS = 40

        /** A saved DSM-KROOT is used for this long: below the number of TESLA steps [tryVerifyDisclosedKey] accepts. */
        private const val MAX_SAVED_KROOT_AGE_SECONDS = 40 * 3600L

        /** OSNMA loose time synchronisation: the subframe must end within this of the device clock. */
        const val MAX_TESLA_SYNC_OFFSET_SECONDS = 30.0

        /** One TESLA step: K_t-30 = trunc(SHA256(K_t || GST(t-30) || alpha)). */
        internal fun teslaStep(key: ByteArray, gstTotal: Long, alpha: ByteArray, keyBytes: Int): ByteArray {
            val v = gstWord(gstTotal)
            val gst = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
            return OsnmaCrypto.sha256(key, gst, alpha).copyOf(keyBytes)
        }

        /** GST_SF: WN (12 bits) || TOW (20 bits). */
        private fun gstWord(gstTotal: Long): Long {
            val g = GstTime.fromTotalSeconds(gstTotal)
            return ((g.weekNumber and 0xFFF).toLong() shl 20) or (g.towSeconds and 0xFFFFF).toLong()
        }

        /** The TOW in WT0/WT5/WT6 is the GST at the page start + 1 s (odd on live signals). */
        private fun timeWordToPageStart(t: Long): Long = if (Math.floorMod(t, 2L) == 1L) t - 1 else t

        private fun decodeNbDk(code: Int): Int = if (code in 1..8) code + 6 else 0

        // OSNMA SIS ICD v1.1 Table 10 (KS) and Table 11 (TS)
        private fun decodeKeySizeBits(code: Int): Int =
            intArrayOf(96, 104, 112, 120, 128, 160, 192, 224, 256).getOrElse(code) { 0 }

        private fun decodeTagSizeBits(code: Int): Int = when (code) {
            5 -> 20
            6 -> 24
            7 -> 28
            8 -> 32
            9 -> 40
            else -> 0
        }

        private fun formatGst(total: Long): String {
            val g = GstTime.fromTotalSeconds(total)
            return "WN ${g.weekNumber} TOW ${g.towSeconds}"
        }

        fun formatSvid(svid: Int): String = String.format(Locale.US, "E%02d", svid)

        private fun u8(data: ByteArray, index: Int): Int = data[index].toInt() and 0xFF
    }

    // Trust anchor (local XML only)
    private var publicKeyId: Int? = null
    private var publicKey: ByteArray? = null

    // Verified TESLA chain parameters
    private var hasVerifiedKroot = false
    private var kroot = ByteArray(0)
    private var alpha = ByteArray(0)
    private var krootGst = 0L
    private var keySizeBits = 128
    private var tagSizeBits = 40
    private var macFunction = 0
    private var activeDsmKroot: ByteArray? = null
    /** Verified DSM-KROOT of the next chain, not in force yet (chain renewal). */
    private var nextDsmKroot: ByteArray? = null
    private var latestSubframeStart: Long? = null
    private var lastSettledHeader: Int? = null
    private var latestNmaHeader: OsnmaNmaHeader? = null
    private var lastVerifiedKeyStart: Long? = null
    private var lastVerifiedKey = ByteArray(0)

    // Broadcast (unverified) DSM-KROOT parameters for the consistency check only
    private var bcastKeySizeBits = 128
    private var bcastTagSizeBits = 40
    private var bcastMacFunction = 0

    private var arrivalToGstOffsetSeconds: Double? = null

    private class SubframeBuffer(val svid: Int, val start: Long) {
        val pages = arrayOfNulls<ParsedGalileoINavPage>(15)
        var processed = false
        /** Its DSM-KROOT bytes were taken (when it completed, or once the satellite moved on to a later subframe). */
        var dsmCollected = false
        /**
         * Page slots that received two different pages, the later one without a time word: one of them was delivered
         * late and placed by its arrival time, so the slot's content is uncertain.
         */
        val conflicted = HashSet<Int>()
        /** Page slots received in time ([isPageTimeAcceptable]); used when the subframe is incomplete. */
        val timely = BooleanArray(PAGES_PER_SUBFRAME)
        /** Its tags were queued from the pages it had. */
        var incompleteProcessed = false
        val isComplete get() = pages.all { it != null }

        /** The 40 OSNMA bits of a slot whose content is certain, or null. */
        fun osnma(index: Int): ByteArray? = if (index in conflicted) null
            else pages[index]?.let { OsnmaHex.decode(it.osnma40Hex) }?.takeIf { it.size == 5 }

        /** The 32 MACK bits of a slot that is certain and arrived in time, or null. */
        fun mackWord(index: Int): Long? = if (!timely[index]) null else osnma(index)?.let { OsnmaBits.read(it, 8, MACK_PAGE_BITS) }

        /** [placedByTimeWord]: the page's own GST gave its position, so it is certainly in the right slot. */
        fun set(index: Int, page: ParsedGalileoINavPage, placedByTimeWord: Boolean, inTime: Boolean) {
            val old = pages[index]
            if (old != null) {
                if (placedByTimeWord) conflicted.remove(index)
                else if (!old.osnma40Hex.equals(page.osnma40Hex, ignoreCase = true) || old.crcValid != page.crcValid) conflicted.add(index)
            }
            pages[index] = page
            timely[index] = inTime
        }
    }

    /** The bytes of one DSM-KROOT received so far (up to 16 blocks of 13 bytes), from any satellite and subframe. */
    private class DsmBytes {
        val data = ByteArray(16 * 13)
        val have = BooleanArray(16 * 13)

        /**
         * Stores one byte; a different value replaces only that byte. A page delivered late (USB bursts) can be
         * placed in the wrong page slot, so dropping every byte on a mismatch would lose minutes of reception; the
         * wrong byte is corrected when the page is broadcast again, and a new DSM-KROOT replaces its bytes the same
         * way. Only a DSM-KROOT whose ECDSA signature verifies is ever used.
         */
        fun put(index: Int, value: Byte): Boolean {
            if (have[index] && data[index] == value) return false
            data[index] = value
            have[index] = true
            return true
        }

        fun has(from: Int, until: Int) = (from until until).all { have[it] }
    }

    private class MackTag(val index: Int, val tag: Long, val prnD: Int, val adkd: Int, val cop: Int)
    /** [tag0] is null when its pages are missing. */
    private class Mack(val tag0: Long?, val cop0: Int, val tags: List<MackTag>)

    private class PendingTags(
        val prnA: Int,
        val subframeStart: Long,
        val nmas: Int,
        val mack: Mack,
        val timeOk: Boolean,
        /** From a subframe with missing pages: a mismatch proves nothing. */
        val incomplete: Boolean = false,
        /** Tags (by index) already authenticated from this subframe while it was incomplete. */
        val authenticatedTags: MutableSet<Int> = HashSet()
    ) {
        var authenticationDone = false
        var consistencyDone = false
        var slowAuthenticationDone = false
        var slowConsistencyDone = false
    }

    private class Tracker {
        var hasOsnmaSignal = false
        var lastOsnmaMillis = 0L
        var lastAuthenticatedMillis: Long? = null
        var lastSlowMacMillis: Long? = null
    }

    private class NavWord(val start: Long, val data: ByteArray)

    private val subframes = HashMap<Pair<Int, Long>, SubframeBuffer>()
    private val dsmKroots = TreeMap<Int, DsmBytes>()
    private val navWords = HashMap<Pair<Int, Int>, ArrayDeque<NavWord>>()
    private val disclosedKeys = TreeMap<Long, MutableList<ByteArray>>()
    private val verifiedKeys = TreeMap<Long, ByteArray>()
    private val pendingTags = TreeMap<Long, MutableList<PendingTags>>()
    private val satellites = TreeMap<Int, Tracker>()
    private val ephemerides = HashMap<Int, AuthenticatedEphemeris>()
    private val events = ArrayList<OsnmaLiveEvent>()
    private var lastRejectedDsmKroot: ByteArray? = null
    private var latestPageStart = Long.MIN_VALUE
    /** Last key put together from several satellites that did not verify, not to hash it again with every page. */
    private var lastUnusableKey: ByteArray? = null

    private var assembledSubframes = 0
    private var verifiedTeslaKeys = 0
    private var rejectedTeslaKeys = 0
    private var verifiedTags = 0
    private var verifiedSlowMacTags = 0
    private var failedTags = 0
    private var inconclusiveTags = 0
    private var consistentUnauthenticatedTags = 0
    private var inconsistentUnauthenticatedTags = 0

    // ---------- Trust anchors, events and results ----------

    /** Arms verification with the public key read from the local XML files. */
    fun applyTrustAnchors(anchors: EuspaTrustAnchors, nowMillis: Long = System.currentTimeMillis()) {
        publicKeyId = anchors.publicKeyId
        publicKey = OsnmaHex.decode(anchors.publicKeyCompressedHex)
        // Over-the-air DSM-KROOT blocks may already be complete
        dsmKroots.keys.toList().forEach { tryActivateDsmKroot(it, nowMillis) }
    }

    /** Returns and clears the verification events recorded since the last call. */
    fun drainEvents(): List<OsnmaLiveEvent> {
        val drained = events.toList()
        events.clear()
        return drained
    }

    fun authenticatedEphemerides(): Map<Int, AuthenticatedEphemeris> = ephemerides.toMap()

    /** The verified DSM-KROOT as broadcast, to save it for the next start. */
    fun verifiedDsmKroot(): ByteArray? = activeDsmKroot?.takeIf { hasVerifiedKroot }

    /**
     * Warm start with a DSM-KROOT saved by an earlier session. Its signature is verified again with the EUSPA
     * public key, so a modified file is rejected; a newer one received over the air replaces it.
     */
    fun restoreDsmKroot(dsm: ByteArray, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val key = publicKey ?: return false
        if (hasVerifiedKroot || dsm.size < 13) return false
        val age = GstTime.fromUtcMillis(nowMillis).totalSeconds - dsmKrootGst(dsm)
        if (age !in 0..MAX_SAVED_KROOT_AGE_SECONDS) return false
        verifyAndActivateDsmKroot(dsm, key, nowMillis)
        return hasVerifiedKroot
    }

    /** The KROOT is the key of the subframe before WN_K/TOWH_K. */
    private fun dsmKrootGst(dsm: ByteArray): Long =
        (((u8(dsm, 4) and 0x0F) shl 8) or u8(dsm, 5)).toLong() * GstTime.SECONDS_PER_WEEK + u8(dsm, 6) * 3600L - SUBFRAME_SECONDS

    /** Forgets the received signal (change of receiver). The trust anchor and a verified KROOT are kept. */
    fun reset() {
        subframes.clear()
        dsmKroots.clear()
        navWords.clear()
        disclosedKeys.clear()
        verifiedKeys.clear()
        pendingTags.clear()
        satellites.clear()
        ephemerides.clear()
        events.clear()
        assembledSubframes = 0
        verifiedTeslaKeys = 0
        rejectedTeslaKeys = 0
        verifiedTags = 0
        verifiedSlowMacTags = 0
        failedTags = 0
        inconclusiveTags = 0
        consistentUnauthenticatedTags = 0
        inconsistentUnauthenticatedTags = 0
        lastVerifiedKeyStart = null
        arrivalToGstOffsetSeconds = null
        nextDsmKroot = null
        latestSubframeStart = null
        lastSettledHeader = null
        latestPageStart = Long.MIN_VALUE
        lastUnusableKey = null
    }

    /** A satellite counts as authenticated while it has an ADKD=0 tag verified in the last 5 minutes. */
    fun summary(hasAnyInavPages: Boolean, nowMillis: Long = System.currentTimeMillis()): OsnmaLiveSummary {
        val authenticated = satellites.filterValues { t ->
            t.lastAuthenticatedMillis?.let { nowMillis - it <= AUTHENTICATION_VALIDITY_MS } ?: false
        }.keys.toList()
        val active = satellites.values.count { it.hasOsnmaSignal }

        val status: OsnmaLiveStatus
        val detail: String
        when {
            failedTags > 0 -> {
                status = OsnmaLiveStatus.TAMPER_DETECTED
                detail = "OSNMA integrity alert: $failedTags tag failure(s) across $active Galileo SV(s)."
            }
            verifiedTags > 0 && authenticated.isNotEmpty() -> {
                status = OsnmaLiveStatus.AUTHENTICATED
                detail = "Live OSNMA authenticated (ECDSA P-256 + TESLA, local public key): $verifiedTags tag(s) and " +
                    "$verifiedTeslaKeys TESLA key(s) verified · authenticated SVs " +
                    "${authenticated.joinToString(",") { formatSvid(it) }}."
            }
            hasAnyInavPages || active > 0 -> {
                status = OsnmaLiveStatus.UNVERIFIED
                val anchor = when {
                    hasVerifiedKroot -> "KROOT verified · $verifiedTeslaKeys TESLA key(s) verified · awaiting tags with complete navigation data"
                    publicKey != null -> "Public key loaded · assembling DSM-KROOT"
                    else -> "Load the public key files in Settings for live authentication"
                }
                val total = consistentUnauthenticatedTags + inconsistentUnauthenticatedTags
                val consistency = if (total > 0) {
                    " · $consistentUnauthenticatedTags/$total tag(s) HMAC-consistent with broadcast keys (not authenticated)"
                } else ""
                detail = "Galileo I/NAV received ($active SV(s) with OSNMA bits, $assembledSubframes subframe(s) assembled). $anchor$consistency."
            }
            else -> {
                status = OsnmaLiveStatus.NOT_AVAILABLE
                detail = "Awaiting Galileo I/NAV pages."
            }
        }
        return OsnmaLiveSummary(
            status = status,
            detailText = detail,
            hasTrustedPublicKey = publicKey != null,
            hasVerifiedKroot = hasVerifiedKroot,
            nmaHeader = latestNmaHeader,
            assembledSubframes = assembledSubframes,
            verifiedTeslaKeys = verifiedTeslaKeys,
            rejectedTeslaKeys = rejectedTeslaKeys,
            verifiedTags = verifiedTags,
            failedTags = failedTags,
            inconclusiveTags = inconclusiveTags,
            consistentUnauthenticatedTags = consistentUnauthenticatedTags,
            inconsistentUnauthenticatedTags = inconsistentUnauthenticatedTags,
            activeOsnmaSatellites = active,
            authenticatedSvids = authenticated,
            verifiedSlowMacTags = verifiedSlowMacTags,
            slowMacSvids = satellites.filterValues { t ->
                t.lastSlowMacMillis?.let { nowMillis - it <= SLOW_MAC_VALIDITY_MS } ?: false
            }.keys.toList(),
            receivingSvids = satellites.filterValues { it.hasOsnmaSignal && nowMillis - it.lastOsnmaMillis <= SIGNAL_TIMEOUT_MS }.keys.toList(),
            ephemerisSvids = GstTime.fromUtcMillis(nowMillis).towSeconds.let { tow ->
                ephemerides.filterValues { a ->
                    a.ephemeris.isHealthy &&
                        kotlin.math.abs(GalileoPvtSolver.wrapWeek(tow - a.ephemeris.toe)) <= GalileoPvtSolver.MAX_EPHEMERIS_AGE_SECONDS
                }.keys.sorted()
            },
            krootPercent = if (hasVerifiedKroot) 100 else dsmKroots.values.maxOfOrNull { krootPercent(it) } ?: 0
        )
    }

    private fun krootPercent(dsm: DsmBytes): Int {
        if (!dsm.have[0]) return 0 // The first byte gives the length
        val size = decodeNbDk((u8(dsm.data, 0) shr 4) and 0x0F) * 13
        return if (size == 0) 0 else (0 until size).count { dsm.have[it] } * 100 / size
    }

    // ---------- Page ingestion ----------

    /**
     * Ingests a decoded Galileo E1-B nominal page. Returns the GST page start used, or null while no time word
     * has been seen yet.
     */
    fun ingest(page: ParsedGalileoINavPage, receivedAtMillis: Long): Long? {
        if (page.svid !in 1..36) return null
        val pageStart = resolvePageStart(page, receivedAtMillis) ?: return null
        val tracker = satellites.getOrPut(page.svid) { Tracker() }
        if (!page.crcValid) return pageStart

        storeNavWord(page, pageStart)
        if (!page.hasNonZeroOsnma) return pageStart
        tracker.hasOsnmaSignal = true
        tracker.lastOsnmaMillis = receivedAtMillis

        val offset = Math.floorMod(pageStart, SUBFRAME_SECONDS)
        val sfStart = pageStart - offset
        val buffer = subframes.getOrPut(page.svid to sfStart) { SubframeBuffer(page.svid, sfStart) }
        val pageIndex = (offset / 2).toInt()
        val placedByTimeWord = page.decodedGst != null || page.decodedTowOnly != null
        // A page delivered late could fill the slot of a lost one, and its OSNMA bits would then look like tampering
        if (!placedByTimeWord && NOMINAL_SLOTS[page.wordType]?.contains(pageIndex) == false) return pageStart
        buffer.set(
            pageIndex, page,
            placedByTimeWord = placedByTimeWord,
            inTime = isPageTimeAcceptable(pageStart, receivedAtMillis)
        )
        if (pageIndex == 0) {
            OsnmaHex.decode(page.osnma40Hex)?.takeIf { it.size == 5 }?.let { latestNmaHeader = OsnmaNmaHeader(it[0].toInt() and 0xFF) }
        }
        if (latestSubframeStart.let { it == null || sfStart > it }) {
            latestSubframeStart = sfStart
            nextDsmKroot?.takeIf { sfStart > dsmKrootGst(it) }?.let { activateDsmKroot(it, receivedAtMillis) }
        }
        // DSM-KROOT bytes are taken from settled subframes only: a late page can still correct its slot until then
        if (buffer.isComplete && !buffer.dsmCollected) {
            buffer.dsmCollected = true
            collectDsmKrootBytes(buffer, receivedAtMillis)
        }
        subframes.filter { (k, older) -> k.first == page.svid && k.second < sfStart && !older.dsmCollected }.values.forEach {
            it.dsmCollected = true
            collectDsmKrootBytes(it, receivedAtMillis)
        }
        if (buffer.isComplete && !buffer.processed) {
            buffer.processed = true
            assembledSubframes++
            processCompletedSubframe(buffer, receivedAtMillis)
        }
        if (pageStart > latestPageStart) {
            latestPageStart = pageStart
            val settledBefore = pageStart - SUBFRAME_SECONDS - INCOMPLETE_SETTLE_SECONDS
            subframes.values.filter { it.start <= settledBefore && !it.isComplete && !it.incompleteProcessed }.forEach {
                it.incompleteProcessed = true
                processIncompleteSubframe(it, receivedAtMillis)
            }
        }
        if (!buffer.isComplete && pageIndex in keyPages()) tryAssembledKey(sfStart, receivedAtMillis)
        prune(sfStart)
        return pageStart
    }

    private fun resolvePageStart(page: ParsedGalileoINavPage, receivedAtMillis: Long): Long? {
        val receivedSec = receivedAtMillis / 1000.0
        val offset = arrivalToGstOffsetSeconds
        var fromWord: Long? = null
        if (page.crcValid) {
            val towOnly = page.decodedTowOnly
            if (page.decodedGst != null) {
                fromWord = timeWordToPageStart(page.decodedGst.totalSeconds)
            } else if (towOnly != null && offset != null) {
                // WT6 carries TOW only: take the week from the current estimate (nearest candidate)
                val estimate = receivedSec + offset
                val week = floor(estimate / GstTime.SECONDS_PER_WEEK).toLong()
                fromWord = (week - 1..week + 1)
                    .map { timeWordToPageStart(it * GstTime.SECONDS_PER_WEEK + towOnly) }
                    .minByOrNull { abs(it - estimate) }
            }
        }
        if (fromWord != null) {
            arrivalToGstOffsetSeconds = fromWord - receivedSec
            return fromWord
        }
        return if (offset == null) null else Math.round((receivedSec + offset) / 2.0) * 2
    }

    private fun storeNavWord(page: ParsedGalileoINavPage, pageStart: Long) {
        if (page.wordType !in 1..6 && page.wordType != 10) return
        val list = navWords.getOrPut(page.svid to page.wordType) { ArrayDeque() }
        if (list.lastOrNull()?.start == pageStart) list.removeLast()
        list.addLast(NavWord(pageStart, page.data128))
        // ADKD=12 tags need the words of ten subframes ago
        while (list.size > MAX_NAV_WORDS || list.first().start < pageStart - NAV_WORD_HISTORY_SECONDS) list.removeFirst()
    }

    private fun latestNavWord(cutoff: Long, svid: Int, wordType: Int): NavWord? =
        navWords[svid to wordType]?.lastOrNull { it.start < cutoff }

    private class NavSegment(val wordType: Int, val fromBit: Int, val length: Int, val maxAgeSeconds: Long)

    /** ADKD=0: WT1[6..125] WT2[6..125] WT3[6..127] WT4[6..125] WT5[6..72]; ADKD=4: WT6[6..104] WT10[86..127]. */
    private val adkd0Segments = listOf(
        NavSegment(1, 6, 120, 30), NavSegment(2, 6, 120, 30), NavSegment(3, 6, 122, 30),
        NavSegment(4, 6, 120, 30), NavSegment(5, 6, 67, 30)
    )
    private val adkd4Segments = listOf(NavSegment(6, 6, 99, 30), NavSegment(10, 86, 42, 60))

    /** ADKD=12 covers the same words as ADKD=0. */
    private fun segments(adkd: Int) = if (adkd == 4) adkd4Segments else adkd0Segments

    /**
     * Appends the navigation data a tag covers. Returns null when a word is missing, otherwise whether every
     * word is recent enough for a mismatch to be conclusive.
     */
    private fun appendNavData(w: OsnmaBitWriter, prnD: Int, adkd: Int, sfStart: Long): Boolean? {
        var fresh = true
        for (seg in segments(adkd)) {
            val word = latestNavWord(sfStart, prnD, seg.wordType) ?: return null
            if (word.start < sfStart - seg.maxAgeSeconds) fresh = false
            w.writeBits(word.data, seg.fromBit, seg.length)
        }
        return fresh
    }

    // ---------- Subframe processing ----------

    /**
     * HKROOT is one byte per page: NMA header, DSM_ID | BID, then 13 bytes of the DSM block. Once a subframe is
     * settled, any CRC-valid page in it whose subframe also has the DSM_ID | BID page gives its byte, so the
     * DSM-KROOT does not need complete subframes (phone chips lose pages often). Slots that received two different
     * pages are skipped. The ECDSA signature still decides.
     */
    private fun collectDsmKrootBytes(sf: SubframeBuffer, nowMillis: Long) {
        fun hkrootByte(i: Int) = sf.osnma(i)?.get(0)
        // Phones lose pages, so complete subframes can be rare: the same "Don't use" header in two settled subframes in a
        // row (any satellites) is enough. One alone could be a late page placed in the wrong slot.
        hkrootByte(0)?.let {
            val header = it.toInt() and 0xFF
            if (OsnmaNmaHeader(header).nmas == OsnmaNmaStatus.DONT_USE && header == lastSettledHeader) discardAuthentication(nowMillis)
            lastSettledHeader = header
        }
        val ids = (hkrootByte(1) ?: return).toInt() and 0xFF
        val dsmId = ids shr 4
        if (dsmId > 11) return // DSM_ID 0..11 carry DSM-KROOT, 12..15 DSM-PKR
        val blockStart = (ids and 0x0F) * 13
        val dsm = dsmKroots.getOrPut(dsmId) { DsmBytes() }
        var changed = false
        for (i in 2..14) {
            hkrootByte(i)?.let { if (dsm.put(blockStart + i - 2, it)) changed = true }
        }
        if (!changed) return
        if (dsm.has(0, 3)) readBroadcastKrootParameters(dsm.data)
        tryActivateDsmKroot(dsmId, nowMillis)
    }

    private fun processCompletedSubframe(sf: SubframeBuffer, nowMillis: Long) {
        val hkroot = ByteArray(15)
        val mackBytes = ByteArray(60)
        for (i in 0 until 15) {
            val osnma = sf.pages[i]?.let { OsnmaHex.decode(it.osnma40Hex) }?.takeIf { it.size == 5 } ?: return
            hkroot[i] = osnma[0]
            System.arraycopy(osnma, 1, mackBytes, i * 4, 4)
        }

        val header = OsnmaNmaHeader(u8(hkroot, 0))
        latestNmaHeader = header

        // NMAS "don't use" or reserved: the MACK must not be used. "Don't use" is acted on before a signature confirms
        // it: after a key revocation the confirmation needs a key this receiver may not have, and believing it can only
        // take trust away.
        if (header.nmas == OsnmaNmaStatus.DONT_USE) discardAuthentication(nowMillis)
        if (header.nmas == OsnmaNmaStatus.DONT_USE || header.nmas == OsnmaNmaStatus.RESERVED) return

        val (nt, lt, lk) = mackLayout() ?: return
        val key = OsnmaBits.slice(mackBytes, nt * (lt + 16), lk)
        if (key.all { it.toInt() == 0 }) return
        val mack = parseMack(mackBytes, nt, lt) { true }

        val s = sf.start
        val keys = disclosedKeys.getOrPut(s) { ArrayList() }
        if (keys.none { it.contentEquals(key) }) keys.add(key)

        // Loose time synchronisation (OSNMA SIS ICD v1.1 Section 6.6)
        val timeOk = isSubframeTimeAcceptable(s + SUBFRAME_SECONDS, nowMillis)
        if (hasVerifiedKroot && timeOk && s !in verifiedKeys) tryVerifyDisclosedKey(s, key, nowMillis)

        // A late page can complete a subframe already used as incomplete: its verified tags are not counted twice
        val entries = pendingTags.getOrPut(s) { ArrayList() }
        val earlier = entries.firstOrNull { it.prnA == sf.svid }
        entries.remove(earlier)
        entries.add(PendingTags(sf.svid, s, header.nmas.ordinal, mack, timeOk, authenticatedTags = earlier?.authenticatedTags ?: HashSet()))
        processPendingTagsAround(s, nowMillis)
    }

    /** Tags that wait for the key disclosed in [s] (ADKD=0/4 and ADKD=12), and those sent in [s]. */
    private fun processPendingTagsAround(s: Long, nowMillis: Long) {
        processPendingTags(s - SUBFRAME_SECONDS, nowMillis)
        processPendingTags(s, nowMillis)
        processPendingTags(s - SLOW_MAC_KEY_DELAY_SECONDS, nowMillis)
    }

    /** Queues the tags of a subframe with missing pages: those whose own pages arrived in time. */
    private fun processIncompleteSubframe(sf: SubframeBuffer, nowMillis: Long) {
        val header = sf.osnma(0)?.let { OsnmaNmaHeader(u8(it, 0)) } ?: headersIn(sf.start).singleOrNull() ?: return
        if (header.nmas == OsnmaNmaStatus.DONT_USE || header.nmas == OsnmaNmaStatus.RESERVED) return
        val (nt, lt, _) = mackLayout() ?: return
        val bytes = ByteArray(PAGES_PER_SUBFRAME * 4)
        for (i in 0 until PAGES_PER_SUBFRAME) if (sf.mackWord(i) != null) System.arraycopy(sf.osnma(i)!!, 1, bytes, i * 4, 4)
        val mack = parseMack(bytes, nt, lt) { i ->
            val from = i * (lt + 16)
            (from / MACK_PAGE_BITS..(from + lt + 15) / MACK_PAGE_BITS).all { sf.mackWord(it) != null }
        }
        if (mack.tag0 == null && mack.tags.isEmpty()) return
        pendingTags.getOrPut(sf.start) { ArrayList() }
            .add(PendingTags(sf.svid, sf.start, header.nmas.ordinal, mack, timeOk = true, incomplete = true))
        processPendingTags(sf.start, nowMillis)
    }

    /** The different NMA headers received in a subframe, from any satellite. */
    private fun headersIn(sfStart: Long): List<OsnmaNmaHeader> =
        subframes.values.filter { it.start == sfStart }.mapNotNull { it.osnma(0) }.map { OsnmaNmaHeader(u8(it, 0)) }.distinct()

    /** Pages that carry the TESLA key. */
    private fun keyPages(): IntRange {
        val (nt, lt, lk) = mackLayout() ?: return IntRange.EMPTY
        return nt * (lt + 16) / MACK_PAGE_BITS..(nt * (lt + 16) + lk - 1) / MACK_PAGE_BITS
    }

    /**
     * Every satellite discloses the same key in a subframe, so its pieces can come from different ones (the most repeated
     * value of each page). It is used only if it hashes to the verified chain. Otherwise nothing is reported: a piece in the
     * wrong page slot gives a wrong key without any tampering.
     */
    private fun tryAssembledKey(sfStart: Long, nowMillis: Long) {
        if (!hasVerifiedKroot || sfStart in verifiedKeys) return
        // The OSNMA status must be known, from this subframe or the one before, and allow using the MACK
        val headers = headersIn(sfStart).ifEmpty { headersIn(sfStart - SUBFRAME_SECONDS) }
        if (headers.isEmpty() || headers.any { it.nmas == OsnmaNmaStatus.DONT_USE || it.nmas == OsnmaNmaStatus.RESERVED }) return
        val (nt, lt, lk) = mackLayout() ?: return
        val keyFrom = nt * (lt + 16)
        val sources = subframes.values.filter { it.start == sfStart }
        val w = OsnmaBitWriter()
        for (i in keyPages()) {
            val from = maxOf(keyFrom - i * MACK_PAGE_BITS, 0)
            val until = minOf(keyFrom + lk - i * MACK_PAGE_BITS, MACK_PAGE_BITS)
            // Only the key bits are compared: the rest of the first and last page is different on each satellite
            val piece = sources.mapNotNull { it.mackWord(i) }.map { (it shr (MACK_PAGE_BITS - until)) and ((1L shl (until - from)) - 1) }
                .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: return
            w.write(piece, until - from)
        }
        val key = w.toByteArray()
        if (key.contentEquals(lastUnusableKey)) return
        if (tryVerifyDisclosedKey(sfStart, key, nowMillis, assembled = true)) processPendingTagsAround(sfStart, nowMillis)
        else lastUnusableKey = key
    }

    /**
     * The time rule of [isSubframeTimeAcceptable] for one page. It is never looser: a page of the subframe is received
     * before the subframe ends.
     */
    private fun isPageTimeAcceptable(pageStart: Long, nowMillis: Long): Boolean = isSubframeTimeAcceptable(pageStart + 2, nowMillis)

    private fun isSubframeTimeAcceptable(subframeEndGst: Long, nowMillis: Long): Boolean {
        val clockGst = GstTime.fromUtcMillis(nowMillis + (clockOffsetSeconds * 1000).toLong()).totalSeconds
        return abs(subframeEndGst - clockGst) <= MAX_TESLA_SYNC_OFFSET_SECONDS
    }

    private fun readBroadcastKrootParameters(block0: ByteArray) {
        bcastMacFunction = u8(block0, 1) and 0x03
        decodeKeySizeBits((u8(block0, 2) shr 4) and 0x0F).takeIf { it > 0 }?.let { bcastKeySizeBits = it }
        decodeTagSizeBits(u8(block0, 2) and 0x0F).takeIf { it > 0 }?.let { bcastTagSizeBits = it }
    }

    private fun tryActivateDsmKroot(dsmId: Int, nowMillis: Long) {
        val key = publicKey ?: return
        val received = dsmKroots[dsmId]?.takeIf { it.have[0] } ?: return
        val expected = decodeNbDk((u8(received.data, 0) shr 4) and 0x0F)
        if (expected == 0 || !received.has(0, expected * 13)) return
        val dsm = received.data.copyOf(expected * 13)
        if (hasVerifiedKroot && dsm.contentEquals(activeDsmKroot) || dsm.contentEquals(nextDsmKroot)) return
        verifyAndActivateDsmKroot(dsm, key, nowMillis)
    }

    private data class MackLayout(val tagCount: Int, val tagBits: Int, val keyBits: Int)

    /** From the verified KROOT, or from the broadcast one before that (consistency check only). */
    private fun mackLayout(): MackLayout? {
        val lt = if (hasVerifiedKroot) tagSizeBits else bcastTagSizeBits
        val lk = if (hasVerifiedKroot) keySizeBits else bcastKeySizeBits
        val nt = (MACK_BITS - lk) / (lt + 16)
        return if (nt < 1 || nt * (lt + 16) + lk > MACK_BITS) null else MackLayout(nt, lt, lk)
    }

    /** [has] says whether the pages of the tag with that index arrived. */
    private fun parseMack(mack: ByteArray, nt: Int, lt: Int, has: (Int) -> Boolean): Mack {
        // MACK = Tag0 (lt) | MACSEQ (12) | COP (4) | (nt-1) x [Tag (lt) | PRN_D (8) | ADKD (4) | COP (4)] | Key (lk) | pad
        val tags = (1 until nt).filter(has).map { i ->
            val off = i * (lt + 16)
            val info = OsnmaBits.read(mack, off + lt, 16).toInt()
            MackTag(i, OsnmaBits.read(mack, off, lt), (info shr 8) and 0xFF, (info shr 4) and 0x0F, info and 0x0F)
        }
        return Mack(if (has(0)) OsnmaBits.read(mack, 0, lt) else null, OsnmaBits.read(mack, lt + 12, 4).toInt(), tags)
    }

    // ---------- TESLA chain ----------

    /** Hashes a key disclosed in subframe [from] back to subframe [to]. */
    private fun hashDown(key: ByteArray, from: Long, to: Long): ByteArray {
        var cur = key
        var t = from
        while (t > to) {
            t -= SUBFRAME_SECONDS
            cur = teslaStep(cur, t, alpha, keySizeBits / 8)
        }
        return cur
    }

    /** [assembled]: put together from several satellites, so a mismatch is not evidence against the signal. */
    private fun tryVerifyDisclosedKey(keyStart: Long, key: ByteArray, nowMillis: Long, assembled: Boolean = false): Boolean {
        if (!hasVerifiedKroot) return false
        val lastStart = lastVerifiedKeyStart
        val ok = if (lastStart != null && keyStart >= lastStart && (keyStart - lastStart) / SUBFRAME_SECONDS <= 240) {
            hashDown(key, keyStart, lastStart).contentEquals(lastVerifiedKey)
        } else {
            (keyStart - krootGst) / SUBFRAME_SECONDS in 0..5000 && keyStart >= krootGst &&
                hashDown(key, keyStart, krootGst).contentEquals(kroot)
        }

        val keyHex = OsnmaHex.encode(key)
        if (!ok && assembled) return false
        if (!ok) {
            rejectedTeslaKeys++
            record(
                OsnmaLiveEventKind.TESLA_KEY_REJECTED,
                "TESLA key REJECTED (does not hash to the verified chain) · subframe ${formatGst(keyStart)} · key $keyHex",
                nowMillis
            )
            return false
        }
        verifiedKeys[keyStart] = key
        verifiedTeslaKeys++
        record(OsnmaLiveEventKind.TESLA_KEY_VERIFIED, "TESLA key verified · subframe ${formatGst(keyStart)} · key $keyHex", nowMillis)
        if (lastStart == null || keyStart > lastStart) {
            lastVerifiedKeyStart = keyStart
            lastVerifiedKey = key
        }
        return true
    }

    private fun onKrootActivated(sameChain: Boolean, nowMillis: Long) {
        if (!sameChain) {
            verifiedKeys.clear()
            // Keys disclosed before the new chain began belong to the old one
            disclosedKeys.headMap(krootGst, true).clear()
        }
        lastVerifiedKeyStart = null
        // Re-check keys and tags that arrived before the KROOT could be verified. Keys older than the KROOT
        // cannot be checked against it.
        for ((start, keys) in disclosedKeys) {
            if (start < krootGst || start in verifiedKeys) continue
            keys.any { tryVerifyDisclosedKey(start, it, nowMillis) }
        }
        lastUnusableKey = null
        subframes.values.map { it.start }.distinct().filter { it >= krootGst }.sorted().forEach { tryAssembledKey(it, nowMillis) }
        pendingTags.keys.toList().forEach { processPendingTags(it, nowMillis) }
    }

    // ---------- Tags ----------

    /**
     * Verifies the queued tags of subframe [sfStart]: Tag0, ADKD=0 and ADKD=4 with the key disclosed in
     * sfStart + 30, ADKD=12 with the key disclosed in sfStart + [SLOW_MAC_KEY_DELAY_SECONDS].
     */
    private fun processPendingTags(sfStart: Long, nowMillis: Long) {
        val entries = pendingTags[sfStart] ?: return
        for (slow in listOf(false, true)) {
            val keyStart = sfStart + if (slow) SLOW_MAC_KEY_DELAY_SECONDS else SUBFRAME_SECONDS
            val verifiedKey = verifiedKeys[keyStart]
            val broadcastKey = disclosedKeys[keyStart]?.firstOrNull()
            for (entry in entries) {
                if (slow && entry.mack.tags.none { it.adkd == 12 }) continue
                if (verifiedKey != null) {
                    if (entry.timeOk && macFunction == 0 && !(if (slow) entry.slowAuthenticationDone else entry.authenticationDone)) {
                        if (slow) entry.slowAuthenticationDone = true else entry.authenticationDone = true
                        verifyTags(entry, verifiedKey, tagSizeBits, true, slow, nowMillis)
                    }
                } else if (broadcastKey != null && bcastMacFunction == 0 && !entry.incomplete &&
                    !(if (slow) entry.slowConsistencyDone else entry.consistencyDone)
                ) {
                    if (slow) entry.slowConsistencyDone = true else entry.consistencyDone = true
                    verifyTags(entry, broadcastKey, bcastTagSizeBits, false, slow, nowMillis)
                }
            }
        }
    }

    private fun verifyTags(entry: PendingTags, key: ByteArray, lt: Int, authenticated: Boolean, slow: Boolean, nowMillis: Long) {
        if (slow) {
            entry.mack.tags.filter { it.adkd == 12 }.forEach { verifyOneTag(entry, key, lt, it, authenticated, nowMillis) }
            return
        }
        // Tag0 authenticates the transmitting satellite's own ADKD=0 data (CTR = 1)
        entry.mack.tag0?.let { verifyOneTag(entry, key, lt, MackTag(0, it, entry.prnA, 0, entry.mack.cop0), authenticated, nowMillis) }
        // Reserved ADKD values are ignored
        entry.mack.tags.filter { it.adkd == 0 || it.adkd == 4 }
            .forEach { verifyOneTag(entry, key, lt, it, authenticated, nowMillis) }
    }

    private fun verifyOneTag(
        entry: PendingTags, key: ByteArray, lt: Int, tag: MackTag, authenticated: Boolean, nowMillis: Long
    ) {
        val prnD = tag.prnD
        if (prnD !in 1..36 || authenticated && tag.index in entry.authenticatedTags) return

        // m = [PRN_D (8)] || PRN_A (8) || GST_SF (32) || CTR (8) || NMAS (2) || NavData || zero padding
        val w = OsnmaBitWriter()
        if (tag.index != 0) w.write(prnD.toLong(), 8)
        w.write(entry.prnA.toLong(), 8)
        w.write(gstWord(entry.subframeStart), 32)
        w.write((tag.index + 1).toLong(), 8)
        w.write(entry.nmas.toLong(), 2)
        val isDummy = tag.cop == 0
        val fresh = if (isDummy) {
            // Dummy tag, computed over zeros instead of the navigation data (ICD v1.1 Sections 4.2.1.2 and 6.7),
            // for example from satellites that are out of service. It says nothing about the broadcast data.
            for (seg in segments(tag.adkd)) repeat(seg.length) { w.write(0L, 1) }
            true
        } else {
            appendNavData(w, prnD, tag.adkd, entry.subframeStart) ?: return
        }

        val match = OsnmaBits.read(OsnmaCrypto.hmacSha256(key, w.toByteArray()), 0, lt) == tag.tag
        val label = "${formatSvid(prnD)} ADKD=${tag.adkd} Tag${tag.index} from ${formatSvid(entry.prnA)} · " +
            "subframe ${formatGst(entry.subframeStart)}"

        if (isDummy && match) {
            if (authenticated) entry.authenticatedTags.add(tag.index)
            record(OsnmaLiveEventKind.TAG_DUMMY, "Dummy tag, as intended (navigation data NOT authenticated) · $label", nowMillis)
            return
        }

        if (!authenticated) {
            if (match) consistentUnauthenticatedTags++ else inconsistentUnauthenticatedTags++
            record(
                if (match) OsnmaLiveEventKind.TAG_CONSISTENT_UNAUTHENTICATED else OsnmaLiveEventKind.TAG_INCONSISTENT_UNAUTHENTICATED,
                "Tag ${if (match) "HMAC-consistent" else "HMAC-INCONSISTENT"} with the broadcast key " +
                    "(NOT authenticated: no verified KROOT) · $label",
                nowMillis
            )
            return
        }

        if (match) {
            entry.authenticatedTags.add(tag.index)
            verifiedTags++
            record(OsnmaLiveEventKind.TAG_AUTHENTICATED, "Tag AUTHENTICATED · $label", nowMillis)
            if (tag.adkd == 12) {
                verifiedSlowMacTags++
                satellites.getOrPut(prnD) { Tracker() }.lastSlowMacMillis = nowMillis
            }
            if (tag.adkd == 0) {
                satellites.getOrPut(prnD) { Tracker() }.lastAuthenticatedMillis = nowMillis
                storeAuthenticatedEphemeris(prnD, entry.subframeStart, nowMillis)
            }
        } else if (entry.incomplete) {
            inconclusiveTags++
            record(OsnmaLiveEventKind.TAG_INCONCLUSIVE, "Tag inconclusive (subframe with missing pages) · $label", nowMillis)
        } else if (fresh) {
            failedTags++
            record(OsnmaLiveEventKind.TAG_FAILED, "Tag FAILED (possible tampering) · $label", nowMillis)
        } else {
            // The navigation data copy is older than the tag's subframe: a mismatch may just be a data update
            inconclusiveTags++
            record(
                OsnmaLiveEventKind.TAG_INCONCLUSIVE,
                "Tag inconclusive (navigation data older than the tag's subframe) · $label",
                nowMillis
            )
        }
    }

    // ---------- DSM-KROOT ----------

    /** Verifies a complete DSM-KROOT (ECDSA P-256 signature and P_DK padding) against the local public key. */
    private fun verifyAndActivateDsmKroot(dsm: ByteArray, key: ByteArray, nowMillis: Long) {
        // Byte 0: NB_DK|PKID · 1: CIDKR|res|HF|MF · 2: KS|TS · 3: MACLT · 4-5: res|WN_K · 6: TOWH_K
        // 7..12: alpha · 13..: KROOT · then DS (64 bytes, r||s) · then P_DK
        val keyBits = decodeKeySizeBits((u8(dsm, 2) shr 4) and 0x0F)
        val tagBits = decodeTagSizeBits(u8(dsm, 2) and 0x0F)
        if (keyBits == 0 || tagBits == 0) return
        val krootOffset = 13
        val dsOffset = krootOffset + keyBits / 8
        val pdkOffset = dsOffset + 64
        if (pdkOffset > dsm.size) return
        val signature = dsm.copyOfRange(dsOffset, pdkOffset)

        // Signed message M = NMA header (1 byte) || DSM-KROOT bytes 1 .. KROOT end. A header change may arrive
        // between blocks, so the usual header values are tried after the one last seen.
        val signed = dsm.copyOf(dsOffset)
        val seenHeader = latestNmaHeader?.rawByte ?: 0x82
        val header = (listOf(seenHeader) + listOf(0x82, 0x92, 0xA2, 0xB2, 0x42, 0x80, 0x84)).distinct().firstOrNull {
            signed[0] = it.toByte()
            P256.verify(key, signed, signature)
        }
        if (header == null) {
            recordKrootRejection(dsm, "ECDSA P-256 signature does not verify with the local public key", nowMillis)
            return
        }
        latestNmaHeader = OsnmaNmaHeader(header)

        val expectedPadding = OsnmaCrypto.sha256(signed, signature)
        val padding = dsm.copyOfRange(pdkOffset, dsm.size)
        if (!padding.contentEquals(expectedPadding.copyOf(padding.size))) {
            recordKrootRejection(dsm, "P_DK padding mismatch", nowMillis)
            return
        }

        val start = dsmKrootGst(dsm)
        val now = latestSubframeStart
        if (OsnmaNmaHeader(header).nmas == OsnmaNmaStatus.DONT_USE) {
            // The chain of this message is ready for when the status is operational again
            discardAuthentication(nowMillis)
        } else if (!isSameChain(dsm)) {
            if (hasVerifiedKroot && start < krootGst) {
                recordKrootRejection(dsm, "it belongs to an earlier TESLA chain than the one in force", nowMillis)
                return
            }
            if (now != null && now <= start) {
                // End of chain (Receiver Guidelines v1.3, Table 2): the current chain stays in use until the new one applies
                nextDsmKroot = dsm
                record(OsnmaLiveEventKind.KROOT_VERIFIED, "DSM-KROOT of the next TESLA chain verified · in force from ${formatGst(start + SUBFRAME_SECONDS)}", nowMillis)
                return
            }
        }
        activateDsmKroot(dsm, nowMillis)
    }

    private fun isSameChain(dsm: ByteArray): Boolean = activeDsmKroot?.let { old ->
        (u8(old, 1) shr 6) == (u8(dsm, 1) shr 6) && old.copyOfRange(7, 13).contentEquals(dsm.copyOfRange(7, 13))
    } == true

    /**
     * NMA status "Don't use" (Receiver Guidelines v1.3, Table 3): the chain or key in use may be compromised, so the
     * verified keys, the waiting tags and every authentication until now stop counting.
     */
    private fun discardAuthentication(nowMillis: Long) {
        verifiedKeys.clear()
        disclosedKeys.clear()
        pendingTags.clear()
        nextDsmKroot = null
        val trusted = ephemerides.isNotEmpty() || satellites.values.any { it.lastAuthenticatedMillis != null || it.lastSlowMacMillis != null }
        if (!trusted) return
        ephemerides.clear()
        satellites.values.forEach {
            it.lastAuthenticatedMillis = null
            it.lastSlowMacMillis = null
        }
        record(OsnmaLiveEventKind.OSNMA_DONT_USE, "Galileo broadcasts the OSNMA status \"Don't use\": earlier authentications are discarded", nowMillis)
    }

    /** Puts a DSM-KROOT whose signature and padding were verified in force. */
    private fun activateDsmKroot(dsm: ByteArray, nowMillis: Long) {
        val keyBits = decodeKeySizeBits((u8(dsm, 2) shr 4) and 0x0F)
        val tagBits = decodeTagSizeBits(u8(dsm, 2) and 0x0F)
        val krootOffset = 13
        val dsOffset = krootOffset + keyBits / 8
        val wnK = ((u8(dsm, 4) and 0x0F) shl 8) or u8(dsm, 5)
        val towhK = u8(dsm, 6)
        // The hourly DSM-KROOT of the same chain (CIDKR, alpha) keeps the keys already verified
        val sameChain = isSameChain(dsm)
        if (dsm.contentEquals(nextDsmKroot)) nextDsmKroot = null
        activeDsmKroot = dsm
        kroot = dsm.copyOfRange(krootOffset, dsOffset)
        alpha = dsm.copyOfRange(7, krootOffset)
        krootGst = dsmKrootGst(dsm)
        keySizeBits = keyBits
        tagSizeBits = tagBits
        macFunction = u8(dsm, 1) and 0x03
        hasVerifiedKroot = true
        record(
            OsnmaLiveEventKind.KROOT_VERIFIED,
            "DSM-KROOT verified (ECDSA P-256 with local public key PKID ${publicKeyId ?: "--"}) · KROOT ${OsnmaHex.encode(kroot)} · " +
                "WN_K $wnK TOWH_K $towhK · key $keyBits b · tag $tagBits b",
            nowMillis
        )
        onKrootActivated(sameChain, nowMillis)
    }

    private fun recordKrootRejection(dsm: ByteArray, reason: String, nowMillis: Long) {
        if (dsm.contentEquals(lastRejectedDsmKroot)) return
        lastRejectedDsmKroot = dsm
        record(OsnmaLiveEventKind.KROOT_REJECTED, "DSM-KROOT REJECTED: $reason", nowMillis)
    }

    // ---------- Authenticated ephemeris ----------

    /** Keeps the ephemeris decoded from exactly the words an authenticated ADKD=0 tag covered. */
    private fun storeAuthenticatedEphemeris(prnD: Int, sfStart: Long, nowMillis: Long) {
        val words = (1..5).map { latestNavWord(sfStart, prnD, it)?.data ?: return }
        val eph = GalileoEphemerisDecoder.decode(prnD, words) ?: return
        val existing = ephemerides[prnD]
        if (existing != null && existing.authenticatedSubframeGst > sfStart) return
        ephemerides[prnD] = AuthenticatedEphemeris(eph, sfStart, nowMillis)
        if (existing?.ephemeris?.iodNav != eph.iodNav) {
            record(
                OsnmaLiveEventKind.EPHEMERIS_AUTHENTICATED,
                "Ephemeris AUTHENTICATED · ${formatSvid(prnD)} IODnav ${eph.iodNav} toe ${eph.toe.toLong()} s · " +
                    "healthy ${eph.isHealthy} · subframe ${formatGst(sfStart)}",
                nowMillis
            )
        }
    }

    private fun record(kind: OsnmaLiveEventKind, message: String, atMillis: Long) {
        if (events.size < MAX_QUEUED_EVENTS) events.add(OsnmaLiveEvent(atMillis, kind, message))
    }

    private fun prune(currentSfStart: Long) {
        subframes.keys.removeAll { it.second < currentSfStart - 300 }
        // ADKD=12 tags wait eleven subframes for their key
        val threshold = currentSfStart - SLOW_MAC_KEY_DELAY_SECONDS - 2 * SUBFRAME_SECONDS
        pendingTags.headMap(threshold).clear()
        disclosedKeys.headMap(threshold).clear()
        verifiedKeys.headMap(threshold).clear()
    }
}
