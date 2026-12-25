package com.glidewish.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.glidewish.app.access.GlidewishAccessibilityService
import com.glidewish.app.service.VoiceAgentService
import com.glidewish.app.session.SessionBus
import com.glidewish.app.settings.AppSettings
import com.glidewish.app.settings.SecureStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private val GlidewishColors = darkColorScheme(
    primary = Color(0xFF2DD4BF),
    onPrimary = Color(0xFF042F2E),
    secondary = Color(0xFF93C5FD),
    background = Color(0xFF060A12),
    surface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFF1E293B),
    onBackground = Color(0xFFE5E7EB),
    onSurface = Color(0xFFE5E7EB),
    onSurfaceVariant = Color(0xFF94A3B8),
    error = Color(0xFFFCA5A5),
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = GlidewishColors) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    GlidewishScreen()
                }
            }
        }
    }
}

@Composable
private fun GlidewishScreen() {
    val context = LocalContext.current
    val session by SessionBus.state.collectAsStateWithLifecycle()

    var apiKey by remember { mutableStateOf(SecureStore.loadApiKey(context)) }
    var savedKey by remember { mutableStateOf(apiKey) }
    var showKey by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var allowPrivateScreens by remember { mutableStateOf(AppSettings.allowPrivateScreens(context)) }
    var confirmRiskyActions by remember { mutableStateOf(AppSettings.confirmRiskyActions(context)) }
    var showCaptions by remember { mutableStateOf(AppSettings.showCaptions(context)) }
    var speakReplies by remember { mutableStateOf(AppSettings.speakReplies(context)) }

    LaunchedEffect(Unit) {
        while (isActive) {
            refreshTick++
            delay(1200)
        }
    }

    val accessibilityEnabled = remember(refreshTick) {
        GlidewishAccessibilityService.isEnabled(context)
    }
    val micGranted = remember(refreshTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }
    val overlayGranted = remember(refreshTick) {
        Settings.canDrawOverlays(context)
    }
    val notificationsGranted = remember(refreshTick) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) message = "Microphone permission is needed for voice commands."
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) message = "Notifications are optional. The session can still run."
    }

    val captureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            message = null
            VoiceAgentService.start(context, result.resultCode, result.data!!)
        } else {
            message = "Screen sharing permission is required so Glidewish can see the phone."
        }
    }

    fun startSession() {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            message = "Enter your Gemini API key first."
            return
        }
        if (!accessibilityEnabled) {
            message = "Enable \"Glidewish screen control\" in Accessibility settings first."
            return
        }
        if (!micGranted) {
            message = "Allow microphone access, then tap Start again."
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        SecureStore.saveApiKey(context, trimmed)
        savedKey = trimmed
        message = null
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureLauncher.launch(manager.createScreenCaptureIntent())
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF13233F)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    text = "Glidewish",
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "Voice control for your Android phone",
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(20.dp))
        SessionCard(
            running = session.running,
            status = session.status,
            userText = session.userText,
            modelText = session.modelText,
            logs = session.logs,
        )

        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                if (session.running) VoiceAgentService.stop(context) else startSession()
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (session.running) Color(0xFFDC2626) else MaterialTheme.colorScheme.primary,
                contentColor = if (session.running) Color.White else MaterialTheme.colorScheme.onPrimary,
            ),
        ) {
            Icon(
                imageVector = if (session.running) Icons.Default.Stop else Icons.Default.Mic,
                contentDescription = null,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = if (session.running) "Stop session" else "Start voice session",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        message?.let { text ->
            Spacer(Modifier.height(10.dp))
            Text(
                text = text,
                color = MaterialTheme.colorScheme.error,
                fontSize = 14.sp,
            )
        }

        Spacer(Modifier.height(18.dp))
        Text(
            text = "Setup",
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(8.dp))
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Gemini API key") },
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (showKey) "Hide key" else "Show key",
                            )
                        }
                    },
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (savedKey.isNotEmpty()) "Saved encrypted on this phone" else "Stored encrypted with Android Keystore",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        SecureStore.saveApiKey(context, apiKey)
                        savedKey = apiKey.trim()
                        message = if (apiKey.isBlank()) "API key cleared." else "API key saved."
                    }) {
                        Text("Save key")
                    }
                }

                Spacer(Modifier.height(8.dp))
                SetupRow(
                    title = "Screen control",
                    detail = "Accessibility service lets Glidewish tap, swipe and type.",
                    granted = accessibilityEnabled,
                    actionLabel = if (accessibilityEnabled) "Settings" else "Enable",
                    onAction = {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                )
                SetupRow(
                    title = "Microphone",
                    detail = "Needed to hear your voice commands.",
                    granted = micGranted,
                    actionLabel = if (micGranted) "Granted" else "Allow",
                    onAction = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    actionEnabled = !micGranted,
                )
                SetupRow(
                    title = "Floating stop pill",
                    detail = "Quick stop button while using other apps. Also shows captions and risky-action confirmations.",
                    granted = overlayGranted,
                    actionLabel = if (overlayGranted) "Granted" else "Allow",
                    onAction = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    },
                    actionEnabled = !overlayGranted,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    SetupRow(
                        title = "Notifications",
                        detail = "Shows the live session notification with a Stop action.",
                        granted = notificationsGranted,
                        actionLabel = if (notificationsGranted) "Granted" else "Allow",
                        onAction = { notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                        actionEnabled = !notificationsGranted,
                    )
                }
                Text(
                    text = "Screen sharing is requested each time you start a session.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }

        Spacer(Modifier.height(18.dp))
        Text(
            text = "Voice & captions",
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(8.dp))
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                ToggleRow(
                    title = "Show captions",
                    detail = when {
                        !showCaptions -> "Off — no captions are shown while Glidewish replies."
                        !overlayGranted -> "On — needs \"Floating stop pill\" (Display over other apps) permission to show captions over apps."
                        else -> "On - a small solid-black two-line caption with white text appears only while Glidewish replies and hides itself after about 2 seconds. With the keyboard open it sits at the top so it never covers the toolbar above the keyboard."
                    },
                    checked = showCaptions,
                    warning = false,
                    onCheckedChange = {
                        showCaptions = it
                        AppSettings.setShowCaptions(context, it)
                    },
                )
                Spacer(Modifier.height(10.dp))
                ToggleRow(
                    title = "Speak replies",
                    detail = if (speakReplies) {
                        "On - Glidewish speaks real answers, questions and failures. Tiny action confirmations like \"Done.\" or \"Opened Chrome.\" stay caption-only, and it stays quiet between steps."
                    } else {
                        "Off - silent mode. Glidewish works without talking; every reply appears only as a caption if captions are on."
                    },
                    checked = speakReplies,
                    warning = !speakReplies && !showCaptions,
                    onCheckedChange = {
                        speakReplies = it
                        AppSettings.setSpeakReplies(context, it)
                    },
                )
            }
        }

        Spacer(Modifier.height(18.dp))
        Text(
            text = "Privacy & safety",
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(8.dp))
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                ToggleRow(
                    title = "See private screens",
                    detail = if (allowPrivateScreens) {
                        "On — screens with passwords, banking, authenticators, OTP codes and private-browsing pages will be shared with Gemini. Use only when you need it."
                    } else {
                        "Off — password fields, banking, wallet, authenticator and private-browsing screens are hidden from Gemini and taps there are blocked locally."
                    },
                    checked = allowPrivateScreens,
                    warning = allowPrivateScreens,
                    onCheckedChange = {
                        allowPrivateScreens = it
                        AppSettings.setAllowPrivateScreens(context, it)
                    },
                )
                Spacer(Modifier.height(10.dp))
                ToggleRow(
                    title = "Confirm risky actions",
                    detail = if (confirmRiskyActions) {
                        "Taps on Send, Buy, Pay, Delete, Call, Transfer, Uninstall and similar buttons pause for a local Allow once / Cancel overlay."
                    } else {
                        "Off — risky taps run without a local confirmation overlay. The assistant is still instructed to ask you first."
                    },
                    checked = confirmRiskyActions,
                    warning = !confirmRiskyActions,
                    onCheckedChange = {
                        confirmRiskyActions = it
                        AppSettings.setConfirmRiskyActions(context, it)
                    },
                )
                Text(
                    text = "While a session is active, microphone audio and visible screen frames are sent to Google's Gemini API. You can stop at any time from the notification, the floating pill, or this screen.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = "Try saying: \"Open Chrome and search for Skydive\", \"What's on my screen?\", or \"Open the calculator and work out 18 percent of 240\".",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SessionCard(
    running: Boolean,
    status: String,
    userText: String,
    modelText: String,
    logs: List<String>,
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF0B1528)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (running) Color(0xFF34D399) else Color(0xFF475569))
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = if (running) "ON AIR" else "OFFLINE",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (running) Color(0xFF34D399) else Color(0xFF94A3B8),
                    letterSpacing = 1.2.sp,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = status,
                fontSize = 16.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (userText.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text("You", fontSize = 11.sp, color = Color(0xFF93C5FD), fontWeight = FontWeight.Bold)
                Text(
                    text = userText,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (modelText.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text("Glidewish", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                Text(
                    text = modelText,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (logs.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text("Activity", fontSize = 11.sp, color = Color(0xFF94A3B8), fontWeight = FontWeight.Bold)
                logs.takeLast(10).forEach { line ->
                    Text(
                        text = line,
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8),
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    detail: String,
    checked: Boolean,
    warning: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = if (warning) Color(0xFFFBBF24) else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = detail,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, end = 8.dp),
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SetupRow(
    title: String,
    detail: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    actionEnabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (granted) Color(0xFF34D399) else Color(0xFF64748B),
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = detail,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onAction, enabled = actionEnabled) {
            Text(actionLabel)
        }
    }
}
