package com.example.myapplication.ui.cockpit

import android.hardware.GeomagneticField
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Switch
import com.example.myapplication.ui.theme.Trisat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.myapplication.data.gnss.model.LocationData
import com.example.myapplication.data.gnss.model.SatelliteDetail
import com.example.myapplication.data.gnss.osnma.AuthenticationLights
import com.example.myapplication.data.gnss.osnma.PositionTrust
import com.example.myapplication.ui.components.AuthenticationLightsRow
import com.example.myapplication.data.gnss.osnma.PositionTrustLevel
import com.example.myapplication.data.nav.ActiveTarget
import com.example.myapplication.data.nav.DistanceFormat
import com.example.myapplication.data.nav.NavMath
import com.example.myapplication.data.nav.NavPreferences
import com.example.myapplication.data.nav.NavigationController
import com.example.myapplication.data.nav.Poi
import com.example.myapplication.data.nav.RouteFile
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

private const val ARRIVAL_RADIUS_M = 100.0
private const val FIX_MAX_AGE_MS = 10_000L

/**
 * Cockpit-style dashboard: ground speed, track, GNSS altitude, accuracy and the OSNMA state, with the
 * compass, the map with the GPX route and the go-to guidance. Every value says where it comes from.
 * A supplementary aid, not certified for navigation.
 */
