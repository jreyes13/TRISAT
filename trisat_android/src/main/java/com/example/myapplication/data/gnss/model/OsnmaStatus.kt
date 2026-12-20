package com.example.myapplication.data.gnss.model

enum class OsnmaStatus(
    val label: String,
    val description: String
) {
    VERIFIED(
        label = "AUTHENTICATED (LIVE)",
        description = "Galileo navigation data authenticated on this device: DSM-KROOT signature checked with the local public key, TESLA keys and tags verified."
    ),
    ASSISTED_AUTHENTICATED(
        label = "AUTHENTICATED (ASSISTED)",
        description = "Galileo E1B navigation data authenticated via Assisted OSNMA cryptographic material."
    ),
    BITWISE_VERIFIED(
        label = "BITWISE VERIFIED (2s)",
        description = "Live 40-bit Galileo OSNMA fields matched Assisted OSNMA reference station."
    ),
    UNAUTHENTICATED(
        label = "I/NAV RECEIVED - UNVERIFIED",
        description = "Galileo navigation data was received. Cryptographic verification is pending or unavailable."
    ),
    FAILED(
        label = "AUTH FAILED",
        description = "An OSNMA tag did not match the received navigation data, the bits disagreed with the Assisted OSNMA reference, or GST time spoofing was detected - potential spoofing or meaconing."
    ),
    SIMULATED(
        label = "SIMULATED",
        description = "OSNMA scenario from the simulator."
    ),
    SIMULATED_FAILURE(
        label = "SIMULATED AUTH FAILURE",
        description = "The selected scenario injects an OSNMA failure."
    ),
    NOT_AVAILABLE(
        label = "NO I/NAV DATA",
        description = "No Galileo I/NAV messages are available for OSNMA verification."
    )
}
