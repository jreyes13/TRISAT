package com.example.myapplication.data.gnss.osnma

/** Color of the lights that are on. */
enum class LightsPhase {
    /** Nothing usable is received: all five lights are red. */
    NO_SIGNAL,

    /** One orange light per authenticated satellite; the next one blinks. */
    COUNTING,

    /** Authenticated position: all five lights are green. */
    AUTHENTICATED
}

/**
 * Formula 1 style start lights, so the user sees that the wait of several minutes is moving: all red without a
 * signal, one orange light per authenticated satellite (which also means that the keys are verified), all green
 * with an authenticated position. They show progress only: [PositionTrust] decides whether the position is
 * authenticated, so four satellites alone are four orange lights, never green.
 */
data class AuthenticationLights(
    val phase: LightsPhase,
    /** Satellites behind the orange lights, at most [PositionTrust.MIN_SATELLITES]. */
    val satellites: List<Int>,
    val hint: String,
    /** Time since the first Galileo page, until the first authenticated position of the session. */
    val waitedSeconds: Long?
) {
    /** Lights that are on and not blinking. */
    val lit: Int get() = if (phase == LightsPhase.COUNTING) satellites.size else COUNT

    companion object {
        /** One per satellite needed, and one for the position. */
        const val COUNT = PositionTrust.MIN_SATELLITES + 1

        /** Without pages for this long (one OSNMA subframe) the signal counts as lost. */
        const val SIGNAL_TIMEOUT_MS = 30_000L

        /** Null when there is nothing to wait for: simulated data, or a failed OSNMA check. */
        fun evaluate(state: LiveOsnmaUiState, trust: PositionTrust, isSimulated: Boolean, nowMillis: Long): AuthenticationLights? {
            if (isSimulated || trust.level == PositionTrustLevel.ALERT) return null
            val summary = state.summary
            val satellites = summary.authenticatedSvids.take(PositionTrust.MIN_SATELLITES)
            if (trust.level == PositionTrustLevel.AUTHENTICATED) {
                return AuthenticationLights(LightsPhase.AUTHENTICATED, satellites, trust.detail, null)
            }
            val waited = state.firstPageAtMillis?.takeIf { state.firstFixAtMillis == null }
                ?.let { (nowMillis - it).coerceAtLeast(0L) / 1000 }
            val hasSignal = summary.activeOsnmaSatellites > 0 &&
                state.lastPageAtMillis?.let { nowMillis - it <= SIGNAL_TIMEOUT_MS } == true
            return when {
                !summary.hasTrustedPublicKey ->
                    AuthenticationLights(LightsPhase.NO_SIGNAL, emptyList(), "Load the EUSPA keys in Settings", waited)
                !hasSignal -> AuthenticationLights(
                    LightsPhase.NO_SIGNAL, emptyList(), "No Galileo OSNMA signal: go outdoors, with a clear view of the sky", waited
                )
                !summary.hasVerifiedKroot -> AuthenticationLights(
                    LightsPhase.COUNTING, emptyList(), "Receiving the signed OSNMA root key: ${summary.krootPercent} %", waited
                )
                else -> AuthenticationLights(LightsPhase.COUNTING, satellites, trust.detail, waited)
            }
        }
    }
}