@Composable
fun CockpitDashboard(
    navigation: NavigationController,
    location: LocationData,
    satellites: List<SatelliteDetail>,
    positionTrust: PositionTrust,
    isSimulated: Boolean,
    authenticatedSvids: Set<Int> = emptySet(),
    authenticationLights: AuthenticationLights? = null,
    osnmaStandby: Boolean = false
) {
    val prefs by navigation.preferences.collectAsState()
    val orientation by navigation.sensors.state.collectAsState()
    val trail by navigation.trail.collectAsState()
    val pois by navigation.pois.collectAsState()
    val target by navigation.target.collectAsState()
    val recording by navigation.recording.collectAsState()
    val geoid by navigation.geoidSeparationM.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            now = System.currentTimeMillis()
        }
    }
    DisposableEffect(Unit) {
        navigation.sensors.acquire()
        onDispose { navigation.sensors.release() }
    }

    val fresh = location.hasSatelliteFix && now - location.timestampMillis <= FIX_MAX_AGE_MS
    val speedMps = if (fresh && location.hasSpeed) location.speed.toDouble() else null
    val moving = speedMps != null && NavMath.isMoving(speedMps)
    val trackDeg = if (fresh && location.hasBearing && moving) location.bearing.toDouble() else null
    val mslM = if (fresh) navigation.mslAltitudeM(location) else null
    val altM = mslM ?: if (fresh) location.ellipsoidAltitudeM else null
    val declination = remember(location.latitude.toInt(), location.longitude.toInt(), location.hasFix) {
        if (location.hasFix) GeomagneticField(location.latitude.toFloat(), location.longitude.toFloat(), 0f, System.currentTimeMillis()).declination.toDouble() else null
    }
    val headingTrue = orientation.magneticHeadingDeg?.let { m -> declination?.let { NavMath.normalize360(m + it) } ?: m }

    // Vertical speed from the GNSS altitude over the last ~10 s
    val altHistory = remember { mutableStateListOf<Pair<Long, Double>>() }
    LaunchedEffect(location.timestampMillis) {
        if (altM != null) {
            altHistory.add(location.timestampMillis to altM)
            while (altHistory.size > 1 && location.timestampMillis - altHistory.first().first > 10_000L) altHistory.removeAt(0)
        }
    }
    val verticalSpeedMps = if (fresh && altHistory.size >= 3) {
        val (t0, a0) = altHistory.first()
        val (t1, a1) = altHistory.last()
        if (t1 - t0 >= 4_000L) (a1 - a0) / ((t1 - t0) / 1000.0) else null
    } else null

    val colors = Trisat.colors
    var showPois by remember { mutableStateOf(false) }
    var showMaps by remember { mutableStateOf(false) }
    if (showPois) PoiDialog(navigation, pois, location, fresh, prefs, onDismiss = { showPois = false })
    var showRoutes by remember { mutableStateOf(false) }
    if (showRoutes) RoutesDialog(navigation, onDismiss = { showRoutes = false })
    if (showMaps) MapsDialog(
        prefs.mapTiles,
        onToggleTiles = { navigation.updatePreferences { it.copy(mapTiles = !it.mapTiles) } },
        onRoutes = { showMaps = false; navigation.refreshRoutes(); showRoutes = true },
        onDismiss = { showMaps = false }
    )

    val (osnmaLabel, osnmaColor, osnmaBg) = when {
        isSimulated -> Triple("SIMULATED", colors.computed, colors.computedBg)
        positionTrust.level == PositionTrustLevel.AUTHENTICATED -> Triple("OSNMA · AUTH FIX", colors.authenticated, colors.authenticatedBg)
        positionTrust.level == PositionTrustLevel.CAUTION -> Triple("OSNMA · CAUTION", colors.caution, colors.cautionBg)
        positionTrust.level == PositionTrustLevel.ALERT -> Triple("OSNMA · FAILED", colors.alert, colors.cautionBg)
        else -> Triple("NOT AUTHENTICATED", MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.surfaceVariant)
    }

    val mapCard: @Composable (Modifier) -> Unit = { mod ->
        Column(mod, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TrackMap(
                trail = trail,
                current = if (fresh) location.latitude to location.longitude else null,
                courseDeg = trackDeg,
                pois = pois,
                target = target?.poi,
                showTiles = prefs.mapTiles,
                onToggleTiles = { navigation.updatePreferences { it.copy(mapTiles = !it.mapTiles) } },
                modifier = Modifier.fillMaxWidth().height(300.dp)
            )
            MapActions(
                recording = recording,
                hasTarget = target != null,
                onMaps = { showMaps = true },
                onRecord = { if (recording.active) navigation.stopRecording() else navigation.startRecording() },
                onGoTo = { showPois = true }
            )
            if (recording.active) RecordBar(recording)
        }
    }
    val ring: @Composable (Modifier) -> Unit = { mod ->
        SpeedSignalRing(
            speedMps = speedMps,
            unit = prefs.speedUnit,
            satellites = satellites,
            authenticatedSvids = authenticatedSvids,
            osnmaLabel = osnmaLabel,
            osnmaColor = osnmaColor,
            osnmaBg = osnmaBg,
            altitudeText = altM?.let { String.format(Locale.US, "%.0f", it * prefs.altitudeUnit.perMeter) } ?: "---",
            altitudeUnit = prefs.altitudeUnit.label + if (altM != null && mslM == null) " ellipsoid" else "",
            accuracyText = if (fresh && location.accuracy > 0) String.format(Locale.US, "±%.0f", location.accuracy * prefs.altitudeUnit.perMeter) else "---",
            accuracyUnit = prefs.altitudeUnit.label,
            modifier = mod.clickable(onClickLabel = "Change the speed unit") {
                navigation.updatePreferences { it.copy(speedUnit = it.speedUnit.next()) }
            }
        )
    }
    val tiles: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CockpitTile(
                "TRK · true track",
                trackDeg?.let { String.format(Locale.US, "%03.0f", it) } ?: "---",
                "°",
                if (trackDeg != null) DataSource.GNSS else DataSource.NONE,
                Modifier.weight(1f),
                detail = if (trackDeg == null && fresh) "Not moving: no track" else "Course over ground"
            )
            CockpitTile(
                "VS · vertical speed",
                verticalSpeedMps?.let { vs ->
                    if (prefs.altitudeUnit.perMeter > 2) String.format(Locale.US, "%+.0f", vs * 196.85) else String.format(Locale.US, "%+.1f", vs)
                } ?: "---",
                if (prefs.altitudeUnit.perMeter > 2) "ft/min" else "m/s",
                if (verticalSpeedMps != null) DataSource.COMPUTED else DataSource.NONE,
                Modifier.weight(1f),
                detail = "From the GNSS altitude, 10 s"
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CockpitTile(
                "ALT · GNSS",
                altM?.let { String.format(Locale.US, "%.0f", it * prefs.altitudeUnit.perMeter) } ?: "---",
                prefs.altitudeUnit.label,
                if (altM != null) DataSource.GNSS else DataSource.NONE,
                Modifier.weight(1f),
                detail = when {
                    altM == null -> "Tap to change unit"
                    location.mslAltitudeM != null -> "Above mean sea level (receiver)"
                    mslM != null -> String.format(Locale.US, "MSL: ellipsoid − geoid %.1f m", geoid ?: 0.0)
                    else -> "Above the WGS-84 ellipsoid, not MSL"
                },
                onClick = { navigation.updatePreferences { it.copy(altitudeUnit = it.altitudeUnit.next()) } }
            )
            CockpitTile(
                "V-ACC · vertical",
                if (fresh && location.verticalAccuracyMeters > 0) String.format(Locale.US, "±%.0f", location.verticalAccuracyMeters * prefs.altitudeUnit.perMeter) else "---",
                prefs.altitudeUnit.label,
                if (fresh && location.verticalAccuracyMeters > 0) DataSource.GNSS else DataSource.NONE,
                Modifier.weight(1f),
                detail = "Vertical accuracy, estimated by the receiver"
            )
        }
        if (orientation.hasBarometer || orientation.hasAccelerometer) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (orientation.hasBarometer) {
                    CockpitTile(
                        "P-ALT · pressure",
                        orientation.pressureAltitudeM?.let { String.format(Locale.US, "%.0f", it * prefs.altitudeUnit.perMeter) } ?: "---",
                        prefs.altitudeUnit.label,
                        if (orientation.pressureHpa != null) DataSource.PHONE_SENSOR else DataSource.NONE,
                        Modifier.weight(1f),
                        detail = orientation.pressureHpa?.let { String.format(Locale.US, "%.1f hPa · std 1013.25, cabin pressure, not QNH", it) }
                    )
                }
                if (orientation.hasAccelerometer) {
                    CockpitTile(
                        "G · load",
                        orientation.loadFactorG?.let { String.format(Locale.US, "%.2f", it) } ?: "---",
                        "g",
                        if (orientation.loadFactorG != null) DataSource.PHONE_SENSOR else DataSource.NONE,
                        Modifier.weight(1f),
                        detail = "Phone accelerometer, 1.00 at rest"
                    )
                }
            }
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        BoxWithConstraints(Modifier.padding(12.dp)) {
            val wide = maxWidth >= 640.dp
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                StatusStrip(positionTrust, isSimulated, location, fresh, satellites, now)
                if (wide) {
                    // Landscape and tablets: map on the right, ring and instruments on the left
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            ring(Modifier.fillMaxWidth().widthIn(max = 380.dp).align(Alignment.CenterHorizontally))
                            CockpitOsnmaCard(positionTrust, authenticationLights, osnmaStandby)
                            InstrumentsPanel(navigation, prefs, orientation, headingTrue, declination, trackDeg, target, location, fresh)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            mapCard(Modifier.fillMaxWidth())
                            if (target != null) GoToPanel(navigation, prefs, target, pois, location, fresh, speedMps, trackDeg, headingTrue, altM, mslM != null)
                            tiles()
                        }
                    }
                } else {
                    // Phone: map, then the speed and signal ring, then compass and horizon
                    mapCard(Modifier.fillMaxWidth())
                    if (target != null) GoToPanel(navigation, prefs, target, pois, location, fresh, speedMps, trackDeg, headingTrue, altM, mslM != null)
                    ring(Modifier.fillMaxWidth().widthIn(max = 420.dp).align(Alignment.CenterHorizontally))
                    CockpitOsnmaCard(positionTrust, authenticationLights, osnmaStandby)
                    InstrumentsPanel(navigation, prefs, orientation, headingTrue, declination, trackDeg, target, location, fresh)
                    tiles()
                }
                Text(
                    "Supplementary aid, not certified for navigation. Speed, track and altitude come from the GNSS receiver " +
                        "and are not authenticated; the OSNMA state says whether an authenticated Galileo position confirms it.",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** The map's three functions: maps (background and offline use), record a GPX route, go to a point of interest. */
@Composable
private fun MapActions(
    recording: com.example.myapplication.data.nav.RecordingState,
    hasTarget: Boolean,
    onMaps: () -> Unit,
    onRecord: () -> Unit,
    onGoTo: () -> Unit
) {
    val colors = Trisat.colors
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onMaps, modifier = Modifier.weight(1f), contentPadding = ButtonDefaults.TextButtonContentPadding) {
            Icon(Icons.Rounded.Layers, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Maps", fontSize = 12.sp, maxLines = 1)
        }
        Button(
            onClick = onRecord,
            modifier = Modifier.weight(1f),
            contentPadding = ButtonDefaults.TextButtonContentPadding,
            colors = ButtonDefaults.buttonColors(containerColor = if (recording.active) colors.alert else MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = if (recording.active) MaterialTheme.colorScheme.surface else colors.alert)
        ) {
            Icon(if (recording.active) Icons.Rounded.Stop else Icons.Rounded.FiberManualRecord, null, Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(if (recording.active) "Stop" else "Record", fontSize = 12.sp, maxLines = 1)
        }
        OutlinedButton(onClick = onGoTo, modifier = Modifier.weight(1f), contentPadding = ButtonDefaults.TextButtonContentPadding) {
            Icon(Icons.Rounded.Navigation, null, Modifier.size(18.dp), tint = if (hasTarget) colors.computed else LocalContentColor.current)
            Spacer(Modifier.width(4.dp)); Text("Go to POI", fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
private fun MapsDialog(showTiles: Boolean, onToggleTiles: () -> Unit, onRoutes: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Maps") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("OpenStreetMap background", fontWeight = FontWeight.Bold)
                        SmallCaption("Off: only the track, the points and the position are drawn, and no map server sees where you are.")
                    }
                    Switch(checked = showTiles, onCheckedChange = { onToggleTiles() })
                }
                HorizontalDivider()
                Text("Without a connection", fontWeight = FontWeight.Bold)
                SmallCaption(
                    "Map areas you have already viewed stay in the phone's cache and show offline, as long as the cache " +
                        "keeps them. Before a flight or a trip with no coverage, pan over the route at the zoom levels you need. " +
                        "Bulk downloads of whole areas are not allowed by the OpenStreetMap tile policy, so TRISAT does not do them. " +
                        "Without a map the track, the points of interest and the go-to guidance keep working."
                )
                HorizontalDivider()
                OutlinedButton(onClick = onRoutes, modifier = Modifier.fillMaxWidth()) { Text("Saved routes (GPX): share, import, delete") }
            }
        }
    )
}

