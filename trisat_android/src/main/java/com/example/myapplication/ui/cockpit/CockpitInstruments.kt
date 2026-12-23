package com.example.myapplication.ui.cockpit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.min
import androidx.compose.ui.graphics.luminance
import com.example.myapplication.ui.theme.Trisat
import kotlin.math.sin

/** Where a value comes from: shown on every cockpit tile so measured and derived data are never confused. */
enum class DataSource(val label: String, val color: Color) {
    GNSS("GNSS", Color(0xFF38BDF8)),
    OSNMA("OSNMA", Color(0xFF10B981)),
    PHONE_SENSOR("PHONE SENSOR", Color(0xFFF59E0B)),
    COMPUTED("COMPUTED", Color(0xFFA78BFA)),
    NONE("NO DATA", Color(0xFF64748B))
}

/** The source colour in the current theme (day, dark or the red night palette). */
val DataSource.themed: Color
    @Composable get() {
        val c = Trisat.colors
        return when (this) {
            DataSource.GNSS -> c.gnss
            DataSource.OSNMA -> c.authenticated
            DataSource.PHONE_SENSOR -> c.caution
            DataSource.COMPUTED -> c.computed
            DataSource.NONE -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    }

@Composable
fun SourceTag(source: DataSource) {
    val color = source.themed
    Surface(shape = RoundedCornerShape(4.dp), color = color.copy(alpha = 0.16f)) {
        Text(
            source.label,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = color,
            maxLines = 1
        )
    }
}

/** One cockpit value: label, big number, unit, a small line under it and its source. */
@Composable
fun CockpitTile(
    label: String,
    value: String,
    unit: String,
    source: DataSource,
    modifier: Modifier = Modifier,
    detail: String? = null,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    onClick: (() -> Unit)? = null
) {
    Surface(
        modifier = modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f), maxLines = 1)
                SourceTag(source)
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value, fontSize = 26.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = valueColor, maxLines = 1)
                Spacer(Modifier.padding(start = 4.dp))
                Text(unit, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 5.dp), maxLines = 1)
            }
            if (detail != null) {
                Text(detail, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            }
        }
    }
}

/**
 * Compass rose turning with the magnetic heading (lubber line at the top). The GNSS track, when moving,
 * is the cyan triangle; the bearing to the go-to target, the green one. All angles are true except the
 * heading, which is corrected by the magnetic declination before drawing.
 */
@Composable
fun CompassRose(
    headingTrueDeg: Double?,
    trackTrueDeg: Double?,
    targetBearingDeg: Double?,
    modifier: Modifier = Modifier
) {
    val measurer = rememberTextMeasurer()
    val onSurface = MaterialTheme.colorScheme.onSurface
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val trackColor = DataSource.GNSS.themed
    val targetColor = Trisat.colors.computed
    val lubber = Trisat.colors.caution
    Canvas(modifier.aspectRatio(1f)) {
        val r = min(size.width, size.height) / 2f * 0.92f
        val c = Offset(size.width / 2f, size.height / 2f)
        val rotation = -(headingTrueDeg ?: trackTrueDeg ?: 0.0).toFloat()
        drawCircle(dim.copy(alpha = 0.5f), r, c, style = Stroke(2f))
        rotate(rotation, c) {
            for (d in 0 until 360 step 5) {
                val a = Math.toRadians(d.toDouble() - 90.0)
                val inner = r * if (d % 30 == 0) 0.82f else if (d % 10 == 0) 0.88f else 0.92f
                drawLine(
                    if (d == 0) Color(0xFFEF4444) else onSurface.copy(alpha = if (d % 10 == 0) 0.9f else 0.45f),
                    Offset(c.x + inner * cos(a).toFloat(), c.y + inner * sin(a).toFloat()),
                    Offset(c.x + r * cos(a).toFloat(), c.y + r * sin(a).toFloat()),
                    strokeWidth = if (d % 30 == 0) 4f else 2f
                )
            }
            listOf(0 to "N", 90 to "E", 180 to "S", 270 to "W", 30 to "3", 60 to "6", 120 to "12", 150 to "15", 210 to "21", 240 to "24", 300 to "30", 330 to "33")
                .forEach { (d, label) ->
                    val a = Math.toRadians(d.toDouble() - 90.0)
                    val p = Offset(c.x + r * 0.68f * cos(a).toFloat(), c.y + r * 0.68f * sin(a).toFloat())
                    val layout = measurer.measure(
                        label,
                        TextStyle(
                            fontSize = if (label.length == 1) 16.sp else 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (d == 0) Color(0xFFEF4444) else onSurface
                        )
                    )
                    rotate(d.toFloat(), p) {
                        drawText(layout, topLeft = Offset(p.x - layout.size.width / 2f, p.y - layout.size.height / 2f))
                    }
                }
            fun marker(deg: Double, color: Color) {
                rotate(deg.toFloat(), c) {
                    val path = Path().apply {
                        moveTo(c.x, c.y - r * 1.0f)
                        lineTo(c.x - r * 0.07f, c.y - r * 0.84f)
                        lineTo(c.x + r * 0.07f, c.y - r * 0.84f)
                        close()
                    }
                    drawPath(path, color)
                }
            }
            trackTrueDeg?.let { marker(it, trackColor) }
            targetBearingDeg?.let { marker(it, targetColor) }
        }
        // Lubber line and the aircraft/vehicle symbol, fixed
        drawLine(lubber, Offset(c.x, c.y - r * 1.04f), Offset(c.x, c.y - r * 0.78f), strokeWidth = 5f)
        drawLine(onSurface, Offset(c.x - r * 0.18f, c.y), Offset(c.x + r * 0.18f, c.y), strokeWidth = 4f)
        drawLine(onSurface, Offset(c.x, c.y - r * 0.14f), Offset(c.x, c.y + r * 0.2f), strokeWidth = 4f)
        drawLine(onSurface, Offset(c.x - r * 0.07f, c.y + r * 0.16f), Offset(c.x + r * 0.07f, c.y + r * 0.16f), strokeWidth = 4f)
    }
}

