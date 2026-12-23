package com.example.myapplication.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.window.core.layout.WindowWidthSizeClass
import com.example.myapplication.ui.components.FunctionSearchDialog
import com.example.myapplication.ui.components.TRISATTopBar
import com.example.myapplication.ui.screens.HomeScreen
import com.example.myapplication.ui.screens.LogScreen
import com.example.myapplication.ui.screens.NavigateScreen
import com.example.myapplication.ui.screens.SettingsScreen
import com.example.myapplication.ui.screens.SignalMonitorScreen
import com.example.myapplication.ui.screens.ThreatAnalysisScreen

@Suppress("DEPRECATION")
@Composable
fun TRISATMainApp() {
    val navigator = rememberAppNavigator()
    var searching by remember { mutableStateOf(false) }
    BackHandler(enabled = navigator.screen != Screen.Home) { navigator.back() }
    if (searching) FunctionSearchDialog(navigator) { searching = false }

    val wide = currentWindowAdaptiveInfo().windowSizeClass.windowWidthSizeClass != WindowWidthSizeClass.COMPACT
    if (wide) {
        Row(Modifier.fillMaxSize()) {
            NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                Spacer(Modifier.weight(1f))
                Screen.items.forEach { screen ->
                    NavigationRailItem(
                        selected = navigator.screen == screen,
                        onClick = { navigator.open(screen) },
                        icon = { Icon(screen.icon, contentDescription = null) },
                        label = { Text(screen.title) },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer
                        )
                    )
                }
                Spacer(Modifier.weight(1f))
            }
            ScreenArea(navigator, Modifier.weight(1f)) { searching = true }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            ScreenArea(navigator, Modifier.weight(1f)) { searching = true }
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                Screen.items.forEach { screen ->
                    val selected = navigator.screen == screen
                    NavigationBarItem(
                        selected = selected,
                        onClick = { navigator.open(screen) },
                        icon = { Icon(screen.icon, contentDescription = null) },
                        label = {
                            Text(screen.title, fontSize = 11.sp, maxLines = 1, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer
                        )
                    )
                }
            }
        }
    }
}

/** On Home the header floats over the map; on the other screens it sits above the content. */
@Composable
private fun ScreenArea(navigator: AppNavigator, modifier: Modifier, onSearch: () -> Unit) {
    AnimatedContent(
        targetState = navigator.screen,
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        modifier = modifier,
        label = "screen_transition"
    ) { screen ->
        val header: @Composable () -> Unit = {
            TRISATTopBar(
                onSearch = onSearch,
                onSettings = { navigator.openSettings() },
                onStatus = { navigator.open(Screen.Security, 1) },
                modifier = Modifier.statusBarsPadding()
            )
        }
        if (screen == Screen.Home) {
            Box(Modifier.fillMaxSize()) {
                HomeScreen(navigator)
                Box(Modifier.align(Alignment.TopCenter)) { header() }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                header()
                Box(Modifier.weight(1f)) {
                    when (screen) {
                        Screen.Navigate -> NavigateScreen(navigator)
                        Screen.Signal -> SignalMonitorScreen(navigator)
                        Screen.Security -> ThreatAnalysisScreen(navigator)
                        Screen.Log -> LogScreen(navigator)
                        else -> SettingsScreen(navigator)
                    }
                }
            }
        }
    }
}
