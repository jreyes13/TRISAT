package com.example.myapplication.data.gnss.osnma

import com.example.myapplication.data.gnss.engine.ParsedGalileoINavPage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException


data class LiveOsnmaUiState(
    val anchors: EuspaTrustAnchors? = null,
    val keyStatusText: String = NO_KEYS,
    val summary: OsnmaLiveSummary = OsnmaLiveSummary(),
    /** Latest verification events, oldest first. */
    val events: List<OsnmaLiveEvent> = emptyList(),
    val fix: AuthenticatedPositionFix? = null,
    val pvtStatusText: String = WAITING,
    /** First fix computed from authenticated navigation data, green or not. */
    val firstFixAtMillis: Long? = null,
    /** First fix that was green (PositionTrust.isAdmissible): the session's first authenticated position. */
    val firstAuthenticatedFixAtMillis: Long? = null,
    val rawxEpochs: Int = 0,
    /** First and latest I/NAV page from the current receiver. */
    val firstPageAtMillis: Long? = null,
    val lastPageAtMillis: Long? = null,
    /** Weakest E1 signal used for the authenticated position, chosen in Settings. */
    val minCnoDbHz: Int = LiveOsnmaSession.DEFAULT_MIN_CNO,
    /** From this C/N0 a signal is strong enough for a position shown in green. */
    val strongCnoDbHz: Int = PvtProfile.PHONE.strongCnoDbHz,
    /** Log time of a session log replay; null for live data. The UI uses it instead of the wall clock. */
    val replayClockMillis: Long? = null
) {
    internal companion object {
        const val NO_KEYS = "No public key loaded: live OSNMA authentication is off."
        const val WAITING = "Waiting for OSNMA-authenticated ephemerides and raw pseudoranges."
    }
}

/**
 * Live OSNMA verification and the OSNMA-authenticated Galileo position, for the phone's own GNSS chip and for
 * external receivers. Thread-safe: USB, UDP and main-thread callbacks all end up here.
 *
 * Only pages and ranges from a real receiver may be fed in; the simulator must never reach this class.
 * A replay of a recorded session runs in its own instance ([forReplay]): it is never mixed with live data.
 */
