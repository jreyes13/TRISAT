package com.example.myapplication.ui.components

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import com.example.myapplication.data.gnss.osnma.LiveOsnmaUiState
import com.example.myapplication.data.gnss.osnma.OsnmaLiveEventKind
import com.example.myapplication.data.gnss.osnma.PvtConsistency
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
private fun OsnmaCard(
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
private fun Note(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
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
    onForget: () -> Unit,
    onAcceptWeakSignals: (Boolean) -> Unit
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { onFilesSelected(it) }
    val anchors = state.anchors
    OsnmaCard(
        title = "OSNMA Trust Anchors (EUSPA XML)",
        icon = Icons.Rounded.Key,
        badge = if (anchors == null) "KEYS MISSING" to StatusLevel.WARNING
        else "KEYS LOADED · PKID ${anchors.publicKeyId}" to StatusLevel.SECURE
    ) {
        Note(
            "Live authentication uses only the EUSPA Public Key and Merkle Tree files stored on this device. Download " +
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
            Text("Select EUSPA XML files")
        }
        if (anchors != null) {
            OutlinedButton(onClick = onForget, modifier = Modifier.fillMaxWidth()) {
                Text("Forget keys", color = MaterialTheme.colorScheme.error)
            }
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Accept weaker signals", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Note(
                    "Minimum E1 C/N0 for the authenticated position: ${state.minCnoDbHz} dB-Hz now. Normally 35 dB-Hz with " +
                        "an external receiver and 30 with this phone's antenna; this lowers it by 5. Weak signals are more " +
                        "often reflected, so the position is less accurate. The navigation data stays OSNMA-authenticated " +
                        "either way."
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(checked = state.acceptWeakSignals, onCheckedChange = onAcceptWeakSignals)
        }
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
    val badge = when {
        receiverMode == GnssReceiverMode.SIMULATION_TLE -> "OFF IN SIMULATION" to StatusLevel.INFO
        fix == null -> (if (state.anchors == null) "NO EUSPA KEYS" else "NO AUTHENTICATED FIX") to StatusLevel.INFO
        fix.consistency == PvtConsistency.FAILED -> "RESIDUAL CHECK FAILED" to StatusLevel.WARNING
        now - fix.receivedAtMillis > 10_000L -> "STALE" to StatusLevel.WARNING
        fix.pdop > 10.0 -> "AUTHENTICATED NAV DATA · WEAK GEOMETRY" to StatusLevel.WARNING
        else -> "AUTHENTICATED NAV DATA" to StatusLevel.SECURE
    }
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
                "EUSPA keys loaded (PKID ${it.publicKeyId}${if (it.merkleVerified) ", Merkle verified" else ""})",
                StatusSecureGreen
            )
        }
        if (receiverMode != GnssReceiverMode.SIMULATION_TLE) Note(state.pvtStatusText)
        when {
            receiverMode == GnssReceiverMode.INTERNAL_TLE -> Note(
                "Source: this phone's GNSS chip. Its small antenna makes the pseudoranges noisier than those of an external receiver."
            )
            receiverMode == GnssReceiverMode.EXTERNAL_HARDWARE && isWifiBridge -> Note(
                "The ESP32 bridge does not send pseudoranges: it can authenticate satellites, but this position needs the " +
                    "ZED-F9P on the USB-C port."
            )
        }
        state.firstFixAtMillis?.let { Note("First authenticated fix: ${clockTime(it)} · measurement epochs: ${state.rawxEpochs}") }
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
    if (state.acceptWeakSignals) append(" (weak-signal mode)")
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
                "tags ${s.verifiedTags} ok / ${s.failedTags} failed / ${s.inconclusiveTags} inconclusive",
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = if (s.failedTags > 0) StatusAlertRed else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Note(s.detailText)
        if (state.events.isEmpty()) {
            Note(
                if (s.hasTrustedPublicKey) "No verification events yet (a DSM-KROOT takes a few minutes to assemble)."
                else "No EUSPA keys loaded: load them in Settings to authenticate on this device."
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
    OsnmaLiveEventKind.KROOT_REJECTED, OsnmaLiveEventKind.TESLA_KEY_REJECTED, OsnmaLiveEventKind.TAG_FAILED,
    OsnmaLiveEventKind.TAG_INCONSISTENT_UNAUTHENTICATED -> StatusAlertRed
}

/** Settings: saves a copy of this session's log, or of an earlier one, wherever the user chooses. */
@Composable
fun SessionLogCard(message: String?, loadLogs: suspend () -> List<File>, onExport: (File, Uri) -> Unit) {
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
