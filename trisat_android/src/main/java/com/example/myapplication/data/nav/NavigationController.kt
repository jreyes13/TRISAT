package com.example.myapplication.data.nav

import android.content.Context
import android.location.Location
import android.net.Uri
import android.os.Build
import com.example.myapplication.data.gnss.model.LocationData
import com.example.myapplication.data.gnss.osnma.LiveOsnmaUiState
import com.example.myapplication.data.gnss.osnma.PositionTrust
import com.example.myapplication.data.gnss.osnma.PositionTrustLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A point of the track drawn on the map. */
data class TrailPoint(val latitude: Double, val longitude: Double, val trust: PointTrust, val timeMillis: Long)

data class RecordingState(
    val active: Boolean = false,
    val fileName: String? = null,
    val startedAtMillis: Long? = null,
    val points: Int = 0,
    val authenticatedPoints: Int = 0,
    val distanceM: Double = 0.0
)

data class RouteFile(val file: File, val sizeBytes: Long, val modifiedMillis: Long) {
    val name: String get() = file.name
}

data class NavPreferences(
    val speedUnit: SpeedUnit = SpeedUnit.KMH,
    val altitudeUnit: AltitudeUnit = AltitudeUnit.M,
    /** OpenStreetMap tiles: the tile server sees the map area. */
    val mapTiles: Boolean = true,
    val levelPitchDeg: Double = 0.0,
    val levelRollDeg: Double = 0.0
)

/** Go-to target: the leg starts where the target was chosen, for the cross-track distance. */
data class ActiveTarget(val poi: Poi, val legStartLat: Double?, val legStartLon: Double?)

/**
 * Dashboard navigation: the track on the map, the GPX recording (separate from the session log), the
 * points of interest and the go-to target. Positions are the receiver's; each point records whether an
 * OSNMA-authenticated Galileo position confirmed it at that moment.
 */
