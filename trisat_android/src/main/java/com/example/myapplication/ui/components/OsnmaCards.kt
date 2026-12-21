package com.example.myapplication.ui.components

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.myapplication.data.gnss.model.GnssReceiverMode
import com.example.myapplication.data.gnss.osnma.AuthenticatedPositionFix
import com.example.myapplication.data.gnss.osnma.GalileoPvtSolver
import com.example.myapplication.data.gnss.osnma.LiveOsnmaSession
import com.example.myapplication.data.gnss.osnma.LiveOsnmaUiState
import com.example.myapplication.data.gnss.usb.UsbReceiverState
import com.example.myapplication.data.gnss.usb.UsbReceiverStatus
import com.example.myapplication.data.gnss.osnma.OsnmaLiveEventKind
import com.example.myapplication.data.gnss.osnma.PositionTrust
import com.example.myapplication.data.gnss.osnma.PvtConsistency
import com.example.myapplication.data.gnss.osnma.ReplayUiState
import androidx.compose.foundation.background
import com.example.myapplication.ui.theme.StatusAlertRed
import com.example.myapplication.ui.theme.StatusSecureGreen
import com.example.myapplication.ui.theme.StatusWarningOrange
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

// Live OSNMA on the device: EUSPA trust anchors and session log (Settings), the OSNMA-authenticated Galileo
// position (Dashboard) and the verification events (Threat Analysis). Same content as the iPad app.

@Composable
internal fun OsnmaCard(
    title: String,
    icon: ImageVector,
    badge: Pair<String, StatusLevel>?,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }
            if (badge != null) {
                Spacer(Modifier.height(8.dp))
                StatusBadge(text = badge.first, level = badge.second)
            }
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
internal fun Note(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.padding(vertical = 3.dp))
}