/**
 * Pitch and roll of the phone from gravity, relative to the "level" reference the user set. Reads almost
 * level in a coordinated turn: a phone tilt meter, not an attitude indicator.
 */
@Composable
fun TiltIndicator(pitchDeg: Double, rollDeg: Double, modifier: Modifier = Modifier) {
    val colors = Trisat.colors
    val day = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val sky = when { colors.isNight -> Color(0xFF2A0C0C); day -> Color(0xFF5B9BD5); else -> Color(0xFF1E5AA8) }
    val ground = when { colors.isNight -> Color(0xFF120404); day -> Color(0xFFA8784A); else -> Color(0xFF8B5A2B) }
    val white = if (colors.isNight) colors.gnss else Color.White
    val amber = colors.caution
    val rim = MaterialTheme.colorScheme.outline
    Canvas(modifier.aspectRatio(1f)) {
        val r = min(size.width, size.height) / 2f * 0.92f
        val c = Offset(size.width / 2f, size.height / 2f)
        val pxPerDeg = r / 30f
        val clip = Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, r)) }
        clipPath(clip) {
            rotate(-rollDeg.toFloat(), c) {
                translate(top = (pitchDeg * pxPerDeg).toFloat().coerceIn(-r, r)) {
                    drawRect(sky, topLeft = Offset(c.x - 2 * r, c.y - 3 * r), size = androidx.compose.ui.geometry.Size(4 * r, 3 * r))
                    drawRect(ground, topLeft = Offset(c.x - 2 * r, c.y), size = androidx.compose.ui.geometry.Size(4 * r, 3 * r))
                    drawLine(white, Offset(c.x - 2 * r, c.y), Offset(c.x + 2 * r, c.y), strokeWidth = 3f)
                    for (p in listOf(-20, -10, 10, 20)) {
                        val y = c.y - p * pxPerDeg
                        drawLine(white.copy(alpha = 0.8f), Offset(c.x - r * 0.25f, y), Offset(c.x + r * 0.25f, y), strokeWidth = 2f)
                    }
                }
            }
        }
        drawCircle(rim, r, c, style = Stroke(4f))
        // Bank marks at 0, 10, 20, 30, 45, 60°
        for (b in listOf(-60, -45, -30, -20, -10, 0, 10, 20, 30, 45, 60)) {
            val a = Math.toRadians(b.toDouble() - 90.0)
            drawLine(white, Offset(c.x + r * 0.88f * cos(a).toFloat(), c.y + r * 0.88f * sin(a).toFloat()),
                Offset(c.x + r * cos(a).toFloat(), c.y + r * sin(a).toFloat()), strokeWidth = if (b % 30 == 0) 4f else 2f)
        }
        rotate(-rollDeg.toFloat(), c) {
            drawPath(Path().apply {
                moveTo(c.x, c.y - r * 0.86f); lineTo(c.x - r * 0.06f, c.y - r * 0.74f); lineTo(c.x + r * 0.06f, c.y - r * 0.74f); close()
            }, amber)
        }
        drawLine(amber, Offset(c.x - r * 0.5f, c.y), Offset(c.x - r * 0.15f, c.y), strokeWidth = 6f)
        drawLine(amber, Offset(c.x + r * 0.15f, c.y), Offset(c.x + r * 0.5f, c.y), strokeWidth = 6f)
        drawCircle(amber, r * 0.04f, c)
    }
}

/** Big arrow pointing to the target relative to where we are going (up = straight ahead). */
@Composable
fun GuidanceArrow(relativeDeg: Double?, color: Color, modifier: Modifier = Modifier) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Box(modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
            val r = min(size.width, size.height) / 2f * 0.9f
            val c = Offset(size.width / 2f, size.height / 2f)
            drawCircle(dim.copy(alpha = 0.35f), r, c, style = Stroke(3f))
            if (relativeDeg == null) return@Canvas
            rotate(relativeDeg.toFloat(), c) {
                val path = Path().apply {
                    moveTo(c.x, c.y - r * 0.85f)
                    lineTo(c.x + r * 0.42f, c.y - r * 0.15f)
                    lineTo(c.x + r * 0.15f, c.y - r * 0.15f)
                    lineTo(c.x + r * 0.15f, c.y + r * 0.7f)
                    lineTo(c.x - r * 0.15f, c.y + r * 0.7f)
                    lineTo(c.x - r * 0.15f, c.y - r * 0.15f)
                    lineTo(c.x - r * 0.42f, c.y - r * 0.15f)
                    close()
                }
                drawPath(path, color)
            }
        }
    }
}

@Composable
fun SmallCaption(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, fontSize = 12.sp, lineHeight = 16.sp, color = color, modifier = Modifier.padding(top = 4.dp))
}
