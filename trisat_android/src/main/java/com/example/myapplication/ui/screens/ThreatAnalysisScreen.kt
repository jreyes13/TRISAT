package com.example.myapplication.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.window.core.layout.WindowWidthSizeClass
import com.example.myapplication.data.gnss.engine.AssistedOsnmaUiState
import com.example.myapplication.data.gnss.model.GeometryDop
import com.example.myapplication.data.gnss.model.IntelligenceLogEntry
import com.example.myapplication.data.gnss.model.OsnmaStatus
import com.example.myapplication.data.gnss.model.ThreatFinding
import com.example.myapplication.data.gnss.model.ThreatScenario
import com.example.myapplication.ui.components.StatusBadge
import com.example.myapplication.ui.components.StatusLevel
import com.example.myapplication.ui.theme.TRISATTheme
import com.example.myapplication.ui.viewmodel.GnssViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Suppress("DEPRECATION")
@Composable
fun ThreatAnalysisScreen(
    gnssViewModel: GnssViewModel = viewModel(),
    onNavigateToSettings: () -> Unit = {}
) {
    val trustReport by gnssViewModel.trustReportState.collectAsState()
    val activeScenario by gnssViewModel.activeScenarioState.collectAsState()
    val gnssStatus by gnssViewModel.gnssStatusState.collectAsState()
    val locationData by gnssViewModel.locationState.collectAsState()
    val gnssMeasurements by gnssViewModel.gnssMeasurementsState.collectAsState()
    val isMockMode by gnssViewModel.isMockMode.collectAsState()
    val receiverMode by gnssViewModel.receiverMode.collectAsState()
    val assistedOsnma by gnssViewModel.assistedOsnmaState.collectAsState()
    val liveOsnma by gnssViewModel.liveOsnmaState.collectAsState()
    val rfMonitor by gnssViewModel.rfMonitorState.collectAsState()

    val isStandby = gnssStatus.satellites.isEmpty() && !isMockMode && receiverMode != com.example.myapplication.data.gnss.model.GnssReceiverMode.SIMULATION_TLE
    if (isStandby) {
        // The RTL-SDR measures the RF band itself, so its card is shown even without GNSS telemetry
        // (RTL-SDR plugged in alone). It never feeds the position or the OSNMA status.
        if (rfMonitor.isConnected) {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
                com.example.myapplication.ui.components.RfInterferenceCard(
                    state = rfMonitor,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)
                )
                ThreatStandbyView(onNavigateToSettings = onNavigateToSettings, modifier = Modifier.weight(1f))
            }
        } else {
            ThreatStandbyView(onNavigateToSettings = onNavigateToSettings)
        }
        return
    }

    val findings = com.example.myapplication.data.gnss.engine.TrustScoringEngine.withRfMonitor(
        trustReport.findings, if (rfMonitor.isConnected) rfMonitor.level else com.example.myapplication.data.rf.RfLevel.OFF, rfMonitor.levelDetail
    )
    val overall = ThreatFinding.overall(findings)
    val osnmaStatus = trustReport.osnmaStatus

    val windowAdaptiveInfo = currentWindowAdaptiveInfo()
    val isWideScreen = windowAdaptiveInfo.windowSizeClass.windowWidthSizeClass != WindowWidthSizeClass.COMPACT

    if (isWideScreen) {
        // Wide Screen Layout (Tablet / Foldable)
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Left Pane: Anti-Spoofing Overview & Interactive Controls & DOP / OSNMA
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    AntiSpoofingOverviewCard(
                        overall = overall,
                        activeScenario = activeScenario,
                        onSelectScenario = { scenario -> gnssViewModel.selectThreatScenario(scenario) }
                    )
                }

                items(findings) { finding ->
                    ThreatFindingCard(finding = finding)
                }

                item {
                    DopGeometryBreakdownCard(
                        dop = trustReport.dop,
                        isSimulated = trustReport.isSimulated
                    )
                }

                item {
                    OsnmaAuthenticationCard(osnmaStatus = osnmaStatus)
                }

                if (!isMockMode) {
                    item {
                        com.example.myapplication.ui.components.OsnmaLiveEventsCard(state = liveOsnma)
                    }
                }

                item {
                    com.example.myapplication.ui.components.RfInterferenceCard(state = rfMonitor)
                }

                if (com.example.myapplication.data.gnss.engine.AssistedOsnmaFeature.ENABLED) item {
                    AssistedOsnmaControlCard(
                        state = assistedOsnma,
                        onUrlChanged = { gnssViewModel.updateAssistedOsnmaUrl(it) },
                        onToggleConnect = { gnssViewModel.toggleAssistedOsnma() }
                    )
                }

            }

            // Right Pane: Live Threat Logs
            LazyColumn(
                modifier = Modifier
                    .weight(1.1f)
                    .fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Text(
                        text = "Check Log (${trustReport.intelligenceLogs.size} Events)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                items(trustReport.intelligenceLogs.reversed()) { log ->
                    IntelligenceLogCard(entry = log)
                }
            }
        }
    } else {
        // Compact Phone Layout
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                AntiSpoofingOverviewCard(
                    overall = overall,
                    activeScenario = activeScenario,
                    onSelectScenario = { scenario -> gnssViewModel.selectThreatScenario(scenario) }
                )
            }

            items(findings) { finding ->
                ThreatFindingCard(finding = finding)
            }

            item {
                com.example.myapplication.ui.screens.EarthIntelligenceLocationCard(
                    location = locationData,
                    satelliteCount = gnssStatus.satelliteCount,
                    constellationCount = gnssStatus.constellationCounts.size
                )
            }

            item {
                com.example.myapplication.ui.screens.Cn0BandDistributionCard(satellites = gnssStatus.satellites)
            }

            item {
                com.example.myapplication.ui.screens.RawClockAndAgcCard(gnssMeasurements = gnssMeasurements)
            }

            item {
                Text(
                    text = "Satellite Geometry",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp)
                )
            }

            item {
                DopGeometryBreakdownCard(
                    dop = trustReport.dop,
                    isSimulated = trustReport.isSimulated
                )
            }

            item {
                OsnmaAuthenticationCard(osnmaStatus = osnmaStatus)
            }

            if (!isMockMode) {
                item {
                    com.example.myapplication.ui.components.OsnmaLiveEventsCard(state = liveOsnma)
                }
            }

            item {
                com.example.myapplication.ui.components.RfInterferenceCard(state = rfMonitor)
            }

            if (com.example.myapplication.data.gnss.engine.AssistedOsnmaFeature.ENABLED) item {
                AssistedOsnmaControlCard(
                    state = assistedOsnma,
                    onUrlChanged = { gnssViewModel.updateAssistedOsnmaUrl(it) },
                    onToggleConnect = { gnssViewModel.toggleAssistedOsnma() }
                )
            }

            item {
                Text(
                    text = "Check Log",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp, top = 8.dp)
                )
            }

            items(trustReport.intelligenceLogs.reversed()) { log ->
                IntelligenceLogCard(entry = log)
            }
        }
    }
}