/** Settings: loads the EUSPA XML files that arm live OSNMA authentication. */
@Composable
fun OsnmaTrustAnchorsCard(
    state: LiveOsnmaUiState,
    message: String?,
    isDownloading: Boolean,
    onDownload: () -> Unit,
    onFilesSelected: (List<Uri>) -> Unit,
    onForget: () -> Unit
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { onFilesSelected(it) }
    val anchors = state.anchors
    OsnmaCard(
        title = "OSNMA Trust Anchors (public key)",
        icon = Icons.Rounded.Key,
        badge = if (anchors == null) "KEYS MISSING" to StatusLevel.WARNING
        else "KEYS LOADED · PKID ${anchors.publicKeyId}" to StatusLevel.SECURE
    ) {
        Note(
            "Live authentication uses only the Public Key and Merkle Tree files stored on this device. Download " +
                "them from the TRISAT mirror (accepted only if they match the Merkle root built into this app), or get " +
                "them from the Galileo Service Centre (GSC) and select both files at once."
        )
        Text(
            state.keyStatusText,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(vertical = 4.dp)
        )
        if (message != null) Note(message)
        Spacer(Modifier.height(4.dp))
        if (anchors == null) {
            Button(onClick = onDownload, enabled = !isDownloading, modifier = Modifier.fillMaxWidth()) {
                Text("Download from trisat.jreyes13.net")
            }
        } else {
            OutlinedButton(onClick = onDownload, enabled = !isDownloading, modifier = Modifier.fillMaxWidth()) {
                Text("Update from trisat.jreyes13.net")
            }
        }
        OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
            Text("Select key files (XML)")
        }
        if (anchors != null) {
            OutlinedButton(onClick = onForget, modifier = Modifier.fillMaxWidth()) {
                Text("Forget keys", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** Settings: how the authenticated position is computed and, with a u-blox on USB, how the receiver works. */
@Composable
fun ReceiverConfigurationCard(
    state: LiveOsnmaUiState,
    usb: UsbReceiverState?,
    galileoOnly: Boolean,
    onMinCno: (Int) -> Unit,
    onGalileoOnly: (Boolean) -> Unit,
    onRestart: () -> Unit
) {
    OsnmaCard("Receiver Configuration", Icons.Rounded.Tune, badge = null) {
        MinCnoSlider(minCnoDbHz = state.minCnoDbHz, strongCnoDbHz = state.strongCnoDbHz, onMinCno = onMinCno)
        Note(
            "In dB-Hz. From ${state.strongCnoDbHz} the signals are strong and the position is green. Below, the position comes " +
                "sooner but is approximate, so it is orange: usually tens of metres off, at worst several hundred. The navigation " +
                "data is authenticated by OSNMA in both cases."
        )
        if (usb == null) return@OsnmaCard
        val connected = usb.status == UsbReceiverStatus.STREAMING && usb.isUblox
        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Galileo only", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Note(
                    "The u-blox receiver tracks only Galileo, the constellation with OSNMA. It needs four Galileo satellites " +
                        "for any position. Switched off, it uses all constellations again."
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(checked = galileoOnly, onCheckedChange = onGalileoOnly, enabled = connected)
        }
        Note("Receiver reports: " + (usb.constellations?.joinToString()?.ifEmpty { "none" } ?: if (connected) "waiting for its answer" else "not connected"))
        Spacer(Modifier.height(4.dp))
        OutlinedButton(onClick = onRestart, enabled = connected, modifier = Modifier.fillMaxWidth()) { Text("Restart position (cold start)") }
        Note(
            "The receiver forgets its satellites and position and starts again, which takes about a minute outdoors. TRISAT keeps " +
                "the verified OSNMA key. These options need the receiver on the USB-C port and are lost when it is unplugged; " +
                "TRISAT sends Galileo only again when it reconnects."
        )
    }
}

/**
 * Weakest E1 signal used for the authenticated position, 20 to 35 dB-Hz in 1 dB steps. The colour follows the position
 * it allows: red at the weakest limit, orange towards the strong threshold, green from it (35 with a u-blox, 30 with
 * the phone's antenna). Saved when the finger is lifted.
 */
@Composable
private fun MinCnoSlider(minCnoDbHz: Int, strongCnoDbHz: Int, onMinCno: (Int) -> Unit) {
    val min = LiveOsnmaSession.MIN_CNO_RANGE.first
    val max = LiveOsnmaSession.MIN_CNO_RANGE.last
    var value by remember(minCnoDbHz) { mutableFloatStateOf(minCnoDbHz.coerceIn(min, max).toFloat()) }
    val current = value.toInt()
    val color = when {
        current >= strongCnoDbHz -> StatusSecureGreen
        strongCnoDbHz <= min -> StatusWarningOrange
        else -> lerp(StatusAlertRed, StatusWarningOrange, (current - min).toFloat() / (strongCnoDbHz - 1 - min).coerceAtLeast(1))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Weakest signal for the authenticated position",
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)
        )
        Text("$current dB-Hz", color = color, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
    Slider(
        value = value,
        onValueChange = { value = it },
        onValueChangeFinished = { if (value.toInt() != minCnoDbHz) onMinCno(value.toInt()) },
        valueRange = min.toFloat()..max.toFloat(),
        steps = max - min - 1,
        colors = SliderDefaults.colors(
            thumbColor = color,
            activeTrackColor = color,
            activeTickColor = Color.Transparent,
            inactiveTickColor = Color.Transparent
        )
    )
    Row {
        Text("$min · more positions, approximate", style = MaterialTheme.typography.labelSmall, color = StatusAlertRed, modifier = Modifier.weight(1f))
        Text("$max · strong signals only", style = MaterialTheme.typography.labelSmall, color = StatusSecureGreen)
    }
}

/** Dashboard: Galileo position computed only from OSNMA-authenticated navigation data. */
@Composable
fun AuthenticatedPositionCard(state: LiveOsnmaUiState, receiverMode: GnssReceiverMode, isWifiBridge: Boolean) {
    // Re-evaluated every second so a fix that stops updating is shown as stale
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            now = System.currentTimeMillis()
        }
    }
    val fix = state.fix
    val replay = state.replayClockMillis != null
    val clock = state.replayClockMillis ?: now
    val badge = when {
        !replay && receiverMode == GnssReceiverMode.SIMULATION_TLE -> "OFF IN SIMULATION" to StatusLevel.INFO
        fix == null -> (if (state.anchors == null) "NO PUBLIC KEY" else "NO AUTHENTICATED FIX") to StatusLevel.INFO
        fix.consistency == PvtConsistency.FAILED -> "RESIDUAL CHECK FAILED" to StatusLevel.WARNING
        fix.consistency == PvtConsistency.AMBIGUOUS -> "AUTHENTICATED NAV DATA · AMBIGUOUS" to StatusLevel.WARNING
        clock - fix.receivedAtMillis > 10_000L -> "STALE" to StatusLevel.WARNING
        fix.approximate -> "AUTHENTICATED NAV DATA · APPROXIMATE" to StatusLevel.WARNING
        fix.pdop > 10.0 -> "AUTHENTICATED NAV DATA · WEAK GEOMETRY" to StatusLevel.WARNING
        fix.consistency == PvtConsistency.NOT_TESTABLE -> "AUTHENTICATED NAV DATA · NO REDUNDANCY CHECK" to StatusLevel.SECURE
        PositionTrust.redundancyText(fix) == PositionTrust.LIMITED_CHECK ->
            "AUTHENTICATED NAV DATA · LIMITED RANGE CHECK" to StatusLevel.SECURE
        else -> "AUTHENTICATED NAV DATA" to StatusLevel.SECURE
    }.let { (text, level) -> (if (replay) "REPLAY · $text" else text) to level }
    OsnmaCard("OSNMA-Authenticated Position (Galileo)", Icons.Rounded.Security, badge) {
        if (fix != null) {
            Text(
                String.format(Locale.US, "%.7f°, %.7f°\nh %.1f m (ellipsoid)", fix.latitudeDeg, fix.longitudeDeg, fix.heightM),
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold
            )
            Note(detailLine(fix, state))
        }
        state.anchors?.let {
            Note(
                "Public key loaded (PKID ${it.publicKeyId}${if (it.merkleVerified) ", Merkle verified" else ""})",
                StatusSecureGreen
            )
        }
        if (replay || receiverMode != GnssReceiverMode.SIMULATION_TLE) Note(state.pvtStatusText)
        when {
            replay -> Note(
                "Source: a recorded session log, verified again on this phone with the local public key. Not live data.",
                ReplayPurple
            )
            receiverMode == GnssReceiverMode.INTERNAL_TLE -> Note(
                "Source: this phone's GNSS chip. Its small antenna makes the pseudoranges noisier than those of an external receiver."
            )
            receiverMode == GnssReceiverMode.EXTERNAL_HARDWARE && isWifiBridge -> Note(
                if (state.rawxEpochs > 0) {
                    "Source: the ZED-F9P over the ESP32 bridge's Wi-Fi, which relays its Galileo pseudoranges."
                } else {
                    "The ESP32 bridge relays the receiver's Galileo pseudoranges over Wi-Fi, but none has arrived yet. Without " +
                        "them satellites can be authenticated, not a position: check the bridge's firmware, or use the USB-C port."
                }
            )
        }
        state.firstFixAtMillis?.let { first ->
            val authenticated = state.firstAuthenticatedFixAtMillis?.let { clockTime(it) } ?: "not yet"
            Note("First fix: ${clockTime(first)} · first authenticated (green): $authenticated · measurement epochs: ${state.rawxEpochs}")
        }
        Text(
            "OSNMA authenticates the navigation data (orbits, clocks, health). The pseudoranges are receiver measurements " +
                "and are not cryptographically protected.",
            fontSize = 11.sp,
            lineHeight = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun detailLine(fix: AuthenticatedPositionFix, state: LiveOsnmaUiState): String = buildString {
    append("SVs ${GalileoPvtSolver.formatSvids(fix.usedSvids)} · ${fix.mode.label}")
    append(String.format(Locale.US, " · PDOP %.1f · RMS %.1f m", fix.pdop, fix.residualRmsM))
    val h = fix.horizontalOffsetToReceiverM
    val v = fix.verticalOffsetToReceiverM
    if (h != null && v != null) append(String.format(Locale.US, " · vs receiver: %.1f m horizontal, %+.1f m vertical", h, v))
    append(" · min C/N0 ${state.minCnoDbHz} dB-Hz")
    if (fix.excludedSvids.isNotEmpty()) append(" · excluded ${GalileoPvtSolver.formatSvids(fix.excludedSvids)}")
}

/** Threat Analysis: the latest on-device verification events (KROOT, TESLA keys, tags, ephemerides). */
@Composable
fun OsnmaLiveEventsCard(state: LiveOsnmaUiState) {
    val s = state.summary
    OsnmaCard("Live OSNMA Verification (on device)", Icons.Rounded.Terminal, badge = null) {
        Text(
            "KROOT ${if (s.hasVerifiedKroot) "verified" else "not verified"} · subframes ${s.assembledSubframes} · " +
                "TESLA keys ${s.verifiedTeslaKeys} ok / ${s.rejectedTeslaKeys} rejected · " +
                "tags ${s.verifiedTags} ok (${s.verifiedSlowMacTags} delayed ADKD 12) / ${s.failedTags} failed / " +
                "${s.inconclusiveTags} inconclusive",
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = if (s.failedTags > 0) StatusAlertRed else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Note(s.detailText)
        if (state.events.isEmpty()) {
            Note(
                if (s.hasTrustedPublicKey) "No verification events yet (a DSM-KROOT takes a few minutes to assemble)."
                else "No public key loaded: load them in Settings to authenticate on this device."
            )
        }
        state.events.takeLast(12).asReversed().forEach { event ->
            Text(
                "${clockTime(event.atMillis)}  ${event.message}",
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontFamily = FontFamily.Monospace,
                color = eventColor(event.kind),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun eventColor(kind: OsnmaLiveEventKind): Color = when (kind) {
    OsnmaLiveEventKind.TAG_DUMMY -> MaterialTheme.colorScheme.onSurfaceVariant
    OsnmaLiveEventKind.KROOT_VERIFIED, OsnmaLiveEventKind.TESLA_KEY_VERIFIED,
    OsnmaLiveEventKind.TAG_AUTHENTICATED, OsnmaLiveEventKind.EPHEMERIS_AUTHENTICATED -> StatusSecureGreen
    OsnmaLiveEventKind.TAG_INCONCLUSIVE, OsnmaLiveEventKind.TAG_CONSISTENT_UNAUTHENTICATED -> StatusWarningOrange
    OsnmaLiveEventKind.KROOT_REJECTED, OsnmaLiveEventKind.OSNMA_DONT_USE, OsnmaLiveEventKind.TESLA_KEY_REJECTED, OsnmaLiveEventKind.TAG_FAILED,
    OsnmaLiveEventKind.TAG_INCONSISTENT_UNAUTHENTICATED -> StatusAlertRed
}

/** Settings: saves a copy of this session's log, or of an earlier one, wherever the user chooses. */
@Composable
fun SessionLogCard(
    message: String?,
    loadLogs: suspend () -> List<File>,
    onExport: (File, Uri) -> Unit,
    recordingStatus: () -> String = { "" },
    isRecording: () -> Boolean = { true },
    onNewFile: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var logs by remember { mutableStateOf<List<File>>(emptyList()) }
    var menuOpen by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<File?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { target ->
        val log = selected
        if (target != null && log != null) onExport(log, target)
    }
    OsnmaCard("Session Logs", Icons.Rounded.Save, badge = null) {
        Note(
            "Each run writes a log with the received data, OSNMA events and authenticated positions, for the Log Analyzer on " +
                "trisat.jreyes13.net. Logs contain your position and stay in the app's private storage until you save a copy. " +
                "The oldest are deleted above 200 MB."
        )
        // Audit F31: the recording state is always visible, so a log that stopped writing does not go unnoticed.
        var status by remember { mutableStateOf(recordingStatus()) }
        var recording by remember { mutableStateOf(isRecording()) }
        LaunchedEffect(Unit) {
            while (true) {
                status = recordingStatus()
                recording = isRecording()
                kotlinx.coroutines.delay(2_000)
            }
        }
        if (status.isNotEmpty()) {
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = if (recording) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
            )
        }
        if (!recording) {
            OutlinedButton(onClick = onNewFile, modifier = Modifier.fillMaxWidth()) { Text("Start a new log file") }
        }
        if (message != null) Note(message)
        Box {
            OutlinedButton(
                onClick = {
                    scope.launch {
                        logs = loadLogs().take(10)
                        menuOpen = true
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Save a session log…") }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                logs.forEachIndexed { i, log ->
                    DropdownMenuItem(
                        text = {
                            Text("${log.name.removeSuffix(".log")} · ${Formatter.formatShortFileSize(context, log.length())}" + if (i == 0) " (current)" else "")
                        },
                        onClick = {
                            menuOpen = false
                            selected = log
                            saver.launch(log.name)
                        }
                    )
                }
            }
        }
    }
}

private fun clockTime(millis: Long): String = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(millis))

/** Colour of everything that comes from a replayed session log, never from live data. */
val ReplayPurple = Color(0xFFB388FF)

private fun utcTime(millis: Long): String =
    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        .format(Date(millis))

private fun duration(millis: Long): String {
    val s = (millis / 1000).coerceAtLeast(0)
    return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
}

/** Shown under the top bar on every screen while a replay is on screen. */
@Composable
fun ReplayStrip(state: ReplayUiState) {
    if (!state.isRunning) return
    val t = state.logTimeMillis
    Text(
        "REPLAY · NOT LIVE DATA · ${state.fileName ?: ""}" + (t?.let { " · ${utcTime(it)}" } ?: "") +
            if (state.status == ReplayUiState.Status.FINISHED) " · end of log" else if (state.status == ReplayUiState.Status.PAUSED) " · paused" else "",
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        color = Color.Black,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().background(ReplayPurple).padding(horizontal = 12.dp, vertical = 4.dp)
    )
}

/**
 * Settings: plays a recorded session log back through a separate OSNMA session at 1x to 60x. OSNMA, the start lights
 * and the authenticated position are computed again with the local EUSPA keys; nothing is written to the session log.
 */
@Composable
fun SessionLogReplayCard(
    state: ReplayUiState,
    loadLogs: suspend () -> List<File>,
    onLoadSaved: (File) -> Unit,
    onLoadDocument: (Uri) -> Unit,
    onStartOffset: (Long) -> Unit,
    onSpeed: (Int) -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var logs by remember { mutableStateOf<List<File>>(emptyList()) }
    var menuOpen by remember { mutableStateOf(false) }
    val opener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(onLoadDocument) }
    val status = state.status
    val badge = when (status) {
        ReplayUiState.Status.PLAYING -> "PLAYING" to StatusLevel.INFO
        ReplayUiState.Status.PAUSED -> "PAUSED" to StatusLevel.INFO
        ReplayUiState.Status.FINISHED -> "END OF LOG" to StatusLevel.INFO
        else -> null
    }
    OsnmaCard("Session Log Replay", Icons.Rounded.History, badge) {
        Note(
            "Plays a recorded session back on this phone: the Galileo pages and pseudoranges in the log are verified again " +
                "with the local public key, on the log's own clock, starting cold. The lights, OSNMA cards and authenticated " +
                "position show the replay, marked REPLAY; satellites, bars and the map stay live. Nothing replayed is " +
                "written to the session log, and simulated pages are never replayed."
        )
        state.errorText?.let { Note(it, StatusAlertRed) }
        if (!state.isRunning) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Box(modifier = Modifier.weight(1f)) {
                    OutlinedButton(
                        onClick = { scope.launch { logs = loadLogs().take(15); menuOpen = true } },
                        enabled = status != ReplayUiState.Status.LOADING,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Saved log…") }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        logs.forEachIndexed { i, log ->
                            DropdownMenuItem(
                                text = {
                                    Text("${log.name.removeSuffix(".log")} · ${Formatter.formatShortFileSize(context, log.length())}" + if (i == 0) " (current)" else "")
                                },
                                onClick = { menuOpen = false; onLoadSaved(log) }
                            )
                        }
                    }
                }
                OutlinedButton(
                    onClick = { opener.launch(arrayOf("text/plain", "application/octet-stream", "*/*")) },
                    enabled = status != ReplayUiState.Status.LOADING,
                    modifier = Modifier.weight(1f)
                ) { Text("Open file…") }
            }
        }
        if (status == ReplayUiState.Status.LOADING) Note("Reading the log…")
        val log = state.log ?: return@OsnmaCard
        val start = log.startMillis ?: return@OsnmaCard
        Note(
            "${state.fileName} · ${duration(log.durationMillis)} from ${utcTime(start)} · ${log.galileoPages} Galileo pages · " +
                "${log.rawxEpochs} pseudorange epochs" +
                (if (log.skippedSimulated > 0) " · ${log.skippedSimulated} simulated pages left out" else "") +
                if (log.unreadable > 0) " · ${log.unreadable} unreadable lines" else ""
        )
        if (log.rawxKindsText.isNotEmpty()) Note("Pseudorange lines: ${log.rawxKindsText}")
        if (log.isNewerFormat) {
            Note("Warning: written by a newer TRISAT (log format ${log.formatVersion}). Lines this version does not know are left out.")
        }
        Note(log.clockNote)
        if (log.trailingSilenceMillis >= 1_000) {
            Note(
                "The last measurement is ${duration(log.trailingSilenceMillis)} before the end of the log; the replay runs " +
                    "on to the end, so its final state is the state when the log ended."
            )
        }
        if (log.mixesSessions) {
            Note(
                "Warning: this file holds ${log.sessionStarts} sessions (an older app version appended runs started in " +
                    "the same second to one file). The replay plays them as one session."
            )
        }
        if (status == ReplayUiState.Status.READY && log.durationMillis > 0) {
            var offset by remember(state.fileName) { mutableFloatStateOf(state.startOffsetMillis.toFloat()) }
            Text(
                "Start at +${duration(offset.toLong())} (${utcTime(start + offset.toLong())})",
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold
            )
            Slider(
                value = offset,
                onValueChange = { offset = it },
                onValueChangeFinished = { onStartOffset(offset.toLong()) },
                valueRange = 0f..log.durationMillis.toFloat(),
                colors = SliderDefaults.colors(thumbColor = ReplayPurple, activeTrackColor = ReplayPurple)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Speed", style = MaterialTheme.typography.bodyMedium)
            ReplayUiState.SPEEDS.forEach { speed ->
                FilterChip(selected = state.speed == speed, onClick = { onSpeed(speed) }, label = { Text("${speed}×") })
            }
        }
        if (state.isRunning) {
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(progress = { state.progress }, color = ReplayPurple, modifier = Modifier.fillMaxWidth())
            state.logTimeMillis?.let { Note("Log time ${utcTime(it)} · +${duration(it - start)} of ${duration(log.durationMillis)}", ReplayPurple) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            when (status) {
                ReplayUiState.Status.PLAYING ->
                    OutlinedButton(onClick = onPause, modifier = Modifier.weight(1f)) { Text("Pause") }
                ReplayUiState.Status.READY, ReplayUiState.Status.PAUSED ->
                    Button(onClick = onPlay, modifier = Modifier.weight(1f)) { Text(if (status == ReplayUiState.Status.PAUSED) "Resume" else "Play") }
                else -> Unit
            }
            if (state.isRunning) {
                OutlinedButton(onClick = onStop, modifier = Modifier.weight(1f)) { Text("Stop · back to live") }
            }
        }
    }
}
