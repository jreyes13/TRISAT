package com.example.myapplication.ui.viewmodel

import com.example.myapplication.data.gnss.net.UdpReceiverState
import com.example.myapplication.data.gnss.usb.UsbReceiverState
import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.myapplication.data.gnss.engine.AssistedOsnmaUiState
import com.example.myapplication.data.gnss.model.GalileoInavMessage
import com.example.myapplication.data.gnss.model.InavDiagnostics
import com.example.myapplication.data.gnss.model.GnssMeasurementsData
import com.example.myapplication.data.gnss.model.GnssReceiverMode
import com.example.myapplication.data.gnss.model.GnssStatusData
import com.example.myapplication.data.gnss.model.LocationData
import com.example.myapplication.data.gnss.model.ThreatScenario
import com.example.myapplication.data.gnss.model.TrustReport
import com.example.myapplication.data.gnss.osnma.EuspaKeyDownloader
import com.example.myapplication.data.gnss.osnma.EuspaKeyException
import com.example.myapplication.data.gnss.osnma.EuspaOsnmaXmlLoader
import com.example.myapplication.data.gnss.osnma.LiveOsnmaUiState
import com.example.myapplication.data.gnss.osnma.ReplayUiState
import com.example.myapplication.data.gnss.osnma.SessionLog
import com.example.myapplication.data.gnss.osnma.SessionLogReplayer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import com.example.myapplication.data.gnss.repository.LocationGnssManager
import com.example.myapplication.data.gnss.tle.TleDownloader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class GnssViewModel(application: Application) : AndroidViewModel(application) {

    val gnssManager = LocationGnssManager(application)

    val receiverMode: StateFlow<GnssReceiverMode> = gnssManager.receiverMode
    val timeOffsetHours: StateFlow<Float> = gnssManager.timeOffsetHours
    val tleDownloader: TleDownloader = gnssManager.tleDownloader

    val gnssStatusState: StateFlow<GnssStatusData> = gnssManager.gnssStatusData
    val gnssMeasurementsState: StateFlow<GnssMeasurementsData> = gnssManager.gnssMeasurementsData
    val inavMessagesState: StateFlow<List<GalileoInavMessage>> = gnssManager.inavMessages
    val hasInavSupportState: StateFlow<Boolean> = gnssManager.hasInavSupport
    val inavDiagnosticsState: StateFlow<InavDiagnostics> = gnssManager.inavDiagnostics
    val locationState: StateFlow<LocationData> = gnssManager.locationData
    val positionHistoryState: StateFlow<List<LocationData>> = gnssManager.positionHistory
    val lastAGnssResetTimeState: StateFlow<Long> = gnssManager.lastAGnssResetTime
    val trustReportState: StateFlow<TrustReport> = gnssManager.trustReportData
    val activeScenarioState: StateFlow<ThreatScenario> = gnssManager.activeScenario
    val isMockMode: StateFlow<Boolean> = gnssManager.isMockMode
    val isMonitoringActive: StateFlow<Boolean> = gnssManager.isMonitoringActive
    val permissionGranted: StateFlow<Boolean> = gnssManager.permissionGranted
    val isBleServerActive: StateFlow<Boolean> = gnssManager.isBleServerActive
    val assistedOsnmaState: StateFlow<AssistedOsnmaUiState> = gnssManager.assistedOsnmaState
    val usbReceiverState: StateFlow<UsbReceiverState> = gnssManager.usbReceiverState

    /** RTL-SDR interference monitor (rtl_tcp). Independent of the receiver mode; never feeds the position. */
    val rfMonitor = com.example.myapplication.data.rf.RtlSdrInterferenceMonitor { line ->
        gnssManager.liveOsnma.log.write("SYS", line)
    }
    val rfMonitorState: StateFlow<com.example.myapplication.data.rf.RfMonitorState> = rfMonitor.state
    val udpReceiverState: StateFlow<UdpReceiverState> = gnssManager.udpReceiverState

    /** Replays a recorded session log in its own OSNMA session; the live session keeps running underneath. */
    private val replayer = SessionLogReplayer(gnssManager.liveOsnma, viewModelScope)
    val replayState: StateFlow<ReplayUiState> = replayer.state

    /** The live OSNMA session, or the replay's while a replay is on screen (its state carries the log clock). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val liveOsnmaState: StateFlow<LiveOsnmaUiState> = replayer.session
        .flatMapLatest { it?.state ?: gnssManager.liveOsnmaState }
        .stateIn(viewModelScope, SharingStarted.Eagerly, gnssManager.liveOsnmaState.value)

    /** Result of the last key download, key import or log export; null when there is nothing to say. */
    private val _keyMessage = MutableStateFlow<String?>(null)
    val keyMessage: StateFlow<String?> = _keyMessage.asStateFlow()
    private val _isDownloadingKeys = MutableStateFlow(false)
    val isDownloadingKeys: StateFlow<Boolean> = _isDownloadingKeys.asStateFlow()
    private val _logMessage = MutableStateFlow<String?>(null)
    val logMessage: StateFlow<String?> = _logMessage.asStateFlow()

    /** Dashboard navigation: GPX route, points of interest, go-to target, compass. Uses the live session only. */
    val navigation = com.example.myapplication.data.nav.NavigationController(
        application, viewModelScope,
        runCatching { application.packageManager.getPackageInfo(application.packageName, 0).versionName }.getOrNull() ?: "?"
    )

    init {
        gnssManager.startMonitoring()
        viewModelScope.launch {
            gnssManager.locationData.collect { location ->
                navigation.onLocation(location, gnssManager.liveOsnmaState.value, gnssManager.isMockMode.value)
            }
        }
    }

    fun startMonitoring() {
        gnssManager.startMonitoring()
    }

    fun stopMonitoring() {
        gnssManager.stopMonitoring()
    }

    fun setReceiverMode(mode: GnssReceiverMode) {
        gnssManager.setReceiverMode(mode)
    }

    fun setTimeOffsetHours(offset: Float) {
        gnssManager.setTimeOffsetHours(offset)
    }

    fun fetchTleOrbits() {
        viewModelScope.launch {
            tleDownloader.fetchAllTleOrbits()
            if (receiverMode.value == GnssReceiverMode.SIMULATION_TLE) {
                gnssManager.updateTleSimulation()
            }
        }
    }

    fun toggleMockMode(forceMock: Boolean) {
        gnssManager.setForceMockMode(forceMock)
    }

    fun toggleBleServer(enable: Boolean): Boolean {
        return gnssManager.toggleBleServer(enable)
    }

    fun selectThreatScenario(scenario: ThreatScenario) {
        gnssManager.setThreatScenario(scenario)
    }

    fun updateAssistedOsnmaUrl(url: String) {
        gnssManager.updateAssistedOsnmaUrl(url)
    }

    fun toggleAssistedOsnma() {
        if (assistedOsnmaState.value.isConnected) {
            gnssManager.disconnectAssistedOsnma()
        } else {
            gnssManager.connectAssistedOsnma()
        }
    }

    fun reconnectUsbReceiver() {
        gnssManager.reconnectUsbReceiver()
    }

    fun recalibrate() {
        gnssManager.resetAGnssData()
    }

    fun resetAGnssData() {
        gnssManager.resetAGnssData()
    }

    fun clearPositionHistory() {
        gnssManager.clearPositionHistory()
    }

    fun refreshPermissions() {
        gnssManager.ensureHardwareCallbacks()
    }

    /** Downloads the EUSPA files from the TRISAT mirror; they are refused unless they match the built-in root. */
    fun downloadEuspaKeys() {
        if (_isDownloadingKeys.value) return
        _isDownloadingKeys.value = true
        _keyMessage.value = "Downloading the key files..."
        viewModelScope.launch(Dispatchers.IO) {
            _keyMessage.value = try {
                val files = EuspaKeyDownloader.fetch()
                if (gnssManager.liveOsnma.loadKeys(files.merkleTreeXml, files.publicKeyXml)) {
                    "Downloaded and verified against the built-in Merkle root."
                } else null
            } catch (e: CancellationException) {
                throw e
            } catch (e: EuspaKeyException) {
                "Files refused: ${e.message}"
            } catch (e: Exception) {
                "Download failed: ${e.message ?: "no connection"}"
            }
            _isDownloadingKeys.value = false
        }
    }

    /** Loads the Merkle Tree and Public Key XML files the user selected (both at once). */
    fun importEuspaKeys(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            var merkle: ByteArray? = null
            var publicKey: ByteArray? = null
            _keyMessage.value = try {
                for (uri in uris) {
                    val data = getApplication<Application>().contentResolver.openInputStream(uri)
                        ?.use { EuspaKeyDownloader.readLimited(it) } ?: continue
                    if (EuspaOsnmaXmlLoader.isMerkleTreeFile(data)) merkle = data else publicKey = data
                }
                when {
                    merkle == null && publicKey == null -> "No readable file was selected."
                    gnssManager.liveOsnma.loadKeys(merkle, publicKey) ->
                        "Files: ${if (merkle != null) "Merkle Tree" else "-"} · ${if (publicKey != null) "Public Key" else "-"}"
                    else -> null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Could not read the files: ${e.message}"
            }
        }
    }

    fun forgetEuspaKeys() {
        _keyMessage.value = null
        viewModelScope.launch(Dispatchers.IO) { gnssManager.liveOsnma.forgetKeys() }
    }

    fun setAuthenticatedPositionMinCno(minCnoDbHz: Int) = gnssManager.setAuthenticatedPositionMinCno(minCnoDbHz)

    val galileoOnly: StateFlow<Boolean> = gnssManager.galileoOnly
    fun setGalileoOnly(enabled: Boolean) = gnssManager.setGalileoOnly(enabled)
    fun restartUsbReceiver() = gnssManager.restartUsbReceiver()

    suspend fun savedSessionLogs(): List<File> = withContext(Dispatchers.IO) { gnssManager.liveOsnma.log.savedLogs() }

    fun loadReplay(log: File) = replayer.load(log.name) {
        // The current session's log is still being written: copy it so its last seconds are included
        val pipe = java.io.ByteArrayOutputStream()
        if (log.length() > SessionLog.MAX_FILE_BYTES) throw SessionLog.tooLargeForReplay() // audit F32: before reading it
        gnssManager.liveOsnma.log.copyTo(log, pipe)
        SessionLog.readForReplay(pipe.toByteArray().inputStream())
    }

    fun loadReplay(uri: Uri) = replayer.load(uri.lastPathSegment?.substringAfterLast('/') ?: "selected log") {
        val input = getApplication<Application>().contentResolver.openInputStream(uri)
            ?: throw java.io.IOException("the file cannot be read")
        input.use { SessionLog.readForReplay(it) } // audit F32: never more than one log file's budget in memory
    }

    fun playReplay() = replayer.play()
    fun pauseReplay() = replayer.pause()
    fun stopReplay() = replayer.stop()
    fun setReplaySpeed(speed: Int) = replayer.setSpeed(speed)
    fun setReplayStart(offsetMillis: Long) = replayer.setStartOffset(offsetMillis)

    fun exportSessionLog(log: File, target: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _logMessage.value = try {
                val out = getApplication<Application>().contentResolver.openOutputStream(target)
                    ?: throw java.io.IOException("the destination cannot be written")
                val current = gnssManager.liveOsnma.log
                out.use { current.copyTo(log, it) }
                // Audit F31: a log that stopped writing is exported, but never as if it were complete.
                if (log.name == current.file.name && current.lastError != null) {
                    "Saved ${log.name}, but it is INCOMPLETE: logging stopped (${current.lastError})"
                } else {
                    "Saved ${log.name}"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Could not save the log: ${e.message}"
            }
        }
    }

    fun sessionLogStatus(): String = gnssManager.liveOsnma.log.statusText()
    fun isSessionLogRecording(): Boolean = gnssManager.liveOsnma.log.isRecording

    fun startNewSessionLog() {
        val started = gnssManager.liveOsnma.log.startNewFile()
        _logMessage.value = if (started) "Started a new log file" else "Could not start a new log file"
    }

    override fun onCleared() {
        rfMonitor.disconnect(quiet = true)
        navigation.stopRecording()
        gnssManager.shutdown()
    }
}
