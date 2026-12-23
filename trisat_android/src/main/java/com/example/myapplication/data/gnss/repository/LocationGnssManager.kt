package com.example.myapplication.data.gnss.repository

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssMeasurementsEvent
import android.location.GnssNavigationMessage
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.example.myapplication.data.gnss.engine.AssistedOsnmaClient
import com.example.myapplication.data.gnss.engine.AssistedOsnmaUiState
import com.example.myapplication.data.gnss.engine.GalileoINavBitParser
import com.example.myapplication.data.gnss.engine.GstTime
import com.example.myapplication.data.gnss.engine.OsnmaVerificationEngine
import com.example.myapplication.data.gnss.engine.TrustScoringEngine
import com.example.myapplication.data.gnss.mock.MockGnssGenerator
import com.example.myapplication.data.gnss.model.ConstellationType
import com.example.myapplication.data.gnss.model.GalileoInavMessage
import com.example.myapplication.data.gnss.model.InavDiagnostics
import com.example.myapplication.data.gnss.model.GnssMeasurementDetail
import com.example.myapplication.data.gnss.model.GnssMeasurementsData
import com.example.myapplication.data.gnss.model.GnssReceiverMode
import com.example.myapplication.data.gnss.model.GnssStatusData
import com.example.myapplication.data.gnss.model.LocationData
import com.example.myapplication.data.gnss.model.OsnmaStatus
import com.example.myapplication.data.gnss.model.SatelliteDetail
import com.example.myapplication.data.gnss.model.ThreatScenario
import com.example.myapplication.data.gnss.model.TrustReport
import com.example.myapplication.data.gnss.osnma.LiveOsnmaSession
import com.example.myapplication.data.gnss.osnma.LiveOsnmaUiState
import com.example.myapplication.data.gnss.osnma.OsnmaHex
import com.example.myapplication.data.gnss.osnma.PhoneClock
import com.example.myapplication.data.gnss.osnma.PhoneGalileoMeasurement
import com.example.myapplication.data.gnss.osnma.PhoneRawxBuilder
import com.example.myapplication.data.gnss.osnma.PvtProfile
import com.example.myapplication.data.gnss.osnma.RawxEpoch
import com.example.myapplication.data.gnss.osnma.ReferencePosition
import com.example.myapplication.data.gnss.osnma.UbxRawxParser
import com.example.myapplication.data.gnss.tle.Sgp4OrbitPropagator
import com.example.myapplication.data.gnss.tle.TleDownloader
import com.example.myapplication.data.gnss.net.GalinavSentence
import com.example.myapplication.data.gnss.net.RawxRelaySentence
import com.example.myapplication.data.gnss.net.UdpGnssReceiver
import com.example.myapplication.data.gnss.net.UdpReceiverState
import com.example.myapplication.data.gnss.usb.ExternalSource
import com.example.myapplication.data.gnss.usb.ExternalSourceSelector
import com.example.myapplication.data.gnss.usb.NmeaGnssParser
import com.example.myapplication.data.gnss.usb.ReceiverFrame
import com.example.myapplication.data.gnss.usb.SfrbxDecoder
import com.example.myapplication.data.gnss.usb.SfrbxGalileoPage
import com.example.myapplication.data.gnss.usb.UbxProtocol
import com.example.myapplication.data.gnss.usb.UsbGnssReceiver
import com.example.myapplication.data.gnss.usb.UsbReceiverState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.Executor

class LocationGnssManager(private val context: Context) {

    private val locationManager =
        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private val mockGnssGenerator = MockGnssGenerator()
    private val trustScoringEngine = TrustScoringEngine()
    private val clockJumps = com.example.myapplication.data.gnss.engine.ClockJumpDetector()
    private val osnmaEngine = OsnmaVerificationEngine()
    private val assistedOsnmaClient = AssistedOsnmaClient()
    private var networkClockOffsetMillis: Long = 0L
    val tleDownloader = TleDownloader(java.io.File(context.filesDir, "tle_cache.txt"))
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val preferences = context.getSharedPreferences("trisat_settings", Context.MODE_PRIVATE)

    /** On-device OSNMA verification (trust anchor: local EUSPA XML files) and the authenticated position. */
    val liveOsnma = LiveOsnmaSession.create(
        baseDirectory = context.noBackupFilesDir,
        minCnoDbHz = preferences.getInt(PREF_MIN_CNO, LiveOsnmaSession.DEFAULT_MIN_CNO)
    )
    val liveOsnmaState: StateFlow<LiveOsnmaUiState> = liveOsnma.state

    /** Last satellite position of the external receiver, with ellipsoidal height. */
    private var externalReference: ReferencePosition? = null

    fun setAuthenticatedPositionMinCno(minCnoDbHz: Int) {
        preferences.edit().putInt(PREF_MIN_CNO, minCnoDbHz).apply()
        liveOsnma.setMinCno(minCnoDbHz)
    }

    private val _galileoOnly = MutableStateFlow(preferences.getBoolean(PREF_GALILEO_ONLY, false))
    val galileoOnly: StateFlow<Boolean> = _galileoOnly.asStateFlow()

    /** Makes the USB u-blox receiver track only Galileo, or every constellation again. */
    fun setGalileoOnly(enabled: Boolean) {
        preferences.edit().putBoolean(PREF_GALILEO_ONLY, enabled).apply()
        _galileoOnly.value = enabled
        usbReceiver.setGalileoOnly(enabled)
        liveOsnma.log.write("SYS", "[UBX] Constellations: " + if (enabled) "Galileo only" else "all")
    }