@Composable
private fun StatusStrip(
    trust: PositionTrust,
    isSimulated: Boolean,
    location: LocationData,
    fresh: Boolean,
    satellites: List<SatelliteDetail>,
    now: Long
) {
    val color = when {
        isSimulated -> Trisat.colors.computed
        trust.level == PositionTrustLevel.AUTHENTICATED -> Trisat.colors.authenticated
        trust.level == PositionTrustLevel.CAUTION -> Trisat.colors.caution
        trust.level == PositionTrustLevel.ALERT -> Trisat.colors.alert
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val utc = remember { SimpleDateFormat("HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") } }
    val sats = satellites.distinctBy { it.constellation to it.svid }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                if (isSimulated) "SIMULATED DATA" else if (trust.level == PositionTrustLevel.AUTHENTICATED) "OSNMA · POSITION CONFIRMED" else trust.title,
                color = color, fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1
            )
            Text(
                when {
                    !location.hasFix -> "No position"
                    location.isNetworkLocation -> "Network location, not satellites"
                    !fresh -> "Position lost (last one ${(now - location.timestampMillis) / 1000} s ago)"
                    else -> "${sats.count { it.usedInFix }} satellites in fix of ${sats.size} tracked"
                },
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1
            )
        }
        Text(utc.format(Date(now)), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    }
}

