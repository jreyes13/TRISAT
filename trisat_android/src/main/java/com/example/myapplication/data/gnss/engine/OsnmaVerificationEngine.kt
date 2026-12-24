package com.example.myapplication.data.gnss.engine

import com.example.myapplication.data.gnss.model.GalileoInavMessage
import com.example.myapplication.data.gnss.model.OsnmaStatus
import com.example.myapplication.data.gnss.osnma.OsnmaLiveStatus

class OsnmaVerificationEngine {

    companion object {
        /** A bitwise match older than this no longer vouches for the live signal. */
        const val BITWISE_MATCH_MAX_AGE_MS = 30_000L
    }

    /**
     * Evaluates Galileo OSNMA status from live received I/NAV pages, the on-device verifier ([liveStatus])
     * and optional Assisted OSNMA results. Preserves strict provenance: VERIFIED only comes from the
     * on-device cryptographic verification with the local public key. Without it, live pages remain
     * UNAUTHENTICATED unless a recent bitwise match against the Assisted OSNMA reference vouches for them.
     * A tag failure or a disagreement with the reference outranks everything else.
     *
     * Assisted results only count while the client is connected; a mismatch or GST time-spoofing alert
     * latches FAILED for the rest of the session (until reconnect).
     */
    fun verifyOsnma(
        inavMessages: List<GalileoInavMessage>,
        assistedState: AssistedOsnmaUiState? = null,
        nowMillis: Long = System.currentTimeMillis(),
        liveStatus: OsnmaLiveStatus = OsnmaLiveStatus.NOT_AVAILABLE
    ): OsnmaStatus {
        if (liveStatus == OsnmaLiveStatus.TAMPER_DETECTED) return OsnmaStatus.FAILED
        if (assistedState != null && assistedState.isConnected) {
            if (assistedState.mismatchCount > 0 || assistedState.isTimeSpoofingSuspected) {
                return OsnmaStatus.FAILED
            }
        }
        if (liveStatus == OsnmaLiveStatus.AUTHENTICATED) return OsnmaStatus.VERIFIED
        if (assistedState != null && assistedState.isConnected) {
            val lastMatch = assistedState.lastMatchAtMillis
            if (assistedState.matchedCount > 0 && lastMatch > 0L &&
                nowMillis - lastMatch in 0..BITWISE_MATCH_MAX_AGE_MS
            ) {
                return OsnmaStatus.BITWISE_VERIFIED
            }
        }
        return if (inavMessages.any { it.isGalileoInav && it.rawBytes.isNotEmpty() }) {
            OsnmaStatus.UNAUTHENTICATED
        } else {
            OsnmaStatus.NOT_AVAILABLE
        }
    }
}