    /** Cold start of the USB u-blox receiver. The verified OSNMA root key is kept, so authentication restarts sooner. */
    fun restartUsbReceiver() {
        if (_receiverMode.value != GnssReceiverMode.EXTERNAL_HARDWARE || !usbReceiver.coldStart()) return
        synchronized(externalLock) {
            nmeaParser.reset()
            externalReference = null
        }
        _gnssStatusData.value = GnssStatusData()
        _locationData.value = LocationData()
        liveOsnma.onReceiverChanged(PvtProfile.EXTERNAL_RECEIVER, "external, cold start requested")
        reevaluateTrust()
    }

    /** Ends the session: no more callbacks, and the session log is closed. */
    fun shutdown() {
        stopMonitoring()
        scope.cancel()
        liveOsnma.log.close()
    }

    private val _assistedOsnmaState = MutableStateFlow(AssistedOsnmaUiState())
    val assistedOsnmaState: StateFlow<AssistedOsnmaUiState> = _assistedOsnmaState.asStateFlow()

    // 3 Operating Modes: 0: INTERNAL_TLE, 1: EXTERNAL_HARDWARE, 2: SIMULATION_TLE
    private val _receiverMode = MutableStateFlow(GnssReceiverMode.INTERNAL_TLE)
    val receiverMode: StateFlow<GnssReceiverMode> = _receiverMode.asStateFlow()

    // 24h Keplerian time scrubbing offset (±12.0h)
    private val _timeOffsetHours = MutableStateFlow(0f)
    val timeOffsetHours: StateFlow<Float> = _timeOffsetHours.asStateFlow()

    private val _gnssStatusData = MutableStateFlow(GnssStatusData())
    val gnssStatusData: StateFlow<GnssStatusData> = _gnssStatusData.asStateFlow()

    private val _gnssMeasurementsData = MutableStateFlow(GnssMeasurementsData())
    val gnssMeasurementsData: StateFlow<GnssMeasurementsData> = _gnssMeasurementsData.asStateFlow()

    private val _inavMessages = MutableStateFlow<List<GalileoInavMessage>>(emptyList())
    val inavMessages: StateFlow<List<GalileoInavMessage>> = _inavMessages.asStateFlow()

    private val _hasInavSupport = MutableStateFlow(false)
    val hasInavSupport: StateFlow<Boolean> = _hasInavSupport.asStateFlow()

    private val _inavDiagnostics = MutableStateFlow(InavDiagnostics())
    val inavDiagnostics: StateFlow<InavDiagnostics> = _inavDiagnostics.asStateFlow()

    private val _locationData = MutableStateFlow(LocationData())
    val locationData: StateFlow<LocationData> = _locationData.asStateFlow()

    private val _positionHistory = MutableStateFlow<List<LocationData>>(emptyList())
    val positionHistory: StateFlow<List<LocationData>> = _positionHistory.asStateFlow()

    private val _lastAGnssResetTime = MutableStateFlow<Long>(0L)
    val lastAGnssResetTime: StateFlow<Long> = _lastAGnssResetTime.asStateFlow()

    private val _trustReportData = MutableStateFlow(TrustReport())
    val trustReportData: StateFlow<TrustReport> = _trustReportData.asStateFlow()

    private val _activeScenario = MutableStateFlow(ThreatScenario.NOMINAL)
    val activeScenario: StateFlow<ThreatScenario> = _activeScenario.asStateFlow()

    private val _isMockMode = MutableStateFlow(false)
    val isMockMode: StateFlow<Boolean> = _isMockMode.asStateFlow()

    private val _isMonitoringActive = MutableStateFlow(false)
    val isMonitoringActive: StateFlow<Boolean> = _isMonitoringActive.asStateFlow()

    private val _permissionGranted = MutableStateFlow(false)
    val permissionGranted: StateFlow<Boolean> = _permissionGranted.asStateFlow()

    private var mockJob: Job? = null

    val bleServer = com.example.myapplication.data.gnss.ble.TrisatBleServer(context)

    private val _isBleServerActive = MutableStateFlow(false)
    val isBleServerActive: StateFlow<Boolean> = _isBleServerActive.asStateFlow()

    fun toggleBleServer(enable: Boolean): Boolean {
        return if (enable) {
            bleServer.onAdvertisingFailed = { _isBleServerActive.value = false }
            val ok = bleServer.startServer()
            _isBleServerActive.value = ok
            ok
        } else {
            bleServer.stopServer()
            _isBleServerActive.value = false
            true
        }
    }

    // External u-blox receiver on the USB-C port (USB Host / OTG), used in EXTERNAL_HARDWARE mode.
    private val nmeaParser = NmeaGnssParser()
    private val usbReceiver = UsbGnssReceiver(context, _galileoOnly.value) { frame -> onUsbFrame(frame) }
    val usbReceiverState: StateFlow<UsbReceiverState> = usbReceiver.state

    // TRISAT ESP32 bridge over its Wi-Fi access point, also used in EXTERNAL_HARDWARE mode.
    private val udpReceiver = UdpGnssReceiver(context) { frame -> onUdpFrame(frame) }
    val udpReceiverState: StateFlow<UdpReceiverState> = udpReceiver.state

    private fun startExternalReceivers() {
        synchronized(externalLock) { nmeaParser.reset() }
        usbReceiver.start()
        udpReceiver.start()
    }

    private fun stopExternalReceivers() {
        usbReceiver.stop()
        udpReceiver.stop()
    }

    /** USB and UDP frames arrive on different reader threads and share [nmeaParser]. */
    private val externalLock = Any()

    fun reconnectUsbReceiver() {
        if (_receiverMode.value == GnssReceiverMode.EXTERNAL_HARDWARE) usbReceiver.connect()
    }

