package com.example.myapplication.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.myapplication.data.gnss.model.ConstellationType
import com.example.myapplication.data.gnss.model.SatelliteDetail
import com.example.myapplication.ui.theme.Trisat
import kotlin.math.cos
import kotlin.math.sin

/** One shape per constellation, so the sky can be read without telling colours apart. */
private fun DrawScope.symbol(type: ConstellationType, c: Offset, r: Float, color: Color, filled: Boolean) {
    val style = if (filled) Fill else Stroke(r * 0.35f)
    fun polygon(p: List<Offset>) {
        val path = Path().apply {
            moveTo(p[0].x, p[0].y)
            p.drop(1).forEach { lineTo(it.x, it.y) }
            close()
        }
        drawPath(path, color, style = style)
    }
    when (type) {
        ConstellationType.GALILEO -> drawCircle(color, r, c, style = style)
        ConstellationType.GPS -> polygon(listOf(Offset(c.x, c.y - r * 1.15f), Offset(c.x + r * 1.1f, c.y + r * 0.85f), Offset(c.x - r * 1.1f, c.y + r * 0.85f)))
        ConstellationType.GLONASS -> drawRect(color, Offset(c.x - r * 0.9f, c.y - r * 0.9f), Size(r * 1.8f, r * 1.8f), style = style)
        ConstellationType.BEIDOU -> polygon(listOf(Offset(c.x, c.y - r * 1.25f), Offset(c.x + r * 1.25f, c.y), Offset(c.x, c.y + r * 1.25f), Offset(c.x - r * 1.25f, c.y)))
        else -> {
            drawLine(color, Offset(c.x - r, c.y - r), Offset(c.x + r, c.y + r), r * 0.4f)
            drawLine(color, Offset(c.x - r, c.y + r), Offset(c.x + r, c.y - r), r * 0.4f)
        }
    }
}

/**
 * Sky from above, north up. Filled = used in the fix, hollow = tracked only, green = navigation data authenticated
 * by OSNMA. [satellites] has one entry per satellite; those without a direction are left out.
 */
@Composable
fun SkyView(
    satellites: List<SatelliteDetail>,
    authenticatedSvids: Set<Int>,
    modifier: Modifier = Modifier,
    selected: String? = null,
    onSelect: ((String) -> Unit)? = null
) {
    val colors = Trisat.colors
    val scheme = MaterialTheme.colorScheme
    val placed = satellites.filter { it.elevationDegrees > 0f }
    val current by rememberUpdatedState(placed)
    fun place(sat: SatelliteDetail, w: Float): Offset {
        val r = w / 2f * 0.94f * (90f - sat.elevationDegrees.coerceIn(0f, 90f)) / 90f
        val a = Math.toRadians(sat.azimuthDegrees.toDouble())
        return Offset(w / 2f + r * sin(a).toFloat(), w / 2f - r * cos(a).toFloat())
    }
    val tap = if (onSelect == null) Modifier else Modifier.pointerInput(Unit) {
        detectTapGestures { p ->
            current.minByOrNull { (place(it, size.width.toFloat()) - p).getDistance() }
                ?.takeIf { (place(it, size.width.toFloat()) - p).getDistance() < 28.dp.toPx() }
                ?.let { onSelect(it.formattedSvid) }
        }
    }
    Box(modifier.aspectRatio(1f).semantics { contentDescription = "Sky view: ${placed.size} satellites, ${placed.count { it.usedInFix }} in use" }) {
        Canvas(Modifier.fillMaxSize().padding(16.dp).then(tap)) {
            val w = size.minDimension
            val c = Offset(w / 2f, w / 2f)
            drawCircle(scheme.surfaceContainerHigh, w / 2f, c)
            listOf(1f, 0.66f, 0.33f).forEach { drawCircle(scheme.outline, w / 2f * it, c, style = Stroke(1.dp.toPx())) }
            drawLine(scheme.outline, Offset(0f, c.y), Offset(w, c.y), 1.dp.toPx())
            drawLine(scheme.outline, Offset(c.x, 0f), Offset(c.x, w), 1.dp.toPx())
            for (deg in 0 until 360 step 10) {
                val a = Math.toRadians(deg.toDouble())
                val d = Offset(sin(a).toFloat(), -cos(a).toFloat())
                drawLine(scheme.outline, c + d * (w / 2f), c + d * (w / 2f - (if (deg % 30 == 0) 7 else 4).dp.toPx()), 1.dp.toPx())
            }
            val r = (w * 0.022f).coerceIn(3.5.dp.toPx(), 7.dp.toPx())
            placed.forEach { sat ->
                val p = place(sat, w)
                val auth = sat.constellation == ConstellationType.GALILEO && sat.svid in authenticatedSvids
                symbol(sat.constellation, p, r, if (auth) colors.authenticated else colors.gnss, sat.usedInFix)
                if (sat.formattedSvid == selected) drawCircle(colors.caution, r * 2.1f, p, style = Stroke(2.dp.toPx()))
            }
        }
        listOf("N" to Alignment.TopCenter, "E" to Alignment.CenterEnd, "S" to Alignment.BottomCenter, "W" to Alignment.CenterStart).forEach { (t, a) ->
            Text(t, Modifier.align(a), fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.Bold, color = if (t == "N") scheme.primary else scheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SkyLegend(showAuthenticated: Boolean) {
    val colors = Trisat.colors
    @Composable
    fun entry(type: ConstellationType, label: String, color: Color, filled: Boolean) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Canvas(Modifier.size(12.dp)) { symbol(type, center, 4.dp.toPx(), color, filled) }
            Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        entry(ConstellationType.GALILEO, "Galileo", colors.gnss, true)
        entry(ConstellationType.GPS, "GPS", colors.gnss, true)
        entry(ConstellationType.GLONASS, "GLONASS", colors.gnss, true)
        entry(ConstellationType.BEIDOU, "BeiDou", colors.gnss, true)
        entry(ConstellationType.GALILEO, "Not in use", colors.gnss, false)
        if (showAuthenticated) entry(ConstellationType.GALILEO, "Authenticated by OSNMA", colors.authenticated, true)
    }
}
