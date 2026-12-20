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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.gnss.osnma.AuthenticationLights
import com.example.myapplication.data.gnss.osnma.LightColor
import com.example.myapplication.data.gnss.osnma.PositionTrust
import com.example.myapplication.data.gnss.osnma.PositionTrustLevel
import com.example.myapplication.ui.theme.StatusAlertRed
import com.example.myapplication.ui.theme.StatusSecureGreen
import com.example.myapplication.ui.theme.StatusWarningOrange
import java.util.Locale

/**
 * Start lights as a plain row inside a card: OSNMA key, four satellites and the position.
 * The key blinks while it is being received.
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
    val blink by rememberInfiniteTransition(label = "start_lights").animateFloat(
        initialValue = 0.25f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "lamp_blink"
    )
    val description = lights.all.joinToString { "${it.description}: ${it.color.name.lowercase()}" }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = description },
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        lights.all.forEach { light ->
            val color = when (light.color) {
                LightColor.RED -> StatusAlertRed
                LightColor.ORANGE -> StatusWarningOrange
                LightColor.GREEN -> StatusSecureGreen
                LightColor.BLUE -> PositionBlue
            }
            val blinking = light === lights.key && light.color == LightColor.ORANGE
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .size(20.dp)
                        .border(1.5.dp, color, CircleShape)
                        .alpha(if (blinking) blink else 1f)
                        .background(color, CircleShape)
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    light.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

private val PositionBlue = Color(0xFF2196F3)
