package com.example.myapplication.data.gnss.model

/** Warnings of the Dashboard. Except for the failed OSNMA check and the mock location, each has innocent causes too. */
enum class ThreatType(
    val title: String,
    val description: String
) {
    SPOOFING_SIMULATOR_DETECTED(
        title = "Unusual signal levels",
        description = "The satellites arrive with nearly equal levels, or stronger than usual. A transmitter of false signals does this; so can chance with few satellites, or a high-gain antenna."
    ),
    RF_JAMMING_ELEVATED(
        title = "Receiver gain reduced",
        description = "The receiver lowered its gain (AGC). Strong interference does this; so can other radio equipment nearby."
    ),
    CLOCK_DRIFT_ANOMALY(
        title = "Clock drift above the limit",
        description = "The receiver clock drifts by more than 100 ns/s. False signals can cause it, but an ordinary phone oscillator can drift this much too."
    ),
    UNAUTHENTICATED_SIGNAL(
        title = "Galileo OSNMA check failed",
        description = "The navigation data received did not pass the OSNMA check. Do not trust the position."
    ),
    LOCATION_MOCK_DETECTED(
        title = "Mock location",
        description = "Android reports that another app supplies the position. It does not come from the receiver."
    ),
    POOR_GEOMETRY_WARNING(
        title = "Poor satellite geometry",
        description = "HDOP above 5: the satellites are close together in the sky, so the position is less precise."
    )
}
