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

/** App theme chosen by the user. AUTO follows the system; NIGHT is the red palette that keeps night vision, OUTDOOR the high-contrast one for direct sun. */
enum class ThemeMode(val label: String) {
    AUTO("Auto"), DAY("Day"), DARK("Dark"), NIGHT("Night"), OUTDOOR("Sun");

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
    authenticated = Color(0xFF00755F),
    authenticatedBg = Color(0xFFDDF3EC),
    gnss = Color(0xFF0756C9),
    gnssBg = Color(0xFFE1ECFC),
    weak = Color(0xFF9DB0C2),
    caution = Color(0xFF9A4A06),
    cautionBg = Color(0xFFFCEBD6),
    computed = Color(0xFF5B21B6),
    computedBg = Color(0xFFEDE5FB),
    alert = Color(0xFFB91C1C),
    track = Color(0xFFD3DFEA),
    isNight = false
)

val DarkTrisatColors = TrisatColors(
    authenticated = Color(0xFF4FE0B0),
    authenticatedBg = Color(0xFF0E3A35),
    gnss = Color(0xFF62DCFF),
    gnssBg = Color(0xFF12384F),
    weak = Color(0xFF56718A),
    caution = Color(0xFFFFB86B),
    cautionBg = Color(0xFF3A2A18),
    computed = Color(0xFFC4B5FD),
    computedBg = Color(0xFF2A2450),
    alert = Color(0xFFFF8A80),
    track = Color(0xFF24405A),
    isNight = false
)

val NightTrisatColors = TrisatColors(
    authenticated = Color(0xFFC9A24A),
    authenticatedBg = Color(0xFF241A08),
    gnss = Color(0xFFFF8369),
    gnssBg = Color(0xFF33110D),
    weak = Color(0xFF74342B),
    caution = Color(0xFFFFAD75),
    cautionBg = Color(0xFF2A1409),
    computed = Color(0xFFE58AA0),
    computedBg = Color(0xFF2A0F17),
    alert = Color(0xFFFF5A45),
    track = Color(0xFF3A1713),
    isNight = true
)

/** Direct sun: dark, saturated colours on pure white. */
val OutdoorTrisatColors = TrisatColors(
    authenticated = Color(0xFF004F38),
    authenticatedBg = Color(0xFFD5EFE5),
    gnss = Color(0xFF003BA6),
    gnssBg = Color(0xFFDCE7FF),
    weak = Color(0xFF6B8190),
    caution = Color(0xFF8D2600),
    cautionBg = Color(0xFFFFE9DC),
    computed = Color(0xFF4A148C),
    computedBg = Color(0xFFEDE3FA),
    alert = Color(0xFFA00012),
    track = Color(0xFFB7C5D1),
    isNight = false
)

val LocalTrisatColors = staticCompositionLocalOf { DarkTrisatColors }

object Trisat {
    val colors: TrisatColors
        @Composable get() = LocalTrisatColors.current
}
