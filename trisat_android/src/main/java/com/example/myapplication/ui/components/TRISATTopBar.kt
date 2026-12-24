package com.example.myapplication.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.myapplication.R
import com.example.myapplication.data.gnss.model.GnssReceiverMode
import com.example.myapplication.data.gnss.osnma.PositionTrustLevel
import com.example.myapplication.ui.theme.ThemeMode
import com.example.myapplication.ui.theme.ThemePreference
import com.example.myapplication.ui.theme.Trisat
import com.example.myapplication.ui.viewmodel.GnssViewModel

/** Floating header: logo, where the position comes from and whether it is authenticated, theme, search, settings. */
@Composable
fun TRISATTopBar(
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onStatus: () -> Unit,
    modifier: Modifier = Modifier,
    gnssViewModel: GnssViewModel = viewModel()
) {
    val location by gnssViewModel.locationState.collectAsState()
    val isSimulated by gnssViewModel.isMockMode.collectAsState()
    val receiverMode by gnssViewModel.receiverMode.collectAsState()
    val liveOsnma by gnssViewModel.liveOsnmaState.collectAsState()
    val replay by gnssViewModel.replayState.collectAsState()
    val (trust, _) = rememberAuthentication(liveOsnma, isSimulated)
    val themeMode by ThemePreference.mode.collectAsState()
    val colors = Trisat.colors
    val scheme = MaterialTheme.colorScheme

    // Green only while the position is authenticated; a plain fix stays neutral
    val fixText = when {
        receiverMode == GnssReceiverMode.SIMULATION_TLE -> "PREDICTED"
        isSimulated -> "SIMULATED"
        location.hasSatelliteFix -> "FIX"
        location.isNetworkLocation -> "NETWORK"
        else -> "NO FIX"
    }
    val prefix = if (liveOsnma.replayClockMillis != null) "REPLAY\n" else ""
    val (text, color, background) = when (trust.level) {
        PositionTrustLevel.AUTHENTICATED -> Triple(prefix + "AUTH FIX", colors.authenticated, colors.authenticatedBg)
        PositionTrustLevel.ALERT -> Triple(prefix + "FAILED", scheme.onErrorContainer, scheme.errorContainer)
        else -> when {
            prefix.isNotEmpty() -> Triple("REPLAY", colors.computed, colors.computedBg)
            isSimulated -> Triple(fixText, colors.computed, colors.computedBg)
            else -> Triple(fixText, scheme.primary, scheme.primaryContainer)
        }
    }

    Column(modifier) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            shape = RoundedCornerShape(18.dp),
            color = scheme.surface.copy(alpha = 0.95f),
            border = BorderStroke(1.dp, scheme.outlineVariant),
            shadowElevation = 4.dp
        ) {
            Row(Modifier.height(52.dp).padding(start = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = painterResource(R.drawable.trisat_app_icon),
                    contentDescription = null,
                    modifier = Modifier.size(34.dp).clip(RoundedCornerShape(9.dp))
                )
                Spacer(Modifier.width(8.dp))
                Text("TRISAT", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, letterSpacing = 1.5.sp, maxLines = 1, softWrap = false)
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    Text(
                        text, color = color, fontWeight = FontWeight.Bold, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 2,
                        textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClickLabel = "Open OSNMA", onClick = onStatus)
                            .background(background)
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
                HeaderButton(
                    when (themeMode) {
                        ThemeMode.AUTO -> Icons.Rounded.BrightnessAuto
                        ThemeMode.DAY -> Icons.Rounded.LightMode
                        ThemeMode.DARK -> Icons.Rounded.DarkMode
                        ThemeMode.NIGHT -> Icons.Rounded.NightsStay
                        ThemeMode.OUTDOOR -> Icons.Rounded.WbSunny
                    },
                    "Theme: ${themeMode.label}. Tap to change"
                ) { ThemePreference.cycle() }
                HeaderButton(Icons.Rounded.Search, "Search functions", onSearch)
                HeaderButton(Icons.Rounded.Settings, "Settings", onSettings)
            }
        }
        ReplayStrip(replay)
    }
}

@Composable
private fun HeaderButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(40.dp)) { Icon(icon, description, Modifier.size(22.dp)) }
}
