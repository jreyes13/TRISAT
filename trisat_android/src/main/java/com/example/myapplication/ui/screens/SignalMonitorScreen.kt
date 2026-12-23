package com.example.myapplication.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.example.myapplication.data.gnss.model.GnssReceiverMode
import com.example.myapplication.navigation.AppNavigator
import com.example.myapplication.navigation.SettingsSection
import com.example.myapplication.ui.components.*
import com.example.myapplication.ui.theme.Trisat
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

@Composable
fun SignalMonitorScreen(navigator: AppNavigator, gnssViewModel: GnssViewModel = viewModel()) {
    val gnssStatus by gnssViewModel.gnssStatusState.collectAsState()
    val gnssMeasurements by gnssViewModel.gnssMeasurementsState.collectAsState()
    val locationData by gnssViewModel.locationState.collectAsState()
    val isMockMode by gnssViewModel.isMockMode.collectAsState()
    val inavMessages by gnssViewModel.inavMessagesState.collectAsState()
    val hasInavSupport by gnssViewModel.hasInavSupportState.collectAsState()
    val inavDiagnostics by gnssViewModel.inavDiagnosticsState.collectAsState()
    val receiverMode by gnssViewModel.receiverMode.collectAsState()
    val liveOsnma by gnssViewModel.liveOsnmaState.collectAsState()
    val udpState by gnssViewModel.udpReceiverState.collectAsState()
    val usbState by gnssViewModel.usbReceiverState.collectAsState()
    val satellites = gnssStatus.satellites
    val predicted = receiverMode == GnssReceiverMode.SIMULATION_TLE
    val (positionTrust, authenticationLights) = rememberAuthentication(
        liveOsnma, isMockMode, locationData,
        galileoInFix = satellites.filter { it.usedInFix && it.constellation == ConstellationType.GALILEO }.map { it.svid }.toSet()
    )
    // Simulated satellites are never marked; nor are live ones from a replayed log's authentication
    val authenticatedSvids = if (isMockMode || liveOsnma.replayClockMillis != null) emptySet()
        else liveOsnma.summary.usableSvids.toSet()

    // Standby view if awaiting live satellite hardware data
    if (satellites.isEmpty() && !isMockMode && !predicted) {
        SignalStandbyView(positionTrust, onNavigateToSettings = { navigator.openSettings(SettingsSection.SOURCE) }, authenticationLights = authenticationLights)
        return
    }

    var constellation by rememberSaveable { mutableStateOf<ConstellationType?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val isWifiBridge = udpState.status == com.example.myapplication.data.gnss.net.UdpReceiverStatus.STREAMING &&
        !usbState.isReceiving(System.currentTimeMillis())

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { ScreenTitle("Signal", "Source") { navigator.openSettings(SettingsSection.SOURCE) } }
        item { DesignTabs(listOf("Satellites", "Bands", "I/NAV"), navigator.signalTab) { navigator.signalTab = it } }
        when (navigator.signalTab) {
            0 -> {
                item {
                    SignalOverview(
                        gnssStatus.strongestSignals, satellites, authenticatedSvids, constellation, selected,
                        source = when {
                            predicted -> "Predicted sky · C/N0 estimated"
                            isMockMode -> "Simulated"
                            else -> null
                        },
                        onConstellation = { constellation = it; selected = null }, onSelect = { selected = it }
                    )
                }
                item {
                    HeroCard {
                        Kicker(if (predicted) "Sky · predicted" else if (isMockMode) "Sky · simulated" else "Sky")
                        SkyView(
                            gnssStatus.strongestSignals.filter { constellation == null || it.constellation == constellation },
                            authenticatedSvids, Modifier.fillMaxWidth().padding(vertical = 10.dp), selected
                        ) { selected = it }
                        SkyLegend(showAuthenticated = authenticatedSvids.isNotEmpty())
                    }
                }
                item {
                    FilteredPositionCard(
                        selected = constellation, satellites = satellites, location = locationData, liveOsnma = liveOsnma,
                        positionTrust = positionTrust, receiverMode = receiverMode, isWifiBridge = isWifiBridge
                    )
                }
                item {
                    ExpandRow("How to read C/N0") {
                        Note(
                            "The height of a bar is the signal's strength over the noise, in dB-Hz. A satellite can be strong and still not take " +
                                "part in the position. Green: OSNMA authenticated its navigation data, which says nothing about its strength."
                        )
                    }
                }
                item { MapAndLocationActionCard(location = locationData) }
            }
            1 -> {
                item { Cn0BandDistributionCard(satellites = satellites) }
                item { ConstellationReceptionCard(satellites = satellites) }
                item { SignalStrengthCard(satellites, authenticatedSvids, constellation) { constellation = it } }
                item { RawClockAndAgcCard(gnssMeasurements = gnssMeasurements) }
            }
            else -> {
                item { GalileoOsnmaReceptionCard(satellites = satellites, diagnostics = inavDiagnostics) }
                item { GalileoInavDiagnosticCard(hasInavSupport = hasInavSupport, inavMessages = inavMessages, diagnostics = inavDiagnostics) }
            }
        }
    }
}

