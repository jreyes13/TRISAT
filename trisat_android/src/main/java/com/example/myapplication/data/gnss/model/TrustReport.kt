package com.example.myapplication.data.gnss.model

data class TrustReport(
    val findings: List<ThreatFinding> = emptyList(),
    val threatsDetected: List<ThreatType> = emptyList(),
    val activeThreatWarnings: List<String> = emptyList(),
    /** Null with fewer than four satellites or directions that cannot fix a position. */
    val dop: GeometryDop? = null,
    val isSimulated: Boolean = false,
    val osnmaStatus: OsnmaStatus = OsnmaStatus.NOT_AVAILABLE,
    val intelligenceLogs: List<IntelligenceLogEntry> = emptyList(),
    val timestampMillis: Long = System.currentTimeMillis()
) {
    val overall: ThreatFinding get() = ThreatFinding.overall(findings)
}