@Composable
private fun InstrumentsPanel(
    navigation: NavigationController,
    prefs: NavPreferences,
    orientation: com.example.myapplication.data.nav.OrientationState,
    headingTrue: Double?,
    declination: Double?,
    trackDeg: Double?,
    target: ActiveTarget?,
    location: LocationData,
    fresh: Boolean
) {
    val targetBearing = target?.takeIf { fresh }?.poi?.let { NavMath.bearingDeg(location.latitude, location.longitude, it.latitude, it.longitude) }
    val pitch = orientation.pitchDeg - prefs.levelPitchDeg
    val roll = orientation.rollDeg - prefs.levelRollDeg
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            CompassRose(headingTrue, trackDeg, targetBearing, Modifier.fillMaxWidth())
            Text(
                headingTrue?.let { String.format(Locale.US, "HDG %03.0f°T", it) } ?: "No compass",
                fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1
            )
            SourceTag(DataSource.PHONE_SENSOR)
            SmallCaption(
                buildString {
                    orientation.magneticHeadingDeg?.let { append(String.format(Locale.US, "Magnetic %03.0f°", it)) }
                    declination?.let { append(String.format(Locale.US, " · declination %+.1f°", it)) }
                    if (orientation.compassAccuracy < 2) append(" · calibrate: move the phone in a figure 8")
                    append(". Deflected in a car or aircraft: when moving, trust the GNSS track (cyan).")
                }
            )
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            TiltIndicator(pitch, roll, Modifier.fillMaxWidth())
            Text(String.format(Locale.US, "P %+.0f°  R %+.0f°", pitch, roll), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
            SourceTag(DataSource.PHONE_SENSOR)
            TextButton(onClick = {
                navigation.updatePreferences { it.copy(levelPitchDeg = orientation.pitchDeg, levelRollDeg = orientation.rollDeg) }
            }) { Text("Set level here", fontSize = 12.sp) }
            SmallCaption(
                "Phone tilt, not an attitude indicator: reads level in a coordinated turn.",
                Trisat.colors.caution
            )
        }
    }
}

