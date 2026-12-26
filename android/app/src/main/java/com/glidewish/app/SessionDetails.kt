package com.glidewish.app

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.glidewish.app.session.SessionHistory
import com.glidewish.app.session.SessionUiState

private enum class Panel(val title: String, val icon: ImageVector) {
    CHAT("Chat", Icons.AutoMirrored.Outlined.Chat),
    ACTIVITY("Activity", Icons.Outlined.Timeline),
    HISTORY("History", Icons.Outlined.History)
}

@Composable
internal fun SessionDetails(session: SessionUiState) {
    var open by remember { mutableStateOf<Panel?>(null) }
    LaunchedEffect(session.running) { if (session.running) open = null }
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(18.dp), color = colors.surface) {
        Column {
            Row(Modifier.fillMaxWidth().padding(4.dp)) {
                Panel.entries.forEach { panel ->
                    val selected = open == panel
                    val ink = if (selected) colors.primary else colors.onSurfaceVariant
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                            .background(if (selected) colors.primary.copy(alpha = 0.12f) else Color.Transparent)
                            .semantics { stateDescription = if (selected) "Expanded" else "Collapsed" }
                            .clickable(role = Role.Button, onClickLabel = if (selected) "Collapse" else "Expand") {
                                open = if (selected) null else panel
                            }.padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(panel.icon, null, tint = ink, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.height(3.dp))
                        Text(panel.title, color = ink, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            AnimatedVisibility(visible = open != null) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
                    HorizontalDivider(color = colors.onSurface.copy(alpha = 0.1f))
                    key(open) {
                        Column(
                            Modifier.fillMaxWidth().heightIn(max = 260.dp)
                                .verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            when (open) {
                                Panel.CHAT -> {
                                    if (session.userText.isBlank() && session.modelText.isBlank())
                                        Hint("Your conversation will appear here during a session.")
                                    if (session.userText.isNotBlank()) {
                                        Bubble("You", session.userText, true)
                                    }
                                    if (session.modelText.isNotBlank()) {
                                        Bubble("Glidewish", session.modelText, false)
                                    }
                                }
                                Panel.ACTIVITY -> {
                                    if (session.logs.isEmpty()) Hint("No activity yet.")
                                    session.logs.asReversed().forEach { Hint(it) }
                                }
                                Panel.HISTORY -> History(session.running)
                                null -> Unit
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ColumnScope.Bubble(author: String, text: String, mine: Boolean) {
    val accent = if (mine) Color(0xFF93C5FD) else MaterialTheme.colorScheme.primary
    Column(
        Modifier.align(if (mine) Alignment.End else Alignment.Start).fillMaxWidth(0.92f)
            .background(accent.copy(alpha = 0.09f), RoundedCornerShape(14.dp)).padding(12.dp)
    ) {
        Text(author, color = accent, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(4.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun History(running: Boolean) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(SessionHistory.enabled(context)) }
    var times by remember(running) { mutableStateOf(SessionHistory.recent(context)) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Keep session history", Modifier.weight(1f), fontWeight = FontWeight.Medium)
        Switch(checked = enabled, onCheckedChange = {
            SessionHistory.enable(context, it)
            enabled = it
            if (!it) times = emptyList()
        })
    }
    Hint("Save the start time and duration of your last 10 sessions on this device. No chats or recordings. Turning this off clears history.")
    if (enabled) {
        if (times.isEmpty()) Hint("New sessions appear here after they end.")
        times.forEach { time ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(DateUtils.formatDateTime(context, time.started,
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH),
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Text(DateUtils.formatElapsedTime(time.seconds), color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelMedium)
            }
        }
        if (times.isNotEmpty()) TextButton(onClick = {
            SessionHistory.clear(context)
            times = emptyList()
        }) { Text("Clear history") }
    }
}
