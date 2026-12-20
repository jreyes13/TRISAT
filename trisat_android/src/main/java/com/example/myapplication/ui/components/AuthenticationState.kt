package com.example.myapplication.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.myapplication.data.gnss.model.LocationData
import com.example.myapplication.data.gnss.osnma.AuthenticationLights
import com.example.myapplication.data.gnss.osnma.LiveOsnmaUiState
import com.example.myapplication.data.gnss.osnma.PositionTrust
import com.example.myapplication.data.gnss.osnma.ReceiverFix
import kotlinx.coroutines.delay

/** Evaluated again every second so an old fix never stays green. */
@Composable
fun rememberAuthentication(
    state: LiveOsnmaUiState,
    isSimulated: Boolean,
    location: LocationData = LocationData(),
    galileoInFix: Set<Int> = emptySet()
): Pair<PositionTrust, AuthenticationLights?> {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            now = System.currentTimeMillis()
        }
    }
    // A replay runs on the log's clock and has no receiver position of its own: the live one is never mixed in
    val replayClock = state.replayClockMillis
    val clock = replayClock ?: now
    val trust = PositionTrust.evaluate(state, isSimulated, clock)
    // A receiver that was unplugged leaves its last position behind
    val hasFix = replayClock == null && location.hasSatelliteFix && now - location.timestampMillis <= PositionTrust.MAX_AGE_MS
    val receiver = ReceiverFix(hasFix, if (replayClock == null) galileoInFix else emptySet())
    return trust to AuthenticationLights.evaluate(state, trust, receiver, isSimulated, clock)
}
