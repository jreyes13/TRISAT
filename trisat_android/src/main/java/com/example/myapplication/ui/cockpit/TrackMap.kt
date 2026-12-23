package com.example.myapplication.ui.cockpit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LayersClear
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.luminance
import com.example.myapplication.ui.theme.Trisat
import com.example.myapplication.ui.theme.TrisatColors
import coil.request.ImageRequest
import com.example.myapplication.data.nav.PointTrust
import com.example.myapplication.data.nav.Poi
import com.example.myapplication.data.nav.TrailPoint
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.tan

private const val TILE = 256.0
private const val MIN_ZOOM = 3
private const val MAX_ZOOM = 19

private fun worldX(lon: Double, z: Int) = (lon + 180.0) / 360.0 * TILE * 2.0.pow(z)
private fun worldY(lat: Double, z: Int): Double {
    val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
    return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * TILE * 2.0.pow(z)
}
private fun lonOf(x: Double, z: Int) = x / (TILE * 2.0.pow(z)) * 360.0 - 180.0
private fun latOf(y: Double, z: Int) = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * y / (TILE * 2.0.pow(z))))))

fun trustColor(t: PointTrust, c: TrisatColors): Color = when (t) {
    PointTrust.AUTHENTICATED -> c.authenticated
    PointTrust.CAUTION -> c.caution
    PointTrust.ALERT -> c.alert
    PointTrust.NOT_AUTHENTICATED -> c.gnss
    PointTrust.SIMULATED -> c.computed
}

/**
 * Slippy map drawn from OpenStreetMap tiles (when [showTiles]; the tile server then sees the map area),
 * with the track coloured by OSNMA trust, the current position, the points of interest and the target.
 * It follows the position until the user drags it; the locate button follows again.
 */