class LiveOsnmaSession(
    private val keyStore: EuspaKeyFileStore,
    val log: SessionLog,
    minCnoDbHz: Int = DEFAULT_MIN_CNO,
    private var verifier: OsnmaLiveVerifier = OsnmaLiveVerifier(),
    /** Wall clock, or the log clock during a replay. */
    private val clock: () -> Long = System::currentTimeMillis,
    /** False for a replay: it starts cold and never saves a DSM-KROOT for the next live start. */
    private val persistent: Boolean = true,
    /** Records the quality of the device clock in the log (audit F18); null in a replay. */
    private val clockEvidence: ClockEvidence? = null
) {
    private val lock = Any()
    private var profile = PvtProfile.PHONE
    private var solver = WeakSignalPvtSolver(profile, minCnoDbHz)
    private var lastLoggedStatus: OsnmaLiveStatus? = null
    private var lastLoggedNoFixReason: String? = null
    private var hasPages = false
    private var savedDsmKroot: ByteArray? = null

    private val _state = MutableStateFlow(
        LiveOsnmaUiState(minCnoDbHz = minCnoDbHz, replayClockMillis = if (persistent) null else clock())
    )
    val state: StateFlow<LiveOsnmaUiState> = _state.asStateFlow()

    // ---------- Trust anchors ----------

    /** Loads EUSPA XML files. On success they are kept on the device and restored at the next start. */
    fun loadKeys(merkleTreeXml: ByteArray?, publicKeyXml: ByteArray?): Boolean = synchronized(lock) {
        if (!applyKeys(merkleTreeXml, publicKeyXml, "Loaded")) return false
        try {
            keyStore.save(merkleTreeXml, publicKeyXml)
        } catch (e: IOException) {
            _state.value = _state.value.copy(keyStatusText = _state.value.keyStatusText + " · could not be saved: ${e.message}")
        }
        true
    }

    /** Re-verifies and loads the files saved by an earlier session. */
    fun restoreKeys() = synchronized(lock) {
        val (merkle, publicKey) = keyStore.load()
        if (merkle != null || publicKey != null) applyKeys(merkle, publicKey, "Restored")
    }

    private fun applyKeys(merkle: ByteArray?, publicKey: ByteArray?, verb: String): Boolean {
        val anchors = try {
            EuspaOsnmaXmlLoader.load(merkle, publicKey)
        } catch (e: EuspaKeyException) {
            // Keys already in use stay in use
            _state.value = _state.value.copy(keyStatusText = "Rejected: ${e.message}")
            log.write("SYS", "[EUSPA] Trust anchors rejected: ${e.message}")
            return false
        }
        val previous = _state.value.anchors
        if (previous != null && previous.publicKeyCompressedHex != anchors.publicKeyCompressedHex) {
            // Nothing verified with the old key may count for the new one
            verifier = OsnmaLiveVerifier()
            clearSession()
        }
        verifier.applyTrustAnchors(anchors, clock())
        keyStore.dsmKroot?.takeIf { persistent }?.let {
            if (verifier.restoreDsmKroot(it, clock())) {
                savedDsmKroot = it
                log.write("SYS", "[OSNMA] Saved DSM-KROOT verified again: warm start")
                // The signed message itself, so a replay or the web certifier can verify it with the EUSPA key
                log.write("OSNMA-DSM", "$DSM_KROOT_PREFIX${OsnmaHex.encode(it)} · saved by an earlier session, signature verified again with the local EUSPA key")
            }
        }
        _state.value = _state.value.copy(anchors = anchors, keyStatusText = "$verb: ${anchors.summary}")
        log.write("SYS", "[EUSPA] Trust anchors loaded: ${anchors.summary}")
        refresh()
        return true
    }

    /** Forgets the keys and everything that was verified with them. */
    fun forgetKeys() = synchronized(lock) {
        keyStore.clear()
        savedDsmKroot = null
        verifier = OsnmaLiveVerifier()
        clearSession()
        _state.value = _state.value.copy(anchors = null, keyStatusText = LiveOsnmaUiState.NO_KEYS)
        log.write("SYS", "[EUSPA] Trust anchors removed")
        refresh()
    }

    // ---------- Receivers ----------

    /** Called when the receiver changes: nothing from the previous one may be combined with the new one. */
    fun onReceiverChanged(newProfile: PvtProfile, description: String) = synchronized(lock) {
        profile = newProfile
        verifier.reset()
        clearSession()
        applyThreshold(_state.value.minCnoDbHz)
        log.write("SYS", "Receiver mode: $description")
        refresh()
    }

    private fun clearSession() {
        hasPages = false
        lastLoggedNoFixReason = null
        _state.value = _state.value.copy(
            events = emptyList(), fix = null, firstFixAtMillis = null, firstAuthenticatedFixAtMillis = null, rawxEpochs = 0, pvtStatusText = LiveOsnmaUiState.WAITING,
            firstPageAtMillis = null, lastPageAtMillis = null
        )
    }

    /** One live Galileo E1-B I/NAV page; [payloadHex] is the page as received, for the log. */
    fun onInavPage(page: ParsedGalileoINavPage, payloadHex: String, receivedAtMillis: Long) = synchronized(lock) {
        hasPages = true
        logClock()
        log.write("INAV", SessionLog.inavLine(page, payloadHex), receivedAtMillis)
        verifier.ingest(page, receivedAtMillis)
        _state.value = _state.value.copy(
            firstPageAtMillis = _state.value.firstPageAtMillis ?: receivedAtMillis, lastPageAtMillis = receivedAtMillis
        )
        refresh()
    }

    /** One epoch of pseudoranges. [rawText] is what the log keeps, so that fixes can be recomputed offline. */
    fun onRawxEpoch(epoch: RawxEpoch, reference: ReferencePosition?, rawText: String) = synchronized(lock) {
        val at = epoch.receivedAtMillis
        logClock()
        log.write("RAWX", rawText, at)
        val state = _state.value.copy(rawxEpochs = _state.value.rawxEpochs + 1)
        val authenticated = verifier.authenticatedEphemerides()
        if (authenticated.isEmpty()) {
            _state.value = state.copy(
                pvtStatusText = if (state.anchors == null) {
                    "Load the public key files in Settings: without them no ephemeris can be authenticated."
                } else {
                    "Pseudoranges received; no OSNMA-authenticated ephemeris yet (needs a verified DSM-KROOT and ADKD=0 tags)."
                }
            )
            logNoFix("no OSNMA-authenticated ephemeris", 0, at)
            return@synchronized
        }
        when (val result = solver.solve(epoch, authenticated, reference)) {
            is GalileoPvtSolver.Result.Fix -> {
                val fix = result.fix
                val admissible = PositionTrust.isAdmissible(fix)
                if (state.firstFixAtMillis == null) {
                    log.write(
                        "AUTH-PVT",
                        "FIRST fix from authenticated navigation data (minimum E1 C/N0 ${state.minCnoDbHz} dB-Hz)", at
                    )
                }
                if (admissible && state.firstAuthenticatedFixAtMillis == null) {
                    log.write(
                        "AUTH-PVT",
                        "FIRST authenticated Galileo fix of the session (minimum E1 C/N0 ${state.minCnoDbHz} dB-Hz)", at
                    )
                }
                lastLoggedNoFixReason = null
                log.write("AUTH-PVT", SessionLog.fixLine(fix), at)
                _state.value = state.copy(
                    fix = fix,
                    firstFixAtMillis = state.firstFixAtMillis ?: at,
                    firstAuthenticatedFixAtMillis = state.firstAuthenticatedFixAtMillis ?: at.takeIf { admissible },
                    pvtStatusText = "${fix.usedSvids.size} authenticated SVs · ${fix.mode.label} · ${fix.consistency.label}" +
                        if (fix.approximate) " · approximate (weak signals)" else ""
                )
            }
            is GalileoPvtSolver.Result.NoFix -> {
                logNoFix(result.reason, authenticated.size, at)
                _state.value = state.copy(
                    fix = state.fix?.takeIf { at - it.receivedAtMillis <= MAX_FIX_AGE_MS },
                    pvtStatusText = "No authenticated fix: ${result.reason}"
                )
            }
        }
    }

    /** Refreshes what depends on the clock (expiry of authentications and of the last fix). */
    fun tick(nowMillis: Long = clock()) = synchronized(lock) {
        val fix = _state.value.fix
        if (fix != null && nowMillis - fix.receivedAtMillis > MAX_FIX_AGE_MS) {
            _state.value = _state.value.copy(fix = null, pvtStatusText = "No authenticated fix: no new pseudoranges")
        }
        refresh(nowMillis)
    }

    /** Weaker signals are more often reflected: they give a position sooner, marked as approximate. */
    fun setMinCno(minCnoDbHz: Int) = synchronized(lock) {
        applyThreshold(minCnoDbHz)
        lastLoggedNoFixReason = null
        log.write("SYS", "[AUTH-PVT] Minimum E1 C/N0 for the authenticated position: $minCnoDbHz dB-Hz")
    }

    private fun applyThreshold(minCnoDbHz: Int) {
        solver = WeakSignalPvtSolver(profile, minCnoDbHz)
        _state.value = _state.value.copy(minCnoDbHz = minCnoDbHz, strongCnoDbHz = profile.strongCnoDbHz)
    }

    private fun refresh(nowMillis: Long = clock()) {
        val newEvents = verifier.drainEvents()
        newEvents.forEach { log.write("OSNMA", "${it.kind.logName}: ${it.message}", it.atMillis) }
        if (newEvents.any { it.kind == OsnmaLiveEventKind.KROOT_VERIFIED }) {
            verifier.verifiedDsmKroot()?.takeIf { persistent && !it.contentEquals(savedDsmKroot) }?.let {
                savedDsmKroot = it
                keyStore.dsmKroot = it
            }
        }
        val summary = verifier.summary(hasPages, nowMillis)
        _state.value = _state.value.copy(
            summary = summary,
            replayClockMillis = if (persistent) null else nowMillis,
            events = if (newEvents.isEmpty()) _state.value.events else (_state.value.events + newEvents).takeLast(MAX_EVENTS)
        )
        if (summary.status != lastLoggedStatus) {
            lastLoggedStatus = summary.status
            log.write("OSNMA-STATUS", "${summary.status.logLabel} · ${summary.detailText}")
        }
    }

    /** The phone's own clock drift, to judge the jump limit with real data. A jump is written at once. */
    fun logPhoneClock(driftNsPerS: Double?, uncertaintyNsPerS: Double?, discontinuities: Int, jumpNsPerS: Double? = null) = synchronized(lock) {
        val now = System.nanoTime()
        val newJump = jumpNsPerS != null && !clockJumpLogged
        clockJumpLogged = jumpNsPerS != null
        if (!newJump && lastPhoneClockLog?.let { now - it < PHONE_LOG_INTERVAL_NS } == true) return@synchronized
        lastPhoneClockLog = now
        log.write("PHONE-CLOCK", SessionLog.phoneClockLine(driftNsPerS, uncertaintyNsPerS, discontinuities, jumpNsPerS))
    }

    /** The phone's own speed with its error margin. The position is left out on purpose. */
    fun logPhoneSpeed(speedMps: Float, speedAccuracyMps: Float?, accuracyM: Float) = synchronized(lock) {
        val now = System.nanoTime()
        if (lastPhoneSpeedLog?.let { now - it < PHONE_LOG_INTERVAL_NS } == true) return@synchronized
        lastPhoneSpeedLog = now
        log.write("PHONE-SPEED", SessionLog.phoneSpeedLine(speedMps, speedAccuracyMps, accuracyM))
    }

    private var lastPhoneClockLog: Long? = null
    private var clockJumpLogged = false
    private var lastPhoneSpeedLog: Long? = null

    private fun logClock() {
        clockEvidence?.next()?.let { (at, line) -> log.write("CLOCK", line, at) }
    }

    private fun logNoFix(reason: String, ephemerides: Int, atMillis: Long) {
        if (reason == lastLoggedNoFixReason) return
        lastLoggedNoFixReason = reason
        log.write("AUTH-PVT", "NO FIX · $reason · authenticated ephemerides $ephemerides", atMillis)
    }

    /**
     * A separate session for replaying a recorded log, with the same EUSPA keys and C/N0 limit. It starts cold (no
     * saved DSM-KROOT; a warm start written in the log is replayed through [restoreLoggedDsmKroot]), runs on [logClock], writes nothing to the session log and saves nothing for live use.
     */
    /**
     * Replay only: a signed DSM-KROOT written in the log by a warm start (`[OSNMA-DSM]`). Its ECDSA signature is
     * verified with the local EUSPA key and its age checked on the log's clock, as for a saved one.
     */
    fun restoreLoggedDsmKroot(dsm: ByteArray): Boolean = synchronized(lock) {
        if (persistent) return false
        verifier.restoreDsmKroot(dsm, clock()).also { if (it) refresh() }
    }

    fun forReplay(logClock: () -> Long): LiveOsnmaSession = LiveOsnmaSession(
        keyStore, SessionLog.disabled(), _state.value.minCnoDbHz, OsnmaLiveVerifier(), logClock, persistent = false
    ).also { it.restoreKeys() }

    companion object {
        /** Start of the `[OSNMA-DSM]` log line that carries the signed DSM-KROOT of a warm start, in hex. */
        const val DSM_KROOT_PREFIX = "DSM-KROOT "
        private const val PHONE_LOG_INTERVAL_NS = 10_000_000_000L
        private const val MAX_EVENTS = 300
        private const val MAX_FIX_AGE_MS = 30_000L

        const val DEFAULT_MIN_CNO = 20
        val MIN_CNO_RANGE = 20..35

        /** Directories under the app's private, never backed up storage: the logs contain positions. */
        fun create(baseDirectory: File, minCnoDbHz: Int) = LiveOsnmaSession(
            EuspaKeyFileStore(File(baseDirectory, "euspa")), SessionLog(File(baseDirectory, "Logs")), minCnoDbHz,
            clockEvidence = ClockEvidence.device()
        )
    }
}
