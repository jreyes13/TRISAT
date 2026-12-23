package com.example.myapplication.ui.screens

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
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
import com.example.myapplication.ui.theme.ThemeMode
import com.example.myapplication.ui.theme.ThemePreference
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SatelliteAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.example.myapplication.data.gnss.net.UdpReceiverState
import com.example.myapplication.data.gnss.net.UdpReceiverStatus
import com.example.myapplication.data.gnss.usb.UsbReceiverState
import androidx.compose.runtime.produceState
import com.example.myapplication.data.gnss.usb.UsbReceiverStatus
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.myapplication.R
import com.example.myapplication.data.gnss.model.GnssReceiverMode
import com.example.myapplication.ui.components.StatusBadge
import com.example.myapplication.ui.components.StatusLevel
import com.example.myapplication.ui.theme.TRISATTheme
import com.example.myapplication.ui.viewmodel.GnssViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Google Play asks for this link inside the app too. Page source: `trisat_web/public/privacy.html`. */
private const val PRIVACY_POLICY_URL = "https://trisat.jreyes13.net/privacy.html"

@Composable
fun SettingsScreen(
    gnssViewModel: GnssViewModel = viewModel()
) {
    val context = LocalContext.current
    val packageInfo = remember(context) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
        } catch (_: Exception) {
            null
        }
    }

    val versionName = packageInfo?.versionName ?: "1.0.2"
    val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        packageInfo?.longVersionCode ?: 1L
    } else {
        @Suppress("DEPRECATION")
        packageInfo?.versionCode?.toLong() ?: 1L
    }

    val buildDate = remember(packageInfo) {
        val lastUpdate = packageInfo?.lastUpdateTime ?: System.currentTimeMillis()
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(lastUpdate))
    }

    var rawGnssLogging by remember { mutableStateOf(true) }
    val liveOsnma by gnssViewModel.liveOsnmaState.collectAsState()
    val keyMessage by gnssViewModel.keyMessage.collectAsState()
    val isDownloadingKeys by gnssViewModel.isDownloadingKeys.collectAsState()
    val logMessage by gnssViewModel.logMessage.collectAsState()
    var sensitivityThreshold by remember { mutableFloatStateOf(0.80f) }

    val isMockMode by gnssViewModel.isMockMode.collectAsState()
    val receiverMode by gnssViewModel.receiverMode.collectAsState()
    val usbState by gnssViewModel.usbReceiverState.collectAsState()
    val galileoOnly by gnssViewModel.galileoOnly.collectAsState()
    val udpState by gnssViewModel.udpReceiverState.collectAsState()

    fun startBleBridge() {
        if (!gnssViewModel.toggleBleServer(true)) {
            Toast.makeText(context, "BLE bridge could not start. Check that Bluetooth is on.", Toast.LENGTH_LONG).show()
        }
    }
    val blePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) {
            startBleBridge()
        } else {
            Toast.makeText(context, "The BLE bridge needs the Nearby devices permission.", Toast.LENGTH_LONG).show()
        }
    }
    fun setBleBridge(enable: Boolean) {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            emptyArray()
        }
        when {
            !enable -> gnssViewModel.toggleBleServer(false)
            needed.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED } -> startBleBridge()
            else -> blePermissionLauncher.launch(needed)
        }
    }
    val isTleDownloading by gnssViewModel.tleDownloader.isDownloading.collectAsState()
    val totalTleCount by gnssViewModel.tleDownloader.totalTleCount.collectAsState()
    val galileoCount by gnssViewModel.tleDownloader.galileoCount.collectAsState()
    val gpsCount by gnssViewModel.tleDownloader.gpsCount.collectAsState()
    val glonassCount by gnssViewModel.tleDownloader.glonassCount.collectAsState()
    val beidouCount by gnssViewModel.tleDownloader.beidouCount.collectAsState()
    val tleStatusText by gnssViewModel.tleDownloader.downloadStatusText.collectAsState()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 0. TRISAT Brand Banner Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.trisat_logo),
                        contentDescription = "TRISAT Logo",
                        modifier = Modifier
                            .height(36.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Fit
                    )
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = "SETTINGS",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        }

        // Appearance: theme and units
        item {
            Text(
                text = "Appearance",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 4.dp)
            )
        }
        item { AppearanceCard(gnssViewModel.navigation) }

        // Section 1: Operating Mode (Unified Architecture)
        item {
            Text(
                text = "GNSS Operating Mode (Operating Engine)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 4.dp)
            )
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    GnssReceiverMode.entries.forEachIndexed { index, mode ->
                        val isSelected = receiverMode == mode
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { gnssViewModel.setReceiverMode(mode) }
                                .padding(vertical = 10.dp, horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (isSelected) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = mode.title,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                                    ) {
                                        Text(
                                            text = mode.badge,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Text(
                                    text = mode.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (index < GnssReceiverMode.entries.size - 1) {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        }
                    }
                }
            }
        }

        // Section 1b: External receivers (visible in EXTERNAL_HARDWARE mode)
        if (receiverMode == GnssReceiverMode.EXTERNAL_HARDWARE) {
            item {
                UsbReceiverCard(state = usbState, onConnect = { gnssViewModel.reconnectUsbReceiver() })
            }
            item {
                WifiReceiverCard(
                    state = udpState,
                    overriddenByUsb = usbState.isReceiving(System.currentTimeMillis())
                )
            }
        }

        if (receiverMode != GnssReceiverMode.SIMULATION_TLE) {
            item {
                com.example.myapplication.ui.components.ReceiverConfigurationCard(
                    state = liveOsnma,
                    usb = usbState.takeIf { receiverMode == GnssReceiverMode.EXTERNAL_HARDWARE },
                    galileoOnly = galileoOnly,
                    onMinCno = { gnssViewModel.setAuthenticatedPositionMinCno(it) },
                    onGalileoOnly = { gnssViewModel.setGalileoOnly(it) },
                    onRestart = { gnssViewModel.restartUsbReceiver() }
                )
            }
        }

        // RTL-SDR interference monitor: available in every mode (RTL-SDR alone or next to a u-blox)
        item {
            val rf by gnssViewModel.rfMonitorState.collectAsState()
            com.example.myapplication.ui.components.RfInterferenceSettingsCard(
                state = rf,
                onHost = { h -> gnssViewModel.rfMonitor.updateSettings { it.copy(host = h) } },
                onPort = { p -> gnssViewModel.rfMonitor.updateSettings { it.copy(port = p) } },
                onGainTenthsDb = { g -> gnssViewModel.rfMonitor.updateSettings { it.copy(gainTenthsDb = g) } },
                onBiasTee = { b -> gnssViewModel.rfMonitor.updateSettings { it.copy(biasTee = b) } },
                onConnect = { gnssViewModel.rfMonitor.connect() },
                onDisconnect = { gnssViewModel.rfMonitor.disconnect() },
                onRelearn = { gnssViewModel.rfMonitor.resetBaseline() }
            )
        }

        // Section 2: CelesTrak TLE Catalog Manager (Visible when Mode 2 is Active)
        if (receiverMode == GnssReceiverMode.SIMULATION_TLE) {
            item {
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
                                    imageVector = Icons.Rounded.SatelliteAlt,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "CelesTrak 4-Constellation TLE Catalog",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Button(
                                onClick = { gnssViewModel.fetchTleOrbits() },
                                enabled = !isTleDownloading,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isTleDownloading) "Updating..." else "Download TLEs",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Text(
                            text = tleStatusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        // 4-Constellation Satellite Badges
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ConstellationTleBadge(name = "Galileo", count = galileoCount, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                            ConstellationTleBadge(name = "GPS", count = gpsCount, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.weight(1f))
                            ConstellationTleBadge(name = "GLONASS", count = glonassCount, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                            ConstellationTleBadge(name = "BeiDou", count = beidouCount, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        item {
            Text(
                text = "GNSS Measurements & Export",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 4.dp)
            )
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    SettingSwitchRow(
                        title = "GNSS Raw Measurements",
                        subtitle = "Stream pseudoranges, doppler, and carrier phase telemetry",
                        icon = Icons.Rounded.Terminal,
                        checked = rawGnssLogging,
                        onCheckedChange = { rawGnssLogging = it }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Save,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text(
                                text = "RINEX Observation Export",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Export unavailable in this version",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "TRISAT Wireless BLE Bridge (Sensor Pod)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 4.dp, top = 8.dp)
            )
        }

        item {
            val isBleActive by gnssViewModel.isBleServerActive.collectAsState()
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    SettingSwitchRow(
                        title = "Broadcast BLE Sensor Stream (Bridge Mode)",
                        subtitle = "Broadcast raw Galileo TYPE_GAL_I frames & sat status over Bluetooth to iOS / external clients",
                        icon = Icons.Rounded.Bluetooth,
                        checked = isBleActive,
                        onCheckedChange = { setBleBridge(it) }
                    )

                    if (isBleActive) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "BLE Sensor Pod Name:",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = gnssViewModel.gnssManager.bleServer.deviceName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "Security & Anti-Spoofing Configuration",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 4.dp, top = 8.dp)
            )
        }

        item {
            com.example.myapplication.ui.components.OsnmaTrustAnchorsCard(
                state = liveOsnma,
                message = keyMessage,
                isDownloading = isDownloadingKeys,
                onDownload = { gnssViewModel.downloadEuspaKeys() },
                onFilesSelected = { gnssViewModel.importEuspaKeys(it) },
                onForget = { gnssViewModel.forgetEuspaKeys() }
            )
        }

        item {
            val replay by gnssViewModel.replayState.collectAsState()
            com.example.myapplication.ui.components.SessionLogReplayCard(
                state = replay,
                loadLogs = { gnssViewModel.savedSessionLogs() },
                onLoadSaved = { gnssViewModel.loadReplay(it) },
                onLoadDocument = { gnssViewModel.loadReplay(it) },
                onStartOffset = { gnssViewModel.setReplayStart(it) },
                onSpeed = { gnssViewModel.setReplaySpeed(it) },
                onPlay = { gnssViewModel.playReplay() },
                onPause = { gnssViewModel.pauseReplay() },
                onStop = { gnssViewModel.stopReplay() }
            )
        }

        item {
            com.example.myapplication.ui.components.SessionLogCard(
                message = logMessage,
                loadLogs = { gnssViewModel.savedSessionLogs() },
                onExport = { log, target -> gnssViewModel.exportSessionLog(log, target) },
                recordingStatus = { gnssViewModel.sessionLogStatus() },
                isRecording = { gnssViewModel.isSessionLogRecording() },
                onNewFile = { gnssViewModel.startNewSessionLog() }
            )
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Security,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "Detection Sensitivity Level",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            Text(
                                text = "${(sensitivityThreshold * 100).toInt()}%",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.ExtraBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Higher sensitivity flags subtle C/N0 power variations and AGC drops quicker",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 32.dp)
                        )
                        Slider(
                            value = sensitivityThreshold,
                            onValueChange = { sensitivityThreshold = it },
                            valueRange = 0.50f..0.99f,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

        item {
            Text(
                text = "Emulator & Testing Controls",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 4.dp, top = 8.dp)
            )
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    SettingSwitchRow(
                        title = "Force Mock GNSS Stream",
                        subtitle = "Override hardware callbacks with synthetic multi-constellation data stream",
                        icon = Icons.Rounded.BugReport,
                        checked = isMockMode,
                        onCheckedChange = { forceMock ->
                            gnssViewModel.toggleMockMode(forceMock)
                        }
                    )
                }
            }
        }

        item {
            Text(
                text = "System Information & Build Details",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 4.dp, top = 8.dp)
            )
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    InfoRow(label = "Application Name", value = "TRISAT - Earth Intelligence")
                    InfoRow(label = "Build Version", value = "v$versionName (Code $versionCode)")
                    InfoRow(label = "Compilation Date", value = buildDate)
                    InfoRow(label = "Galileo OSNMA Engine", value = "ECDSA P-256 + TESLA, ADKD 0 and 4")
                    InfoRow(label = "Supported Satellites", value = "GPS, Galileo, BeiDou, GLONASS, QZSS, SBAS")
                    InfoRow(label = "OSNMA Trust Anchor", value = liveOsnma.anchors?.let { "Public key PKID ${it.publicKeyId}" } ?: "Not loaded")
                    val uriHandler = LocalUriHandler.current
                    TextButton(onClick = {
                        // openUri throws when no browser is installed.
                        runCatching { uriHandler.openUri(PRIVACY_POLICY_URL) }
                            .onFailure { Toast.makeText(context, PRIVACY_POLICY_URL, Toast.LENGTH_LONG).show() }
                    }) { Text("Privacy policy") }
                }
            }
        }
    }
}

