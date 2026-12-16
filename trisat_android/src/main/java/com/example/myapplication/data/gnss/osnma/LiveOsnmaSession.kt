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
    val firstFixAtMillis: Long? = null,
    val rawxEpochs: Int = 0,
    /** First and latest I/NAV page from the current receiver. */
    val firstPageAtMillis: Long? = null,
    val lastPageAtMillis: Long? = null,
    val acceptWeakSignals: Boolean = false,
    val minCnoDbHz: Int = PvtProfile.PHONE.defaultMinCnoDbHz
) {
    internal companion object {
        const val NO_KEYS = "No EUSPA keys loaded: live OSNMA authentication is off."
        const val WAITING = "Waiting for OSNMA-authenticated ephemerides and raw pseudoranges."
    }
}

/**
 * Live OSNMA verification and the OSNMA-authenticated Galileo position, for the phone's own GNSS chip and for
 * external receivers. Thread-safe: USB, UDP and main-thread callbacks all end up here.
 *
 * Only pages and ranges from a real receiver may be fed in; the simulator must never reach this class.
 */
class LiveOsnmaSession(
    private val keyStore: EuspaKeyFileStore,
    val log: SessionLog,
    acceptWeakSignals: Boolean = false,
    private var verifier: OsnmaLiveVerifier = OsnmaLiveVerifier()
) {
    private val lock = Any()
    private var profile = PvtProfile.PHONE
    private var solver = solverFor(profile, acceptWeakSignals)
    private var lastLoggedStatus: OsnmaLiveStatus? = null
    private var lastLoggedNoFixReason: String? = null
    private var hasPages = false

    private val _state = MutableStateFlow(
        LiveOsnmaUiState(acceptWeakSignals = acceptWeakSignals, minCnoDbHz = minCno(profile, acceptWeakSignals))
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
        verifier.applyTrustAnchors(anchors)
        _state.value = _state.value.copy(anchors = anchors, keyStatusText = "$verb: ${anchors.summary}")
        log.write("SYS", "[EUSPA] Trust anchors loaded: ${anchors.summary}")
        refresh()
        return true
    }

    /** Forgets the keys and everything that was verified with them. */
    fun forgetKeys() = synchronized(lock) {
        keyStore.clear()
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
        applyThreshold(_state.value.acceptWeakSignals)
        log.write("SYS", "Receiver mode: $description")
        refresh()
    }

    private fun clearSession() {
        hasPages = false
        lastLoggedNoFixReason = null
        _state.value = _state.value.copy(
            events = emptyList(), fix = null, firstFixAtMillis = null, rawxEpochs = 0, pvtStatusText = LiveOsnmaUiState.WAITING,
            firstPageAtMillis = null, lastPageAtMillis = null
        )
    }

    /** One live Galileo E1-B I/NAV page; [payloadHex] is the page as received, for the log. */
    fun onInavPage(page: ParsedGalileoINavPage, payloadHex: String, receivedAtMillis: Long) = synchronized(lock) {
        hasPages = true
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
        log.write("RAWX", rawText, at)
        val state = _state.value.copy(rawxEpochs = _state.value.rawxEpochs + 1)
        val authenticated = verifier.authenticatedEphemerides()
        if (authenticated.isEmpty()) {
            _state.value = state.copy(
                pvtStatusText = if (state.anchors == null) {
                    "Load the EUSPA XML files in Settings: without them no ephemeris can be authenticated."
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
                if (state.firstFixAtMillis == null) {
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
                    pvtStatusText = "${fix.usedSvids.size} authenticated SVs · ${fix.mode.label} · ${fix.consistency.label}"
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
    fun tick(nowMillis: Long = System.currentTimeMillis()) = synchronized(lock) {
        val fix = _state.value.fix
        if (fix != null && nowMillis - fix.receivedAtMillis > MAX_FIX_AGE_MS) {
            _state.value = _state.value.copy(fix = null, pvtStatusText = "No authenticated fix: no new pseudoranges")
        }
        refresh(nowMillis)
    }

    /**
     * Weak-signal mode lowers the minimum C/N0 of the authenticated position. Weaker signals are more often
     * reflected, so the position is less accurate; the navigation data is authenticated either way.
     */
    fun setAcceptWeakSignals(accept: Boolean) = synchronized(lock) {
        applyThreshold(accept)
        lastLoggedNoFixReason = null
        log.write(
            "SYS",
            "[AUTH-PVT] Minimum E1 C/N0 for the authenticated position: ${_state.value.minCnoDbHz} dB-Hz" +
                if (accept) " (weak-signal mode)" else ""
        )
    }

    private fun applyThreshold(acceptWeak: Boolean) {
        solver = solverFor(profile, acceptWeak)
        _state.value = _state.value.copy(acceptWeakSignals = acceptWeak, minCnoDbHz = minCno(profile, acceptWeak))
    }

    private fun refresh(nowMillis: Long = System.currentTimeMillis()) {
        val newEvents = verifier.drainEvents()
        newEvents.forEach { log.write("OSNMA", "${it.kind.logName}: ${it.message}", it.atMillis) }
        val summary = verifier.summary(hasPages, nowMillis)
        _state.value = _state.value.copy(
            summary = summary,
            events = if (newEvents.isEmpty()) _state.value.events else (_state.value.events + newEvents).takeLast(MAX_EVENTS)
        )
        if (summary.status != lastLoggedStatus) {
            lastLoggedStatus = summary.status
            log.write("OSNMA-STATUS", "${summary.status.logLabel} · ${summary.detailText}")
        }
    }

    private fun logNoFix(reason: String, ephemerides: Int, atMillis: Long) {
        if (reason == lastLoggedNoFixReason) return
        lastLoggedNoFixReason = reason
        log.write("AUTH-PVT", "NO FIX · $reason · authenticated ephemerides $ephemerides", atMillis)
    }

    companion object {
        private const val MAX_EVENTS = 300
        private const val MAX_FIX_AGE_MS = 30_000L

        private fun minCno(profile: PvtProfile, weak: Boolean) =
            if (weak) profile.weakSignalMinCnoDbHz else profile.defaultMinCnoDbHz

        private fun solverFor(profile: PvtProfile, weak: Boolean) = GalileoPvtSolver(profile, minCno(profile, weak))

        /** Directories under the app's private, never backed up storage: the logs contain positions. */
        fun create(baseDirectory: File, acceptWeakSignals: Boolean) = LiveOsnmaSession(
            EuspaKeyFileStore(File(baseDirectory, "euspa")), SessionLog(File(baseDirectory, "Logs")), acceptWeakSignals
        )
    }
}
