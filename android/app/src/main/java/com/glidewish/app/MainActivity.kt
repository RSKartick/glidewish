package com.glidewish.app

import com.glidewish.app.overlay.CaptionOverlay
import androidx.core.net.toUri
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.media.projection.MediaProjectionConfig
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.background
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.glidewish.app.overlay.HudOverlay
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
import androidx.compose.ui.text.input.KeyboardType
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
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            MaterialTheme(colorScheme = GlidewishColors) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    GlidewishScreen { moveTaskToBack(true) }
                }
            }
        }
    }
}

@Composable
private fun GlidewishScreen(background: () -> Unit) {
    val context = LocalContext.current
    val session by SessionBus.state.collectAsStateWithLifecycle()
    LaunchedEffect(session.backgroundPending) {
        if (session.backgroundPending && SessionBus.consumeBackgroundRequest()) background()
    }

    var preview by remember { mutableStateOf<HudOverlay?>(null) }
    DisposableEffect(preview) {
        val controls = preview
        val demo = controls?.let { CaptionOverlay(context, preview = true) { it.bounds() } }
        demo?.show("Drag the square to move it. Hold for Mic and Aa.")
        onDispose { demo?.release() }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                preview?.hide()
                preview = null
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); preview?.hide() }
    }

    var apiKey by remember { mutableStateOf(SecureStore.loadApiKey(context)) }
    var savedKey by remember { mutableStateOf(apiKey) }
    var setupOpen by remember { mutableStateOf<Boolean?>(null) }
    var showKey by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var allowPrivateBrowsing by remember { mutableStateOf(AppSettings.allowPrivateBrowsing(context)) }
    var showPointer by remember { mutableStateOf(AppSettings.showPointer(context)) }
    var showCaptions by remember { mutableStateOf(AppSettings.showCaptions(context)) }
    var confirmChat by remember { mutableStateOf(AppSettings.confirmChat(context)) }
    var speakReplies by remember { mutableStateOf(AppSettings.speakReplies(context)) }
    var blockedAppsText by remember { mutableStateOf(AppSettings.blockedApps(context).sorted().joinToString(", ")) }
    var idleMinutesText by remember { mutableStateOf(AppSettings.idleTimeoutMinutes(context).toString()) }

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

    fun saveKey(): Boolean {
        val normalized = SecureStore.normalizeApiKey(apiKey)
        try {
            SecureStore.saveApiKey(context, normalized)
        } catch (_: Exception) {
            message = "Could not save the API key in Android Keystore."
            return false
        }
        savedKey = normalized
        return true
    }

    fun startSession() {
        preview?.hide()
        preview = null
        val trimmed = SecureStore.normalizeApiKey(apiKey)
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
        if (trimmed != savedKey && !saveKey()) return
        message = null
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val consent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        captureLauncher.launch(consent)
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
                    text = "Voice and text control",
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(20.dp))
        SessionCard(
            running = session.running,
            status = session.status,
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

        Spacer(Modifier.height(10.dp))
        if (session.running) {
            TextButton(onClick = { VoiceAgentService.pause(context, !session.paused) }) {
                Text(if (session.paused) "Resume session" else "Pause session")
            }
        }
        Text(
            if (session.paused) "Paused. Screen sharing, listening and controls are paused."
            else if (session.running) "Screen sharing is active. Stop ends the session."
            else "Shares your screen and microphone with Gemini. After permission, Glidewish moves to the background.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp
        )
        Spacer(Modifier.height(12.dp))
        SessionDetails(session)
        if (!session.running && overlayGranted) {
            TextButton(onClick = {
                if (preview != null) {
                    preview?.hide()
                    preview = null
                } else {
                    lateinit var controls: HudOverlay
                    controls = HudOverlay(context,
                        onStop = { preview?.hide(); preview = null },
                        onMute = {}, onEditing = {}, canEdit = { true },
                        submit = {
                            android.widget.Toast.makeText(context, "Preview only. Nothing sent.", android.widget.Toast.LENGTH_SHORT).show()
                            true
                        },
                        onPause = { controls.setPaused(it) },
                    )
                    if (controls.show()) preview = controls
                }
            }) { Text(if (preview == null) "Preview controls" else "End preview · no recording") }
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
        val needsSetup = savedKey.isBlank() || !micGranted || !accessibilityEnabled || !overlayGranted
        val expandedSetup = setupOpen ?: needsSetup
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (needsSetup) "Finish setup" else "Session settings",
                fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            TextButton(onClick = { setupOpen = !expandedSetup; showKey = false }) {
                Text(if (expandedSetup) "Hide setup" else "Key & permissions")
            }
        }
        if (expandedSetup) {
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
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false,
                        ),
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
                            if (saveKey()) message = if (savedKey.isEmpty()) "API key cleared." else "API key saved."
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
                        title = "Floating controls",
                        detail = "Tap the floating square to stop. Drag it to move, or hold for Mic and Aa. Also enables captions.",
                        granted = overlayGranted,
                        actionLabel = if (overlayGranted) "Granted" else "Allow",
                        onAction = {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    "package:${context.packageName}".toUri()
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
        }
        Spacer(Modifier.height(18.dp))
        Text(
            text = "Voice & visual feedback",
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
                    title = "Show gesture pointer",
                    detail = "A rounded white arrow points to taps and follows swipes and scrolling.",
                    checked = showPointer,
                    warning = false,
                    onCheckedChange = {
                        showPointer = it
                        AppSettings.setShowPointer(context, it)
                        if (!it) GlidewishAccessibilityService.instance?.clearPointer()
                    },
                )
                if (showPointer) {
                    TextButton(
                        enabled = accessibilityEnabled && !session.running,
                        onClick = { GlidewishAccessibilityService.instance?.previewPointer() },
                    ) { Text("Preview pointer") }
                }
                Spacer(Modifier.height(10.dp))
                ToggleRow(
                    title = "Show captions",
                    detail = when {
                        !showCaptions -> "Off — no captions are shown while Glidewish replies."
                        !overlayGranted -> "On — needs \"Floating controls\" (Display over other apps) permission to show captions over apps."
                        else -> "Replies appear near the last action and move away from controls and the keyboard. Captions disappear automatically."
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
                        "Off. Normal replies use captions if enabled. Voice approval questions still play."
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
                Text(
                    text = "Always protected",
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Glidewish blocks detected password, banking and verification screens. It hides sensitive notification cards and pauses screen sharing when it cannot isolate them. Keep secrets out of voice commands.",
                    fontSize = 14.sp,
                )
                Spacer(Modifier.height(12.dp))
                ToggleRow(
                    title = "Allow private browsing",
                    detail = if (allowPrivateBrowsing) {
                        "Private tabs can be shared with Gemini. Credential and banking protections stay on."
                    } else {
                        "Hide detected incognito and private tabs. Regular browsing stays available."
                    },
                    checked = allowPrivateBrowsing,
                    warning = allowPrivateBrowsing,
                    onCheckedChange = {
                        allowPrivateBrowsing = it
                        AppSettings.setAllowPrivateBrowsing(context, it)
                    },
                )
                Spacer(Modifier.height(10.dp))
                ToggleRow(
                    title = "Confirm chat actions",
                    detail = if (confirmChat) {
                        "Ask before sending a chat message or deleting a WhatsApp message for me."
                    } else {
                        "Direct requests can send text messages and delete a selected WhatsApp message for me without asking again."
                    },
                    checked = confirmChat,
                    warning = !confirmChat,
                    onCheckedChange = {
                        confirmChat = it
                        AppSettings.setConfirmChat(context, it)
                    },
                )
                Spacer(Modifier.height(10.dp))
                Text("Voice confirmation", fontWeight = FontWeight.SemiBold)
                Text(
                    text = "Files, Delete for everyone and other sensitive actions still require approval. Say yes to proceed or cancel to stop. Silence cancels.",
                    fontSize = 14.sp,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = blockedAppsText,
                    onValueChange = { value ->
                        blockedAppsText = value
                        AppSettings.setBlockedApps(
                            context,
                            value.split(',', ' ', '\n', ';').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Private apps (package names, comma separated)") },
                    supportingText = { Text("Listed apps are hidden from Gemini and blocked from opening. Example: com.whatsapp, com.example.bank") },
                    singleLine = false,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = idleMinutesText,
                    onValueChange = { value ->
                        if (value.length <= 3 && value.all { it.isDigit() }) {
                            idleMinutesText = value
                            AppSettings.setIdleTimeoutMinutes(context, value.toIntOrNull() ?: 0)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("End session after idle minutes (0 = never)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Text(
                    text = "While a session is active, microphone audio and visible screen frames are sent to Google's Gemini API. You can stop at any time from the notification, the floating Stop button, or this screen.",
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
private fun SignalRibbon(running: Boolean) {
    val phase = if (running) rememberInfiniteTransition(label = "session").animateFloat(
        0f, 6.2831855f, infiniteRepeatable(tween(2700, easing = LinearEasing)), label = "wave"
    ) else null
    val gradient = remember { Brush.horizontalGradient(listOf(
        Color(0xff7a92ff), Color(0xff56d7ff), Color(0xff6effcc), Color(0xff69b1ff)
    )) }
    Canvas(Modifier.fillMaxWidth().height(62.dp)) {
        val t = phase?.value ?: 0.8f
        val mid = size.height / 2
        for (i in 0..60) {
            val ratio = i / 60f
            val wave = kotlin.math.sin(3.141593f * ratio)
            val energy = 0.55f + 0.28f * kotlin.math.sin(20 * ratio + t) +
                0.17f * kotlin.math.cos(37 * ratio - 2 * t)
            val h = 1.5.dp.toPx() + mid * 0.82f * energy * wave * wave
            val x = 3.dp.toPx() + (size.width - 6.dp.toPx()) * ratio
            drawLine(gradient, Offset(x, mid - h), Offset(x, mid + h), 2.5.dp.toPx(),
                cap = StrokeCap.Round, alpha = 0.4f + 0.6f * wave)
        }
    }
}

@Composable
private fun SessionCard(
    running: Boolean,
    status: String,
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF0B1528)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (running) "●  LIVE" else "○  STANDBY", fontSize = 12.sp,
                    letterSpacing = 1.sp, fontWeight = FontWeight.Bold,
                    color = if (running) MaterialTheme.colorScheme.primary else Color(0xFFA8B9D1))
                Text("Gemini 4 Live", fontSize = 12.sp, color = Color(0xFFA8B9D1))
            }
            SignalRibbon(running)
            Text(if (status == "Idle") "Ready to start" else status, fontSize = 21.sp,
                fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(4.dp))
            Text("Hold the floating Stop button for Mic and Aa. Drag to move it.",
                fontSize = 14.sp, lineHeight = 20.sp, color = Color(0xFFB2C2D9))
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