class NavigationController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val appVersion: String
) {
    private val prefs = context.getSharedPreferences("trisat_nav", Context.MODE_PRIVATE)
    private val routesDir = File(context.filesDir, "routes").apply { mkdirs() }
    private val poiFile = File(context.filesDir, "poi.gpx")

    val sensors = OrientationSensors(context)

    private val _preferences = MutableStateFlow(loadPreferences())
    val preferences: StateFlow<NavPreferences> = _preferences.asStateFlow()

    private val _pois = MutableStateFlow(loadPois())
    val pois: StateFlow<List<Poi>> = _pois.asStateFlow()

    private val _target = MutableStateFlow<ActiveTarget?>(null)
    val target: StateFlow<ActiveTarget?> = _target.asStateFlow()

    private val _recording = MutableStateFlow(RecordingState())
    val recording: StateFlow<RecordingState> = _recording.asStateFlow()

    private val _routes = MutableStateFlow<List<RouteFile>>(emptyList())
    val routes: StateFlow<List<RouteFile>> = _routes.asStateFlow()

    private val _trail = MutableStateFlow<List<TrailPoint>>(emptyList())
    val trail: StateFlow<List<TrailPoint>> = _trail.asStateFlow()

    /** Geoid height (ellipsoid − mean sea level) near the last position, from Android's geoid model. */
    private val _geoidSeparationM = MutableStateFlow<Double?>(null)
    val geoidSeparationM: StateFlow<Double?> = _geoidSeparationM.asStateFlow()
    private var geoidAt: Pair<Double, Double>? = null
    private var geoidBusy = false

    private var writer: BufferedWriter? = null
    private var lastPointMillis = 0L
    private var lastRecorded: TrackPoint? = null

    init {
        repairUnfinishedRoutes()
        refreshRoutes()
        prefs.getString("activePoi", null)?.let { id -> _pois.value.firstOrNull { it.id == id } }
            ?.let { _target.value = ActiveTarget(it, null, null) }
    }

    // ---------------------------------------------------------------- positions

    /** Called for every receiver position; [osnma] is the live session (a replay is never recorded). */
    fun onLocation(location: LocationData, osnma: LiveOsnmaUiState, isSimulated: Boolean) {
        if (!location.hasSatelliteFix) return
        if (location.timestampMillis - lastPointMillis < 900L) return
        lastPointMillis = location.timestampMillis
        updateGeoid(location)
        val now = System.currentTimeMillis()
        val replaying = osnma.replayClockMillis != null
        val trust = when {
            isSimulated || location.isMock -> PointTrust.SIMULATED
            replaying -> PointTrust.NOT_AUTHENTICATED
            else -> when (PositionTrust.evaluate(osnma, false, now).level) {
                PositionTrustLevel.AUTHENTICATED -> PointTrust.AUTHENTICATED
                PositionTrustLevel.CAUTION -> PointTrust.CAUTION
                PositionTrustLevel.ALERT -> PointTrust.ALERT
                PositionTrustLevel.NOT_AUTHENTICATED -> PointTrust.NOT_AUTHENTICATED
            }
        }
        val fix = osnma.fix?.takeIf { !replaying && now - it.receivedAtMillis <= PositionTrust.MAX_AGE_MS }
        val authOffset = fix?.let { NavMath.distanceM(it.latitudeDeg, it.longitudeDeg, location.latitude, location.longitude) }
        val msl = mslAltitudeM(location)
        val point = TrackPoint(
            timeMillis = location.timestampMillis,
            latitude = location.latitude,
            longitude = location.longitude,
            altitudeM = msl ?: location.ellipsoidAltitudeM,
            altitudeIsMsl = msl != null,
            speedMps = location.speed.toDouble().takeIf { location.hasSpeed },
            courseDeg = location.bearing.toDouble().takeIf { location.hasBearing },
            horizontalAccuracyM = location.accuracy.toDouble().takeIf { it > 0 },
            trust = trust,
            authenticatedOffsetM = authOffset
        )
        val recordingNow = _recording.value.active
        val keepFrom = if (recordingNow) _recording.value.startedAtMillis ?: 0L else location.timestampMillis - TRAIL_WINDOW_MS
        _trail.value = (_trail.value.filter { it.timeMillis >= keepFrom } +
            TrailPoint(point.latitude, point.longitude, trust, point.timeMillis)).takeLast(MAX_TRAIL_POINTS)
        if (recordingNow) record(point)
    }

    /** Height above mean sea level: from the receiver, else the ellipsoidal height minus the geoid model. */
    fun mslAltitudeM(location: LocationData): Double? =
        location.mslAltitudeM ?: run {
            val n = _geoidSeparationM.value ?: return null
            location.ellipsoidAltitudeM?.minus(n)
        }

    private fun updateGeoid(location: LocationData) {
        if (Build.VERSION.SDK_INT < 34 || geoidBusy) return
        val ellipsoid = location.ellipsoidAltitudeM ?: return
        if (location.mslAltitudeM != null) {
            _geoidSeparationM.value = ellipsoid - location.mslAltitudeM
            return
        }
        val at = geoidAt
        if (at != null && NavMath.distanceM(at.first, at.second, location.latitude, location.longitude) < 5_000) return
        geoidBusy = true
        scope.launch(Dispatchers.IO) {
            try {
                val l = Location("gps").apply {
                    latitude = location.latitude
                    longitude = location.longitude
                    altitude = ellipsoid
                }
                android.location.altitude.AltitudeConverter().addMslAltitudeToLocation(context, l)
                _geoidSeparationM.value = ellipsoid - l.mslAltitudeMeters
                geoidAt = location.latitude to location.longitude
            } catch (_: Exception) {
                // No geoid model on this phone: altitudes stay ellipsoidal and are labelled so
            } finally {
                geoidBusy = false
            }
        }
    }

    // ---------------------------------------------------------------- GPX recording

    @Synchronized
    fun startRecording() {
        if (_recording.value.active) return
        val start = System.currentTimeMillis()
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(start)) + "_TRISAT.gpx"
        val file = File(routesDir, name)
        writer = file.bufferedWriter().apply {
            write(Gpx.header(appVersion))
            write(Gpx.trackStart("TRISAT route ${name.removeSuffix("_TRISAT.gpx")}", start))
            flush()
        }
        lastRecorded = null
        _trail.value = emptyList()
        _recording.value = RecordingState(active = true, fileName = name, startedAtMillis = start)
        refreshRoutes()
    }

    @Synchronized
    fun stopRecording() {
        writer?.let {
            it.write(Gpx.TRACK_END)
            it.close()
        }
        writer = null
        _recording.value = _recording.value.copy(active = false)
        refreshRoutes()
    }

    @Synchronized
    private fun record(p: TrackPoint) {
        val w = writer ?: return
        w.write(Gpx.trackPoint(p))
        w.flush()
        val step = lastRecorded?.let { NavMath.distanceM(it.latitude, it.longitude, p.latitude, p.longitude) } ?: 0.0
        lastRecorded = p
        val r = _recording.value
        _recording.value = r.copy(
            points = r.points + 1,
            authenticatedPoints = r.authenticatedPoints + if (p.trust == PointTrust.AUTHENTICATED) 1 else 0,
            distanceM = r.distanceM + step
        )
    }

    fun refreshRoutes() {
        _routes.value = routesDir.listFiles { f -> f.name.endsWith(".gpx") }.orEmpty()
            .sortedByDescending { it.name }
            .map { RouteFile(it, it.length(), it.lastModified()) }
    }

    fun deleteRoute(route: RouteFile) {
        if (route.name == _recording.value.fileName && _recording.value.active) return
        route.file.delete()
        refreshRoutes()
    }

    suspend fun exportRoute(route: RouteFile, uri: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri)?.use { out -> route.file.inputStream().use { it.copyTo(out) } }
    }

    /** A route left open by a crash or a killed app gets its closing tags. */
    private fun repairUnfinishedRoutes() {
        routesDir.listFiles { f -> f.name.endsWith(".gpx") }.orEmpty().forEach { f ->
            val tail = f.readText().takeLast(32)
            if (!tail.contains("</gpx>")) f.appendText(Gpx.TRACK_END)
        }
    }

    // ---------------------------------------------------------------- points of interest

    fun addPoi(poi: Poi) = savePois(_pois.value.filter { it.id != poi.id } + poi)

    fun deletePoi(poi: Poi) {
        if (_target.value?.poi?.id == poi.id) setTarget(null, null)
        savePois(_pois.value.filter { it.id != poi.id })
    }

    fun setTarget(poi: Poi?, from: LocationData?) {
        _target.value = poi?.let {
            ActiveTarget(it, from?.takeIf { l -> l.hasSatelliteFix }?.latitude, from?.takeIf { l -> l.hasSatelliteFix }?.longitude)
        }
        prefs.edit().putString("activePoi", poi?.id).apply()
    }

    suspend fun importPois(uri: Uri): Int = withContext(Dispatchers.IO) {
        val found = context.contentResolver.openInputStream(uri)?.use { Gpx.readWaypoints(it) }.orEmpty()
        val merged = (_pois.value + found).distinctBy { it.id }
        savePois(merged)
        found.size
    }

    suspend fun exportPois(uri: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri)?.use { it.write(Gpx.waypoints(_pois.value, appVersion).toByteArray()) }
    }

    private fun savePois(list: List<Poi>) {
        _pois.value = list.sortedBy { it.name.lowercase(Locale.ROOT) }
        poiFile.writeText(Gpx.waypoints(_pois.value, appVersion))
    }

    private fun loadPois(): List<Poi> = try {
        if (poiFile.exists()) poiFile.inputStream().use { Gpx.readWaypoints(it) } else emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    // ---------------------------------------------------------------- preferences

    fun updatePreferences(change: (NavPreferences) -> NavPreferences) {
        val p = change(_preferences.value)
        _preferences.value = p
        prefs.edit()
            .putString("speedUnit", p.speedUnit.name)
            .putString("altitudeUnit", p.altitudeUnit.name)
            .putBoolean("mapTiles", p.mapTiles)
            .putFloat("levelPitch", p.levelPitchDeg.toFloat())
            .putFloat("levelRoll", p.levelRollDeg.toFloat())
            .apply()
    }

    private fun loadPreferences() = NavPreferences(
        speedUnit = runCatching { SpeedUnit.valueOf(prefs.getString("speedUnit", null)!!) }.getOrDefault(SpeedUnit.KMH),
        altitudeUnit = runCatching { AltitudeUnit.valueOf(prefs.getString("altitudeUnit", null)!!) }.getOrDefault(AltitudeUnit.M),
        mapTiles = prefs.getBoolean("mapTiles", true),
        levelPitchDeg = prefs.getFloat("levelPitch", 0f).toDouble(),
        levelRollDeg = prefs.getFloat("levelRoll", 0f).toDouble()
    )

    companion object {
        private const val TRAIL_WINDOW_MS = 30 * 60_000L
        private const val MAX_TRAIL_POINTS = 20_000
    }
}
