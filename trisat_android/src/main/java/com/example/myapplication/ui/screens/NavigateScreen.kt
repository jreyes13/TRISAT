package com.example.myapplication.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.myapplication.data.gnss.model.*
import com.example.myapplication.navigation.AppNavigator
import com.example.myapplication.navigation.SettingsSection
import com.example.myapplication.ui.cockpit.*
import com.example.myapplication.ui.components.*
import com.example.myapplication.ui.theme.Trisat
import com.example.myapplication.ui.viewmodel.GnssViewModel
import java.util.Locale
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import kotlin.math.sqrt


@Composable
fun NavigateScreen(navigator: AppNavigator, gnssViewModel: GnssViewModel = viewModel()) {
    val location by gnssViewModel.locationState.collectAsState()
    val history by gnssViewModel.positionHistoryState.collectAsState()
    val isMockMode by gnssViewModel.isMockMode.collectAsState()
    val cockpit = rememberCockpitState(gnssViewModel.navigation, location)
    val navigation = cockpit.navigation
    var showPois by remember { mutableStateOf(false) }
    var showMaps by remember { mutableStateOf(false) }
    var showRoutes by remember { mutableStateOf(false) }
    if (showPois) PoiDialog(navigation, cockpit.pois, location, cockpit.fresh, cockpit.prefs) { showPois = false }
    if (showRoutes) RoutesDialog(navigation) { showRoutes = false }
    if (showMaps) MapsDialog(
        cockpit.prefs.mapTiles, onToggleTiles = { cockpit.toggleTiles() },
        onRoutes = { showMaps = false; navigation.refreshRoutes(); showRoutes = true }, onDismiss = { showMaps = false }
    )

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { ScreenTitle("Navigate", "Units") { navigator.openSettings(SettingsSection.APPEARANCE) } }
        item { DesignTabs(listOf("Instruments", "Routes and points", "History"), navigator.navigateTab) { navigator.navigateTab = it } }
        when (navigator.navigateTab) {
            0 -> {
                item {
                    if (cockpit.target != null) HeroCard {
                        GoToPanel(
                            navigation, cockpit.prefs, cockpit.target, cockpit.pois, location, cockpit.fresh, cockpit.speedMps,
                            cockpit.trackDeg, cockpit.headingTrue, cockpit.altM, cockpit.mslM != null
                        )
                    } else EntryRow(Icons.Rounded.Place, "Choose a destination", "Distance, bearing and guidance to a point") { showPois = true }
                }
                item {
                    HeroCard {
                        Row {
                            Column(Modifier.weight(1f)) {
                                Kicker(if (isMockMode) "Speed · simulated" else "Speed", if (isMockMode) Trisat.colors.computed else MaterialTheme.colorScheme.primary)
                                Text(
                                    "${cockpit.speedText} ${cockpit.prefs.speedUnit.label}", fontSize = 32.sp, fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(cockpit.altitudeLabel, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${cockpit.altitudeText} ${cockpit.prefs.altitudeUnit.label}", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        InstrumentsPanel(
                            navigation, cockpit.prefs, cockpit.orientation, cockpit.headingTrue, cockpit.declination, cockpit.trackDeg,
                            cockpit.target, location, cockpit.fresh
                        )
                    }
                }
                item { CockpitTiles(cockpit) }
                item {
                    SmallCaption(
                        "Supplementary aid, not certified for navigation. Speed, track and altitude come from the GNSS receiver and are not authenticated."
                    )
                }
            }
            1 -> {
                item {
                    val recording = cockpit.recording
                    HeroCard {
                        Kicker(if (recording.active) "Recording" else "GPX route", if (recording.active) Trisat.colors.alert else MaterialTheme.colorScheme.primary)
                        Text(if (recording.active) "Your route is being recorded" else "Record your route", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        if (recording.active) RecordBar(recording)
                        else SmallCaption("Kept on this phone. Each point says whether an OSNMA-authenticated position confirmed it.")
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { if (recording.active) navigation.stopRecording() else navigation.startRecording() },
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = if (recording.active) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
                            else ButtonDefaults.buttonColors()
                        ) {
                            Icon(if (recording.active) Icons.Rounded.Stop else Icons.Rounded.FiberManualRecord, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (recording.active) "Stop recording" else "Record GPX route", fontWeight = FontWeight.Bold)
                        }
                    }
                }
                item { EntryRow(Icons.Rounded.Place, "Points of interest", "${cockpit.pois.size} saved · add, import, go to") { showPois = true } }
                item { EntryRow(Icons.Rounded.Folder, "Saved routes", "Save a copy or delete") { navigation.refreshRoutes(); showRoutes = true } }
                item { EntryRow(Icons.Rounded.Map, "Map background", if (cockpit.prefs.mapTiles) "OpenStreetMap" else "Off") { showMaps = true } }
            }
            else -> item {
                PositionHistoryCard(history, isMockMode, { gnssViewModel.clearPositionHistory() }, { gnssViewModel.resetAGnssData() })
            }
        }
    }
}

/** What the receiver says about its own accuracy, over the samples kept. It is not an error against a known point. */
@Composable
private fun PositionHistoryCard(history: List<LocationData>, simulated: Boolean, onClear: () -> Unit, onRemoveAGnss: () -> Unit) {
    fun rms(values: List<Float>): Double? = values.filter { it > 0f }.takeIf { it.isNotEmpty() }?.let { v -> sqrt(v.sumOf { it.toDouble() * it } / v.size) }
    val horizontal = remember(history) { rms(history.map { it.accuracy }) }
    val vertical = remember(history) { rms(history.map { it.verticalAccuracyMeters }) }
    fun shown(value: Double?) = value?.let { String.format(Locale.US, "%.2f m", it) } ?: "--"
    HeroCard {
        Kicker(if (simulated) "Position history · simulated" else "Position history", if (simulated) Trisat.colors.computed else MaterialTheme.colorScheme.primary)
        Text("${history.size} samples", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        InfoRow("Horizontal accuracy, RMS", shown(horizontal))
        InfoRow("Vertical accuracy, RMS", shown(vertical))
        InfoRow("3D accuracy, RMS", shown(if (horizontal != null && vertical != null) sqrt(horizontal * horizontal + vertical * vertical) else null))
        Spacer(Modifier.height(6.dp))
        SmallCaption("Estimated by the receiver itself, not measured against a known point.")
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClear, Modifier.fillMaxWidth(), enabled = history.isNotEmpty()) {
            Icon(Icons.Rounded.DeleteSweep, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Clear the history")
        }
        OutlinedButton(onRemoveAGnss, Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Remove A-GNSS data")
        }
    }
}
