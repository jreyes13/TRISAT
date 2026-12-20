package com.example.myapplication.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.example.myapplication.data.gnss.model.ConstellationType
import com.example.myapplication.data.gnss.model.GnssReceiverMode
import com.example.myapplication.data.gnss.model.LocationData
import com.example.myapplication.data.gnss.model.SatelliteDetail
import com.example.myapplication.data.gnss.osnma.LiveOsnmaUiState
import com.example.myapplication.data.gnss.osnma.PositionTrust
import java.util.Locale

/**
 * The position for the constellation chosen above the satellite bars.
 *
 * Galileo: TRISAT's own position from OSNMA-authenticated navigation data (the only one that can be green).
 * Any other choice: the receiver's own position. The receiver (phone chip or external module) mixes every
 * constellation it tracks and nothing in it is authenticated; TRISAT does not compute a GPS, GLONASS or
 * BeiDou position of its own yet, so the card says which satellites of the chosen constellation the
 * receiver used instead of pretending to filter it.
 */
@Composable
fun FilteredPositionCard(
    selected: ConstellationType?,
    satellites: List<SatelliteDetail>,
    location: LocationData,
    liveOsnma: LiveOsnmaUiState,
    positionTrust: PositionTrust,
    receiverMode: GnssReceiverMode,
    isWifiBridge: Boolean
) {
    if (selected == ConstellationType.GALILEO) {
        AuthenticatedPositionCard(state = liveOsnma, receiverMode = receiverMode, isWifiBridge = isWifiBridge)
        return
    }
    val sats = satellites.distinctBy { it.constellation to it.svid }
    val name = selected?.displayName ?: "All constellations"
    val badge = when {
        !location.hasFix -> "NO RECEIVER FIX" to StatusLevel.INFO
        location.isNetworkLocation -> "NETWORK LOCATION · NOT SATELLITES" to StatusLevel.WARNING
        location.isMock -> "SIMULATED" to StatusLevel.WARNING
        else -> "RECEIVER POSITION · NOT AUTHENTICATED" to StatusLevel.INFO
    }
    OsnmaCard("Position · $name", Icons.Rounded.MyLocation, badge) {
        if (location.hasFix) {
            Text(
                String.format(
                    Locale.US, "%.7f°, %.7f°\nalt %.1f m · ±%.1f m horizontal",
                    location.latitude, location.longitude, location.altitude, location.accuracy
                ),
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold
            )
        }
        val used = sats.filter { it.usedInFix }
        val byConstellation = used.groupBy { it.constellation }.entries
            .sortedByDescending { it.value.size }
            .joinToString(" · ") { "${it.key.displayName} ${it.value.size}" }
        if (selected == null) {
            Note("Satellites in the receiver's fix: ${if (byConstellation.isEmpty()) "none reported" else byConstellation}")
            Note("Galileo OSNMA: ${positionTrust.title.lowercase(Locale.US)}. Choose Galileo above to see the authenticated position.")
        } else {
            val tracked = sats.count { it.constellation == selected }
            val inFix = used.count { it.constellation == selected }
            Note("${selected.displayName} satellites in the receiver's fix: $inFix of $tracked tracked")
            if (byConstellation.isNotEmpty()) Note("The receiver mixes them with: $byConstellation")
            Note(
                "TRISAT does not compute a ${selected.displayName}-only position yet: this is the receiver's own " +
                    "position. Only Galileo can be authenticated (OSNMA)."
            )
        }
        Note("Source: ${if (location.provider == "unknown") "receiver" else location.provider} · never authenticated")
    }
}
