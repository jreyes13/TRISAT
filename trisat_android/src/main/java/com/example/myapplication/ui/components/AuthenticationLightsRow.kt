package com.example.myapplication.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.gnss.osnma.AuthenticationLights
import com.example.myapplication.data.gnss.osnma.LightsPhase
import com.example.myapplication.data.gnss.osnma.OsnmaLiveVerifier
import com.example.myapplication.data.gnss.osnma.PositionTrust
import com.example.myapplication.data.gnss.osnma.PositionTrustLevel
import com.example.myapplication.ui.theme.StatusAlertRed
import com.example.myapplication.ui.theme.StatusSecureGreen
import com.example.myapplication.ui.theme.StatusWarningOrange
import java.util.Locale

/**
 * Start lights as a plain row inside a card: four satellites and the position. The one being waited for blinks.
 * The line below says what is missing and for how long. Without [lights] (simulation, failed check) only that line.
 */
@Composable
fun AuthenticationLightsRow(trust: PositionTrust, lights: AuthenticationLights?, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        if (lights != null) Lamps(lights)
        val waited = lights?.waitedSeconds?.let { String.format(Locale.US, " · %d:%02d", it / 60, it % 60) }.orEmpty()
        val alert = trust.level == PositionTrustLevel.ALERT
        Text(
            if (lights != null) lights.hint + waited else if (alert) "${trust.title}: ${trust.detail}" else trust.detail,
            style = MaterialTheme.typography.labelSmall,
            color = if (alert) StatusAlertRed else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

@Composable
private fun Lamps(lights: AuthenticationLights) {
    val lampOff = MaterialTheme.colorScheme.outlineVariant
    val litColor = when (lights.phase) {
        LightsPhase.NO_SIGNAL -> StatusAlertRed
        LightsPhase.COUNTING -> StatusWarningOrange
        LightsPhase.AUTHENTICATED -> StatusSecureGreen
    }
    val blink by rememberInfiniteTransition(label = "start_lights").animateFloat(
        initialValue = 0.1f, targetValue = 0.6f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "lamp_blink"
    )
    val description = when (lights.phase) {
        LightsPhase.NO_SIGNAL -> "Five red lights: nothing to authenticate yet"
        LightsPhase.COUNTING -> "${lights.lit} of ${AuthenticationLights.COUNT} lights on, orange"
        LightsPhase.AUTHENTICATED -> "Five green lights: position authenticated"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = description },
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        repeat(AuthenticationLights.COUNT) { index ->
            val current = index == lights.lit
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .size(20.dp)
                        .background(if (index < lights.lit) litColor else lampOff, CircleShape)
                        .border(1.5.dp, if (current) litColor else Color.Transparent, CircleShape)
                ) {
                    if (current) {
                        Box(Modifier.size(20.dp).alpha(blink).background(litColor, CircleShape))
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    when {
                        index == AuthenticationLights.COUNT - 1 -> "Position"
                        index < lights.satellites.size -> OsnmaLiveVerifier.formatSvid(lights.satellites[index])
                        else -> "Sat ${index + 1}"
                    },
                    style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                    color = if (index <= lights.lit) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
