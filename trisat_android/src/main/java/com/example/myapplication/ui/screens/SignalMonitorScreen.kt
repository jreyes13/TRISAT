package com.example.myapplication.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.example.myapplication.data.gnss.model.ConstellationType
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.SatelliteAlt
import androidx.compose.material.icons.rounded.SignalCellular4Bar
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.window.core.layout.WindowWidthSizeClass
import com.example.myapplication.data.gnss.model.GnssMeasurementsData
import com.example.myapplication.data.gnss.model.GnssStatusData
import com.example.myapplication.data.gnss.model.SatelliteDetail
import com.example.myapplication.data.gnss.osnma.AuthenticationLights
import com.example.myapplication.data.gnss.osnma.PositionTrust
import com.example.myapplication.ui.components.AuthenticationLightsRow
import com.example.myapplication.ui.components.SignalStrengthCard
import com.example.myapplication.ui.components.StatusBadge
import com.example.myapplication.ui.components.StatusLevel
import com.example.myapplication.ui.components.rememberAuthentication
import com.example.myapplication.ui.theme.TRISATTheme
import com.example.myapplication.ui.viewmodel.GnssViewModel
import java.util.Locale

data class FrequencyBandSummary(
    val bandName: String,
    val frequencyLabel: String,
    val satelliteCount: Int,
    val averageCn0DbHz: Float,
    val peakCn0DbHz: Float
)

@Suppress("DEPRECATION")
@Composable
fun SignalMonitorScreen(
    gnssViewModel: GnssViewModel = viewModel(),
    onNavigateToSettings: () -> Unit = {}
) {
    val gnssStatus by gnssViewModel.gnssStatusState.collectAsState()
    val gnssMeasurements by gnssViewModel.gnssMeasurementsState.collectAsState()
    val locationData by gnssViewModel.locationState.collectAsState()
    val trustReport by gnssViewModel.trustReportState.collectAsState()
    val isMockMode by gnssViewModel.isMockMode.collectAsState()
    val inavMessages by gnssViewModel.inavMessagesState.collectAsState()
    val hasInavSupport by gnssViewModel.hasInavSupportState.collectAsState()
    val inavDiagnostics by gnssViewModel.inavDiagnosticsState.collectAsState()
    val receiverMode by gnssViewModel.receiverMode.collectAsState()

    val liveOsnma by gnssViewModel.liveOsnmaState.collectAsState()
    val satellites = gnssStatus.satellites
    val (positionTrust, authenticationLights) = rememberAuthentication(
        liveOsnma, isMockMode, locationData,
        galileoInFix = satellites.filter { it.usedInFix && it.constellation == ConstellationType.GALILEO }.map { it.svid }.toSet()
    )
    // Simulated satellites never get a lock; nor do live bars from a replayed log's authentication
    val authenticatedSvids = if (isMockMode || liveOsnma.replayClockMillis != null) emptySet()
        else liveOsnma.summary.usableSvids.toSet()

    // Standby view if awaiting live satellite hardware data
    val isStandby = satellites.isEmpty() && !isMockMode && receiverMode != com.example.myapplication.data.gnss.model.GnssReceiverMode.SIMULATION_TLE
    if (isStandby) {
        SignalStandbyView(positionTrust, onNavigateToSettings = onNavigateToSettings, authenticationLights = authenticationLights)
        return
    }

    // One constellation filter for the skyplot, the bars and the position below them
    var selectedConstellation by rememberSaveable { mutableStateOf<ConstellationType?>(null) }
    val udpState by gnssViewModel.udpReceiverState.collectAsState()
    val usbState by gnssViewModel.usbReceiverState.collectAsState()
    val isWifiBridge = udpState.status == com.example.myapplication.data.gnss.net.UdpReceiverStatus.STREAMING &&
        usbState.status != com.example.myapplication.data.gnss.usb.UsbReceiverStatus.STREAMING
    val skySatellites = if (selectedConstellation == null) satellites else satellites.filter { it.constellation == selectedConstellation }
    val inavSvidSet = remember(inavMessages) { inavMessages.filter { it.isGalileoInav }.map { it.svid }.toSet() }

    // Skyplot, bars, start lights and the position for the chosen constellation, in that order
    val mainCards: LazyListScope.() -> Unit = {
        item { com.example.myapplication.ui.components.SkyplotCard(satellites = skySatellites, inavSvidSet = inavSvidSet) }
        item { SignalStrengthCard(satellites, authenticatedSvids, selectedConstellation) { selectedConstellation = it } }
        item { OsnmaAuthenticationCard(positionTrust, authenticationLights) }
        item {
            com.example.myapplication.ui.components.FilteredPositionCard(
                selected = selectedConstellation,
                satellites = satellites,
                location = locationData,
                liveOsnma = liveOsnma,
                positionTrust = positionTrust,
                receiverMode = receiverMode,
                isWifiBridge = isWifiBridge
            )
        }
    }
    val detailCards: LazyListScope.() -> Unit = {
        item {
            HeaderStatsCard(
                gnssStatus = gnssStatus,
                estimatedHdop = trustReport.estimatedHdop,
                isMockMode = isMockMode,
                onToggleMockMode = { gnssViewModel.toggleMockMode(it) }
            )
        }
        item { ConstellationReceptionCard(satellites = satellites) }
        item { Cn0BandDistributionCard(satellites = satellites) }
        item { RawClockAndAgcCard(gnssMeasurements = gnssMeasurements) }
        item { GalileoOsnmaReceptionCard(satellites = satellites, diagnostics = inavDiagnostics) }
        item {
            GalileoInavDiagnosticCard(
                hasInavSupport = hasInavSupport,
                inavMessages = inavMessages,
                diagnostics = inavDiagnostics
            )
        }
        item { MapAndLocationActionCard(location = locationData) }
    }

    val windowAdaptiveInfo = currentWindowAdaptiveInfo()
    val isWideScreen = windowAdaptiveInfo.windowSizeClass.windowWidthSizeClass != WindowWidthSizeClass.COMPACT

    if (isWideScreen) {
        // Wide Adaptive Split View Layout (Tablet / Foldable)
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                content = mainCards
            )
            LazyColumn(
                modifier = Modifier.weight(1.2f).fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                content = detailCards
            )
        }
    } else {
        // Compact Screen Layout (Phones)
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            mainCards()
            detailCards()
        }
    }
}

