package com.example.myapplication.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector

sealed class Screen(val route: String, val title: String, val icon: ImageVector) {
    data object Home : Screen("home", "Home", Icons.Rounded.Home)
    data object Navigate : Screen("navigate", "Navigate", Icons.Rounded.NearMe)
    data object Signal : Screen("signal", "Signal", Icons.Rounded.SignalCellularAlt)
    data object Security : Screen("security", "Security", Icons.Rounded.VerifiedUser)
    data object Log : Screen("log", "Log", Icons.AutoMirrored.Rounded.Article)

    /** Opened from the header, not from the bar. */
    data object Settings : Screen("settings", "Settings", Icons.Rounded.Settings)

    companion object {
        val items get() = listOf(Home, Navigate, Signal, Security, Log)
        fun of(route: String): Screen = (items + Settings).firstOrNull { it.route == route } ?: Home
    }
}

enum class SettingsSection(val title: String, val summary: String) {
    APPEARANCE("Appearance and units", "Theme, speed and altitude"),
    SOURCE("Position source", "Phone, USB or Wi-Fi receiver, orbital simulation"),
    KEYS("Galileo OSNMA keys", "EUSPA public key and Merkle tree"),
    RF("RF interference monitor", "RTL-SDR over rtl_tcp"),
    MEASUREMENTS("Measurements and Bluetooth", "Raw data and the BLE bridge"),
    TESTING("Detection and testing", "Sensitivity and simulated data"),
    ABOUT("About TRISAT", "Version and privacy policy")
}

/** Where the user is: the screen, the open tab of each screen and the open Settings section. */
class AppNavigator(route: String = Screen.Home.route, tabs: List<Int> = listOf(0, 0, 0, 0), section: String? = null) {
    var route by mutableStateOf(route)
        private set
    var navigateTab by mutableIntStateOf(tabs[0])
    var signalTab by mutableIntStateOf(tabs[1])
    var securityTab by mutableIntStateOf(tabs[2])
    var logTab by mutableIntStateOf(tabs[3])
    var section by mutableStateOf(section?.let { runCatching { SettingsSection.valueOf(it) }.getOrNull() })

    val screen: Screen get() = Screen.of(route)

    fun open(screen: Screen, tab: Int? = null) {
        if (tab != null) when (screen) {
            Screen.Navigate -> navigateTab = tab
            Screen.Signal -> signalTab = tab
            Screen.Security -> securityTab = tab
            Screen.Log -> logTab = tab
            else -> Unit
        }
        route = screen.route
    }

    fun openSettings(section: SettingsSection? = null) {
        this.section = section
        open(Screen.Settings)
    }

    /** False on Home, where Back leaves the app. */
    fun back(): Boolean {
        if (route == Screen.Settings.route && section != null) section = null
        else if (route != Screen.Home.route) open(Screen.Home)
        else return false
        return true
    }

    companion object {
        val Saver = listSaver<AppNavigator, Any>(
            save = { listOf(it.route, it.navigateTab, it.signalTab, it.securityTab, it.logTab, it.section?.name ?: "") },
            restore = { v -> AppNavigator(v[0] as String, v.subList(1, 5).map { it as Int }, (v[5] as String).ifEmpty { null }) }
        )
    }
}

@Composable
fun rememberAppNavigator(): AppNavigator = rememberSaveable(saver = AppNavigator.Saver) { AppNavigator() }
