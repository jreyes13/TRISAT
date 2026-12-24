package com.example.myapplication.ui.cockpit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.myapplication.data.gnss.osnma.PositionTrust
import com.example.myapplication.data.gnss.osnma.PositionTrustLevel
import com.example.myapplication.data.nav.SpeedUnit
import com.example.myapplication.ui.theme.Trisat
import java.util.Locale

/**
 * Auto-ranging speed scale. It starts at 0–30 and steps up when the speed passes the top. It never steps
 * down until the app process ends, so the needle-less arc does not jump around in traffic or turbulence.
 */
object SpeedScale {
    private val STEPS = intArrayOf(30, 50, 100, 150, 200, 300, 400, 600, 800, 1000)
    private var maxSeenMps = 0.0

    fun maxFor(speedMps: Double?, unit: SpeedUnit): Int {
        if (speedMps != null && speedMps > maxSeenMps) maxSeenMps = speedMps
        val top = maxSeenMps * unit.perMps
        return STEPS.firstOrNull { it >= top } ?: STEPS.last()
    }
}

/**
 * Speedometer: the ground speed on the auto-ranging scale and, in the centre, whether OSNMA confirms the position.
 * Altitude, accuracy and satellites have their own place on Home and are not repeated here.
 */
@Composable
fun Speedometer(speedMps: Double?, unit: SpeedUnit, trust: PositionTrust, isSimulated: Boolean, modifier: Modifier = Modifier) {
    val colors = Trisat.colors
    val scheme = MaterialTheme.colorScheme
    val maxScale = SpeedScale.maxFor(speedMps, unit)
    val speedValue = speedMps?.let { it * unit.perMps }
    val fraction = ((speedValue ?: 0.0) / maxScale).coerceIn(0.0, 1.0).toFloat()
    val speedText = speedValue?.let { String.format(Locale.US, "%.0f", it) } ?: "---"
    val (label, ink, background) = when {
        isSimulated -> Triple("SIMULATED", colors.computed, colors.computedBg)
        trust.level == PositionTrustLevel.AUTHENTICATED -> Triple("OSNMA · AUTH FIX", colors.authenticated, colors.authenticatedBg)
        trust.level == PositionTrustLevel.CAUTION -> Triple("OSNMA · CAUTION", colors.caution, colors.cautionBg)
        trust.level == PositionTrustLevel.ALERT -> Triple("OSNMA · FAILED", scheme.onErrorContainer, scheme.errorContainer)
        else -> Triple("NOT AUTHENTICATED", scheme.onSurfaceVariant, scheme.surfaceVariant)
    }

    // Wider than tall: the arc is open at the bottom, where the ends of the scale go
    Box(modifier.aspectRatio(1.18f).semantics { contentDescription = "Speed $speedText ${unit.label} on a 0 to $maxScale scale. $label" }) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = size.width * 0.07f
            val r = size.width / 2f - stroke / 2f
            val c = Offset(size.width / 2f, r + stroke / 2f)
            val start = 160f
            val sweep = 220f
            val topLeft = Offset(c.x - r, c.y - r)
            val arc = Size(r * 2, r * 2)
            drawArc(colors.track, start, sweep, false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round))
            if (fraction > 0f) {
                drawArc(
                    Brush.sweepGradient(listOf(colors.gnss.copy(alpha = 0.55f), colors.gnss, colors.gnss.copy(alpha = 0.55f)), c),
                    start, sweep * fraction, false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round)
                )
            }
        }
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(speedText, fontSize = 44.sp, lineHeight = 48.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
            Text(unit.label, fontSize = 14.sp, lineHeight = 17.sp, color = scheme.onSurfaceVariant, maxLines = 1)
            Text(
                label, color = ink, fontWeight = FontWeight.Bold, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1,
                modifier = Modifier.padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).background(background).padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            Text("0", Modifier.weight(1f).padding(start = 12.dp), fontSize = 11.sp, color = scheme.onSurfaceVariant)
            Text("$maxScale", Modifier.padding(end = 6.dp), fontSize = 11.sp, color = scheme.onSurfaceVariant)
        }
    }
}
