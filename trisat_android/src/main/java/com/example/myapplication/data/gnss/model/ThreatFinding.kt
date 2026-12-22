package com.example.myapplication.data.gnss.model

/**
 * Result of one check. The text names only what was measured: without data the result is NOT_CHECKED, never a good one,
 * and nothing here says that the position is authenticated (that is [com.example.myapplication.data.gnss.osnma.PositionTrust]).
 */
data class ThreatFinding(val title: String, val status: String, val tone: Tone, val details: String) {
    enum class Tone { CLEAR, NOT_CHECKED, CAUTION, ALERT, SIMULATED }

    companion object {
        /** The most serious result. A real alert is never hidden by a simulation. */
        fun overall(findings: List<ThreatFinding>): ThreatFinding {
            fun first(tone: Tone) = findings.firstOrNull { it.tone == tone }
            (first(Tone.ALERT) ?: first(Tone.SIMULATED) ?: first(Tone.CAUTION))?.let { return it }
            val clear = first(Tone.CLEAR) != null
            val unchecked = findings.isEmpty() || first(Tone.NOT_CHECKED) != null
            return when {
                !clear -> ThreatFinding("Overall", "NOT CHECKED", Tone.NOT_CHECKED, "There is no data to check.")
                unchecked -> ThreatFinding("Overall", "NO ALERTS, NOT ALL CHECKED", Tone.NOT_CHECKED, "The checks that could be made raised no alert. The others have no data.")
                else -> ThreatFinding("Overall", "NO ALERTS", Tone.CLEAR, "No check raised an alert.")
            }
        }
    }
}