@Composable
fun TrackMap(
    trail: List<TrailPoint>,
    current: Pair<Double, Double>?,
    courseDeg: Double?,
    pois: List<Poi>,
    target: Poi?,
    showTiles: Boolean,
    onToggleTiles: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    /** Parts of the map covered by the header and by the panel: buttons and attribution stay clear of them. */
    topInset: Dp = 0.dp,
    bottomInset: Dp = 0.dp
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val colors = Trisat.colors
    val dayTheme = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val background = MaterialTheme.colorScheme.surfaceVariant
    val onMap = MaterialTheme.colorScheme.onSurface
    var zoom by rememberSaveable { mutableIntStateOf(15) }
    var follow by rememberSaveable { mutableStateOf(true) }
    var centerLat by rememberSaveable { mutableDoubleStateOf(current?.first ?: 0.0) }
    var centerLon by rememberSaveable { mutableDoubleStateOf(current?.second ?: 0.0) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    if (follow && current != null) {
        centerLat = current.first
        centerLon = current.second
    }
    val hasCenter = current != null || centerLat != 0.0 || centerLon != 0.0
    // Tiles are 256 dp on screen: map coordinates are scaled by the screen density
    val k = density.density.toDouble()
    val ox = worldX(centerLon, zoom) * k - size.width / 2.0
    val oy = worldY(centerLat, zoom) * k - size.height / 2.0
    fun px(lat: Double, lon: Double) = Offset((worldX(lon, zoom) * k - ox).toFloat(), (worldY(lat, zoom) * k - oy).toFloat())
    val tilePx = TILE * k

    Box(
        modifier
            .clip(shape)
            .background(background)
            .onSizeChanged { size = it }
            .pointerInput(zoom) {
                detectDragGestures { change, drag ->
                    change.consume()
                    follow = false
                    val cx = worldX(centerLon, zoom) - drag.x / density.density
                    val cy = worldY(centerLat, zoom) - drag.y / density.density
                    centerLon = lonOf(cx, zoom)
                    centerLat = latOf(cy, zoom)
                }
            }
            .pointerInput(zoom) {
                detectTapGestures(onDoubleTap = { if (zoom < MAX_ZOOM) zoom++ })
            }
    ) {
        if (hasCenter && size.width > 0 && showTiles) {
            val n = 1 shl zoom
            // Day: tiles as they are. Dark: light roads on navy. Night: the same in dim red, to keep night vision.
            val dark = remember(dayTheme, colors.isNight) {
                when {
                    dayTheme -> null
                    colors.isNight -> invertedTiles(18f, 5f, 4f, 1.15f, 0.36f, 0.30f)
                    else -> invertedTiles(5f, 25f, 46f, 0.72f, 0.98f, 1.15f)
                }
            }
            for (tx in floor(ox / tilePx).toInt()..floor((ox + size.width) / tilePx).toInt()) {
                for (ty in floor(oy / tilePx).toInt()..floor((oy + size.height) / tilePx).toInt()) {
                    if (ty < 0 || ty >= n) continue
                    val wx = ((tx % n) + n) % n
                    val url = "https://tile.openstreetmap.org/$zoom/$wx/$ty.png"
                    AsyncImage(
                        model = ImageRequest.Builder(context).data(url)
                            .addHeader("User-Agent", "TRISAT-Android (+https://trisat.jreyes13.net)")
                            .build(),
                        contentDescription = null,
                        colorFilter = dark,
                        modifier = Modifier
                            .offset { IntOffset((tx * tilePx - ox).toInt(), (ty * tilePx - oy).toInt()) }
                            .size(TILE.dp)
                    )
                }
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            if (!hasCenter) return@Canvas
            // Track, coloured by trust; gaps over 15 s break it
            for (i in 1 until trail.size) {
                val a = trail[i - 1]
                val b = trail[i]
                if (b.timeMillis - a.timeMillis > 15_000L) continue
                drawLine(trustColor(b.trust, colors), px(a.latitude, a.longitude), px(b.latitude, b.longitude), strokeWidth = 7f, cap = StrokeCap.Round)
            }
            pois.forEach { p ->
                val o = px(p.latitude, p.longitude)
                val isTarget = target?.id == p.id
                drawCircle(if (isTarget) colors.computed else onMap.copy(alpha = 0.85f), if (isTarget) 14f else 9f, o)
                drawCircle(background, if (isTarget) 14f else 9f, o, style = Stroke(3f))
            }
            if (target != null && current != null) {
                drawLine(colors.computed.copy(alpha = 0.8f), px(current.first, current.second), px(target.latitude, target.longitude),
                    strokeWidth = 4f, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(18f, 12f)))
            }
            current?.let { (lat, lon) ->
                val o = px(lat, lon)
                drawCircle(colors.caution.copy(alpha = 0.25f), 30f, o)
                drawCircle(background, 15f, o)
                drawCircle(colors.caution, 11f, o)
                courseDeg?.let { c ->
                    val a = Math.toRadians(c - 90.0)
                    drawLine(colors.caution, o, Offset(o.x + 60f * cos(a).toFloat(), o.y + 60f * kotlin.math.sin(a).toFloat()), strokeWidth = 6f, cap = StrokeCap.Round)
                }
            }
        }
        if (!hasCenter) {
            Text("Waiting for a position", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.Center))
        }
        Column(Modifier.align(Alignment.TopEnd).padding(top = topInset).padding(8.dp)) {
            MapButton({ if (zoom < MAX_ZOOM) zoom++ }) { Icon(Icons.Rounded.Add, "Zoom in") }
            MapButton({ if (zoom > MIN_ZOOM) zoom-- }) { Icon(Icons.Rounded.Remove, "Zoom out") }
            MapButton({ follow = true }) { Icon(Icons.Rounded.MyLocation, "Follow my position", tint = if (follow) colors.gnss else Color.Unspecified) }
            MapButton(onToggleTiles) {
                Icon(if (showTiles) Icons.Rounded.Layers else Icons.Rounded.LayersClear, if (showTiles) "Hide map background" else "Show map background")
            }
        }
        val mPerDp = 156543.03392 * cos(Math.toRadians(centerLat)) / 2.0.pow(zoom)
        Text(
            (if (showTiles) "© OpenStreetMap contributors · " else "") + String.format(Locale.US, "zoom %d · 100 dp ≈ %s", zoom,
                if (mPerDp * 100 >= 1000) String.format(Locale.US, "%.1f km", mPerDp / 10) else "${(mPerDp * 100).toInt()} m"),
            fontSize = 9.sp,
            color = onMap,
            modifier = Modifier.align(Alignment.BottomStart).padding(bottom = bottomInset).background(background.copy(alpha = 0.75f)).padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

/** Tiles inverted over a base colour: paper becomes the base or darker, text and lines become light. */
private fun invertedTiles(r: Float, g: Float, b: Float, kr: Float, kg: Float, kb: Float): ColorFilter {
    fun row(k: Float, base: Float) = floatArrayOf(-k * 0.30f, -k * 0.59f, -k * 0.11f, 0f, base + k * 236f)
    return ColorFilter.colorMatrix(ColorMatrix(row(kr, r) + row(kg, g) + row(kb, b) + floatArrayOf(0f, 0f, 0f, 1f, 0f)))
}

@Composable
private fun MapButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(40.dp).padding(2.dp)) { content() }
}