private fun ThreatFinding.Tone.statusLevel(): StatusLevel = when (this) {
    ThreatFinding.Tone.CLEAR -> StatusLevel.SECURE
    ThreatFinding.Tone.CAUTION -> StatusLevel.WARNING
    ThreatFinding.Tone.ALERT -> StatusLevel.ALERT
    ThreatFinding.Tone.NOT_CHECKED, ThreatFinding.Tone.SIMULATED -> StatusLevel.INFO
}

@Composable
fun ThreatFindingCard(finding: ThreatFinding) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = finding.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            StatusBadge(text = finding.status, level = finding.tone.statusLevel())
            Text(
                text = finding.details,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun AntiSpoofingOverviewCard(
    overall: ThreatFinding,
    activeScenario: ThreatScenario,
    onSelectScenario: (ThreatScenario) -> Unit
) {
    val isAlert = overall.tone == ThreatFinding.Tone.ALERT
    val textColor = if (isAlert) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isAlert) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = when (overall.tone) {
                        ThreatFinding.Tone.CLEAR -> Icons.Rounded.GppGood
                        ThreatFinding.Tone.ALERT -> Icons.Rounded.GppBad
                        ThreatFinding.Tone.CAUTION -> Icons.Rounded.Warning
                        else -> Icons.Rounded.Shield
                    },
                    contentDescription = null,
                    tint = when (overall.tone) {
                        ThreatFinding.Tone.CLEAR -> MaterialTheme.colorScheme.tertiary
                        ThreatFinding.Tone.ALERT -> MaterialTheme.colorScheme.onErrorContainer
                        ThreatFinding.Tone.CAUTION -> MaterialTheme.colorScheme.secondary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(38.dp)
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = overall.status,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = textColor
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Most serious result of the checks below. It does not say whether the position is authenticated: see the Cockpit.",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isAlert) textColor else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "Simulated scenario (simulation mode only):",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (isAlert) textColor else MaterialTheme.colorScheme.primary
            )

            Spacer(modifier = Modifier.height(8.dp))

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(ThreatScenario.entries) { scenario ->
                    val isSelected = activeScenario == scenario
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelectScenario(scenario) },
                        label = { Text(scenario.displayName, fontSize = 12.sp) },
                        leadingIcon = if (isSelected) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        } else null
                    )
                }
            }
        }
    }
}

