package com.example.myapplication.data.gnss.osnma

import java.util.Locale
import kotlin.math.ceil

enum class PositionTrustLevel { NOT_AUTHENTICATED, AUTHENTICATED, CAUTION, ALERT }

/**
 * Answers one question on every screen: is there an OSNMA-authenticated position right now?
 * Independent of the trust score, which rates signals and navigation data, not the position.
 * Same rule on iOS/macOS (`PositionTrust.swift`) and Windows/Linux (`PositionTrust.cs`), including the
 * approximate (amber) position when a used signal is below the strong-signal floor (audit F11).
 *
 * "Authenticated" means computed only from OSNMA-authenticated navigation data: pseudoranges are never
 * cryptographically protected.
 */
data class PositionTrust(val level: PositionTrustLevel, val title: String, val detail: String) {
    companion object {
        const val MAX_AGE_MS = 10_000L
        const val MIN_SATELLITES = 4
        const val MAX_PDOP = 10.0
        private const val NOT_AUTHENTICATED = "POSITION NOT AUTHENTICATED"
        private const val AUTHENTICATED = "OSNMA-AUTHENTICATED POSITION"
        const val NO_REDUNDANCY = "No redundancy check (4 satellites)"
        const val CROSS_CHECKED = "Ranges cross-checked"
        /** Audit F05: one satellite to spare; in the lab sweep a 100 m error in one range passed the test. */
        const val LIMITED_CHECK = "Limited range check (5 satellites): an error of 100 m can go unnoticed"

        /** What the residual test of a green fix is worth, by the satellites it used. */
        fun redundancyText(fix: AuthenticatedPositionFix): String = when {
            fix.consistency == PvtConsistency.NOT_TESTABLE -> NO_REDUNDANCY
            fix.usedSvids.size <= MIN_SATELLITES + 1 -> LIMITED_CHECK
            else -> CROSS_CHECKED
        }

        fun ambiguityText(fix: AuthenticatedPositionFix): String = fix.alternativeSeparationM
            ?.let { String.format(Locale.US, "Another set of satellites also fits, %.0f m away", it) }
            ?: "Too many satellites removed to tell which one was wrong"

        /**
         * True when this fix, while fresh, is green: the first such fix is the session's first authenticated
         * position. A fix that is computed but amber does not count (audit F12).
         */
        fun isAdmissible(fix: AuthenticatedPositionFix): Boolean =
            fix.consistency != PvtConsistency.FAILED && fix.consistency != PvtConsistency.AMBIGUOUS &&
                !fix.approximate && fix.pdop <= MAX_PDOP

        /**
         * PDOP for the session log: rounded up to hundredths, so the logged value passes PDOP <= 10 exactly when
         * the fix did (audit F09). Plain rounding would log 10.004 as 10.00 and let the server call it green.
         */
        fun logPdop(pdop: Double): String = String.format(Locale.US, "%.2f", ceil(pdop * 100.0) / 100.0)

        fun evaluate(state: LiveOsnmaUiState, isSimulated: Boolean, nowMillis: Long): PositionTrust {
            fun no(detail: String) = PositionTrust(PositionTrustLevel.NOT_AUTHENTICATED, NOT_AUTHENTICATED, detail)
            if (isSimulated) return no("Simulated data is never authenticated")
            val summary = state.summary
            if (summary.failedTags > 0) {
                return PositionTrust(
                    PositionTrustLevel.ALERT, "OSNMA CHECK FAILED",
                    "${summary.failedTags} tag(s) did not match the navigation data: do not trust the position"
                )
            }
            val fix = state.fix
            val ageMs = fix?.let { (nowMillis - it.receivedAtMillis).coerceAtLeast(0L) }
            if (fix != null && ageMs != null && ageMs <= MAX_AGE_MS) {
                val offset = fix.horizontalOffsetToReceiverM
                    ?.let { String.format(Locale.US, " · %.1f m from the receiver position", it) }.orEmpty()
                val detail = "${fix.usedSvids.size} authenticated satellites · ${ageMs / 1000} s ago$offset"
                return when {
                    fix.consistency == PvtConsistency.FAILED ->
                        PositionTrust(PositionTrustLevel.CAUTION, NOT_AUTHENTICATED, "The satellite ranges are not consistent · $detail")
                    fix.consistency == PvtConsistency.AMBIGUOUS ->
                        PositionTrust(PositionTrustLevel.CAUTION, "$AUTHENTICATED · AMBIGUOUS", "${ambiguityText(fix)} · $detail")
                    fix.approximate ->
                        PositionTrust(PositionTrustLevel.CAUTION, "$AUTHENTICATED · APPROXIMATE", "Approximate position, weak signals · $detail")
                    !isAdmissible(fix) ->
                        PositionTrust(PositionTrustLevel.CAUTION, "$AUTHENTICATED · WEAK GEOMETRY", detail)
                    // Green also with four or five satellites, but the detail says how little the ranges were checked
                    else -> PositionTrust(PositionTrustLevel.AUTHENTICATED, AUTHENTICATED, "${redundancyText(fix)} · $detail")
                }
            }
            val count = summary.usableSvids.size
            val reason = when {
                !summary.hasTrustedPublicKey -> "Load the public key in Settings"
                !summary.hasVerifiedKroot -> "Waiting for the signed OSNMA root key"
                count < MIN_SATELLITES -> "$count of $MIN_SATELLITES satellites authenticated"
                else -> "$count satellites authenticated, no position: ${state.pvtStatusText.removePrefix("No authenticated fix: ")}"
            }
            return if (state.firstFixAtMillis != null) {
                PositionTrust(PositionTrustLevel.CAUTION, "POSITION AUTHENTICATION LOST", reason)
            } else {
                no(reason)
            }
        }
    }
}