@Composable
fun SettingSwitchRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = MaterialTheme.colorScheme.primary
            )
        )
    }
}

@Composable
fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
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
fun ConstellationTleBadge(
    name: String,
    count: Int,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = color.copy(alpha = 0.12f)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = color
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "$count SVs",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.ExtraBold,
                color = color
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun AppearanceCard(navigation: com.example.myapplication.data.nav.NavigationController) {
    val themeMode by ThemePreference.mode.collectAsState()
    val prefs by navigation.preferences.collectAsState()
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Theme", fontWeight = FontWeight.Bold)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                ThemeMode.entries.forEachIndexed { i, m ->
                    SegmentedButton(
                        selected = themeMode == m,
                        onClick = { ThemePreference.set(m) },
                        shape = SegmentedButtonDefaults.itemShape(i, ThemeMode.entries.size)
                    ) { Text(m.label, maxLines = 1) }
                }
            }
            Text(
                "Auto follows the phone. Night is red on black, to keep night vision. Tapping the TRISAT logo also changes it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text("Speed unit", fontWeight = FontWeight.Bold)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                val units = com.example.myapplication.data.nav.SpeedUnit.entries
                units.forEachIndexed { i, u ->
                    SegmentedButton(
                        selected = prefs.speedUnit == u,
                        onClick = { navigation.updatePreferences { it.copy(speedUnit = u) } },
                        shape = SegmentedButtonDefaults.itemShape(i, units.size)
                    ) { Text(u.label, maxLines = 1) }
                }
            }
            Text("Altitude unit", fontWeight = FontWeight.Bold)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                val units = com.example.myapplication.data.nav.AltitudeUnit.entries
                units.forEachIndexed { i, u ->
                    SegmentedButton(
                        selected = prefs.altitudeUnit == u,
                        onClick = { navigation.updatePreferences { it.copy(altitudeUnit = u) } },
                        shape = SegmentedButtonDefaults.itemShape(i, units.size)
                    ) { Text(u.label, maxLines = 1) }
                }
            }
        }
    }
}

