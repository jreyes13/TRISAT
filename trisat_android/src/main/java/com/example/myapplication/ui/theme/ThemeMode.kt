package com.example.myapplication.ui.theme

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** App theme chosen by the user. AUTO follows the system; NIGHT is the red palette that keeps night vision. */
enum class ThemeMode(val label: String) {
    AUTO("Auto"), DAY("Day"), DARK("Dark"), NIGHT("Night");

    fun next(): ThemeMode = entries[(ordinal + 1) % entries.size]
}

/** Saved across launches. The TRISAT logo in the top bar and Settings › Appearance both change it. */
object ThemePreference {
    private const val FILE = "trisat_ui"
    private const val KEY = "theme_mode"
    private var prefs: SharedPreferences? = null
    private val _mode = MutableStateFlow(ThemeMode.AUTO)
    val mode: StateFlow<ThemeMode> = _mode.asStateFlow()

    fun init(context: Context) {
        val p = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs = p
        _mode.value = p.getString(KEY, null)?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.AUTO
    }

    fun set(mode: ThemeMode) {
        _mode.value = mode
        prefs?.edit()?.putString(KEY, mode.name)?.apply()
    }

    fun cycle() = set(_mode.value.next())
}

/**
 * Colours with a meaning, the same in every screen: green = authenticated by OSNMA, blue = GNSS / used in the fix,
 * grey = tracked but weak, orange = caution or phone sensor, purple = computed or point of interest, red = alert.
 */
@Immutable
data class TrisatColors(
    val authenticated: Color,
    val authenticatedBg: Color,
    val gnss: Color,
    val gnssBg: Color,
    val weak: Color,
    val caution: Color,
    val cautionBg: Color,
    val computed: Color,
    val computedBg: Color,
    val alert: Color,
    val track: Color,
    val isNight: Boolean
)

val DayTrisatColors = TrisatColors(
    authenticated = Color(0xFF11703F), authenticatedBg = Color(0xFFDDF3E6),
    gnss = Color(0xFF0A6A9C), gnssBg = Color(0xFFDCEFF9),
    weak = Color(0xFFB4C0CA),
    caution = Color(0xFF9A4A06), cautionBg = Color(0xFFFCEBD6),
    computed = Color(0xFF5B21B6), computedBg = Color(0xFFEDE5FB),
    alert = Color(0xFFB91C1C), track = Color(0xFFE3E9EE), isNight = false
)

val DarkTrisatColors = TrisatColors(
    authenticated = Color(0xFF3DDC84), authenticatedBg = Color(0xFF0E2A1B),
    gnss = Color(0xFF38BDF8), gnssBg = Color(0xFF0A2433),
    weak = Color(0xFF3A4A5A),
    caution = Color(0xFFFBBF24), cautionBg = Color(0xFF2E2208),
    computed = Color(0xFFC4B5FD), computedBg = Color(0xFF221A38),
    alert = Color(0xFFF87171), track = Color(0xFF1F2B38), isNight = false
)

val NightTrisatColors = TrisatColors(
    authenticated = Color(0xFF8FB05A), authenticatedBg = Color(0xFF141A0A),
    gnss = Color(0xFFE0533F), gnssBg = Color(0xFF1C0707),
    weak = Color(0xFF3A1210),
    caution = Color(0xFFD98A3D), cautionBg = Color(0xFF1E1006),
    computed = Color(0xFFD9708A), computedBg = Color(0xFF1E0A10),
    alert = Color(0xFFFF4A3D), track = Color(0xFF1C0707), isNight = true
)

val LocalTrisatColors = staticCompositionLocalOf { DarkTrisatColors }

object Trisat {
    val colors: TrisatColors
        @Composable get() = LocalTrisatColors.current
}
