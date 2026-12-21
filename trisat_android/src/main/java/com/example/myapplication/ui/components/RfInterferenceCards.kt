package com.example.myapplication.ui.components

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.rf.RfLevel
import com.example.myapplication.data.rf.RfMonitorState
import java.util.Locale

/** Fixed level colours, the same in every theme (as on iPad). */
fun RfLevel.color(): Color = when (this) {
    RfLevel.OFF -> Color(0xFF9E9E9E)
    RfLevel.LEARNING -> Color(0xFF2196F3)
    RfLevel.CLEAN -> Color(0xFF00C853)
    RfLevel.ELEVATED -> Color(0xFFF97316)
    RfLevel.INTERFERENCE -> Color(0xFFDC2626)
}

@Composable
private fun LevelBadge(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(6.dp), color = color.copy(alpha = 0.15f)) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = color,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

/**
 * Settings card for the RTL-SDR interference monitor. Shown in every receiver mode: the RTL-SDR can be
 * plugged in alone (the phone's own GNSS chip gives the position) or next to a u-blox through a hub.
 */
@Composable
fun RfInterferenceSettingsCard(
    state: RfMonitorState,
    onHost: (String) -> Unit,
    onPort: (Int) -> Unit,
    onGainTenthsDb: (Int) -> Unit,
    onBiasTee: (Boolean) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onRelearn: () -> Unit
) {
    var portText by remember { mutableStateOf(state.settings.port.toString()) }
    var gainText by remember { mutableStateOf(String.format(Locale.US, "%.1f", state.settings.gainTenthsDb / 10.0)) }
    var driverMessage by remember { mutableStateOf<String?>(null) }

    fun applyFields() {
        portText.trim().toIntOrNull()?.takeIf { it in 1..65535 }?.let(onPort)
        gainText.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.0..60.0 }?.let {
            onGainTenthsDb(Math.round(it * 10).toInt())
        }
    }

    // The "SDR driver" app (rtl_tcp_andro) asks for USB permission and starts its rtl_tcp server.
    val driverLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            driverMessage = null
            onConnect()
        } else {
            driverMessage = "The SDR driver did not start the rtl_tcp server. Check that the RTL-SDR is plugged in " +
                "and that USB access was allowed."
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "RTL-SDR Interference Monitor",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                LevelBadge(if (state.isConnected) "STREAMING" else "OFF", if (state.isConnected) RfLevel.CLEAN.color() else RfLevel.OFF.color())
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Watches the Galileo E1 / GPS L1 band (1575.42 MHz) for jamming. Works in any mode, with the " +
                    "RTL-SDR alone or next to a u-blox through a powered USB-C hub. It never authenticates anything " +
                    "and never feeds the position.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.settings.host,
                    onValueChange = { onHost(it.trim()) },
                    label = { Text("Host") },
                    singleLine = true,
                    enabled = !state.isConnected,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it },
                    label = { Text("Port") },
                    singleLine = true,
                    enabled = !state.isConnected,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.width(88.dp)
                )
                OutlinedTextField(
                    value = gainText,
                    onValueChange = { gainText = it },
                    label = { Text("Gain dB") },
                    singleLine = true,
                    enabled = !state.isConnected,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.width(88.dp)
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Bias tee (powers an active antenna; leave off if the antenna is powered by the u-blox " +
                        "through a splitter). The SDR driver app may ignore it.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                Switch(checked = state.settings.biasTee, onCheckedChange = onBiasTee, enabled = !state.isConnected)
            }
            Spacer(Modifier.height(8.dp))
            if (state.isConnected) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDisconnect, modifier = Modifier.weight(1f)) { Text("Disconnect") }
                    OutlinedButton(onClick = onRelearn, modifier = Modifier.weight(1f)) { Text("Re-learn baseline") }
                }
            } else {
                val launchDriver: () -> Unit = {
                    applyFields()
                    val uri = Uri.parse("iqsrc://-a 127.0.0.1 -p ${portText.trim().toIntOrNull() ?: 1234} -s ${state.settings.sampleRate}")
                    try {
                        driverLauncher.launch(Intent(Intent.ACTION_VIEW, uri))
                    } catch (e: ActivityNotFoundException) {
                        driverMessage = "The \"SDR driver\" app (rtl_tcp_andro) is not installed. Install it from " +
                            "Google Play, or run rtl_tcp on another machine and connect to its address."
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = launchDriver, modifier = Modifier.weight(1f)) { Text("Start USB RTL-SDR") }
                    OutlinedButton(onClick = { applyFields(); onConnect() }, modifier = Modifier.weight(1f)) {
                        Text("Connect to rtl_tcp")
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = (driverMessage ?: state.statusText) + if (state.tunerName.isEmpty()) "" else " · Tuner: ${state.tunerName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "\"Start USB RTL-SDR\" opens the free SDR driver app, which asks for USB access and serves " +
                    "rtl_tcp on 127.0.0.1. \"Connect to rtl_tcp\" uses the host above (e.g. a PC running rtl_tcp -a 0.0.0.0).",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

/** Threats card: level, averaged spectrum and the measured values. */
@Composable
fun RfInterferenceCard(state: RfMonitorState, modifier: Modifier = Modifier) {
    val color = state.level.color()
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "RF Interference (RTL-SDR · 1575.42 MHz)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                LevelBadge(state.level.label, color)
            }
            Spacer(Modifier.height(8.dp))
            if (state.isConnected) {
                SpectrumPlot(
                    values = state.spectrumDb,
                    color = color,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                )
                Spacer(Modifier.height(6.dp))
                Text(state.levelDetail, style = MaterialTheme.typography.bodySmall)
                if (state.samplesPerSecond > 0) {
                    Text(
                        text = String.format(Locale.US, "%.2f MS/s received", state.samplesPerSecond / 1e6) +
                            if (state.tunerName.isEmpty()) "" else " · ${state.tunerName}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = "Relative, uncalibrated dB against the baseline learned at connection. The RTL-SDR only " +
                        "watches the RF band: it never authenticates anything, and the position comes from the GNSS receiver.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            } else {
                Text(
                    text = state.statusText + " Connect it in Settings › RTL-SDR Interference Monitor.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Polyline of the averaged spectrum, scaled to its own min/max. */
@Composable
private fun SpectrumPlot(values: FloatArray, color: Color, modifier: Modifier) {
    Canvas(modifier = modifier) {
        if (values.size < 2) return@Canvas
        val lo = values.min()
        val span = (values.max() - lo).coerceAtLeast(1f)
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = size.width * i / (values.size - 1)
            val y = size.height - size.height * ((v - lo) / span) * 0.9f - size.height * 0.05f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(width = 1.5.dp.toPx()))
        // Centre frequency marker
        drawLine(color.copy(alpha = 0.3f), Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), 1f)
    }
}
