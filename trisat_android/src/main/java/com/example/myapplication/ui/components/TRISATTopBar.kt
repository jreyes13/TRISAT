package com.example.myapplication.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import com.example.myapplication.ui.theme.ThemeMode
import com.example.myapplication.ui.theme.ThemePreference
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.myapplication.R
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.myapplication.data.gnss.osnma.PositionTrustLevel
import com.example.myapplication.navigation.Screen
import com.example.myapplication.ui.viewmodel.GnssViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TRISATTopBar(
    currentScreen: Screen,
    modifier: Modifier = Modifier,
    gnssViewModel: GnssViewModel = viewModel()
) {
    val location by gnssViewModel.locationState.collectAsState()
    val isSimulated by gnssViewModel.isMockMode.collectAsState()
    val liveOsnma by gnssViewModel.liveOsnmaState.collectAsState()
    val replay by gnssViewModel.replayState.collectAsState()
    val (trust, _) = rememberAuthentication(liveOsnma, isSimulated)
    val themeMode by ThemePreference.mode.collectAsState()
    Column(modifier = modifier) {
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            titleContentColor = MaterialTheme.colorScheme.onBackground
        ),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                // Tapping the logo cycles the theme: Auto → Day → Dark → Night
                Image(
                    painter = painterResource(id = R.drawable.trisat_app_icon),
                    contentDescription = "TRISAT logo: change theme, now ${themeMode.label}",
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { ThemePreference.cycle() }
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "TRISAT",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.primary,
                            letterSpacing = 1.sp
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "• ${currentScreen.title}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Text(
                        text = currentScreen.subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                val fixText = when {
                    isSimulated -> "SIMULATED"
                    location.hasSatelliteFix -> "FIX"
                    location.isNetworkLocation -> "NETWORK"
                    else -> "NO FIX"
                }
                // Green only while the position is authenticated; a plain FIX stays neutral
                val isReplay = liveOsnma.replayClockMillis != null
                val (badgeText, badgeLevel) = when (trust.level) {
                    PositionTrustLevel.AUTHENTICATED -> (if (isReplay) "REPLAY · AUTH FIX" else "AUTH FIX") to StatusLevel.SECURE
                    PositionTrustLevel.ALERT -> (if (isReplay) "REPLAY · OSNMA FAILED" else "OSNMA FAILED") to StatusLevel.ALERT
                    PositionTrustLevel.CAUTION, PositionTrustLevel.NOT_AUTHENTICATED ->
                        (if (isReplay) "REPLAY" else fixText) to StatusLevel.INFO
                }
                StatusBadge(
                    text = badgeText,
                    level = badgeLevel,
                    icon = if (trust.level == PositionTrustLevel.AUTHENTICATED) Icons.Rounded.VerifiedUser else null,
                    modifier = Modifier.padding(end = 2.dp)
                )
                IconButton(onClick = { ThemePreference.cycle() }) {
                    Icon(
                        when (themeMode) {
                            ThemeMode.AUTO -> Icons.Rounded.BrightnessAuto
                            ThemeMode.DAY -> Icons.Rounded.LightMode
                            ThemeMode.DARK -> Icons.Rounded.DarkMode
                            ThemeMode.NIGHT -> Icons.Rounded.NightsStay
                        },
                        contentDescription = "Theme: ${themeMode.label}. Tap to change"
                    )
                }
            }
        }
    )
    ReplayStrip(replay)
    val recording by gnssViewModel.recording.collectAsState()
    if (recording.error != null) {
        Text(
            "Live session log stopped · See Settings → Session Logs",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer)
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
    }
}
