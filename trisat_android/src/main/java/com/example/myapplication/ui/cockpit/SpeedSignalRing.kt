package com.example.myapplication.ui.cockpit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.myapplication.data.gnss.model.ConstellationType
import com.example.myapplication.data.gnss.model.SatelliteDetail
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

/** What the inner ring shows for one satellite. */
enum class SatRingState { AUTHENTICATED, USED, WEAK }

/**
 * Double ring: the outer arc is the ground speed on the auto-ranging scale, the inner arc has one segment per
 * tracked satellite (green authenticated by OSNMA, blue used in the fix, grey tracked but not used). Speed and
 * signal have the same weight, because the app is often used static. The centre holds four equal values.
 */
@Composable
fun SpeedSignalRing(
    speedMps: Double?,
    unit: SpeedUnit,
    satellites: List<SatelliteDetail>,
    authenticatedSvids: Set<Int>,
    osnmaLabel: String,
    osnmaColor: Color,
    osnmaBg: Color,
    altitudeText: String,
    altitudeUnit: String,
    accuracyText: String,
    accuracyUnit: String,
    modifier: Modifier = Modifier
) {
    val colors = Trisat.colors
    val scheme = MaterialTheme.colorScheme
    val maxScale = SpeedScale.maxFor(speedMps, unit)
    val speedValue = speedMps?.let { it * unit.perMps }
    val fraction = ((speedValue ?: 0.0) / maxScale).coerceIn(0.0, 1.0).toFloat()

    val sats = satellites.distinctBy { it.constellation to it.svid }
        .map { s ->
            val state = when {
                s.constellation == ConstellationType.GALILEO && s.svid in authenticatedSvids -> SatRingState.AUTHENTICATED
                s.usedInFix -> SatRingState.USED
                else -> SatRingState.WEAK
            }
            state to s.cn0DbHz
        }
        .sortedWith(compareBy({ it.first.ordinal }, { -it.second }))
    val nAuth = sats.count { it.first == SatRingState.AUTHENTICATED }
    val nUsed = sats.count { it.first != SatRingState.WEAK }
    val avgCn0 = sats.filter { it.first != SatRingState.WEAK }.map { it.second }.takeIf { it.isNotEmpty() }?.average()

    val speedText = speedValue?.let { String.format(Locale.US, "%.0f", it) } ?: "---"
    val description = "Speed $speedText ${unit.label} on a 0 to $maxScale scale. ${sats.size} satellites tracked, " +
        "$nUsed used, $nAuth authenticated. $osnmaLabel."

    BoxWithConstraints(modifier.aspectRatio(1f).semantics { contentDescription = description }) {
        val side = maxWidth
        val small = side < 260.dp
        Canvas(Modifier.fillMaxSize()) {
            val w = size.minDimension
            val c = Offset(size.width / 2f, size.height / 2f)
            val outerStroke = w * 0.055f
            val innerStroke = w * 0.038f
            val rOuter = w / 2f - outerStroke / 2f - 2f
            val rInner = rOuter - outerStroke / 2f - innerStroke / 2f - w * 0.035f
            val start = 140f
            val sweep = 260f
            fun arcRect(r: Float) = Pair(Offset(c.x - r, c.y - r), Size(r * 2, r * 2))

            // Outer: speed
            val (tlO, szO) = arcRect(rOuter)
            drawArc(colors.track, start, sweep, false, tlO, szO, style = Stroke(outerStroke, cap = StrokeCap.Round))
            if (fraction > 0f) {
                drawArc(
                    Brush.sweepGradient(listOf(colors.gnss.copy(alpha = 0.55f), colors.gnss, colors.gnss.copy(alpha = 0.55f)), c),
                    start, sweep * fraction, false, tlO, szO, style = Stroke(outerStroke, cap = StrokeCap.Round)
                )
            }

            // Inner: one segment per satellite
            val (tlI, szI) = arcRect(rInner)
            if (sats.isEmpty()) {
                drawArc(colors.track, start, sweep, false, tlI, szI, style = Stroke(innerStroke, cap = StrokeCap.Butt))
            } else {
                val gap = 2.5f
                val seg = sweep / sats.size
                sats.forEachIndexed { i, (state, _) ->
                    val color = when (state) {
                        SatRingState.AUTHENTICATED -> colors.authenticated
                        SatRingState.USED -> colors.gnss
                        SatRingState.WEAK -> colors.weak
                    }
                    drawArc(color, start + i * seg + gap / 2, seg - gap, false, tlI, szI, style = Stroke(innerStroke, cap = StrokeCap.Butt))
                }
            }
        }

        // Scale end labels
        Text("0", Modifier.align(Alignment.BottomStart).padding(start = side * 0.16f, bottom = side * 0.11f), fontSize = 11.sp, color = scheme.onSurfaceVariant)
        Text("$maxScale", Modifier.align(Alignment.BottomEnd).padding(end = side * 0.13f, bottom = side * 0.11f), fontSize = 11.sp, color = scheme.onSurfaceVariant)

        // Centre: OSNMA chip and four equal values
        Column(
            Modifier.align(Alignment.Center).width(side * 0.56f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (small) 4.dp else 8.dp)
        ) {
            Surface(shape = RoundedCornerShape(8.dp), color = osnmaBg) {
                Text(osnmaLabel, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), color = osnmaColor, fontWeight = FontWeight.Bold, fontSize = if (small) 9.sp else 11.sp, maxLines = 1)
            }
            Row(Modifier.fillMaxWidth()) {
                RingCell("SPEED", speedText, unit.label, Modifier.weight(1f), small)
                RingCell("ALT MSL", altitudeText, altitudeUnit, Modifier.weight(1f), small)
            }
            Row(Modifier.fillMaxWidth()) {
                RingCell("SATS", "$nUsed", "$nAuth auth", Modifier.weight(1f), small, unitColor = colors.authenticated)
                RingCell("ACCURACY", accuracyText, accuracyUnit, Modifier.weight(1f), small)
            }
        }

        // Bottom gap of the ring: signal summary and scale
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = side * 0.03f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                when {
                    avgCn0 != null -> String.format(Locale.US, "SIGNAL · %.0f dB-Hz avg", avgCn0)
                    sats.isNotEmpty() -> "SIGNAL · ${sats.size} tracked, none in fix"
                    else -> "SIGNAL · no satellites"
                },
                fontSize = if (small) 9.sp else 11.sp, fontWeight = FontWeight.Bold, color = scheme.onSurfaceVariant
            )
            Text("speed scale 0–$maxScale ${unit.label}", fontSize = if (small) 8.sp else 10.sp, color = scheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RingCell(label: String, value: String, unit: String, modifier: Modifier, small: Boolean, unitColor: Color? = null) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = if (small) 8.sp else 10.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        Text(value, fontSize = if (small) 18.sp else 24.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, textAlign = TextAlign.Center)
        Text(unit, fontSize = if (small) 9.sp else 11.sp, color = unitColor ?: MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