@Composable
fun DopGeometryBreakdownCard(
    dop: GeometryDop?,
    isSimulated: Boolean
) {
    val rating = when {
        dop == null -> "NO DATA"
        dop.hdop <= 2.0 -> "EXCELLENT"
        dop.hdop <= 3.5 -> "GOOD"
        dop.hdop <= 5.0 -> "MODERATE"
        else -> "POOR GEOMETRY"
    }
    val geometryRating = if (isSimulated && dop != null) "SIMULATED · $rating" else rating
    val ratingLevel = when {
        dop == null || isSimulated -> StatusLevel.INFO
        dop.hdop <= 2.0 -> StatusLevel.SECURE
        dop.hdop <= 5.0 -> StatusLevel.WARNING
        else -> StatusLevel.ALERT
    }
    fun shown(value: Double?) = if (value == null) "--" else String.format(Locale.US, "%.2f", value)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Dilution of Precision",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                StatusBadge(
                    text = geometryRating,
                    level = ratingLevel
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                DopMetricBox(
                    label = "HDOP (Horizontal)",
                    value = shown(dop?.hdop),
                    status = "Lower is better",
                    modifier = Modifier.weight(1f)
                )

                Spacer(modifier = Modifier.width(10.dp))

                DopMetricBox(
                    label = "VDOP (Vertical)",
                    value = shown(dop?.vdop),
                    status = "Lower is better",
                    modifier = Modifier.weight(1f)
                )

                Spacer(modifier = Modifier.width(10.dp))

                DopMetricBox(
                    label = "PDOP (Position)",
                    value = shown(dop?.pdop),
                    status = "Lower is better",
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
fun DopMetricBox(
    label: String,
    value: String,
    status: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = status,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary,
                fontSize = 10.sp
            )
        }
    }
}

@Composable
fun OsnmaAuthenticationCard(osnmaStatus: OsnmaStatus) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Key,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Galileo OSNMA",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                val level = when (osnmaStatus) {
                    OsnmaStatus.VERIFIED, OsnmaStatus.ASSISTED_AUTHENTICATED, OsnmaStatus.BITWISE_VERIFIED -> StatusLevel.SECURE
                    OsnmaStatus.UNAUTHENTICATED -> StatusLevel.WARNING
                    OsnmaStatus.FAILED -> StatusLevel.ALERT
                    OsnmaStatus.SIMULATED_FAILURE -> StatusLevel.WARNING
                    OsnmaStatus.SIMULATED, OsnmaStatus.NOT_AVAILABLE -> StatusLevel.INFO
                }

                StatusBadge(
                    text = osnmaStatus.label,
                    level = level
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = osnmaStatus.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(10.dp))

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = "E1B Navigation Message Cryptography:",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Session status: ${osnmaStatus.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                }
            }
        }
    }
}

@Composable
fun AssistedOsnmaControlCard(
    state: AssistedOsnmaUiState,
    onUrlChanged: (String) -> Unit,
    onToggleConnect: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Assisted OSNMA (GST & 2s Bitwise)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                StatusBadge(
                    text = if (state.isConnected) "CONNECTED" else "STANDBY",
                    level = if (state.mismatchCount > 0 || state.isTimeSpoofingSuspected) StatusLevel.ALERT
                    else if (state.isConnected) StatusLevel.SECURE
                    else StatusLevel.INFO
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            OutlinedTextField(
                value = state.serverUrl,
                onValueChange = onUrlChanged,
                singleLine = true,
                label = { Text("Assisted OSNMA Server URL") },
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(8.dp))

            Button(
                onClick = onToggleConnect,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (state.isConnected) "Disconnect Assisted OSNMA" else "Connect Assisted OSNMA")
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = state.gstBanner,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = state.bitwiseBanner,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun IntelligenceLogCard(entry: IntelligenceLogEntry) {
    val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    val timeStr = formatter.format(Date(entry.timestampMillis))

    val statusLevel = when (entry.severity) {
        "SECURE" -> StatusLevel.SECURE
        "WARNING" -> StatusLevel.WARNING
        "ALERT" -> StatusLevel.ALERT
        else -> StatusLevel.INFO
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "[${entry.tag}] $timeStr",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                StatusBadge(
                    text = entry.severity,
                    level = statusLevel
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = entry.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun ThreatStandbyView(
    onNavigateToSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(0.92f),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                    modifier = Modifier.size(80.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(42.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                Text(
                    text = "Threat Analysis Standby",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "Electronic warfare, jamming, spoofing, and Galileo OSNMA verification metrics require an active RF satellite stream.\n\nStandby until satellite signals are locked, or activate CelesTrak TLE Simulation in Settings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(24.dp))

                Button(
                    onClick = onNavigateToSettings,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Go to Settings / TLE")
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
fun ThreatAnalysisScreenPreview() {
    TRISATTheme {
        ThreatAnalysisScreen()
    }
}
