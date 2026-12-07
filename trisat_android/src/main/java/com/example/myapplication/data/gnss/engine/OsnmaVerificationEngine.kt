package com.example.myapplication.data.gnss.engine

import com.example.myapplication.data.gnss.model.GalileoInavMessage
import com.example.myapplication.data.gnss.model.OsnmaStatus

class OsnmaVerificationEngine {

    companion object {
        /** A bitwise match older than this no longer vouches for the live signal. */
        const val BITWISE_MATCH_MAX_AGE_MS = 30_000L
    }

    /**
     * Evaluates Galileo OSNMA status from live received I/NAV pages and optional Assisted OSNMA results.
     * Preserves strict provenance: live pages remain UNAUTHENTICATED unless a recent bitwise match
     * against the Assisted OSNMA reference station vouches for them. Android performs no OSNMA
     * cryptography itself, so it never reports VERIFIED or ASSISTED_AUTHENTICATED.
     *
     * Assisted results only count while the client is connected; a mismatch or GST time-spoofing alert
     * latches FAILED for the rest of the session (until reconnect).
     */
    fun verifyOsnma(
        inavMessages: List<GalileoInavMessage>,
        assistedState: AssistedOsnmaUiState? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): OsnmaStatus {
        if (assistedState != null && assistedState.isConnected) {
            if (assistedState.mismatchCount > 0 || assistedState.isTimeSpoofingSuspected) {
                return OsnmaStatus.FAILED
            }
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