    private var lastHardwareEventTime = 0L

    private val mainExecutor: Executor by lazy {
        ContextCompat.getMainExecutor(context)
    }

    private val handler by lazy {
        Handler(Looper.getMainLooper())
    }

    // Hardware Callbacks
    private val gnssStatusCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            lastHardwareEventTime = System.currentTimeMillis()
            val count = status.satelliteCount
            val satList = mutableListOf<SatelliteDetail>()

            for (i in 0 until count) {
                val constType = ConstellationType.fromGnssStatusConstellation(status.getConstellationType(i))
                val svid = status.getSvid(i)
                val cn0 = status.getCn0DbHz(i)
                val elev = status.getElevationDegrees(i)
                val azim = status.getAzimuthDegrees(i)
                val used = status.usedInFix(i)
                val hasAlmanac = status.hasAlmanacData(i)
                val hasEphemeris = status.hasEphemerisData(i)

                var carrierFreqHz = 0.0
                var hasCarrierFreq = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && status.hasCarrierFrequencyHz(i)) {
                    carrierFreqHz = status.getCarrierFrequencyHz(i).toDouble()
                    hasCarrierFreq = true
                }

                var basebandCn0 = 0f
                var hasBasebandCn0 = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && status.hasBasebandCn0DbHz(i)) {
                    basebandCn0 = status.getBasebandCn0DbHz(i)
                    hasBasebandCn0 = true
                }

                satList.add(
                    SatelliteDetail(
                        svid = svid,
                        constellation = constType,
                        cn0DbHz = cn0,
                        elevationDegrees = elev,
                        azimuthDegrees = azim,
                        carrierFrequencyHz = carrierFreqHz,
                        hasCarrierFrequency = hasCarrierFreq,
                        usedInFix = used,
                        hasAlmanacData = hasAlmanac,
                        hasEphemerisData = hasEphemeris,
                        hasBasebandCn0 = hasBasebandCn0,
                        basebandCn0DbHz = basebandCn0
                    )
                )
            }

            if (_receiverMode.value == GnssReceiverMode.INTERNAL_TLE) {
                stopMockStream()
                _isMockMode.value = false
                val newStatus = GnssStatusData(
                    satellites = satList,
                    isMock = false,
                    timestampMillis = System.currentTimeMillis()
                )
                _gnssStatusData.value = newStatus
                reevaluateTrust(newStatus = newStatus)

                if (bleServer.isServerActive) {
                    bleServer.broadcastSatStatus(satList)
                }
            }
        }
    }

    private val gnssMeasurementsCallback = object : GnssMeasurementsEvent.Callback() {
        override fun onGnssMeasurementsReceived(event: GnssMeasurementsEvent) {
            lastHardwareEventTime = System.currentTimeMillis()
            val clock = event.clock
            val clockTimeNanos = clock.timeNanos
            val discontinuity = clock.hardwareClockDiscontinuityCount
            val biasNanos = if (clock.hasBiasNanos()) clock.biasNanos else null
            val driftNanosPerSecond = if (clock.hasDriftNanosPerSecond()) clock.driftNanosPerSecond else null

            val measurements = event.measurements
            val detailList = mutableListOf<GnssMeasurementDetail>()

            for (m in measurements) {
                val svid = m.svid
                val constType = ConstellationType.fromGnssStatusConstellation(m.constellationType)
                val cn0 = m.cn0DbHz
                val state = m.state

                var agcDb = 0.0
                var hasAgc = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && m.hasAutomaticGainControlLevelDb()) {
                    @Suppress("DEPRECATION")
                    agcDb = m.automaticGainControlLevelDb
                    hasAgc = true
                }

                detailList.add(
                    GnssMeasurementDetail(
                        svid = svid,
                        constellation = constType,
                        state = state,
                        receivedSvTimeNanos = m.receivedSvTimeNanos,
                        cn0DbHz = cn0,
                        pseudorangeRateMetersPerSecond = m.pseudorangeRateMetersPerSecond,
                        pseudorangeRateUncertaintyMetersPerSecond = m.pseudorangeRateUncertaintyMetersPerSecond,
                        carrierFrequencyHz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && m.hasCarrierFrequencyHz()) m.carrierFrequencyHz else 0f,
                        automaticGainControlLevelDb = agcDb,
                        hasAgc = hasAgc
                    )
                )
            }

            if (_receiverMode.value == GnssReceiverMode.INTERNAL_TLE) {
                val driftUncertainty = if (clock.hasDriftUncertaintyNanosPerSecond()) clock.driftUncertaintyNanosPerSecond else null
                val driftChange = clockJumps.add(android.os.SystemClock.elapsedRealtimeNanos(), driftNanosPerSecond, driftUncertainty, discontinuity)
                val newMeas = GnssMeasurementsData(
                    clockTimeNanos = clockTimeNanos,
                    driftUncertaintyNanosPerSecond = driftUncertainty,
                    driftChange = driftChange,
                    clockHardwareClockDiscontinuityCount = discontinuity,
                    biasNanos = biasNanos,
                    driftNanosPerSecond = driftNanosPerSecond,
                    measurements = detailList,
                    timestampMillis = System.currentTimeMillis()
                )
                _gnssMeasurementsData.value = newMeas
                liveOsnma.logPhoneClock(
                    driftNanosPerSecond, driftUncertainty, discontinuity,
                    jumpNsPerS = driftChange?.takeIf { it.jumped }?.nanosPerSecond
                )
                feedPhonePseudoranges(event)
                reevaluateTrust(newMeasurements = newMeas)
            }
        }
    }

    /** Galileo pseudoranges of the phone's own chip for the OSNMA-authenticated position. */
    private fun feedPhonePseudoranges(event: GnssMeasurementsEvent) {
        val clock = event.clock
        if (!clock.hasFullBiasNanos()) return // the chip does not know GPS time yet
        val galileo = event.measurements
            .filter { it.constellationType == GnssStatus.CONSTELLATION_GALILEO }
            .map { m ->
                PhoneGalileoMeasurement(
                    svid = m.svid,
                    state = m.state,
                    receivedSvTimeNanos = m.receivedSvTimeNanos,
                    receivedSvTimeUncertaintyNanos = m.receivedSvTimeUncertaintyNanos,
                    timeOffsetNanos = m.timeOffsetNanos,
                    cn0DbHz = m.cn0DbHz,
                    carrierFrequencyHz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && m.hasCarrierFrequencyHz()) {
                        m.carrierFrequencyHz.toDouble()
                    } else null
                )
            }
        val epoch = PhoneRawxBuilder.build(
            PhoneClock(clock.timeNanos, clock.fullBiasNanos, if (clock.hasBiasNanos()) clock.biasNanos else 0.0),
            galileo,
            System.currentTimeMillis()
        )
        if (epoch.measurements.isEmpty()) return
        val location = _locationData.value
        val reference = if (location.hasSatelliteFix && !location.isMock) {
            ReferencePosition(location.latitude, location.longitude, location.altitude) // Android altitude is ellipsoidal
        } else null
        liveOsnma.onRawxEpoch(epoch, reference, phoneEpochText(epoch))
    }

    private fun phoneEpochText(epoch: RawxEpoch): String =
        String.format(Locale.US, "PHONE WN %d TOW %.9f", epoch.week, epoch.rcvTowSeconds) +
            epoch.measurements.joinToString("") {
                String.format(
                    Locale.US, " · E%02d sig %d %.3f m %.1f dB-Hz sigma %.1f m",
                    it.svId, it.sigId, it.pseudorangeM, it.cnoDbHz, it.pseudorangeStdevM
                )
            }

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val isMockLocation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                location.isMock
            } else {
                @Suppress("DEPRECATION")
                location.isFromMockProvider
            }

            val locData = LocationData(
                latitude = location.latitude,
                longitude = location.longitude,
                altitude = location.altitude,
                speed = location.speed,
                bearing = location.bearing,
                accuracy = location.accuracy,
                verticalAccuracyMeters = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasVerticalAccuracy()) location.verticalAccuracyMeters else 0f,
                speedAccuracyMetersPerSecond = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond else 0f,
                bearingAccuracyDegrees = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasBearingAccuracy()) location.bearingAccuracyDegrees else 0f,
                elapsedRealtimeNanos = location.elapsedRealtimeNanos,
                timestampMillis = location.time,
                provider = location.provider ?: "gps",
                isMock = isMockLocation,
                hasFix = true,
                hasSpeed = location.hasSpeed(),
                hasBearing = location.hasBearing(),
                // Android's Location.altitude is the height above the WGS-84 ellipsoid
                ellipsoidAltitudeM = location.altitude.takeIf { location.hasAltitude() },
                mslAltitudeM = if (Build.VERSION.SDK_INT >= 34 && location.hasMslAltitude()) location.mslAltitudeMeters else null
            )

            if (_receiverMode.value == GnssReceiverMode.INTERNAL_TLE) {
                val current = _locationData.value
                // A network location never replaces a recent satellite fix nor enters the error statistics.
                if (locData.isNetworkLocation && current.hasSatelliteFix &&
                    locData.timestampMillis - current.timestampMillis < 30_000L
                ) return
                _locationData.value = locData
                if (locData.hasSatelliteFix && !locData.isMock && locData.hasSpeed) {
                    liveOsnma.logPhoneSpeed(locData.speed, locData.speedAccuracyMetersPerSecond.takeIf { it > 0f }, locData.accuracy)
                }
                if (locData.hasSatelliteFix) {
                    _positionHistory.value = (_positionHistory.value + locData).takeLast(200)
                }
                reevaluateTrust(newLocation = locData)

                if (bleServer.isServerActive && !locData.isMock) {
                    bleServer.broadcastLocation(locData)
                }
            }
        }
    }

    fun clearPositionHistory() {
        _positionHistory.value = emptyList()
    }

    fun setThreatScenario(scenario: ThreatScenario) {
        _activeScenario.value = scenario
        mockGnssGenerator.setScenario(scenario)
        if (_receiverMode.value == GnssReceiverMode.SIMULATION_TLE) {
            updateTleSimulation()
        }
        reevaluateTrust()
    }

    fun setReceiverMode(mode: GnssReceiverMode) {
        if (_receiverMode.value != mode) {
            _inavMessages.value = emptyList()
            _hasInavSupport.value = false
            _inavDiagnostics.value = InavDiagnostics()
            _gnssStatusData.value = GnssStatusData()
            _gnssMeasurementsData.value = GnssMeasurementsData()
            _locationData.value = LocationData()
            externalReference = null
        }
        val modeChanged = _receiverMode.value != mode
        _receiverMode.value = mode
        if (modeChanged) {
            externalSources.reset()
            liveOsnma.onReceiverChanged(
                if (mode == GnssReceiverMode.EXTERNAL_HARDWARE) PvtProfile.EXTERNAL_RECEIVER else PvtProfile.PHONE,
                mode.title
            )
        }
        when (mode) {
            GnssReceiverMode.INTERNAL_TLE -> {
                stopExternalReceivers()
                stopMockStream()
                _isMockMode.value = false
                ensureHardwareCallbacks()
            }
            GnssReceiverMode.EXTERNAL_HARDWARE -> {
                unregisterHardwareCallbacks()
                stopMockStream()
                _isMockMode.value = false
                startExternalReceivers()
            }
            GnssReceiverMode.SIMULATION_TLE -> {
                stopExternalReceivers()
                unregisterHardwareCallbacks()
                stopMockStream()
                _isMockMode.value = true
                updateTleSimulation()
            }
        }
        reevaluateTrust()
    }

    fun setTimeOffsetHours(offset: Float) {
        _timeOffsetHours.value = offset.coerceIn(-12f, 12f)
        if (_receiverMode.value == GnssReceiverMode.SIMULATION_TLE) {
            updateTleSimulation()
        }
    }

    fun updateTleSimulation() {
        // Default to Fuentecén (Ribera del Duero / Burgos, ES) if no live GNSS fix is active
        val lat = if (_locationData.value.hasFix && _locationData.value.latitude != 0.0) _locationData.value.latitude else 41.6378
        val lon = if (_locationData.value.hasFix && _locationData.value.longitude != 0.0) _locationData.value.longitude else -3.8689
        var sats = Sgp4OrbitPropagator.propagateToSkyplot(
            tles = tleDownloader.parsedTles.value,
            utcMillis = System.currentTimeMillis() + (_timeOffsetHours.value * 3_600_000.0).toLong(),
            observerLat = lat,
            observerLon = lon
        )

        // Apply Threat Scenario transformation on simulated satellites
        when (_activeScenario.value) {
            ThreatScenario.SPOOFING_SIMULATOR -> {
                sats = sats.map { it.copy(cn0DbHz = 48.5f) }
            }
            ThreatScenario.RF_JAMMING -> {
                sats = sats.map { it.copy(cn0DbHz = (it.cn0DbHz - 18f).coerceAtLeast(12f), usedInFix = false) }
            }
            else -> {}
        }

        val status = GnssStatusData(
            satellites = sats,
            isMock = true,
            timestampMillis = System.currentTimeMillis()
        )
        _gnssStatusData.value = status
        reevaluateTrust(newStatus = status)

    }

    fun reevaluateTrust(
        newStatus: GnssStatusData = _gnssStatusData.value,
        newMeasurements: GnssMeasurementsData = _gnssMeasurementsData.value,
        newLocation: LocationData = _locationData.value
    ) {
        val realOsnmaStatus = if (_hasInavSupport.value || _assistedOsnmaState.value.isConnected) {
            osnmaEngine.verifyOsnma(
                _inavMessages.value, _assistedOsnmaState.value, liveStatus = liveOsnma.state.value.summary.status
            )
        } else null

        val osnmaOverride = if (_receiverMode.value == GnssReceiverMode.SIMULATION_TLE &&
            _activeScenario.value == ThreatScenario.OSNMA_FAILURE
        ) {
            OsnmaStatus.SIMULATED_FAILURE
        } else realOsnmaStatus

        val report = trustScoringEngine.evaluateTrust(
            gnssStatus = newStatus,
            gnssMeasurements = newMeasurements,
            location = newLocation,
            osnmaOverride = osnmaOverride
        )
        _trustReportData.value = report
    }

    @SuppressLint("MissingPermission")
    fun resetAGnssData() {
        _lastAGnssResetTime.value = System.currentTimeMillis()
        try {
            val bundle = android.os.Bundle()
            bundle.putBoolean("ephemeris", true)
            bundle.putBoolean("almanac", true)
            bundle.putBoolean("position", true)
            bundle.putBoolean("time", true)
            bundle.putBoolean("iono", true)
            bundle.putBoolean("utc", true)
            bundle.putBoolean("health", true)
            bundle.putBoolean("svdir", true)
            bundle.putBoolean("svsteer", true)
            bundle.putBoolean("sadata", true)
            bundle.putBoolean("rti", true)
            bundle.putBoolean("celldb-info", true)
            bundle.putBoolean("all", true)
            locationManager.sendExtraCommand("gps", "delete_aiding_data", bundle)
        } catch (_: Exception) {}

        _gnssStatusData.value = GnssStatusData()
        _gnssMeasurementsData.value = GnssMeasurementsData()
        _locationData.value = LocationData()

        try {
            locationManager.removeUpdates(locationListener)
            handler.postDelayed({
                if (_isMonitoringActive.value && _receiverMode.value == GnssReceiverMode.INTERNAL_TLE) {
                    try {
                        if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                            locationManager.requestLocationUpdates(
                                LocationManager.GPS_PROVIDER,
                                1000L,
                                0f,
                                locationListener,
                                Looper.getMainLooper()
                            )
                        }
                    } catch (_: Exception) {}
                }
            }, 2500L)
        } catch (_: Exception) {}

        reevaluateTrust()
    }

    fun hasLocationPermission(): Boolean {
        val finePermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val coarsePermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val granted = finePermission || coarsePermission
        _permissionGranted.value = granted
        return granted
    }

    fun startMonitoring() {
        if (_isMonitoringActive.value) return
        _isMonitoringActive.value = true

        hasLocationPermission()

        if (_receiverMode.value == GnssReceiverMode.SIMULATION_TLE) {
            updateTleSimulation()
            return
        }

        if (_receiverMode.value == GnssReceiverMode.EXTERNAL_HARDWARE) {
            startExternalReceivers()
            return
        }

        ensureHardwareCallbacks()
    }

    private var hardwareCallbacksRegistered = false

    /**
     * Registers the phone's GNSS callbacks once, as soon as internal mode is monitoring and the
     * location permission is granted. Called again when the app resumes, because on the first launch
     * the user grants the permission after monitoring has already started.
     */
    fun ensureHardwareCallbacks() {
        val permissionOk = hasLocationPermission()
        if (hardwareCallbacksRegistered || !permissionOk || !_isMonitoringActive.value ||
            _receiverMode.value != GnssReceiverMode.INTERNAL_TLE
        ) return
        try {
            registerHardwareCallbacks()
            hardwareCallbacksRegistered = true
        } catch (e: Exception) {
            // A partial registration must not leave duplicates behind for the next attempt.
            unregisterHardwareCallbacks()
            if (e is SecurityException) _permissionGranted.value = false
        }
    }

    fun stopMonitoring() {
        _isMonitoringActive.value = false
        unregisterHardwareCallbacks()
        stopMockStream()
        stopExternalReceivers()
    }

    fun setForceMockMode(enabled: Boolean) {
        setReceiverMode(if (enabled) GnssReceiverMode.SIMULATION_TLE else GnssReceiverMode.INTERNAL_TLE)
    }

    fun updateAssistedOsnmaUrl(url: String) {
        _assistedOsnmaState.value = _assistedOsnmaState.value.copy(serverUrl = url)
    }

    fun connectAssistedOsnma() {
        if (!com.example.myapplication.data.gnss.engine.AssistedOsnmaFeature.ENABLED) return
        val targetUrl = _assistedOsnmaState.value.serverUrl.trim()
        if (targetUrl.isEmpty()) return
        _assistedOsnmaState.value = _assistedOsnmaState.value.copy(statusText = "Connecting...")
        scope.launch(Dispatchers.IO) {
            try {
                val gst = assistedOsnmaClient.fetchGst(targetUrl)
                val localGstSec = GstTime.fromUtcMillis(System.currentTimeMillis()).totalSeconds
                networkClockOffsetMillis = (gst.totalSeconds - localGstSec) * 1000L
                // New session: results from a previous server/session must not carry over.
                _assistedOsnmaState.value = _assistedOsnmaState.value.copy(
                    isConnected = true,
                    statusText = "Connected ($targetUrl)",
                    gstBanner = "GST WN ${gst.weekNumber} · TOW ${gst.towSeconds}s (${gst.clockSource})",
                    bitwiseBanner = "Bitwise 40-bit OSNMA armed · 0 matched · 0 mismatch",
                    matchedCount = 0,
                    mismatchCount = 0,
                    isTimeSpoofingSuspected = false,
                    lastReason = null,
                    lastMatchAtMillis = 0L
                )
                reevaluateTrust()
            } catch (e: Exception) {
                _assistedOsnmaState.value = _assistedOsnmaState.value.copy(
                    isConnected = false,
                    statusText = "Connection failed"
                )
            }
        }
    }

    fun disconnectAssistedOsnma() {
        _assistedOsnmaState.value = _assistedOsnmaState.value.copy(
            isConnected = false,
            statusText = "Disconnected",
            bitwiseBanner = "Bitwise Cross-Check: Standby"
        )
        reevaluateTrust()
    }

    private val gnssNavigationCallback = object : GnssNavigationMessage.Callback() {
        override fun onGnssNavigationMessageReceived(event: GnssNavigationMessage) {
            if (_receiverMode.value != GnssReceiverMode.INTERNAL_TLE) return
            lastHardwareEventTime = System.currentTimeMillis()
            if (event.type == GnssNavigationMessage.TYPE_GAL_I) {
                ingestGalileoInavPage(
                    svid = event.svid,
                    data = GalileoINavBitParser.alignAndroid228(event.data),
                    submessageId = event.submessageId,
                    messageId = event.messageId,
                    status = event.status
                )
            }
        }
    }

    /**
     * Shared Galileo E1-B I/NAV pipeline for the phone's GNSS chip (TYPE_GAL_I) and USB receivers
     * (UBX-RXM-SFRBX repacked to the same 29-byte layout): message list, diagnostics, GST check and
     * the Assisted OSNMA bitwise cross-check.
     */
    private fun ingestGalileoInavPage(svid: Int, data: ByteArray, submessageId: Int, messageId: Int, status: Int) {
                _hasInavSupport.value = true
                val hexString = data.joinToString("") { "%02X".format(it) }
                val inavMsg = GalileoInavMessage(
                    svid = svid,
                    type = GnssNavigationMessage.TYPE_GAL_I,
                    typeName = "GAL_I",
                    submessageId = submessageId,
                    messageId = messageId,
                    status = status,
                    rawBytes = data,
                    hexData = hexString
                )
                val updatedList = (_inavMessages.value + inavMsg).takeLast(50)
                _inavMessages.value = updatedList

                // Android TYPE_GAL_I pages are 228 bits in 29 bytes; 30+ bytes means a full 240-bit page.
                val parsed = GalileoINavBitParser.parseAndroidNavMessage(svid, data)
                val diag = _inavDiagnostics.value
                val osnmaOk = parsed != null && parsed.crcValid && parsed.hasNonZeroOsnma
                _inavDiagnostics.value = diag.copy(
                    pagesReceived = diag.pagesReceived + 1,
                    unparsedPages = diag.unparsedPages + if (parsed == null) 1 else 0,
                    crcValidPages = diag.crcValidPages + if (parsed?.crcValid == true) 1 else 0,
                    nonZeroOsnmaPages = diag.nonZeroOsnmaPages + if (osnmaOk) 1 else 0,
                    lastPayloadBytes = data.size,
                    satellitesWithOsnma = if (osnmaOk) diag.satellitesWithOsnma + svid else diag.satellitesWithOsnma,
                    lastOsnmaSvid = if (osnmaOk) svid else diag.lastOsnmaSvid,
                    lastOsnma40Hex = if (osnmaOk) parsed.osnma40Hex else diag.lastOsnma40Hex
                )
                if (parsed != null) liveOsnma.onInavPage(parsed, hexString, inavMsg.timestampMillis)
                if (parsed != null && parsed.crcValid) {
                    val netGst = GstTime.fromUtcMillis(System.currentTimeMillis() + networkClockOffsetMillis)
                    if (parsed.decodedGst != null) {
                        val drift = kotlin.math.abs(parsed.decodedGst.totalSeconds - netGst.totalSeconds)
                        val spoof = drift > 5L
                        _assistedOsnmaState.value = _assistedOsnmaState.value.copy(
                            isTimeSpoofingSuspected = spoof,
                            gstBanner = "GST ${parsed.decodedGst.formatted} | Δt(RX-Net): ${drift}s" +
                                if (spoof) " [TIME-SPOOFING ALERT]" else " [SYNC OK]"
                        )
                    }
                    if (_assistedOsnmaState.value.isConnected && parsed.hasNonZeroOsnma) {
                        val url = _assistedOsnmaState.value.serverUrl
                        val gstSec = parsed.decodedGst?.totalSeconds ?: netGst.totalSeconds
                        val osnmaHex = parsed.osnma40Hex
                        scope.launch(Dispatchers.IO) {
                            try {
                                val res = assistedOsnmaClient.checkBitwise(url, svid, gstSec, osnmaHex)
                                if (res.hasReference) {
                                    val cur = _assistedOsnmaState.value
                                    val matched = cur.matchedCount + if (res.matched) 1 else 0
                                    val mismatched = cur.mismatchCount + if (res.matched) 0 else 1
                                    _assistedOsnmaState.value = cur.copy(
                                        matchedCount = matched,
                                        mismatchCount = mismatched,
                                        lastReason = res.reason,
                                        lastMatchAtMillis = if (res.matched) System.currentTimeMillis() else cur.lastMatchAtMillis,
                                        bitwiseBanner = "Bitwise 40-bit OSNMA: $matched matched · $mismatched mismatch"
                                    )
                                    reevaluateTrust()
                                }
                            } catch (_: Exception) {
                                // Non-fatal network miss
                            }
                        }
                    }
                }

                reevaluateTrust()

                if (bleServer.isServerActive) {
                    bleServer.broadcastInavFrame(inavMsg)
                }
    }

    private fun onUsbFrame(frame: ReceiverFrame) {
        if (_receiverMode.value != GnssReceiverMode.EXTERNAL_HARDWARE) return
        if (!acceptExternal(ExternalSource.USB)) return
        synchronized(externalLock) { ingestExternalFrame(frame, PROVIDER_USB) }
    }

    /** One checked frame from the USB receiver or from Wi-Fi; both reach the same pages, measurements and NMEA path. */
    private fun ingestExternalFrame(frame: ReceiverFrame, provider: String) {
        when (frame) {
            is ReceiverFrame.Ubx -> {
                if (frame.msgClass != UbxProtocol.CLASS_RXM) return
                when (frame.msgId) {
                    UbxProtocol.ID_RXM_SFRBX -> SfrbxDecoder.decodeGalileo(frame.payload)?.let { ingestExternalPage(it) }
                    UbxProtocol.ID_RXM_RAWX -> ingestExternalRawx(frame.payload)
                }
            }
            is ReceiverFrame.Nmea -> when {
                GalinavSentence.isGalinav(frame.sentence) -> GalinavSentence.parse(frame.sentence)?.let { ingestExternalPage(it) }
                // ESP32 Wi-Fi relay of the receiver's RAWX payload (audit F22); only the ESP32 sends it
                RawxRelaySentence.isRelay(frame.sentence) -> RawxRelaySentence.payload(frame.sentence)?.let { ingestExternalRawx(it) }
                else -> ingestExternalNmea(frame.sentence, provider)
            }
        }
    }

    private fun ingestExternalRawx(payload: ByteArray) {
        val epoch = UbxRawxParser.parsePayload(payload, System.currentTimeMillis()) ?: return
        liveOsnma.onRawxEpoch(
            epoch, externalReference, OsnmaHex.encode(UbxProtocol.build(UbxProtocol.CLASS_RXM, UbxProtocol.ID_RXM_RAWX, payload))
        )
    }

    private val externalSources = ExternalSourceSelector()

    /**
     * The USB receiver has priority while it delivers frames; Wi-Fi data is used only when USB is closed or silent for
     * [UsbReceiverState.STALE_MS], and the two are never mixed: a change of source resets the signal state (audit F24).
     */
    private fun acceptExternal(source: ExternalSource): Boolean {
        val decision = externalSources.select(source, usbReceiver.state.value.isReceiving(System.currentTimeMillis()))
        if (decision.sourceChanged) {
            liveOsnma.onReceiverChanged(PvtProfile.EXTERNAL_RECEIVER, "external, now from the ${source.label}")
        }
        return decision.accept
    }

    private fun onUdpFrame(frame: ReceiverFrame) {
        if (_receiverMode.value != GnssReceiverMode.EXTERNAL_HARDWARE) return
        if (!acceptExternal(ExternalSource.WIFI)) return
        synchronized(externalLock) { ingestExternalFrame(frame, PROVIDER_UDP) }
    }

    private fun ingestExternalPage(page: SfrbxGalileoPage) {
        if (!page.isE1) return // E5b-I pages carry no OSNMA
        val android228 = GalileoINavBitParser.sfrbxWordsToAndroid228(page.words) ?: return
        ingestGalileoInavPage(svid = page.svid, data = android228, submessageId = 0, messageId = 0, status = 0)
    }

    private fun ingestExternalNmea(sentence: String, provider: String) {
        val now = System.currentTimeMillis()
        liveOsnma.log.write("RX", sentence.trim(), now)
        if (!nmeaParser.parse(sentence, now)) return
        // One status/location update per epoch, when the GGA sentence arrives.
        if (!sentence.regionMatches(3, "GGA", 0, 3)) return
        val sats = nmeaParser.satellites(now).map {
            SatelliteDetail(
                svid = it.svid,
                constellation = it.constellation,
                cn0DbHz = it.cn0DbHz,
                elevationDegrees = it.elevationDegrees,
                azimuthDegrees = it.azimuthDegrees,
                carrierFrequencyHz = it.carrierFrequencyHz,
                hasCarrierFrequency = it.carrierFrequencyHz > 0.0,
                usedInFix = it.usedInFix
            )
        }
        val status = GnssStatusData(satellites = sats, isMock = false, timestampMillis = now)
        _gnssStatusData.value = status
        val fix = nmeaParser.lastFix
        externalReference = fix?.takeIf { it.quality > 0 }?.let {
            ReferencePosition(it.latitude, it.longitude, it.altitudeMeters + (it.geoidSeparationMeters ?: 0.0))
        }
        val location = if (fix != null && fix.quality > 0) {
            LocationData(
                latitude = fix.latitude,
                longitude = fix.longitude,
                altitude = fix.altitudeMeters,
                timestampMillis = now,
                provider = provider,
                // GGA gives the height above mean sea level and the geoid separation
                mslAltitudeM = fix.altitudeMeters,
                ellipsoidAltitudeM = fix.geoidSeparationMeters?.let { fix.altitudeMeters + it },
                speed = nmeaParser.lastMotion?.speedMps?.toFloat() ?: 0f,
                hasSpeed = nmeaParser.lastMotion != null,
                bearing = nmeaParser.lastMotion?.courseDeg?.toFloat() ?: 0f,
                hasBearing = nmeaParser.lastMotion?.courseDeg != null,
                isMock = false,
                hasFix = true
            )
        } else {
            LocationData(timestampMillis = now, provider = provider, hasFix = false)
        }
        _locationData.value = location
        if (location.hasFix) {
            _positionHistory.value = (_positionHistory.value + location).takeLast(200)
        }
        reevaluateTrust(newStatus = status, newLocation = location)
    }

    @SuppressLint("MissingPermission")
    private fun registerHardwareCallbacks() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            locationManager.registerGnssStatusCallback(mainExecutor, gnssStatusCallback)
            locationManager.registerGnssMeasurementsCallback(mainExecutor, gnssMeasurementsCallback)
            locationManager.registerGnssNavigationMessageCallback(mainExecutor, gnssNavigationCallback)
        } else {
            @Suppress("DEPRECATION")
            locationManager.registerGnssStatusCallback(gnssStatusCallback, handler)
            @Suppress("DEPRECATION")
            locationManager.registerGnssMeasurementsCallback(gnssMeasurementsCallback, handler)
            @Suppress("DEPRECATION")
            locationManager.registerGnssNavigationMessageCallback(gnssNavigationCallback, handler)
        }

        if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                1000L,
                0f,
                locationListener,
                Looper.getMainLooper()
            )
        }

        if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
            locationManager.requestLocationUpdates(
                LocationManager.NETWORK_PROVIDER,
                2000L,
                0f,
                locationListener,
                Looper.getMainLooper()
            )
        }
    }

    private fun unregisterHardwareCallbacks() {
        hardwareCallbacksRegistered = false
        try {
            locationManager.unregisterGnssStatusCallback(gnssStatusCallback)
            locationManager.unregisterGnssMeasurementsCallback(gnssMeasurementsCallback)
            locationManager.unregisterGnssNavigationMessageCallback(gnssNavigationCallback)
            locationManager.removeUpdates(locationListener)
        } catch (_: Exception) {}
    }

    private fun startMockStream() {
        if (mockJob?.isActive == true) return
        _isMockMode.value = true

        mockJob = scope.launch {
            launch {
                mockGnssGenerator.createGnssStatusFlow().collect { status ->
                    if (_isMockMode.value) {
                        _gnssStatusData.value = status
                        reevaluateTrust(newStatus = status)
                    }
                }
            }
            launch {
                mockGnssGenerator.createGnssMeasurementsFlow().collect { measurements ->
                    if (_isMockMode.value) {
                        _gnssMeasurementsData.value = measurements
                        reevaluateTrust(newMeasurements = measurements)
                    }
                }
            }
            launch {
                mockGnssGenerator.createLocationFlow().collect { location ->
                    if (_isMockMode.value) {
                        _locationData.value = location
                        reevaluateTrust(newLocation = location)
                    }
                }
            }
        }
    }

    private fun stopMockStream() {
        mockJob?.cancel()
        mockJob = null
        _isMockMode.value = false
    }

    // Last in the class: the coroutine uses properties declared above.
    init {
        scope.launch(Dispatchers.IO) {
            liveOsnma.restoreKeys()
            reevaluateTrust()
            while (true) {
                delay(5_000L)
                liveOsnma.tick()
            }
        }
    }

    private companion object {
        const val PREF_MIN_CNO = "authPvtMinCnoDbHz"
        const val PREF_GALILEO_ONLY = "ubloxGalileoOnly"
        const val PROVIDER_USB = "usb-ublox"
        const val PROVIDER_UDP = "wifi-esp32"
    }
}
