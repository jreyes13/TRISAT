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
    primary = DeepBluePrimaryDark,
    onPrimary = Color.White,
    primaryContainer = DeepBlueContainer,
    onPrimaryContainer = OnDeepBlueContainer,
    secondary = TealSecondaryLight,
    onSecondary = Color.Black,
    secondaryContainer = TealContainer,
    onSecondaryContainer = OnTealContainer,
    tertiary = EmeraldAccent,
    onTertiary = Color.Black,
    tertiaryContainer = EmeraldContainer,
    onTertiaryContainer = OnEmeraldContainer,
    background = DarkBackground,
    onBackground = DarkOnBackground,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceContainer = DarkSurfaceContainer,
    surfaceContainerHigh = DarkSurfaceContainerHigh,
    outline = DarkOutline,
    error = StatusAlertRed,
    onError = Color.White
)

private val TRISATLightColorScheme = lightColorScheme(
    primary = DeepBluePrimary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E4FF),
    onPrimaryContainer = Color(0xFF001B3E),
    secondary = TealSecondary,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFB2EBF2),
    onSecondaryContainer = Color(0xFF002022),
    tertiary = EmeraldAccentDark,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFC8E6C9),
    onTertiaryContainer = Color(0xFF0A210C),
    background = LightBackground,
    onBackground = LightOnBackground,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceContainer = LightSurfaceContainer,
    surfaceContainerHigh = LightSurfaceContainerHigh,
    outline = LightOutline,
    error = StatusAlertRed,
    onError = Color.White
)

/** Red on black: keeps night vision in a cockpit or outdoors at night. */
private val TRISATNightColorScheme = darkColorScheme(
    primary = Color(0xFFE0533F),
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF2A0C0C),
    onPrimaryContainer = Color(0xFFFF7A66),
    secondary = Color(0xFFD9708A),
    onSecondary = Color.Black,
    secondaryContainer = Color(0xFF1E0A10),
    onSecondaryContainer = Color(0xFFFF7A66),
    tertiary = Color(0xFF8FB05A),
    onTertiary = Color.Black,
    tertiaryContainer = Color(0xFF141A0A),
    onTertiaryContainer = Color(0xFFB8CF8A),
    background = Color.Black,
    onBackground = Color(0xFFFF7A66),
    surface = Color(0xFF050101),
    onSurface = Color(0xFFFF7A66),
    surfaceVariant = Color(0xFF140505),
    onSurfaceVariant = Color(0xFFB5524A),
    surfaceContainer = Color(0xFF0A0303),
    surfaceContainerHigh = Color(0xFF140505),
    surfaceContainerHighest = Color(0xFF1C0707),
    surfaceContainerLow = Color(0xFF070202),
    outline = Color(0xFF3A1210),
    outlineVariant = Color(0xFF2A0C0C),
    error = Color(0xFFFF4A3D),
    onError = Color.Black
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
        ThemeMode.DAY -> false
        ThemeMode.DARK, ThemeMode.NIGHT -> true
    }
    val colorScheme = when {
        mode == ThemeMode.NIGHT -> TRISATNightColorScheme
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> TRISATDarkColorScheme
        else -> TRISATLightColorScheme
    }
    val trisatColors = when {
        mode == ThemeMode.NIGHT -> NightTrisatColors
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
