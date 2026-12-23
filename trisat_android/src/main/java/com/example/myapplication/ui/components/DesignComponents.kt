package com.example.myapplication.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.myapplication.navigation.AppNavigator
import com.example.myapplication.navigation.Screen
import com.example.myapplication.navigation.SettingsSection

@Composable
fun ScreenTitle(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).semantics { heading() })
        if (action != null) TextButton(onClick = onAction) { Text(action, fontWeight = FontWeight.Bold) }
    }
}

@Composable
fun DesignTabs(labels: List<String>, current: Int, onSelect: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(scheme.surfaceContainerHigh, RoundedCornerShape(16.dp)).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        labels.forEachIndexed { i, label ->
            val on = i == current
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(if (on) scheme.primaryContainer else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(i) }
                    .semantics { selected = on },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label, fontSize = 13.sp, maxLines = 1, textAlign = TextAlign.Center,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    color = if (on) scheme.primary else scheme.onSurfaceVariant
                )
            }
        }
    }
}

/** The main card of a screen. */
@Composable
fun HeroCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = scheme.surfaceContainer, border = BorderStroke(1.dp, scheme.outlineVariant)) {
        Column(
            Modifier.background(Brush.linearGradient(listOf(scheme.surfaceContainer, scheme.surfaceContainerHigh))).padding(18.dp),
            content = content
        )
    }
}

@Composable
fun Kicker(text: String, color: Color = MaterialTheme.colorScheme.primary) {
    Text(text.uppercase(), color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
}

@Composable
fun IconTile(icon: ImageVector, tint: Color = MaterialTheme.colorScheme.primary, background: Color = MaterialTheme.colorScheme.primaryContainer) {
    Box(Modifier.size(40.dp).background(background, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(22.dp), tint = tint)
    }
}

/** A row that opens something else. */
@Composable
fun EntryRow(icon: ImageVector, title: String, summary: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconTile(icon)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(summary, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A line with its result, and the explanation when it is tapped. */
@Composable
fun ExpandRow(
    title: String,
    value: String? = null,
    dot: Color? = null,
    hollowDot: Boolean = false,
    initiallyOpen: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    var open by rememberSaveable(title) { mutableStateOf(initiallyOpen) }
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(onClickLabel = if (open) "Hide details" else "Show details") { open = !open },
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (dot != null) {
                Box(
                    if (hollowDot) Modifier.size(9.dp).background(dot, CircleShape).padding(1.5.dp).background(scheme.background, CircleShape)
                    else Modifier.size(9.dp).background(dot, CircleShape)
                )
                Spacer(Modifier.width(12.dp))
            }
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
            if (value != null) {
                Text(
                    value, fontSize = 13.sp, color = if (dot != null && !hollowDot) dot else scheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1.1f)
                )
            }
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
        HorizontalDivider(color = scheme.outlineVariant)
    }
}

private class AppFunction(val title: String, val summary: String, val icon: ImageVector, val open: AppNavigator.() -> Unit)

private val FUNCTIONS = listOf(
    AppFunction("Map and position", "Home", Screen.Home.icon) { open(Screen.Home) },
    AppFunction("Compass, tilt and speed", "Navigate", Screen.Navigate.icon) { open(Screen.Navigate, 0) },
    AppFunction("Go to a point of interest", "Navigate · Routes and points", Screen.Navigate.icon) { open(Screen.Navigate, 1) },
    AppFunction("Record a GPX route", "Navigate · Routes and points", Screen.Navigate.icon) { open(Screen.Navigate, 1) },
    AppFunction("Position history and accuracy", "Navigate · History", Screen.Navigate.icon) { open(Screen.Navigate, 2) },
    AppFunction("Satellites, C/N0 and sky view", "Signal · Satellites", Screen.Signal.icon) { open(Screen.Signal, 0) },
    AppFunction("Frequency bands, clock and AGC gain", "Signal · Bands", Screen.Signal.icon) { open(Screen.Signal, 1) },
    AppFunction("Galileo I/NAV pages", "Signal · I/NAV", Screen.Signal.icon) { open(Screen.Signal, 2) },
    AppFunction("Spoofing, jamming, clock and geometry (DOP)", "Security · Summary", Screen.Security.icon) { open(Screen.Security, 0) },
    AppFunction("OSNMA authentication and authenticated position", "Security · OSNMA", Screen.Security.icon) { open(Screen.Security, 1) },
    AppFunction("Check log and OSNMA events", "Security · Events", Screen.Security.icon) { open(Screen.Security, 2) },
    AppFunction("Save a session log", "Log · Session", Screen.Log.icon) { open(Screen.Log, 0) },
    AppFunction("Replay a session log", "Log · Replay", Screen.Log.icon) { open(Screen.Log, 1) }
) + SettingsSection.entries.map { s -> AppFunction(s.title, "Settings · ${s.summary}", Screen.Settings.icon) { openSettings(s) } }

@Composable
fun FunctionSearchDialog(navigator: AppNavigator, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val words = query.trim().lowercase().split(' ').filter { it.isNotEmpty() }
    val matches = FUNCTIONS.filter { f -> words.all { w -> "${f.title} ${f.summary}".lowercase().contains(w) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Search functions") },
        text = {
            Column {
                OutlinedTextField(
                    query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    leadingIcon = { Icon(Icons.Rounded.Search, null) }, placeholder = { Text("GPX, clock, theme…") }
                )
                LazyColumn(Modifier.heightIn(max = 380.dp).padding(top = 8.dp)) {
                    if (matches.isEmpty()) item { Text("Nothing found.", Modifier.padding(vertical = 16.dp)) }
                    items(matches) { f ->
                        EntryRow(f.icon, f.title, f.summary) {
                            onDismiss()
                            f.open(navigator)
                        }
                    }
                }
            }
        }
    )
}
