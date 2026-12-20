package com.example.myapplication.data.nav

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.pow

/**
 * Phone sensors, never GNSS. Heading is magnetic (the rotation vector uses the magnetometer); pitch and
 * roll come from gravity, so in a coordinated turn they read almost level: not an attitude indicator.
 */
data class OrientationState(
    val hasCompass: Boolean = false,
    /** Magnetic heading of the top of the phone (flat) or of the back camera (upright), 0..360°. */
    val magneticHeadingDeg: Double? = null,
    /** Phone upright (screen facing the user), the heading is then the direction the camera looks. */
    val upright: Boolean = false,
    val pitchDeg: Double = 0.0,
    val rollDeg: Double = 0.0,
    /** Compass accuracy reported by Android: 0 unreliable … 3 high. */
    val compassAccuracy: Int = SensorManager.SENSOR_STATUS_UNRELIABLE,
    val hasBarometer: Boolean = false,
    val pressureHpa: Double? = null,
    val hasAccelerometer: Boolean = false,
    /** Load factor: total acceleration of the phone / 1 g, smoothed. 1.0 at rest or in steady flight. */
    val loadFactorG: Double? = null
) {
    /** Pressure altitude: standard atmosphere, 1013.25 hPa. Not an altitude above sea level without QNH. */
    val pressureAltitudeM: Double? get() = pressureHpa?.let { 44_330.0 * (1.0 - (it / 1013.25).pow(0.190263)) }
}

class OrientationSensors(context: Context) : SensorEventListener {
    private val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotation: Sensor? = manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val pressure: Sensor? = manager.getDefaultSensor(Sensor.TYPE_PRESSURE)
    private val accelerometer: Sensor? = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val _state = MutableStateFlow(
        OrientationState(hasCompass = rotation != null, hasBarometer = pressure != null, hasAccelerometer = accelerometer != null)
    )
    val state: StateFlow<OrientationState> = _state.asStateFlow()
    private var users = 0
    private val matrix = FloatArray(9)
    private val remapped = FloatArray(9)
    private val angles = FloatArray(3)
    private var smoothedHeading: Double? = null

    /** Sensors run only while a screen shows them. */
    @Synchronized
    fun acquire() {
        if (users++ == 0) {
            rotation?.let { manager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
            pressure?.let { manager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
            accelerometer?.let { manager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        }
    }

    @Synchronized
    fun release() {
        if (users > 0 && --users == 0) manager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_PRESSURE -> _state.value = _state.value.copy(pressureHpa = event.values[0].toDouble())
            Sensor.TYPE_ACCELEROMETER -> {
                val (x, y, z) = Triple(event.values[0].toDouble(), event.values[1].toDouble(), event.values[2].toDouble())
                val g = kotlin.math.sqrt(x * x + y * y + z * z) / SensorManager.STANDARD_GRAVITY
                val old = _state.value.loadFactorG
                _state.value = _state.value.copy(loadFactorG = if (old == null) g else old + 0.2 * (g - old))
            }
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(matrix, event.values)
                SensorManager.getOrientation(matrix, angles)
                val pitch = Math.toDegrees(angles[1].toDouble())
                val roll = Math.toDegrees(angles[2].toDouble())
                // Upright phone: the heading of the camera axis is stable, the flat-phone azimuth is not
                val upright = abs(pitch) > 50.0
                val azimuth = if (upright) {
                    SensorManager.remapCoordinateSystem(matrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, remapped)
                    val a = FloatArray(3)
                    SensorManager.getOrientation(remapped, a)
                    Math.toDegrees(a[0].toDouble())
                } else Math.toDegrees(angles[0].toDouble())
                val heading = smooth(NavMath.normalize360(azimuth))
                _state.value = _state.value.copy(
                    magneticHeadingDeg = heading,
                    upright = upright,
                    pitchDeg = pitch,
                    rollDeg = roll
                )
            }
        }
    }

    private fun smooth(newDeg: Double): Double {
        val old = smoothedHeading ?: return newDeg.also { smoothedHeading = it }
        val delta = NavMath.relativeDeg(newDeg, old)
        return NavMath.normalize360(old + 0.25 * delta).also { smoothedHeading = it }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
        if (sensor.type == Sensor.TYPE_ROTATION_VECTOR || sensor.type == Sensor.TYPE_MAGNETIC_FIELD) {
            _state.value = _state.value.copy(compassAccuracy = accuracy)
        }
    }
}