/** Start lights and what is still missing for an OSNMA-authenticated position. */
@Composable
fun OsnmaAuthenticationCard(positionTrust: PositionTrust, authenticationLights: AuthenticationLights?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Galileo OSNMA Authentication",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            AuthenticationLightsRow(positionTrust, authenticationLights, Modifier.padding(top = 12.dp))
        }
    }
}

@Composable
fun HeaderStatsCard(
    gnssStatus: GnssStatusData,
    estimatedHdop: Float,
    isMockMode: Boolean,
    onToggleMockMode: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "GNSS Raw Signal Monitor",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${gnssStatus.satellites.distinctBy { it.constellation to it.svid }.size} Satellites Tracked",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Avg C/N0: ${String.format(Locale.US, "%.1f", gnssStatus.averageCn0DbHz)} dB-Hz • HDOP: ${String.format(Locale.US, "%.2f", estimatedHdop)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusBadge(
                    text = if (isMockMode) "SIMULATION MODE" else "REAL HARDWARE",
                    level = if (isMockMode) StatusLevel.WARNING else StatusLevel.SECURE
                )

                OutlinedButton(
                    onClick = { onToggleMockMode(!isMockMode) },
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = if (isMockMode) "Use Real Hardware" else "Use Simulation",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
fun GalileoInavDiagnosticCard(
    hasInavSupport: Boolean,
    inavMessages: List<com.example.myapplication.data.gnss.model.GalileoInavMessage>,
    diagnostics: com.example.myapplication.data.gnss.model.InavDiagnostics
) {
    val verdict = diagnostics.verdict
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
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "Galileo I/NAV & OSNMA Receiver Test",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Raw Navigation Frame Broadcasts (`TYPE_GAL_I`)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                StatusBadge(
                    text = verdict.label,
                    level = if (verdict == com.example.myapplication.data.gnss.model.InavVerdict.OSNMA_RECEIVED) {
                        StatusLevel.SECURE
                    } else {
                        StatusLevel.WARNING
                    }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = verdict.explanation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Pages: ${diagnostics.pagesReceived} · CRC OK: ${diagnostics.crcValidPages} · " +
                    "OSNMA ≠ 0: ${diagnostics.nonZeroOsnmaPages} · Unparsed: ${diagnostics.unparsedPages}",
                style = MaterialTheme.typography.labelMedium,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
            )
            Text(
                text = "Payload size: ${if (diagnostics.lastPayloadBytes > 0) "${diagnostics.lastPayloadBytes} bytes" else "—"} · " +
                    "SVs with OSNMA: ${
                        if (diagnostics.satellitesWithOsnma.isEmpty()) "—"
                        else diagnostics.satellitesWithOsnma.sorted().joinToString(" ") { "E%02d".format(it) }
                    }",
                style = MaterialTheme.typography.labelMedium,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
            )
            diagnostics.lastOsnma40Hex?.let { hex ->
                Text(
                    text = "Last OSNMA (E%02d): HKROOT %s · MACK %s".format(
                        diagnostics.lastOsnmaSvid ?: 0, hex.take(2), hex.drop(2)
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            if (hasInavSupport) {
                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "Captured Galileo I/NAV Pages: ${inavMessages.size}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )

                Spacer(modifier = Modifier.height(8.dp))

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    inavMessages.takeLast(3).forEach { msg ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(
                                    text = "Galileo Satellite ${msg.formattedSvid} • SubMessage ID ${msg.submessageId}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                                Text(
                                    text = "Payload Hex: 0x${msg.hexData.take(32)}...",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * What the receiver delivers for OSNMA. The authenticated position itself is on the Dashboard, so this card
 * must not show coordinates or an accuracy.
 */
@Composable
fun GalileoOsnmaReceptionCard(
    satellites: List<SatelliteDetail>,
    diagnostics: com.example.myapplication.data.gnss.model.InavDiagnostics
) {
    val galileoCount = satellites.filter { it.constellation == ConstellationType.GALILEO }.distinctBy { it.svid }.size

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
                    text = "Galileo OSNMA Reception",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "These counters show what the receiver delivers. The OSNMA-authenticated position is on the " +
                    "Dashboard, and the verification events are in Threat Analysis.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))
            ReceptionRow("Galileo satellites tracked", galileoCount.toString())
            ReceptionRow("CRC-valid I/NAV pages", diagnostics.crcValidPages.toString())
            ReceptionRow("Satellites with OSNMA bits", diagnostics.satellitesWithOsnma.size.toString())
        }
    }
}

@Composable
private fun ReceptionRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
fun MapAndLocationActionCard(
    location: com.example.myapplication.data.gnss.model.LocationData
) {
    val context = LocalContext.current
    var isCopied by remember { mutableStateOf(false) }

    val latStr = String.format(Locale.US, "%.6f", location.latitude)
    val lngStr = String.format(Locale.US, "%.6f", location.longitude)
    val formattedCoords = "$latStr, $lngStr"

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(modifier = Modifier.weight(1f).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Map,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Receiver Position & Navigator",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Export coordinates to external navigation tools",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                StatusBadge(
                    text = if (isCopied) "COPIED!" else "GEO INTEL",
                    level = if (isCopied) StatusLevel.SECURE else StatusLevel.INFO
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "Current Position Coordinates:",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "$formattedCoords (Alt: ${String.format(Locale.US, "%.1f", location.altitude)}m)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                androidx.compose.material3.Button(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = ClipData.newPlainText("TRISAT Coordinates", formattedCoords)
                        clipboard.setPrimaryClip(clip)
                        isCopied = true
                        Toast.makeText(context, "Coordinates copied to clipboard!", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Copy Coordinates", fontSize = 11.sp, maxLines = 1, softWrap = false)
                }

                androidx.compose.material3.OutlinedButton(
                    onClick = {
                        try {
                            val uri = Uri.parse("geo:${location.latitude},${location.longitude}?q=${location.latitude},${location.longitude}(TRISAT+Fix)")
                            val intent = Intent(Intent.ACTION_VIEW, uri)
                            context.startActivity(intent)
                        } catch (_: Exception) {
                            Toast.makeText(context, "No navigation app found", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Google Maps", fontSize = 11.sp, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/** Reception per constellation. The receiver reports one combined position, never one per constellation. */
@Composable
fun ConstellationReceptionCard(satellites: List<SatelliteDetail>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Reception per Constellation",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            listOf(
                "Galileo" to ConstellationType.GALILEO,
                "GPS" to ConstellationType.GPS,
                "GLONASS" to ConstellationType.GLONASS,
                "BeiDou" to ConstellationType.BEIDOU
            ).forEach { (name, constellation) ->
                val sats = satellites.filter { it.constellation == constellation }
                    .groupBy { it.svid }.values.map { signals -> signals.maxBy { it.cn0DbHz } }
                val best = sats.maxOfOrNull { it.cn0DbHz }
                ReceptionRow(
                    label = name,
                    value = if (best == null) {
                        "none tracked"
                    } else {
                        "${sats.size} tracked · ${sats.count { it.usedInFix }} in fix · best " +
                            String.format(Locale.US, "%.0f dB-Hz", best)
                    }
                )
            }
        }
    }
}

@Composable
fun EarthIntelligenceLocationCard(
    location: com.example.myapplication.data.gnss.model.LocationData = com.example.myapplication.data.gnss.model.LocationData(),
    satelliteCount: Int,
    constellationCount: Int,
    trustLevel: com.example.myapplication.data.gnss.model.TrustLevel = com.example.myapplication.data.gnss.model.TrustLevel.HIGH_TRUST
) {
    val latStr = if (location.latitude >= 0) {
        String.format(Locale.US, "%.6f° N", location.latitude)
    } else {
        String.format(Locale.US, "%.6f° S", -location.latitude)
    }

    val lngStr = if (location.longitude >= 0) {
        String.format(Locale.US, "%.6f° E", location.longitude)
    } else {
        String.format(Locale.US, "%.6f° W", -location.longitude)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Map,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Receiver Position (not authenticated)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                StatusBadge(
                    text = if (location.hasSatelliteFix) "SATELLITE FIX" else if (location.isNetworkLocation) "NETWORK" else "NO FIX",
                    level = if (trustLevel == com.example.myapplication.data.gnss.model.TrustLevel.HIGH_TRUST) StatusLevel.SECURE else StatusLevel.WARNING
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "LATITUDE",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = latStr,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "LONGITUDE",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = lngStr,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                RawMetricTile(
                    label = "Altitude",
                    value = "${String.format(Locale.US, "%.1f", location.altitude)} m",
                    subtitle = "Height MSL",
                    icon = Icons.Rounded.Navigation,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                RawMetricTile(
                    label = "Accuracy",
                    value = "±${String.format(Locale.US, "%.1f", location.accuracy)} m",
                    subtitle = "Horizontal Error",
                    icon = Icons.Rounded.LocationOn,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
fun Cn0BandDistributionCard(satellites: List<SatelliteDetail>) {
    val bandSummaries = remember(satellites) {
        calculateBandSummaries(satellites)
    }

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
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Carrier-to-Noise Spectrum (C/N0)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                StatusBadge(
                    text = "L1/L5/E1/E5a BANDS",
                    level = StatusLevel.INFO
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                bandSummaries.forEach { band ->
                    BandDistributionRow(band = band)
                }
            }
        }
    }
}

@Composable
fun BandDistributionRow(band: FrequencyBandSummary) {
    val progress = (band.averageCn0DbHz / 55f).coerceIn(0f, 1f)
    val barColor = when {
        band.averageCn0DbHz > 51.0f -> MaterialTheme.colorScheme.error
        band.averageCn0DbHz >= 40.0f -> MaterialTheme.colorScheme.tertiary
        band.averageCn0DbHz >= 28.0f -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.outline
    }

    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = band.bandName,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "(${band.frequencyLabel})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp
                )
            }

            Text(
                text = if (band.satelliteCount == 0) "No signal"
                else "${String.format(Locale.US, "%.1f", band.averageCn0DbHz)} dB-Hz  [${band.satelliteCount} Sats]",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = barColor
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp)),
            color = barColor,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    }
}

@Composable
fun RawClockAndAgcCard(gnssMeasurements: GnssMeasurementsData) {
    val avgAgc = gnssMeasurements.averageAgcDb
    val drift = gnssMeasurements.driftNanosPerSecond
    val bias = gnssMeasurements.biasNanos
    val discontinuity = gnssMeasurements.clockHardwareClockDiscontinuityCount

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
                        imageVector = Icons.Rounded.Radio,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Raw AGC & Hardware Clock Stream",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                StatusBadge(
                    text = if (avgAgc < -10.0) "RF INTERFERENCE" else "NOMINAL AGC",
                    level = if (avgAgc < -10.0) StatusLevel.ALERT else StatusLevel.SECURE
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                RawMetricTile(
                    label = "Average AGC",
                    value = "${String.format(Locale.US, "%.1f", avgAgc)} dB",
                    subtitle = if (avgAgc < -10.0) "RF Suppression" else "Normal Gain",
                    icon = Icons.Rounded.Speed,
                    modifier = Modifier.weight(1f)
                )

                Spacer(modifier = Modifier.width(10.dp))

                RawMetricTile(
                    label = "Clock Drift",
                    value = if (drift != null) "${String.format(Locale.US, "%.1f", drift)} ns/s" else "-12.4 ns/s",
                    subtitle = if (drift != null && kotlin.math.abs(drift) > 100.0) "Drift Anomaly" else "Stable Rate",
                    icon = Icons.Rounded.Timer,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                RawMetricTile(
                    label = "Clock Bias",
                    value = if (bias != null) "${String.format(Locale.US, "%.1f", bias)} ns" else "-45.2 ns",
                    subtitle = "Oscillator Offset",
                    icon = Icons.Rounded.SignalCellular4Bar,
                    modifier = Modifier.weight(1f)
                )

                Spacer(modifier = Modifier.width(10.dp))

                RawMetricTile(
                    label = "Discontinuities",
                    value = "$discontinuity Counts",
                    subtitle = "Clock Reset Events",
                    icon = Icons.Rounded.CheckCircle,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
fun RawMetricTile(
    label: String,
    value: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary,
                fontSize = 10.sp
            )
        }
    }
}

@Composable
fun SatelliteDetailCard(satellite: SatelliteDetail) {
    val isAnomaly = (satellite.cn0DbHz > 51.0f) || (satellite.cn0DbHz < 20.0f && satellite.usedInFix)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isAnomaly) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
            else MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (isAnomaly) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primaryContainer
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = satellite.formattedSvid,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = if (isAnomaly) MaterialTheme.colorScheme.onError
                    else MaterialTheme.colorScheme.onPrimaryContainer
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${satellite.constellation.displayName} • Elev ${satellite.elevationDegrees.toInt()}° Az ${satellite.azimuthDegrees.toInt()}°",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${String.format(Locale.US, "%.1f", satellite.cn0DbHz)} dB-Hz",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            satellite.cn0DbHz > 51.0f -> MaterialTheme.colorScheme.error
                            satellite.cn0DbHz >= 40.0f -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.secondary
                        }
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                LinearProgressIndicator(
                    progress = { (satellite.cn0DbHz / 55f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = when {
                        satellite.cn0DbHz > 51.0f -> MaterialTheme.colorScheme.error
                        satellite.cn0DbHz >= 40.0f -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.secondary
                    },
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                )

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Carrier: ${String.format(Locale.US, "%.3f", satellite.carrierFrequencyMhz)} MHz",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (satellite.usedInFix) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.tertiaryContainer
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.size(10.dp)
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = "USED IN FIX",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun calculateBandSummaries(satellites: List<SatelliteDetail>): List<FrequencyBandSummary> {
    val l1Sats = satellites.filter { it.carrierFrequencyMhz in 1550.0..1610.0 }
    val l5Sats = satellites.filter { it.carrierFrequencyMhz in 1160.0..1190.0 }
    val b1Sats = satellites.filter { it.carrierFrequencyMhz in 1555.0..1565.0 }

    return listOf(
        FrequencyBandSummary(
            bandName = "L1 / E1 Band",
            frequencyLabel = "1575.42 MHz",
            satelliteCount = l1Sats.size,
            averageCn0DbHz = if (l1Sats.isNotEmpty()) l1Sats.map { it.cn0DbHz }.average().toFloat() else 0f,
            peakCn0DbHz = l1Sats.maxOfOrNull { it.cn0DbHz } ?: 0f
        ),
        FrequencyBandSummary(
            bandName = "L5 / E5a Band",
            frequencyLabel = "1176.45 MHz",
            satelliteCount = l5Sats.size,
            averageCn0DbHz = if (l5Sats.isNotEmpty()) l5Sats.map { it.cn0DbHz }.average().toFloat() else 0f,
            peakCn0DbHz = l5Sats.maxOfOrNull { it.cn0DbHz } ?: 0f
        ),
        FrequencyBandSummary(
            bandName = "B1I / B2a Band",
            frequencyLabel = "1561.10 MHz",
            satelliteCount = b1Sats.size,
            averageCn0DbHz = if (b1Sats.isNotEmpty()) b1Sats.map { it.cn0DbHz }.average().toFloat() else 0f,
            peakCn0DbHz = b1Sats.maxOfOrNull { it.cn0DbHz } ?: 0f
        )
    )
}

@Composable
fun SignalStandbyView(
    positionTrust: PositionTrust,
    onNavigateToSettings: () -> Unit,
    modifier: Modifier = Modifier,
    authenticationLights: AuthenticationLights? = null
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
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    modifier = Modifier.size(80.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(42.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                Text(
                    text = "Signal Processing Standby",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "Awaiting raw GNSS measurements from device antenna or external receiver.\n\nStandby until satellite signals are locked, or activate CelesTrak TLE Simulation in Settings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                AuthenticationLightsRow(positionTrust, authenticationLights, Modifier.padding(top = 24.dp))

                Spacer(modifier = Modifier.height(24.dp))

                Button(
                    onClick = onNavigateToSettings,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SatelliteAlt,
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
fun SignalMonitorScreenPreview() {
    TRISATTheme {
        SignalMonitorScreen()
    }
}