@Composable
private fun GoToPanel(
    navigation: NavigationController,
    prefs: NavPreferences,
    target: ActiveTarget?,
    pois: List<Poi>,
    location: LocationData,
    fresh: Boolean,
    speedMps: Double?,
    trackDeg: Double?,
    headingTrue: Double?,
    altM: Double?,
    altIsMsl: Boolean
) {
    var showPois by remember { mutableStateOf(false) }
    if (showPois) PoiDialog(navigation, pois, location, fresh, prefs, onDismiss = { showPois = false })

    if (target == null) {
        Column(Modifier.fillMaxWidth().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("No target", fontWeight = FontWeight.Bold)
            SmallCaption("Choose a point of interest, or add one with its coordinates, to get distance, bearing and guidance.")
            Spacer(Modifier.height(8.dp))
            Button(onClick = { showPois = true }) { Text("Points of interest (${pois.size})") }
        }
        return
    }
    val poi = target.poi
    val dist = if (fresh) NavMath.distanceM(location.latitude, location.longitude, poi.latitude, poi.longitude) else null
    val brg = if (fresh) NavMath.bearingDeg(location.latitude, location.longitude, poi.latitude, poi.longitude) else null
    val reference = trackDeg ?: headingTrue
    val relative = brg?.let { b -> reference?.let { NavMath.relativeDeg(b, it) } ?: b }
    val arrived = dist != null && dist <= ARRIVAL_RADIUS_M
    val xtk = if (fresh && target.legStartLat != null && target.legStartLon != null)
        NavMath.crossTrackM(target.legStartLat, target.legStartLon, poi.latitude, poi.longitude, location.latitude, location.longitude) else null
    val tc = Trisat.colors
    val arrowColor = when {
        arrived -> tc.authenticated
        relative == null -> MaterialTheme.colorScheme.onSurfaceVariant
        abs(relative) <= 10 -> tc.authenticated
        abs(relative) <= 45 -> tc.caution
        else -> tc.alert
    }
    val dAlt = if (poi.altitudeM != null && altM != null && altIsMsl) poi.altitudeM - altM else null

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(poi.name, fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1)
                Text(
                    when {
                        !fresh -> "Waiting for a position"
                        arrived -> "Arrived (within ${ARRIVAL_RADIUS_M.toInt()} m)"
                        relative == null -> "Bearing shown from north: no track or heading yet"
                        trackDeg != null -> if (abs(relative) <= 5) "On course" else String.format(Locale.US, "Turn %s %.0f°", if (relative > 0) "right" else "left", abs(relative))
                        else -> "Arrow relative to the phone compass (not moving)"
                    },
                    fontSize = 12.sp, color = arrowColor, fontWeight = FontWeight.SemiBold
                )
            }
            OutlinedButton(onClick = { showPois = true }) { Text("POI", fontSize = 12.sp) }
            IconButton(onClick = { navigation.setTarget(null, null) }) { Icon(Icons.Rounded.Stop, "Stop guidance") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            GuidanceArrow(if (fresh) relative else null, arrowColor, Modifier.weight(1f))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                NavLine("DIST", dist?.let { DistanceFormat.format(it, prefs.speedUnit) } ?: "---")
                NavLine("BRG", brg?.let { String.format(Locale.US, "%03.0f°T", it) } ?: "---")
                NavLine("ETA", DistanceFormat.eta(dist?.let { d -> speedMps?.let { NavMath.etaSeconds(d, it) } }))
                NavLine("XTK", xtk?.let { String.format(Locale.US, "%s %s", DistanceFormat.format(abs(it), prefs.speedUnit), if (it >= 0) "R" else "L") } ?: "---")
                if (poi.altitudeM != null) {
                    NavLine("ΔALT", dAlt?.let { String.format(Locale.US, "%+.0f %s", it * prefs.altitudeUnit.perMeter, prefs.altitudeUnit.label) } ?: "---")
                    if (dAlt != null && dist != null) {
                        NavLine("ANGLE", String.format(Locale.US, "%+.1f°", NavMath.verticalAngleDeg(dist, dAlt)))
                        NavLine("SLANT", DistanceFormat.format(NavMath.slantRangeM(dist, dAlt), prefs.speedUnit))
                    }
                }
            }
        }
        SmallCaption(
            "Great-circle distance and true bearing from the GNSS position. XTK: off the line from where the target " +
                "was chosen. ΔALT, ANGLE (+ climb, − descend) and SLANT need the point's altitude and an MSL altitude."
        )
    }
}

