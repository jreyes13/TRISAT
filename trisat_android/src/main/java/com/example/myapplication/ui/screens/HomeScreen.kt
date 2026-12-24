package com.example.myapplication.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.myapplication.data.gnss.model.*
import com.example.myapplication.data.gnss.osnma.PositionTrustLevel
import com.example.myapplication.navigation.AppNavigator
import com.example.myapplication.navigation.Screen
import com.example.myapplication.ui.cockpit.*
import com.example.myapplication.ui.components.*
import com.example.myapplication.ui.theme.Trisat
import com.example.myapplication.ui.viewmodel.GnssViewModel
import java.util.Locale
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.SatelliteAlt
import androidx.compose.material.icons.rounded.Height
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import kotlin.math.abs


private val HEADER_HEIGHT = 68.dp
private val PANEL_OVERLAP = 26.dp

/**
 * Map first, with a panel that slides over it: state of the position, OSNMA lights, sky and the main values.
 * Fully open, the panel adds the speed and signal ring and the rest of the notices.
 */
@Composable
fun HomeScreen(navigator: AppNavigator, gnssViewModel: GnssViewModel = viewModel()) {
    val receiverMode by gnssViewModel.receiverMode.collectAsState()
    val trustReport by gnssViewModel.trustReportState.collectAsState()
    val gnssStatus by gnssViewModel.gnssStatusState.collectAsState()
    val location by gnssViewModel.locationState.collectAsState()
    val permissionGranted by gnssViewModel.permissionGranted.collectAsState()
    val isMockMode by gnssViewModel.isMockMode.collectAsState()
    val liveOsnma by gnssViewModel.liveOsnmaState.collectAsState()

    val predicted = receiverMode == GnssReceiverMode.SIMULATION_TLE
    val simulated = isMockMode || gnssStatus.isMock
    val satellites = gnssStatus.strongestSignals
    val (trust, lights) = rememberAuthentication(
        liveOsnma, simulated, location,
        galileoInFix = satellites.filter { it.usedInFix && it.constellation == ConstellationType.GALILEO }.map { it.svid }.toSet()
    )
    // Simulated or replayed data never marks a live satellite as authenticated
    val authenticated = if (simulated || liveOsnma.replayClockMillis != null) emptySet() else liveOsnma.summary.usableSvids.toSet()
    val cockpit = rememberCockpitState(gnssViewModel.navigation, location)
    val warnings = trustReport.threatsDetected
    val warningText = when {
        trust.level == PositionTrustLevel.ALERT -> "OSNMA check failed · do not trust the position"
        warnings.isEmpty() -> null
        else -> (if (trustReport.isSimulated) "Simulated: " else "") + warnings.first().title + if (warnings.size > 1) " · ${warnings.size - 1} more" else ""
    }
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val replayStrip = if (liveOsnma.replayClockMillis != null) 24.dp else 0.dp
    val headerBottom = statusBar + HEADER_HEIGHT + replayStrip

    val map: @Composable (Modifier, Dp) -> Unit = { modifier, bottomInset ->
        TrackMap(
            trail = cockpit.trail,
            current = if (cockpit.fresh) location.latitude to location.longitude else null,
            courseDeg = cockpit.trackDeg,
            pois = cockpit.pois,
            target = cockpit.target?.poi,
            showTiles = cockpit.prefs.mapTiles,
            onToggleTiles = { cockpit.toggleTiles() },
            modifier = modifier,
            shape = RectangleShape,
            topInset = headerBottom + if (warningText != null) 48.dp else 0.dp,
            bottomInset = bottomInset
        )
    }
    val panel: @Composable ColumnScope.(Boolean) -> Unit = { full ->
        PositionRow(cockpit, simulated, predicted, trust, onClick = { navigator.open(Screen.Security, 1) })
        if (predicted) OsnmaStandbyLights()
        else AuthenticationLightsRow(trust, lights)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            SkyView(
                satellites, authenticated,
                Modifier.weight(1.08f).clickable(onClickLabel = "Open the satellites") { navigator.open(Screen.Signal, 0) }
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Metric(Icons.Rounded.Height, cockpit.altitudeLabel, cockpit.altitudeText, cockpit.prefs.altitudeUnit.label) { cockpit.nextAltitudeUnit() }
                Metric(Icons.Rounded.MyLocation, "Accuracy", cockpit.accuracyText, cockpit.prefs.altitudeUnit.label) { navigator.open(Screen.Navigate, 2) }
                Metric(
                    Icons.Rounded.SatelliteAlt, if (predicted) "In use / predicted" else "In use / visible",
                    "${gnssStatus.usedInFixCount}/${gnssStatus.satelliteCount}", ""
                ) { navigator.open(Screen.Signal, 0) }
            }
        }
        if (!permissionGranted && !predicted) {
            LocationPermissionHandler(
                isPermissionGranted = false,
                isMockMode = isMockMode,
                onPermissionResult = { granted ->
                    if (granted) {
                        gnssViewModel.refreshPermissions()
                        gnssViewModel.toggleMockMode(false)
                        gnssViewModel.startMonitoring()
                    }
                }
            )
        }
        if (predicted) OrbitOffsetCard(gnssViewModel)
        if (full) {
            Speedometer(
                cockpit.speedMps, cockpit.prefs.speedUnit, trust, simulated,
                Modifier.align(Alignment.CenterHorizontally).width(200.dp)
                    .clickable(onClickLabel = "Change the speed unit") { cockpit.nextSpeedUnit() }
            )
            SmallCaption(
                "Supplementary aid, not certified for navigation. Speed, track and altitude come from the GNSS receiver " +
                    "and are not authenticated; the OSNMA state says whether an authenticated Galileo position confirms it."
            )
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= 640.dp) {
            Row(Modifier.fillMaxSize()) {
                map(Modifier.weight(1.2f).fillMaxHeight(), 0.dp)
                Surface(Modifier.weight(1f).fillMaxHeight(), color = MaterialTheme.colorScheme.surface) {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = headerBottom + 8.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) { panel(true) }
                }
            }
        } else {
            // Fully open it stops below the warning, which would cover the position title.
            // The middle height fits the lights and the sky, whose size follows the width
            val anchors = listOf(108.dp, minOf(maxHeight * 0.60f, 190.dp + (maxWidth - 44.dp) * 0.52f), maxHeight - headerBottom - if (warningText != null) 52.dp else 0.dp)
            var level by rememberSaveable { mutableIntStateOf(1) }
            var drag by remember { mutableFloatStateOf(0f) }
            val density = LocalDensity.current
            val settled by animateDpAsState(anchors[level], label = "panel")
            val height = (settled + with(density) { drag.toDp() }).coerceIn(anchors.first(), anchors.last())
            // The map only follows the settled position, so it does not reload tiles while the panel moves
            map(Modifier.fillMaxWidth().height(maxHeight - anchors[minOf(level, 1)] + PANEL_OVERLAP), PANEL_OVERLAP + 4.dp)
            Surface(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(height),
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = 12.dp
            ) {
                Column {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(26.dp)
                            .draggable(
                                rememberDraggableState { drag -= it }, Orientation.Vertical,
                                onDragStopped = { velocity ->
                                    val now = anchors[level] + with(density) { drag.toDp() }
                                    level = when {
                                        velocity < -900f -> minOf(level + 1, 2)
                                        velocity > 900f -> maxOf(level - 1, 0)
                                        else -> anchors.indices.minByOrNull { abs((anchors[it] - now).value) } ?: 1
                                    }
                                    drag = 0f
                                }
                            )
                            .clickable(onClickLabel = "Resize the panel") { level = if (level == 2) 1 else level + 1 }
                            .semantics { contentDescription = "Panel handle" },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(Modifier.size(46.dp, 5.dp).background(MaterialTheme.colorScheme.outline, RoundedCornerShape(3.dp)))
                    }
                    Column(
                        Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) { panel(level == 2) }
                }
            }
        }
        if (warningText != null) {
            // Red only for what says the position is wrong; the other warnings have innocent causes too
            val serious = trust.level == PositionTrustLevel.ALERT ||
                warnings.any { it == ThreatType.UNAUTHENTICATED_SIGNAL || it == ThreatType.LOCATION_MOCK_DETECTED }
            val (background, ink) = when {
                trustReport.isSimulated && trust.level != PositionTrustLevel.ALERT -> Trisat.colors.computedBg to Trisat.colors.computed
                serious -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
                else -> Trisat.colors.cautionBg to Trisat.colors.caution
            }
            Surface(
                onClick = { navigator.open(Screen.Security, 0) },
                // On wide screens only over the map: the panel beside it holds the position state
                modifier = Modifier.align(Alignment.TopStart).fillMaxWidth(if (this@BoxWithConstraints.maxWidth >= 640.dp) 1.2f / 2.2f else 1f)
                    .padding(top = headerBottom, start = 12.dp, end = 12.dp),
                shape = RoundedCornerShape(14.dp),
                color = background,
                contentColor = ink,
                border = BorderStroke(1.dp, ink.copy(alpha = 0.5f))
            ) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Warning, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(warningText, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "See the warnings", Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun PositionRow(
    cockpit: CockpitState,
    simulated: Boolean,
    predicted: Boolean,
    trust: com.example.myapplication.data.gnss.osnma.PositionTrust,
    onClick: () -> Unit
) {
    val colors = Trisat.colors
    val location = cockpit.location
    val (title, tint) = when {
        predicted -> "Predicted sky" to colors.computed
        simulated -> "Simulated position" to colors.computed
        trust.level == PositionTrustLevel.ALERT -> "Do not trust the position" to colors.alert
        trust.level == PositionTrustLevel.AUTHENTICATED -> "Position confirmed by OSNMA" to colors.authenticated
        !location.hasFix -> "No position" to MaterialTheme.colorScheme.onSurfaceVariant
        location.isNetworkLocation -> "Network location" to colors.caution
        !cockpit.fresh -> "Position lost" to colors.caution
        else -> "Position available" to colors.gnss
    }
    val detail = when {
        predicted -> "Orbits, not reception"
        simulated -> "Never authenticated"
        trust.level == PositionTrustLevel.AUTHENTICATED -> "Galileo navigation data authenticated"
        trust.level == PositionTrustLevel.ALERT -> "OSNMA check failed"
        location.isNetworkLocation -> "From cell or Wi-Fi, not satellites"
        location.hasFix && !cockpit.fresh -> "Last one ${(cockpit.now - location.timestampMillis) / 1000} s ago"
        trust.level == PositionTrustLevel.CAUTION -> "OSNMA: caution"
        else -> "Not authenticated"
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = "Open OSNMA", onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconTile(Icons.Rounded.SatelliteAlt, tint, tint.copy(alpha = 0.16f))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            // A second line only with large text: "Position confirmed by OSNMA" must never lose its last word
            Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp, lineHeight = 21.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(detail, fontSize = 13.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Metric(icon: ImageVector, label: String, value: String, unit: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick, shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column {
                Text(label, fontSize = 12.sp, lineHeight = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(value, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 24.sp, maxLines = 1)
                    if (unit.isNotEmpty()) Text(" $unit", fontSize = 13.sp, lineHeight = 21.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Moves the predicted sky up to 12 hours back or forward. */
@Composable
private fun OrbitOffsetCard(gnssViewModel: GnssViewModel) {
    val offset by gnssViewModel.timeOffsetHours.collectAsState()
    val count by gnssViewModel.tleDownloader.totalTleCount.collectAsState()
    val status by gnssViewModel.tleDownloader.downloadStatusText.collectAsState()
    val downloading by gnssViewModel.tleDownloader.isDownloading.collectAsState()
    HeroCard {
        Row {
            Text("Time offset", Modifier.weight(1f), fontWeight = FontWeight.Bold)
            Text(String.format(Locale.US, "%+.1f h", offset), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
        Slider(offset, { gnssViewModel.setTimeOffsetHours(it) }, valueRange = -12f..12f, steps = 47)
        SmallCaption(if (count == 0) status else "Predicted sky, not reception: C/N0 is estimated from the elevation. $status")
        if (count == 0) TextButton(onClick = { gnssViewModel.fetchTleOrbits() }, enabled = !downloading) { Text("Download orbits") }
    }
}
