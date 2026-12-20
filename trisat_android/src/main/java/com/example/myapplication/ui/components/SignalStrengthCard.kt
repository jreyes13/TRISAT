package com.example.myapplication.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.gnss.model.ConstellationType
import com.example.myapplication.data.gnss.model.SatelliteDetail
import com.example.myapplication.ui.screens.SatelliteDetailCard
import com.example.myapplication.ui.theme.StatusAlertRed
import com.example.myapplication.ui.theme.StatusSecureGreen

private const val FULL_SCALE_DB_HZ = 54f
private val BarHeight = 140.dp
private val MAIN_CONSTELLATIONS =
    listOf(ConstellationType.GALILEO, ConstellationType.GPS, ConstellationType.GLONASS, ConstellationType.BEIDOU)

/**
 * One entry per satellite, with its signals from the highest to the lowest frequency. All constellations when
 * [constellation] is null, Galileo first, each one in PRN order.
 */
internal fun signalsBySatellite(satellites: List<SatelliteDetail>, constellation: ConstellationType?): List<List<SatelliteDetail>> =
    satellites.filter { constellation == null || it.constellation == constellation }
        .groupBy { it.formattedSvid }.values
        .map { signals -> signals.sortedByDescending { it.carrierFrequencyMhz } }
        .sortedWith(compareBy({ displayOrder(it.first().constellation) }, { it.first().svid }))

private fun displayOrder(constellation: ConstellationType): Int =
    MAIN_CONSTELLATIONS.indexOf(constellation).takeIf { it >= 0 } ?: (MAIN_CONSTELLATIONS.size + constellation.ordinal)

/** Empty when the receiver does not report the carrier frequency. */
internal fun bandLabel(constellation: ConstellationType, mhz: Double): String {
    val galileo = constellation == ConstellationType.GALILEO
    val beidou = constellation == ConstellationType.BEIDOU
    return when {
        mhz <= 0.0 -> ""
        constellation == ConstellationType.GLONASS -> if (mhz > 1500) "G1" else if (mhz > 1220) "G2" else "G3"
        mhz > 1500 -> if (galileo) "E1" else if (beidou) "B1" else "L1"
        mhz > 1250 -> if (galileo) "E6" else if (beidou) "B3" else "L6"
        mhz > 1220 -> "L2"
        mhz > 1190 -> if (galileo) "E5b" else if (beidou) "B2" else "L2"
        else -> if (galileo) "E5a" else if (beidou) "B2a" else "L5"
    }
}

/** Same thresholds as the bar chart on iPad and Mac. */
private fun cn0Color(cn0: Float): Color = when {
    cn0 >= 35f -> StatusSecureGreen
    cn0 >= 25f -> Color(0xFFFFB300)
    else -> StatusAlertRed
}

/**
 * C/N0 as vertical bars: all the satellites, or only one constellation. Tapping a satellite shows its details.
 * A lock marks the Galileo satellites in [authenticatedSvids]: OSNMA verified their navigation data.
 */
@Composable
fun SignalStrengthCard(
    satellites: List<SatelliteDetail>,
    authenticatedSvids: Set<Int> = emptySet(),
    selected: ConstellationType? = null,
    onSelect: (ConstellationType?) -> Unit = {}
) {
    var openSatellite by rememberSaveable { mutableStateOf<String?>(null) }
    val others = satellites.map { it.constellation }.distinct().filter { it !in MAIN_CONSTELLATIONS }.sorted()
    val bars = signalsBySatellite(satellites, selected)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("Signal Strength C/N0 (dB-Hz)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (listOf<ConstellationType?>(null) + MAIN_CONSTELLATIONS + others).forEach { constellation ->
                    val count = signalsBySatellite(satellites, constellation).size
                    FilterChip(
                        selected = constellation == selected,
                        onClick = {
                            onSelect(constellation)
                            openSatellite = null
                        },
                        label = { Text("${constellation?.displayName ?: "All"} $count") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = constellation?.let { getConstellationColor(it).copy(alpha = 0.35f) }
                                ?: MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onSurface
                        )
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            if (bars.isEmpty()) {
                Text(
                    "No ${selected?.let { "${it.displayName} " }.orEmpty()}satellites received",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            } else {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    bars.forEach { signals ->
                        val name = signals.first().formattedSvid
                        val locked = signals.first().constellation == ConstellationType.GALILEO && signals.first().svid in authenticatedSvids
                        SatelliteBars(signals, locked, open = name == openSatellite) {
                            openSatellite = if (name == openSatellite) null else name
                        }
                    }
                }
                val open = bars.firstOrNull { it.first().formattedSvid == openSatellite }
                if (open == null) {
                    Text(
                        (if (authenticatedSvids.isEmpty()) "" else "Lock: authenticated by OSNMA · ") + "Tap a satellite for its details",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                } else {
                    open.forEach { SatelliteDetailCard(satellite = it) }
                }
            }
        }
    }
}

@Composable
private fun SatelliteBars(signals: List<SatelliteDetail>, locked: Boolean, open: Boolean, onClick: () -> Unit) {
    val first = signals.first()
    val color = getConstellationColor(first.constellation)
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (open) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            signals.forEachIndexed { index, signal ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "%.0f".format(signal.cn0DbHz), style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold
                    )
                    Box(
                        Modifier
                            .width(if (signals.size > 1) 16.dp else 24.dp)
                            .height(BarHeight)
                            .clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .fillMaxHeight((signal.cn0DbHz / FULL_SCALE_DB_HZ).coerceIn(0f, 1f))
                                .background(cn0Color(signal.cn0DbHz), RoundedCornerShape(4.dp))
                        )
                        if (locked && index == 0) {
                            Icon(
                                Icons.Rounded.Lock, contentDescription = "Authenticated by OSNMA", tint = Color.Black,
                                modifier = Modifier.padding(bottom = 3.dp).size(14.dp)
                            )
                        }
                    }
                    Text(
                        bandLabel(signal.constellation, signal.carrierFrequencyMhz),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Text(
            first.formattedSvid, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
            modifier = Modifier
                .background(color.copy(alpha = 0.3f), RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp)
        )
    }
}