@Composable
fun SettingsScreenPreview() {
    TRISATTheme {
        SettingsScreen()
    }
}

@Composable
fun UsbReceiverCard(state: UsbReceiverState, onConnect: () -> Unit) {
    // Audit F24: link state and data age are shown apart; an open but silent link is not "receiving".
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            kotlinx.coroutines.delay(1_000)
        }
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "USB GNSS Receiver",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                val streaming = state.isReceiving(now)
                val badge = when {
                    streaming -> "RECEIVING"
                    state.status == UsbReceiverStatus.STREAMING -> "NO DATA"
                    else -> state.status.name.replace('_', ' ')
                }
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (streaming) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        color = if (streaming) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = state.linkText(now) + (state.lastError?.let { ": $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            InfoRow("Device", state.deviceName ?: "—")
            InfoRow("Firmware (UBX-MON-VER)", state.firmware ?: "—")
            InfoRow("Bytes read", state.bytesRead.toString())
            InfoRow("NMEA sentences", state.nmeaSentences.toString())
            InfoRow("UBX messages", state.ubxMessages.toString())
            InfoRow("Galileo SFRBX pages", state.galileoSfrbxPages.toString())
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Plug the receiver into the USB-C port with an OTG cable or adapter. Galileo I/NAV pages " +
                    "appear in the Signal Monitor I/NAV diagnostics card. With the public key loaded, TRISAT verifies OSNMA " +
                    "on this device and computes the authenticated position from the receiver's raw pseudoranges.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (state.status != UsbReceiverStatus.STREAMING && state.status != UsbReceiverStatus.CONNECTING) {
                Spacer(modifier = Modifier.height(8.dp))
                Button(onClick = onConnect, modifier = Modifier.fillMaxWidth()) {
                    Text("Connect USB receiver")
                }
            }
        }
    }
}

