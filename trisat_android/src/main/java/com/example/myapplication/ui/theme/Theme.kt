package com.example.myapplication.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val TRISATDarkColorScheme = darkColorScheme(
    primary = Color(0xFF62DCFF),
    onPrimary = Color(0xFF03243A),
    primaryContainer = Color(0xFF163B54),
    onPrimaryContainer = Color(0xFFC9F1FF),
    secondary = Color(0xFF62DCFF),
    onSecondary = Color(0xFF03243A),
    secondaryContainer = Color(0xFF163B54),
    onSecondaryContainer = Color(0xFFC9F1FF),
    tertiary = Color(0xFF4FE0B0),
    onTertiary = Color(0xFF00382A),
    tertiaryContainer = Color(0xFF0E3A35),
    onTertiaryContainer = Color(0xFFBFF5E3),
    background = Color(0xFF041422),
    onBackground = Color(0xFFEDF5FB),
    surface = Color(0xFF0A2035),
    onSurface = Color(0xFFEDF5FB),
    surfaceVariant = Color(0xFF1B3148),
    onSurfaceVariant = Color(0xFFA9C0D4),
    surfaceContainerLowest = Color(0xFF020D18),
    surfaceContainerLow = Color(0xFF0A2035),
    surfaceContainer = Color(0xFF10283F),
    surfaceContainerHigh = Color(0xFF17334C),
    surfaceContainerHighest = Color(0xFF1F3E5A),
    outline = Color(0xFF3C5872),
    outlineVariant = Color(0xFF24405A),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3B0906),
    errorContainer = Color(0xFF4A1D1C),
    onErrorContainer = Color(0xFFFFDAD6)
)

private val TRISATLightColorScheme = lightColorScheme(
    primary = Color(0xFF0756C9),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE1ECFC),
    onPrimaryContainer = Color(0xFF0A2F66),
    secondary = Color(0xFF0756C9),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE1ECFC),
    onSecondaryContainer = Color(0xFF0A2F66),
    tertiary = Color(0xFF00755F),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFDDF3EC),
    onTertiaryContainer = Color(0xFF00382C),
    background = Color(0xFFF1F5FA),
    onBackground = Color(0xFF10243A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF10243A),
    surfaceVariant = Color(0xFFE6EDF5),
    onSurfaceVariant = Color(0xFF456078),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFEDF3F9),
    surfaceContainerHighest = Color(0xFFE1EAF3),
    outline = Color(0xFFA9BBCB),
    outlineVariant = Color(0xFFD3DFEA),
    error = Color(0xFFB91C1C),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFDE3E1),
    onErrorContainer = Color(0xFF5F0F0F)
)

/** Red on black: keeps night vision in a cockpit or outdoors at night. */
private val TRISATNightColorScheme = darkColorScheme(
    primary = Color(0xFFFF8369),
    onPrimary = Color(0xFF2A0803),
    primaryContainer = Color(0xFF3D1712),
    onPrimaryContainer = Color(0xFFFFCEC0),
    secondary = Color(0xFFFF8369),
    onSecondary = Color(0xFF2A0803),
    secondaryContainer = Color(0xFF3D1712),
    onSecondaryContainer = Color(0xFFFFCEC0),
    tertiary = Color(0xFFC9A24A),
    onTertiary = Color(0xFF241A08),
    tertiaryContainer = Color(0xFF241A08),
    onTertiaryContainer = Color(0xFFE8CF93),
    background = Color(0xFF100403),
    onBackground = Color(0xFFFFCEC0),
    surface = Color(0xFF170807),
    onSurface = Color(0xFFFFCEC0),
    surfaceVariant = Color(0xFF2E1310),
    onSurfaceVariant = Color(0xFFFFAB97),
    surfaceContainerLowest = Color(0xFF0A0202),
    surfaceContainerLow = Color(0xFF170807),
    surfaceContainer = Color(0xFF220D0B),
    surfaceContainerHigh = Color(0xFF2E1310),
    surfaceContainerHighest = Color(0xFF3A1914),
    outline = Color(0xFFAC5649),
    outlineVariant = Color(0xFF5A2921),
    error = Color(0xFFFF5A45),
    onError = Color(0xFF2A0803),
    errorContainer = Color(0xFF4A120C),
    onErrorContainer = Color(0xFFFFCEC0)
)

/** High contrast for direct sun: white surfaces, near-black text and strong outlines. */
private val TRISATOutdoorColorScheme = lightColorScheme(
    primary = Color(0xFF003BA6),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE7FF),
    onPrimaryContainer = Color(0xFF001B52),
    secondary = Color(0xFF003BA6),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCE7FF),
    onSecondaryContainer = Color(0xFF001B52),
    tertiary = Color(0xFF004F38),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD5EFE5),
    onTertiaryContainer = Color(0xFF002A1D),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF030B17),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF030B17),
    surfaceVariant = Color(0xFFE9EFF5),
    onSurfaceVariant = Color(0xFF192C40),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFF0F4F8),
    surfaceContainerHighest = Color(0xFFE3EAF1),
    outline = Color(0xFF476178),
    outlineVariant = Color(0xFF6B8190),
    error = Color(0xFFA00012),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFE0DE),
    onErrorContainer = Color(0xFF4F0008)
)

@Composable
fun TRISATTheme(
    mode: ThemeMode = ThemeMode.AUTO,
    dynamicColor: Boolean = false, // Set default false to showcase signature TRISAT Earth Intelligence brand palette
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val darkTheme = when (mode) {
        ThemeMode.AUTO -> systemDark
        ThemeMode.DAY, ThemeMode.OUTDOOR -> false
        ThemeMode.DARK, ThemeMode.NIGHT -> true
    }
    val colorScheme = when {
        mode == ThemeMode.NIGHT -> TRISATNightColorScheme
        mode == ThemeMode.OUTDOOR -> TRISATOutdoorColorScheme
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> TRISATDarkColorScheme
        else -> TRISATLightColorScheme
    }
    val trisatColors = when {
        mode == ThemeMode.NIGHT -> NightTrisatColors
        mode == ThemeMode.OUTDOOR -> OutdoorTrisatColors
        darkTheme -> DarkTrisatColors
        else -> DayTrisatColors
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = Color.Transparent.toArgb()
            window.navigationBarColor = Color.Transparent.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
            WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = !darkTheme
        }
    }

    CompositionLocalProvider(LocalTrisatColors provides trisatColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}
