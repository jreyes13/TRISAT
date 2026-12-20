package com.example.myapplication.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SatelliteAlt
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.ui.graphics.vector.ImageVector

sealed class Screen(
    val route: String,
    val title: String,
    val icon: ImageVector,
    val subtitle: String
) {
    data object Dashboard : Screen(
        route = "dashboard",
        title = "Cockpit",
        icon = Icons.Rounded.Speed,
        subtitle = "Position, speed and map"
    )

    data object SignalMonitor : Screen(
        route = "signal_monitor",
        title = "Signal",
        icon = Icons.Rounded.SatelliteAlt,
        subtitle = "Satellites, C/N0 and OSNMA"
    )

    data object ThreatAnalysis : Screen(
        route = "threat_analysis",
        title = "Threats",
        icon = Icons.Rounded.Shield,
        subtitle = "Spoofing & Jamming"
    )

    data object Settings : Screen(
        route = "settings",
        title = "Settings",
        icon = Icons.Rounded.Settings,
        subtitle = "Receivers, keys, logs and appearance"
    )

    companion object {
        val items get() = listOf(Dashboard, SignalMonitor, ThreatAnalysis, Settings)
    }
}