@Composable
fun WifiReceiverCard(state: UdpReceiverState, overriddenByUsb: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "ESP32 Bridge over Wi-Fi",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                val streaming = state.status == UdpReceiverStatus.STREAMING && !overriddenByUsb
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (streaming) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = if (overriddenByUsb) "USB IN USE" else state.status.name,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        color = if (streaming) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (overriddenByUsb) {
                    "Wi-Fi data is ignored while the USB receiver is streaming."
                } else {
                    state.status.label + (state.lastError?.let { ": $it" } ?: "")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            InfoRow(
                "Source",
                state.source?.let { if (state.isEsp32AccessPoint) "$it (ESP32 address)" else "$it (not the ESP32 address)" } ?: "—"
            )
            InfoRow("UDP packets", state.packets.toString())
            InfoRow("NMEA sentences", state.nmeaSentences.toString())
            InfoRow("Galileo I/NAV pages", state.galileoPages.toString())
            InfoRow("Ignored (other senders)", state.ignoredPackets.toString())
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Join the bridge's Wi-Fi network (TRISAT-GNSS) and stay connected when Android warns that it " +
                    "has no internet. The bridge sends every Galileo E1 I/NAV page over Wi-Fi; its Bluetooth link " +
                    "sends only some of them. The UDP link itself is not authenticated.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