@Composable
private fun NavLine(label: String, value: String) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(52.dp))
        Text(value, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
    }
}

@Composable
private fun RecordBar(recording: com.example.myapplication.data.nav.RecordingState) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Recording GPX route", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Trisat.colors.alert)
        Text(
            String.format(Locale.US, "%d points · %d confirmed by OSNMA · %.2f km", recording.points, recording.authenticatedPoints, recording.distanceM / 1000),
            fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun RoutesDialog(navigation: NavigationController, onDismiss: () -> Unit) {
    val routes by navigation.routes.collectAsState()
    val recording by navigation.recording.collectAsState()
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf<RouteFile?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
        val r = exporting
        if (uri != null && r != null) scope.launch {
            runCatching { navigation.exportRoute(r, uri) }
                .onSuccess { message = "Saved ${r.name}" }.onFailure { message = "Could not save: ${it.message}" }
        }
        exporting = null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("GPX routes") },
        text = {
            Column {
                Text("Recorded on this phone, separate from the session log. Save one to share it or open it in another app.", fontSize = 12.sp)
                message?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary) }
                Spacer(Modifier.height(8.dp))
                if (routes.isEmpty()) Text("No routes yet.", fontSize = 12.sp)
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(routes, key = { it.name }) { r ->
                        val live = recording.active && recording.fileName == r.name
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(r.name.removeSuffix("_TRISAT.gpx"), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                                Text(if (live) "recording…" else "${r.sizeBytes / 1024} KB", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(enabled = !live, onClick = { exporting = r; exportLauncher.launch(r.name) }) { Icon(Icons.Rounded.Upload, "Save a copy") }
                            IconButton(enabled = !live, onClick = { navigation.deleteRoute(r) }) { Icon(Icons.Rounded.Delete, "Delete") }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    )
}

@Composable
private fun PoiDialog(
    navigation: NavigationController,
    pois: List<Poi>,
    location: LocationData,
    fresh: Boolean,
    prefs: NavPreferences,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching { navigation.importPois(uri) }
                .onSuccess { message = "$it points imported" }.onFailure { message = "Could not read the GPX file: ${it.message}" }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
        if (uri != null) scope.launch {
            runCatching { navigation.exportPois(uri) }.onSuccess { message = "Points saved" }.onFailure { message = "Could not save: ${it.message}" }
        }
    }
    if (editing) {
        AddPoiDialog(location, fresh, prefs, navigation.mslAltitudeM(location).takeIf { fresh }, onDismiss = { editing = false }) {
            navigation.addPoi(it)
            editing = false
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Points of interest") },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { editing = true }) { Text("Add", fontSize = 12.sp) }
                    OutlinedButton(onClick = { importLauncher.launch(arrayOf("*/*")) }) { Text("Import", fontSize = 12.sp) }
                    OutlinedButton(onClick = { exportLauncher.launch("TRISAT_POI.gpx") }, enabled = pois.isNotEmpty()) { Text("Export", fontSize = 12.sp) }
                }
                message?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary) }
                Spacer(Modifier.height(8.dp))
                if (pois.isEmpty()) Text("No points yet. Add one, or import GPX waypoints.", fontSize = 12.sp)
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(pois, key = { it.id }) { p ->
                        val d = if (fresh) NavMath.distanceM(location.latitude, location.longitude, p.latitude, p.longitude) else null
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(p.name, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
                                Text(
                                    String.format(Locale.US, "%.5f, %.5f", p.latitude, p.longitude) +
                                        (p.altitudeM?.let { String.format(Locale.US, " · %.0f %s", it * prefs.altitudeUnit.perMeter, prefs.altitudeUnit.label) } ?: "") +
                                        (d?.let { " · " + DistanceFormat.format(it, prefs.speedUnit) } ?: ""),
                                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = { navigation.setTarget(p, location); onDismiss() }) { Text("Go") }
                            IconButton(onClick = { navigation.deletePoi(p) }) { Icon(Icons.Rounded.Delete, "Delete") }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    )
}

/** Parses "40.4168, -3.7038" or two separate fields; decimal degrees only. */
internal fun parseCoordinates(lat: String, lon: String): Pair<Double, Double>? {
    val joined = if (lon.isBlank() && lat.contains(',')) lat.split(',').map { it.trim() } else listOf(lat.trim(), lon.trim())
    if (joined.size != 2) return null
    val la = joined[0].replace(" ", "").toDoubleOrNull() ?: return null
    val lo = joined[1].replace(" ", "").toDoubleOrNull() ?: return null
    return if (la in -90.0..90.0 && lo in -180.0..180.0) la to lo else null
}

@Composable
private fun AddPoiDialog(
    location: LocationData,
    fresh: Boolean,
    prefs: NavPreferences,
    currentMslM: Double?,
    onDismiss: () -> Unit,
    onSave: (Poi) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var lat by remember { mutableStateOf("") }
    var lon by remember { mutableStateOf("") }
    var alt by remember { mutableStateOf("") }
    val coords = parseCoordinates(lat, lon)
    val altValue = alt.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull()
    val altOk = alt.isBlank() || altValue != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New point of interest") },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && coords != null && altOk, onClick = {
                onSave(Poi(name.trim(), coords!!.first, coords.second, altValue?.let { it / prefs.altitudeUnit.perMeter }))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(lat, { lat = it }, label = { Text("Latitude (or \"lat, lon\")") }, singleLine = true)
                OutlinedTextField(lon, { lon = it }, label = { Text("Longitude") }, singleLine = true)
                OutlinedTextField(alt, { alt = it }, label = { Text("Altitude MSL (${prefs.altitudeUnit.label}, optional)") }, singleLine = true)
                Text("Decimal degrees, south and west negative.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (fresh) {
                    TextButton(onClick = {
                        lat = String.format(Locale.US, "%.6f", location.latitude)
                        lon = String.format(Locale.US, "%.6f", location.longitude)
                        currentMslM?.let { alt = String.format(Locale.US, "%.0f", it * prefs.altitudeUnit.perMeter) }
                        if (name.isBlank()) name = "Here " + SimpleDateFormat("HH:mm", Locale.US).format(Date())
                    }) { Text("Use my current position") }
                }
            }
        }
    )
}

/**
 * OSNMA start lights under the speed ring, as on iPhone and iPad. With the TLE-predicted sky there are no
 * Galileo navigation messages, so the card shows unlit lamps and says how to start the checks.
 */
@Composable
private fun CockpitOsnmaCard(trust: PositionTrust, lights: AuthenticationLights?, standby: Boolean) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(16.dp))
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Shield, contentDescription = null, tint = Trisat.colors.gnss, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Galileo OSNMA Authentication", style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (standby) {
                Text("STANDBY", fontSize = 10.sp, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
        Spacer(Modifier.height(10.dp))
        if (standby) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                repeat(6) {
                    Box(Modifier.size(20.dp).background(MaterialTheme.colorScheme.outlineVariant, CircleShape))
                }
            }
            Text(
                "The predicted sky carries no Galileo navigation messages, so nothing can be authenticated. " +
                    "Use the phone's receiver, a USB receiver or the UDP bridge to start the OSNMA checks.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp)
            )
        } else {
            AuthenticationLightsRow(trust, lights)
        }
    }
}
