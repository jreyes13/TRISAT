package com.example.myapplication.data.gnss.osnma

enum class LightColor { RED, ORANGE, GREEN, BLUE }

data class StartLight(val label: String, val color: LightColor, val description: String)

/** The receiver's own position, with the Galileo satellites it uses. */
data class ReceiverFix(val hasFix: Boolean = false, val galileoSvids: Set<Int> = emptySet())

/**
 * Formula 1 style start lights, so the user sees that the wait of several minutes is moving. Six lights:
 *  - Key: red without the signed OSNMA root key, orange while it is received, green once it is verified.
 *  - Four satellites: red without OSNMA, orange while OSNMA is received, green when authenticated.
 *  - Position: red without one, blue when it is not authenticated, orange when it uses some authenticated satellite
 *    or is only approximate, green when authenticated. [PositionTrust] alone decides the green one.
 */
data class AuthenticationLights(
    val key: StartLight,
    val satellites: List<StartLight>,
    val position: StartLight,
    val hint: String,
    /** Time since the first Galileo page, until the first authenticated position of the session. */
    val waitedSeconds: Long?
) {
    val all: List<StartLight> get() = listOf(key) + satellites + position

    companion object {
        /** Null when there is nothing to wait for: simulated data, or a failed OSNMA check. */
        fun evaluate(
            state: LiveOsnmaUiState, trust: PositionTrust, receiver: ReceiverFix, isSimulated: Boolean, nowMillis: Long
        ): AuthenticationLights? {
            if (isSimulated || trust.level == PositionTrustLevel.ALERT) return null
            val summary = state.summary
            val hasSignal = summary.activeOsnmaSatellites > 0 &&
                state.lastPageAtMillis?.let { nowMillis - it <= OsnmaLiveVerifier.SIGNAL_TIMEOUT_MS } == true
            val key = when {
                summary.hasVerifiedKroot -> StartLight("Key", LightColor.GREEN, "OSNMA key verified")
                summary.hasTrustedPublicKey && hasSignal ->
                    StartLight("Key ${summary.krootPercent}%", LightColor.ORANGE, "receiving the OSNMA key, ${summary.krootPercent} percent")
                else -> StartLight("Key", LightColor.RED, "no OSNMA key")
            }
            return AuthenticationLights(
                key = key,
                satellites = satelliteLights(state, hasSignal),
                position = positionLight(state, trust, receiver, nowMillis),
                hint = when {
                    trust.level == PositionTrustLevel.AUTHENTICATED -> trust.detail
                    !summary.hasTrustedPublicKey -> "Load the public key in Settings"
                    !hasSignal -> "No Galileo OSNMA signal: go outdoors, with a clear view of the sky"
                    !summary.hasVerifiedKroot -> "Receiving the signed OSNMA root key: ${summary.krootPercent} %"
                    else -> trust.detail
                },
                waitedSeconds = state.firstPageAtMillis?.takeIf { state.firstFixAtMillis == null }
                    ?.let { (nowMillis - it).coerceAtLeast(0L) / 1000 }
            )
        }

        /** Authenticated satellites first, the ones in the position before the others. */
        private fun satelliteLights(state: LiveOsnmaUiState, hasSignal: Boolean): List<StartLight> {
            // Same set as the authenticated position: a recent tag, or an authenticated ephemeris still valid
            val authenticated = if (hasSignal) state.summary.usableSvids else emptyList()
            val recent = state.summary.authenticatedSvids.toSet()
            val receiving = if (hasSignal) state.summary.receivingSvids - authenticated.toSet() else emptyList()
            val inPosition = state.fix?.usedSvids.orEmpty()
            val lights = authenticated.sortedWith(compareBy({ it !in inPosition }, { it })).map {
                val name = OsnmaLiveVerifier.formatSvid(it)
                StartLight(
                    name, LightColor.GREEN,
                    if (it in recent) "$name authenticated" else "$name navigation data authenticated earlier, still valid"
                )
            } + receiving.sorted().map {
                val name = OsnmaLiveVerifier.formatSvid(it)
                StartLight(name, LightColor.ORANGE, "$name receiving OSNMA")
            }
            return List(PositionTrust.MIN_SATELLITES) { i ->
                lights.getOrNull(i) ?: StartLight("Sat ${i + 1}", LightColor.RED, "satellite ${i + 1} without OSNMA")
            }
        }

        private fun positionLight(state: LiveOsnmaUiState, trust: PositionTrust, receiver: ReceiverFix, nowMillis: Long): StartLight {
            val partial = state.fix?.let {
                nowMillis - it.receivedAtMillis <= PositionTrust.MAX_AGE_MS && it.consistency != PvtConsistency.FAILED
            } == true
            return when {
                trust.level == PositionTrustLevel.AUTHENTICATED ->
                    StartLight("Position", LightColor.GREEN, "position authenticated")
                partial || receiver.hasFix && receiver.galileoSvids.any { it in state.summary.usableSvids } ->
                    StartLight("Position", LightColor.ORANGE, "position partly authenticated or approximate")
                receiver.hasFix -> StartLight("Position", LightColor.BLUE, "position not authenticated")
                else -> StartLight("Position", LightColor.RED, "no position")
            }
        }
    }
}