/** Every satellite as one bar, its strongest signal: filled = in use, hollow = tracked only, green = OSNMA-authenticated data. */
@Composable
private fun SignalOverview(
    strongest: List<SatelliteDetail>,
    allSignals: List<SatelliteDetail>,
    authenticatedSvids: Set<Int>,
    constellation: ConstellationType?,
    selected: String?,
    source: String?,
    onConstellation: (ConstellationType?) -> Unit,
    onSelect: (String?) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val colors = Trisat.colors
    val shown = strongest.filter { constellation == null || it.constellation == constellation }
        .sortedWith(compareBy({ !it.usedInFix }, { it.constellation != ConstellationType.GALILEO }, { it.constellation.ordinal }, { it.svid }))
    val index = shown.indexOfFirst { it.formattedSvid == selected }
    fun step(by: Int) { if (shown.isNotEmpty()) onSelect(shown[if (index < 0) 0 else (index + by + shown.size) % shown.size].formattedSvid) }
    HeroCard {
        if (source != null) Kicker(source, colors.computed)
        Row {
            Column(Modifier.weight(1f)) {
                Text("${shown.count { it.usedInFix }} / ${shown.size}", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = scheme.primary)
                Text(if (source?.startsWith("Predicted") == true) "In use / predicted" else "In use / tracked", fontSize = 13.sp, color = scheme.onSurfaceVariant)
            }
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(top = 8.dp)) {
                Text(
                    if (shown.isEmpty()) "--" else String.format(Locale.US, "%.1f dB-Hz", shown.map { it.cn0DbHz }.average()),
                    fontSize = 17.sp, fontWeight = FontWeight.Bold
                )
                Text("Mean C/N0", fontSize = 13.sp, color = scheme.onSurfaceVariant)
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (listOf<ConstellationType?>(null) + ConstellationType.entries.filter { c -> strongest.any { it.constellation == c } }).forEach { c ->
                FilterChip(
                    selected = c == constellation, onClick = { onConstellation(c) },
                    label = { Text("${c?.displayName ?: "All"} ${strongest.count { c == null || it.constellation == c }}") }
                )
            }
        }
        if (shown.isNotEmpty()) {
            val current by rememberUpdatedState(shown)
            Canvas(
                Modifier.fillMaxWidth().height(96.dp)
                    .semantics { contentDescription = "Signal strength of ${shown.size} satellites. Use the buttons below to go through them." }
                    .pointerInput(Unit) {
                        detectTapGestures { p -> current.getOrNull((p.x / size.width * current.size).toInt())?.let { onSelect(it.formattedSvid) } }
                    }
            ) {
                val slot = size.width / shown.size
                val bar = (slot * 0.7f).coerceAtMost(22.dp.toPx())
                val line = 1.5.dp.toPx()
                shown.forEachIndexed { i, sat ->
                    val h = (size.height * (sat.cn0DbHz / 55f).coerceIn(0.03f, 1f))
                    val x = slot * i + (slot - bar) / 2f
                    val color = if (sat.constellation == ConstellationType.GALILEO && sat.svid in authenticatedSvids) colors.authenticated else colors.gnss
                    val radius = CornerRadius(3.dp.toPx())
                    if (sat.usedInFix) drawRoundRect(color, Offset(x, size.height - h), Size(bar, h), radius)
                    else drawRoundRect(color, Offset(x + line / 2, size.height - h + line / 2), Size(bar - line, h - line), radius, style = Stroke(line))
                    if (i == index) drawRoundRect(colors.caution, Offset(slot * i, 0f), Size(slot, size.height), radius, style = Stroke(line))
                }
            }
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalIconButton(onClick = { step(-1) }) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous satellite") }
                val sat = shown.getOrNull(index)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        sat?.let { "${it.formattedSvid} · ${String.format(Locale.US, "%.0f dB-Hz", it.cn0DbHz)}" } ?: "Tap a satellite",
                        fontWeight = FontWeight.Bold, color = scheme.primary
                    )
                    Text(
                        when {
                            sat == null -> "0–55 dB-Hz · filled = in use"
                            sat.constellation == ConstellationType.GALILEO && sat.svid in authenticatedSvids -> "Data authenticated by OSNMA"
                            sat.usedInFix -> "In use"
                            else -> "Tracked, not in use"
                        },
                        fontSize = 12.sp, color = scheme.onSurfaceVariant
                    )
                }
                FilledTonalIconButton(onClick = { step(1) }) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next satellite") }
            }
            if (selected != null) allSignals.filter { it.formattedSvid == selected }.forEach { SatelliteDetailCard(satellite = it) }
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
                text = "These counters show what the receiver delivers. The OSNMA-authenticated position is on " +
                    "Home, and the verification events are in Security.",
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
    constellationCount: Int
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
                    text = if (location.hasSatelliteFix) "SAT FIX" else if (location.isNetworkLocation) "NETWORK" else "NO FIX",
                    level = if (location.hasSatelliteFix) StatusLevel.INFO else StatusLevel.WARNING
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
                    text = if (avgAgc == null) "NO AGC" else if (avgAgc < -10.0) "GAIN REDUCED" else "NORMAL GAIN",
                    level = if (avgAgc == null) StatusLevel.INFO else if (avgAgc < -10.0) StatusLevel.WARNING else StatusLevel.SECURE
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                RawMetricTile(
                    label = "Average AGC",
                    value = if (avgAgc != null) "${String.format(Locale.US, "%.1f", avgAgc)} dB" else "--",
                    subtitle = if (avgAgc == null) "Not reported" else if (avgAgc < -10.0) "Gain reduced" else "Normal gain",
                    icon = Icons.Rounded.Speed,
                    modifier = Modifier.weight(1f)
                )

                Spacer(modifier = Modifier.width(10.dp))

                RawMetricTile(
                    label = "Clock Drift",
                    value = if (drift != null) "${String.format(Locale.US, "%.1f", drift)} ns/s" else "--",
                    subtitle = when {
                        gnssMeasurements.driftChange?.jumped == true -> "Sudden change"
                        drift == null -> "Not reported"
                        gnssMeasurements.driftChange == null -> "Not compared yet"
                        else -> "No jumps"
                    },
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
                    value = if (bias != null) "${String.format(Locale.US, "%.1f", bias)} ns" else "--",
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

