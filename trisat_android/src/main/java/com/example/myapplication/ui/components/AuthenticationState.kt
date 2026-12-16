package com.example.myapplication.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.myapplication.data.gnss.osnma.AuthenticationLights
import com.example.myapplication.data.gnss.osnma.LiveOsnmaUiState
import com.example.myapplication.data.gnss.osnma.PositionTrust
import kotlinx.coroutines.delay

/** Evaluated again every second so an old fix never stays green. */
@Composable
fun rememberAuthentication(state: LiveOsnmaUiState, isSimulated: Boolean): Pair<PositionTrust, AuthenticationLights?> {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            now = System.currentTimeMillis()
        }
    }
    val trust = PositionTrust.evaluate(state, isSimulated, now)
    return trust to AuthenticationLights.evaluate(state, trust, isSimulated, now)
}
