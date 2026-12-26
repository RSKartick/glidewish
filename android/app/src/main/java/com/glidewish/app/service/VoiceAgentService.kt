package com.glidewish.app.service

import com.glidewish.app.session.SessionHistory
import com.glidewish.app.agent.GateCall
import com.glidewish.app.agent.GateTarget
import com.glidewish.app.agent.PolicyRules
import com.glidewish.app.agent.PrivacyRules
import com.glidewish.app.agent.RequestTracker
import com.glidewish.app.agent.ToolGate
import com.glidewish.app.agent.Verdict
import com.glidewish.app.access.ScreenPrivacy
import com.glidewish.app.access.FieldState
import com.glidewish.app.access.ResolvedTarget
import com.glidewish.app.access.ToggleInfo
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import kotlin.math.hypot
import com.glidewish.app.agent.DialogGrant
import androidx.core.graphics.createBitmap
import com.glidewish.app.agent.FeedFrame
import com.glidewish.app.agent.FeedState
import com.glidewish.app.agent.awaitFeed
import com.glidewish.app.agent.Bubble
import com.glidewish.app.agent.TaskSafety
import com.glidewish.app.agent.ChatChecks
import com.glidewish.app.agent.BackGuard
import com.glidewish.app.agent.VoiceOverride
import com.glidewish.app.agent.DocumentTarget
import com.glidewish.app.agent.LastHomeApp
import com.glidewish.app.agent.LocalDeleteFlow
import com.glidewish.app.agent.DeleteDialog
import com.glidewish.app.agent.LocalDeleteApproval
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.glidewish.app.MainActivity
import com.glidewish.app.R
import com.glidewish.app.access.GlidewishAccessibilityService
import com.glidewish.app.agent.ActionLoopGuard
import com.glidewish.app.agent.ActionResult
import com.glidewish.app.agent.Prompts
import com.glidewish.app.agent.ReplySpeechPolicy
import com.glidewish.app.agent.RiskyActions
import com.glidewish.app.agent.ToolRepeatGuard
import com.glidewish.app.agent.ToolSchema
import com.glidewish.app.audio.AudioPlayer
import com.glidewish.app.audio.MicCapture
import com.glidewish.app.live.GeminiLiveClient
import com.glidewish.app.live.LiveListener
import com.glidewish.app.live.ToolCall
import com.glidewish.app.overlay.CaptionOverlay
import com.glidewish.app.overlay.ConfirmOverlay
import com.glidewish.app.overlay.HudOverlay
import com.glidewish.app.session.SessionBus
import com.glidewish.app.settings.AppSettings
import com.glidewish.app.settings.SecureStore
import com.glidewish.app.util.VisualDiff
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale

class VoiceAgentService : Service(), LiveListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var client: GeminiLiveClient? = null
    private var mic: MicCapture? = null
    private var player: AudioPlayer? = null
    private var screenCapture: ScreenCapture? = null
    private var hud: HudOverlay? = null
    private val input = LiveInput()
    private fun listeningStatus() = when {
        input.typing -> "Typing · microphone and screen uploads paused"
        input.muted -> "Mic muted · tap Aa to type"
        else -> "Listening"
    }
    private var captionOverlay: CaptionOverlay? = null
    private var confirmOverlay: ConfirmOverlay? = null
    private val captionLock = Any()
    private val captionBuffer = StringBuilder()
    private var captionHideTask: Runnable? = null
    @Volatile
    private var speaking = false
    // Reply-speech state: short action confirmations stay caption-only; real answers are
    // spoken. Audio chunks arriving before the transcript is complete are buffered briefly
    // so a caption-only "Done." never starts playing.
    @Volatile
    private var dialogGrant: DialogGrant? = null
    private var currentUserRequest = ""
    @Volatile
    private var turnAwaitingReply = false
    private val speechLock = Any()
    private var speechDecided = false
    private var speakCurrentTurn = true
    private var turnAudioBuffer: ByteArrayOutputStream? = null
    private var turnAudioBytes = 0
    @Volatile
    private var acting = false
    @Volatile
    private var lastModelAudioAt = 0L
    @Volatile
    private var unmuteNotBefore = 0L
    private val backGuard = BackGuard()
    private val batches = mutableMapOf<Job, List<ToolCall>>()
    private var whileActing = ""
    private var voiceStopped = false
    private val toolMutex = Mutex()
    private val requests = RequestTracker()
    @Volatile
    private var lastActivityAt = 0L
    private val repeatGuard = ToolRepeatGuard(700L)
    private val loopGuard = ActionLoopGuard(LOOP_WINDOW_MS)
    @Volatile
    private var stopping = false
    @Volatile
    private var sessionId = 0L
    private var toolJob: Job? = null

    @Volatile private var queuedFrame = 0L
    private data class PostActionCapture(val fresh: Boolean, val visualChanged: Boolean)

    // Gestures never mute input. Guard against speaker feedback on devices without AEC.
    private fun updateMic() {
        val capture = mic ?: return
        val now = SystemClock.elapsedRealtime()
        val tail = now < unmuteNotBefore || (lastModelAudioAt > 0 && now - lastModelAudioAt < MIC_AUDIO_TAIL_MS)
        capture.muted = !input.listen(acting, player?.hasPendingAudio() == true, capture.echoCancelled, tail)
    }

    private val micGate = object : Runnable {
        override fun run() {
            updateMic()
            mainHandler.postDelayed(this, MIC_GATE_POLL_MS)
        }
    }
    @Volatile
    private var privateScreenActive = false
    @Volatile private var reviewing = false
    @Volatile
    private var placeholderJpeg: ByteArray? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        try {
            registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        } catch (_: Exception) {
        }
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF && SessionBus.state.value.running) {
                postForSession { stopSession("Screen off") }
            }
        }
    }

    private val idleCheck = object : Runnable {
        override fun run() {
            if (stopping) return
            val minutes = AppSettings.idleTimeoutMinutes(this@VoiceAgentService)
            val now = SystemClock.elapsedRealtime()
            if (SessionBus.state.value.running && minutes > 0 && !acting &&
                lastActivityAt > 0 && now - lastActivityAt > minutes * 60_000L
            ) {
                stopSession("Idle timeout")
                return
            }
            mainHandler.postDelayed(this, 10_000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopSession("Idle")
            ACTION_START -> beginSession(intent)
            else -> if (!SessionBus.state.value.running) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun beginSession(intent: Intent) {
        cleanup()
        val id = sessionId
        toolJob = SupervisorJob(scope.coroutineContext[Job])
        stopping = false
        acting = false
        lastModelAudioAt = 0L
        unmuteNotBefore = 0L
        synchronized(captionLock) {
            speaking = false
            captionBuffer.setLength(0)
        }
        resetTurnSpeechState()
        repeatGuard.clear()
        backGuard.clear()
        loopGuard.clear()
        requests.reset()
        selection = null
        lastHomeApp = null
        dismissed.clear()
        dialogGrant = null
        currentUserRequest = ""
        turnAwaitingReply = false
        lastActivityAt = SystemClock.elapsedRealtime()
        mainHandler.removeCallbacks(idleCheck)
        mainHandler.postDelayed(idleCheck, 10_000L)
        SessionBus.startSession()
        if (!startForegroundCompat("Starting voice session…")) {
            SessionBus.finishSession("Could not start foreground session")
            stopSelf()
            return
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, android.app.Activity.RESULT_CANCELED)
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultCode != android.app.Activity.RESULT_OK || resultData == null) {
            stopSession("Screen sharing permission was denied")
            return
        }
        if (GlidewishAccessibilityService.instance == null) {
            stopSession("Enable the Glidewish accessibility service first")
            return
        }
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            stopSession("Microphone permission is required")
            return
        }
        val apiKey = SecureStore.loadApiKey(this).trim()
        if (apiKey.isEmpty()) {
            stopSession("Add your Gemini API key first")
            return
        }

        val audioPlayer = AudioPlayer().also { it.start() }
        player = audioPlayer

        val frameGate = FramePrivacyGate()
        val capture = ScreenCapture(this) { jpeg, policy -> handleFrame(id, jpeg, policy, frameGate) }
        nextVideoAt = 0L
        input.muted = false
        input.typing = false
        capture.shouldEncode = {
            id == sessionId && !stopping && !reviewing && !input.typing && client?.ready == true &&
                GlidewishAccessibilityService.instance?.pointerShowing() != true
        }
        screenCapture = capture
        capture.onStopped = {
            postForSession(id) { stopSession("Screen sharing was stopped") }
        }
        if (!capture.start(resultCode, resultData)) {
            stopSession("Could not start screen capture")
            return
        }
        val micCapture = MicCapture { chunk ->
            val live = client
            if (id == sessionId && !stopping && input.voice && live?.ready == true) live.sendAudio(chunk)
        }
        if (!micCapture.start()) {
            stopSession("Microphone unavailable")
            return
        }
        mic = micCapture
        micCapture.muted = true
        mainHandler.removeCallbacks(micGate)
        mainHandler.post(micGate)

        if (Settings.canDrawOverlays(this)) {
            hud = HudOverlay(this,
                onStop = { stopSession("Idle") },
                onMute = { muted ->
                    input.muted = muted
                    if (muted) mic?.muted = true
                    SessionBus.setStatus(listeningStatus())
                    updateNotification(listeningStatus())
                },
                onEditing = { editing ->
                    input.typing = editing
                    if (editing) mic?.muted = true else screenCapture?.requestFrame()
                    if (!stopping) SessionBus.setStatus(if (turnAwaitingReply) "Working…" else listeningStatus())
                },
                canEdit = { client?.ready == true && !acting && !turnAwaitingReply && !speaking },
                submit = { text ->
                    val accepted = id == sessionId && !acting && !stopping && !turnAwaitingReply &&
                        !PrivacyRules.protectedCommand(text) && client?.sendText(text) == true
                    if (accepted) onUserText(text)
                    accepted
                }
            ).also { it.show() }
            captionOverlay = CaptionOverlay(this) { hud?.bounds() }
            confirmOverlay = ConfirmOverlay(this)
        }

        SessionBus.captureStarted()
        SessionBus.setStatus("Connecting to Gemini…")
        val liveClient = GeminiLiveClient(
            apiKey = apiKey,
            systemPrompt = buildSystemPrompt(),
            declarations = ToolSchema.declarations(),
            listener = sessionListener(id)
        )
        client = liveClient
        liveClient.connect()
        mainHandler.postDelayed({
            if (id == sessionId && !stopping && !liveClient.ready) {
                stopSession("Gemini setup timed out")
            }
        }, 25_000L)
    }

    private fun postForSession(id: Long = sessionId, block: () -> Unit) {
        mainHandler.post { if (id == sessionId && !stopping) block() }
    }

    private fun sessionListener(id: Long) = object : LiveListener {
        override fun onReady() = postForSession(id) { this@VoiceAgentService.onReady() }
        override fun onAudio(pcm: ByteArray) = postForSession(id) { this@VoiceAgentService.onAudio(pcm) }
        override fun onUserText(text: String) = postForSession(id) { this@VoiceAgentService.onUserText(text) }
        override fun onModelText(text: String) = postForSession(id) { this@VoiceAgentService.onModelText(text) }
        override fun onTurnComplete() = postForSession(id) { this@VoiceAgentService.onTurnComplete() }
        override fun onCancelled(ids: Set<String>) = postForSession(id) {
            this@VoiceAgentService.onCancelled(ids)
        }
        override fun onInterrupted() = postForSession(id) { this@VoiceAgentService.onInterrupted() }
        override fun onToolCalls(calls: List<ToolCall>) = postForSession(id) { this@VoiceAgentService.onToolCalls(calls) }
        override fun onClosed(reason: String) = postForSession(id) { this@VoiceAgentService.onClosed(reason) }
    }

    private var historyStart: Pair<Long, Long>? = null

    private fun finishHistory() {
        val (started, elapsed) = historyStart ?: return
        historyStart = null
        SessionHistory.record(this, started, elapsed)
    }

    override fun onReady() {
        postForSession {
            lastActivityAt = SystemClock.elapsedRealtime()
            if (historyStart == null && SessionHistory.enabled(this)) {
                historyStart = System.currentTimeMillis() to SystemClock.elapsedRealtime()
            }
            lastModelAudioAt = 0L
            unmuteNotBefore = 0L
            mic?.muted = !input.voice
            SessionBus.setStatus(listeningStatus())
            updateNotification("Listening — speak now")
            screenCapture?.requestFrame()
        }
    }

    private fun buildSystemPrompt(): String {
        val base = Prompts.systemPrompt(this)
        val ownApp = try {
            val pm = packageManager
            @Suppress("DEPRECATION")
            val info = pm.getApplicationInfo(packageName, 0)
            val label = pm.getApplicationLabel(info).toString()
            if (label.isBlank() || label == packageName) packageName else label
        } catch (_: Exception) {
            "Glidewish"
        }
        val self = """

            About YOU (self-awareness - important):
            - You ARE Glidewish, the app running as "$ownApp" (package $packageName). Glidewish is this voice assistant app, not a browser or another user app. Its main screen (with the Glidewish title/settings, session status and "Start voice session" button) and its task in Recents belong to YOU.
            - Your tools and overlays (accessibility service, screen capture, voice session service, floating Stop button, captions) are also Glidewish. They are not separate apps the user is asking about.
            - An ordinary request to close an app, including Glidewish, means press_key HOME if that app is in front. Leave its Recent Apps card intact. For explicit removal from Recents, phone tabs or background tabs use close_recent_task. For 'remove that app' after HOME pass app='that app'. Never substitute a swipe or Clear all.
            - When the user asks "what can you do?" or "who are you?", answer briefly as Glidewish: a voice assistant that can see the screen and operate apps, settings, quick settings and searches on this phone.
            - Your settings screen is Glidewish itself: if the user asks to open or change Glidewish settings, press_key HOME then open_app "$ownApp" (or tap RECENTS and pick "$ownApp" if present).
        """.trimIndent()
        return base + "\n\n" + self
    }

    private fun screenIsHidden(): Boolean {
        val accessibility = GlidewishAccessibilityService.instance ?: return true
        return try {
            accessibility.isSensitiveScreen()
        } catch (_: Exception) {
            // Privacy gate fails closed if the screen cannot be inspected.
            true
        }
    }

    private var nextVideoAt = 0L
    private fun handleFrame(id: Long, jpeg: ByteArray, policy: ScreenPrivacy, gate: FramePrivacyGate) {
        val live = client
        if (id != sessionId || stopping || input.typing || live?.ready != true) return
        val now = SystemClock.elapsedRealtime()
        if (now < nextVideoAt) return
        val current = GlidewishAccessibilityService.instance?.privacy()
        val decision = gate.evaluate(now, reviewing, current == policy, policy.blocked)
        if (decision == FrameDecision.HOLD) {
            // A window transition is not evidence that the destination is sensitive.
            // Never send pixels from a mismatched or blocked frame.
            if (!reviewing) {
                if (policy.blocked || current?.blocked != false) live.sendVideo(privacyPlaceholder())
                nextVideoAt = now + 150L
                screenCapture?.requestFrame()
            }
            return
        }
        nextVideoAt = now + 1000L
        if (decision == FrameDecision.PRIVATE) {
            if (!privateScreenActive) {
                privateScreenActive = true
                SessionBus.log("Private screen hidden from Gemini")
                SessionBus.setStatus("Private screen hidden — screen not shared")
                live.sendText(PRIVACY_HIDDEN_NOTICE)
            }
            live.sendVideo(privacyPlaceholder())
            return
        }
        if (privateScreenActive) {
            privateScreenActive = false
            SessionBus.log("Screen sharing resumed")
            if (SessionBus.state.value.running) {
                SessionBus.setStatus(listeningStatus())
            }
            // Clear the earlier "private screen" notice in the model's context so it does
            // not keep saying the screen is private after the user has returned to a
            // normal screen.
            live.sendText(PRIVACY_RESUMED_NOTICE)
        }
        // Wait for the clean frame after the local pointer fades.
        if (GlidewishAccessibilityService.instance?.pointerShowing() == true) {
            screenCapture?.requestFrame()
            return
        }
        if (!reviewing && live.sendVideo(jpeg) && sessionId == id) queuedFrame++
    }

    private fun privacyPlaceholder(): ByteArray {
        placeholderJpeg?.let { return it }
        val bitmap = createBitmap(64, 64)
        bitmap.eraseColor(Color.BLACK)
        val output = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 50, output)
        bitmap.recycle()
        val bytes = output.toByteArray()
        placeholderJpeg = bytes
        return bytes
    }

    private fun resetTurnSpeechState() {
        synchronized(speechLock) {
            speechDecided = false
            speakCurrentTurn = true
            turnAudioBuffer?.reset()
            turnAudioBytes = 0
        }
    }

    private fun currentReplyText(): String = synchronized(captionLock) {
        captionBuffer.toString().trim()
    }

    /**
     * Decide once per model turn whether the reply is spoken or caption-only. Called as
     * soon as the captured reply text looks complete, or at turn completion. A short
     * action confirmation ("Done.", "Opened Chrome.", "Bluetooth is now on.") is
     * caption-only; answers to actual questions, clarifications and failures are spoken.
     *
     * Audio chunks arrive before the transcript is complete, so they are buffered until
     * this decision. If the reply should be spoken, the buffered chunks are enqueued in
     * order right here and later chunks are enqueued directly in onAudio().
     */
    private fun commitSpeech(final: Boolean = false) {
        val reply = currentReplyText()
        if (!final) {
            // Early decision is only for replies that should be SPOKEN, so a spoken answer
            // starts with minimal latency. Caption-only confirmations wait for turnComplete
            // (no audio is played for them, so this adds no delay) which also avoids cutting
            // off a reply that continues after an initial "Sure." or "Done.".
            if (reply.isEmpty()) return
            val complete = ReplySpeechPolicy.isSentenceComplete(reply) ||
                reply.length >= SPEECH_DECISION_MAX_CHARS
            if (!complete) return
            if (!ReplySpeechPolicy.shouldSpeak(reply, currentUserRequest)) return
        }
        val speak = ReplySpeechPolicy.shouldSpeak(reply, currentUserRequest)
        var bytes = 0
        val enqueueBuffered = AppSettings.speakReplies(this)
        synchronized(speechLock) {
            if (speechDecided) return
            speakCurrentTurn = speak
            speechDecided = true
            bytes = turnAudioBytes
            val pending = turnAudioBuffer?.toByteArray()
            turnAudioBuffer = null
            turnAudioBytes = 0
            if (speak && enqueueBuffered && pending != null && pending.isNotEmpty()) {
                lastModelAudioAt = SystemClock.elapsedRealtime()
                player?.enqueue(pending)
                updateMic()
            }
        }
        if (!speak) {
            // Caption-only: drop any buffered audio and keep the mic open so the user can
            // talk immediately without waiting for a speech tail.
            unmuteNotBefore = 0L
        }
        Log.i(TAG, "reply speech=${if (speak) "SPEAK" else "CAPTION-ONLY"} chars=${reply.length} bytes=$bytes")
    }

    override fun onAudio(pcm: ByteArray) {
        // Optional silent mode: captions still show, but no spoken audio is played.
        if (!AppSettings.speakReplies(this)) return
        val decided: Boolean
        val speak: Boolean
        synchronized(speechLock) {
            decided = speechDecided
            speak = decided && speakCurrentTurn
            if (!decided) {
                // Buffer until the caption transcript tells us whether this is a tiny
                // acknowledgement (caption-only) or a real answer to speak.
                val buffer = turnAudioBuffer ?: ByteArrayOutputStream().also { turnAudioBuffer = it }
                buffer.write(pcm)
                turnAudioBytes += pcm.size
            }
        }
        if (!decided) {
            // The audio chunk may have arrived before the text chunk; decide as soon as
            // the transcript is complete (no-op while it is still partial).
            postForSession { commitSpeech() }
            return
        }
        if (!speak) return
        lastModelAudioAt = SystemClock.elapsedRealtime()
        player?.enqueue(pcm)
        updateMic()
    }

    override fun onUserText(text: String) {
        if (!turnAwaitingReply && !acting) voiceStopped = false
        var controlOnly = false
        if (acting) {
            whileActing = (whileActing + text).takeLast(180)
            if (VoiceOverride.detect(whileActing)) {
                controlOnly = true
                val pending = batches.filterKeys { it.isActive }.values.flatten()
                val spoken = whileActing
                onInterrupted()
                voiceStopped = Regex("""(?i)\b(stop|cancel|never mind)\b""").containsMatchIn(spoken)
                if (pending.isNotEmpty()) client?.sendToolResponses(pending.map {
                    it to JSONObject().put("ok", false).put("interrupted", true)
                        .put("result", "User interrupted. Stop the old plan. An input may already have occurred. Check current state before any new request.")
                })
                SessionBus.setStatus("Interrupted · listening")
            }
        }
        dialogGrant = null
        SessionBus.appendUserText(text)
        if (!turnAwaitingReply) {
            // First transcription of a new request: remember it to tell answers from actions.
            currentUserRequest = text
            turnAwaitingReply = true
            resetTurnSpeechState()
        } else {
            currentUserRequest = (currentUserRequest + text).takeLast(400)
        }
        val nowText = SystemClock.elapsedRealtime()
        // A "stop/cancel" control phrase cancels the active request; it must not become a
        // new tool-authorizing request.
        if (controlOnly) requests.interrupt() else requests.onUserText(text, nowText)
        lastActivityAt = nowText
        // A new user utterance starts; clear any lingering reply caption.
        val shouldHide = synchronized(captionLock) {
            if (speaking) return@synchronized false
            captionBuffer.setLength(0)
            true
        }
        if (shouldHide) {
            postForSession {
                cancelCaptionHide()
                captionOverlay?.hide()
            }
        }
    }

    override fun onModelText(text: String) {
        lastActivityAt = SystemClock.elapsedRealtime()
        SessionBus.appendModelText(text)
        val full = synchronized(captionLock) {
            if (!speaking) {
                captionBuffer.setLength(0)
                speaking = true
            }
            captionBuffer.append(text)
            if (captionBuffer.length > 400) {
                captionBuffer.delete(0, captionBuffer.length - 400)
            }
            captionBuffer.toString()
        }
        postForSession {
            cancelCaptionHide()
            showCaption(full)
        }
        // Decide as soon as the reply looks complete; otherwise wait for more text or
        // turnComplete. This keeps latency tiny for short "Done." / "Opened Chrome."
        commitSpeech()
    }

    override fun onTurnComplete() {
        // Decide with the complete reply text (also flushes buffered audio for answers).
        commitSpeech(final = true)
        val speakNow: Boolean
        synchronized(speechLock) { speakNow = speechDecided && speakCurrentTurn }
        synchronized(captionLock) { speaking = false }
        backGuard.clear()
        loopGuard.clear()
        turnAwaitingReply = false
        requests.complete(SystemClock.elapsedRealtime())
        unmuteNotBefore = SystemClock.elapsedRealtime() +
            if (speakNow && AppSettings.speakReplies(this)) MIC_TURN_GRACE_MS else 0L
        scheduleCaptionHide()
        if (!stopping && SessionBus.state.value.running) {
            SessionBus.setStatus(listeningStatus())
        }
    }

    override fun onCancelled(ids: Set<String>) {
        // Never let a late cancellation abort a newer request.
        batches.filterValues { batch -> batch.any { it.id in ids } }.keys.toList().forEach { it.cancel() }
    }

    override fun onInterrupted() {
        GlidewishAccessibilityService.instance?.clearPointer()
        selection = null
        attachment = null
        toolJob?.cancelChildren()
        player?.interrupt()
        synchronized(captionLock) {
            speaking = false
            captionBuffer.setLength(0)
        }
        lastModelAudioAt = 0L
        backGuard.clear()
        loopGuard.clear()
        resetTurnSpeechState()
        turnAwaitingReply = false
        requests.interrupt()
        unmuteNotBefore = SystemClock.elapsedRealtime() + MIC_INTERRUPT_GRACE_MS
        postForSession {
            cancelCaptionHide()
            captionOverlay?.hide()
        }
    }

    private fun showCaption(text: String) {
        if (!AppSettings.showCaptions(this)) {
            captionOverlay?.hide()
            return
        }
        captionOverlay?.show(text)
    }

    private fun cancelCaptionHide() {
        captionHideTask?.let { mainHandler.removeCallbacks(it) }
        captionHideTask = null
    }

    private fun scheduleCaptionHide() {
        mainHandler.post {
            cancelCaptionHide()
            val task = Runnable {
                captionHideTask = null
                captionOverlay?.hide()
            }
            captionHideTask = task
            mainHandler.postDelayed(task, CAPTION_LINGER_MS)
        }
    }

    override fun onToolCalls(calls: List<ToolCall>) {
        if (voiceStopped) {
            client?.sendToolResponses(calls.map { it to JSONObject().put("ok", false).put("result", "User stopped the task. Await a new request.") })
            return
        }
        if (input.typing) {
            client?.sendToolResponses(calls.map { it to JSONObject().put("ok", false).put("result", "User is typing. Stop.") })
            return
        }
        val job = toolJob ?: return
        val batch = scope.launch(job, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            // Serialize tool batches so two overlapping calls can never both run gestures.
            toolMutex.withLock {
                if (!stopping) handleToolCalls(calls)
            }
        }
        batches[batch] = calls
        batch.invokeOnCompletion { mainHandler.post { batches.remove(batch) } }
        batch.start()
    }

    override fun onClosed(reason: String) {
        stopSession(reason)
    }

    private suspend fun handleToolCalls(calls: List<ToolCall>) {
        whileActing = ""
        lastActivityAt = SystemClock.elapsedRealtime()
        acting = true
        updateMic()
        try {
            runToolCalls(calls)
        } finally {
            acting = false
            updateMic()
        }
    }

    private suspend fun runToolCalls(calls: List<ToolCall>) {
        val responses = mutableListOf<Pair<ToolCall, JSONObject>>()
        // Only one screen-changing action is executed per model step, so the model always
        // sees the result of the first tap before deciding on another. Extra actions that
        // arrive in the same batch are skipped and answered with an explanation.
        var actionSeenInBatch = false
        for (call in calls) {
            if (stopping) return
            val isAction = call.name in SCREEN_CHANGING_TOOLS && call.name != "wait"
            if (isAction) {
                if (actionSeenInBatch) {
                    Log.i(TAG, "Skipped extra action in same batch: ${call.name}")
                    SessionBus.log("Skipped extra ${call.name} (one action at a time)")
                    val payload = JSONObject()
                        .put("ok", false)
                        .put("skipped", true)
                        .put("result", BATCH_SKIPPED_NOTE)
                    responses.add(call to payload)
                    continue
                }
                actionSeenInBatch = true
            }
            val argsMap = callArgsMap(call.args)
            val pendingDialog = dialogGrant?.takeIf {
                call.name == "tap_text" && it.label == call.args.optString("text").trim().lowercase()
            }
            val loopReason = if (pendingDialog != null) null else loopGuard.blockReason(call.name, argsMap, SystemClock.elapsedRealtime())
            if (loopReason != null) {
                Log.i(TAG, "Loop guard blocked ${call.name}")
                SessionBus.log("Loop prevented: ${describe(call)}")
                val payload = JSONObject()
                    .put("ok", false)
                    .put("loop_prevented", true)
                    .put("result", loopReason)
                responses.add(call to payload)
                continue
            }
            val isBack = call.name == "press_key" && call.args.optString("key").trim().equals("BACK", true)
            val dedupe = pendingDialog == null && call.name in DEDUPED_TOOLS && !isBack
            val signature = if (dedupe) {
                ToolRepeatGuard.signature(call.name, argsMap)
            } else {
                null
            }
            if (signature != null) {
                val now = SystemClock.elapsedRealtime()
                if (repeatGuard.isDuplicate(signature, now)) {
                    Log.i(TAG, "Skipped duplicate tool call: ${call.name}")
                    SessionBus.log("Skipped duplicate ${call.name}")
                    val payload = JSONObject().put("ok", false).put("skipped", true)
                        .put("result", DUPLICATE_NOTE)
                    responses.add(call to payload)
                    continue
                }
            }
            SessionBus.setStatus("Working on it…")
            SessionBus.log("Action: ${describe(call)}")
            val tracked = call.name in SCREEN_CHANGING_TOOLS
            val acc = GlidewishAccessibilityService.instance
            var beforeUi: String? = null

            val beforeVisual = screenCapture?.latestVisualSignature
            if (tracked && acc != null && !screenIsHidden()) {
                beforeUi = try {
                    acc.screenSignature()
                } catch (_: Exception) {
                    null
                }
            }
            val rawResult = executeTool(call)
            val result = if (call.name == "get_ui_tree" && screenIsHidden())
                ActionResult(false, "Protected screen. Tree withheld.") else rawResult
            kotlin.coroutines.coroutineContext.ensureActive()
            Log.i(TAG, "Executed ${call.name} -> ${result.ok}")
            if (call.name != "get_ui_tree") SessionBus.log(if (result.ok) "✓ ${result.message}" else "✗ ${result.message}")
            val payload = JSONObject().put("ok", result.ok).put("result", result.message)
            if (attachment != null) payload.put("attachment", "Pending file selection. Never press Enter or send by coordinates. Verify preview then tap_text Send.")
            if (call.name == "open_app" && result.ok) dismissed.clear()
            if (call.name == "close_recent_task") {
                payload.put("already_dismissed", org.json.JSONArray(dismissed.toList()))
                if (!screenIsHidden() && acc != null && acc.isRecentsVisible())
                    payload.put("visible_recent_cards", org.json.JSONArray(acc.recentCardLabels()))
            }
            if (tracked) payload.put("verification", "Check the requested outcome independently. Input acceptance alone proves no task outcome.")
            if (tracked && result.expectScreenChange && (result.ok || call.name == "select_message" || call.name == "tap_text")) {
                // Let the UI settle (keyboard, formatting toolbar, page or camera switch
                // transition), wait for a genuinely fresh frame, and push it to the model
                // together with grounded accessibility + visual screen feedback.
                val post = capturePostAction(beforeVisual, beforeUi, result.settleMs)
                payload.put("fresh_frame_queued", post.fresh)
                if (!post.fresh) payload.put("frame_warning", "No new screenshot queued after settling. Inspect get_ui_tree before acting or claiming success.")
                if (!awaitVisibleFeedback { screenIsHidden() }) {
                    payload.put("fresh_frame_queued", false)
                    if (privateScreenActive) payload.put("screen_hidden", true)
                    payload.put("frame_warning", "No safe view of the result yet. Wait and inspect again. Do not repeat the action.")
                } else {
                    val afterAcc = GlidewishAccessibilityService.instance
                    if (afterAcc != null) {
                        try {
                            payload.put("keyboard_open", afterAcc.imeTopInsetPx() > 0)
                            afterAcc.chatScreen()?.let { screen ->
                                payload.put("navigation", screen.navigation())
                                payload.put("loading", screen.loading)
                            }
                            val foreground = afterAcc.foregroundSummary()
                            if (foreground.isNotEmpty()) payload.put("foreground", foreground)
                            val afterUi = afterAcc.screenSignature()
                            if (beforeUi != null) {
                                val uiChanged = beforeUi != afterUi
                                val visualChanged = post.visualChanged && call.name !in SCROLL_TOOLS
                                val changed = uiChanged || visualChanged
                                payload.put("screen_changed", changed)
                                payload.put("visual_changed", post.visualChanged)
                                if (!changed && call.name != "wait") {
                                    payload.put(
                                        "note",
                                        if (call.name in SCROLL_TOOLS) UNCHANGED_SWIPE_NOTE else UNCHANGED_NOTE
                                    )
                                }
                            }
                            val controls = afterAcc.controlsSummary()
                            if (controls.isNotEmpty()) payload.put("visible_controls", controls)
                        } catch (_: Exception) {
                        }
                    }
                }
            }
            if (result.ok) {
                loopGuard.record(call.name, argsMap, SystemClock.elapsedRealtime(), result.point)
            }
            if (signature != null) {
                repeatGuard.record(signature, SystemClock.elapsedRealtime())
            }
            responses.add(call to payload)
        }
        client?.sendToolResponses(responses)
        if (!stopping && SessionBus.state.value.running) {
            SessionBus.setStatus(listeningStatus())
        }
    }

    /**
     * Waits until a new screen frame has arrived and either the accessibility UI changed or
     * the screen visibly changed (a camera preview switched, a page painted, etc.), then
     * reports whether a new non-private frame was queued before the deadline.
     */
    private suspend fun capturePostAction(
        beforeVisual: IntArray?,
        beforeUi: String?,
        settleMs: Long,
    ): PostActionCapture {
        delay(settleMs)
        val capture = screenCapture ?: return PostActionCapture(false, false)
        val beforeSeq = queuedFrame
        val deadline = SystemClock.elapsedRealtime() + MAX_FRESH_FRAME_WAIT_MS
        var lastChangedTree: String? = null
        var visualChanged: Boolean
        while (true) {
            capture.requestFrame()
            delay(FRAME_POLL_MS)
            val fresh = queuedFrame > beforeSeq
            val afterUi = if (beforeUi != null) {
                try {
                    GlidewishAccessibilityService.instance?.screenSignature() ?: beforeUi
                } catch (_: Exception) {
                    beforeUi
                }
            } else {
                beforeUi
            }
            val uiChanged = beforeUi != null && afterUi != null && afterUi != beforeUi
            val stableChange = uiChanged && afterUi == lastChangedTree
            lastChangedTree = afterUi.takeIf { uiChanged }
            visualChanged = VisualDiff.changed(beforeVisual, capture.latestVisualSignature, VISUAL_CHANGE_THRESHOLD)
            val now = SystemClock.elapsedRealtime()
            // A stable accessibility tree can answer before the next video slot.
            if (stableChange || (fresh && visualChanged && !uiChanged) || now >= deadline) break
        }
        return PostActionCapture(queuedFrame > beforeSeq, visualChanged)
    }

    private fun callArgsMap(args: JSONObject): Map<String, Any?> {
        val map = HashMap<String, Any?>()
        val keys = args.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            map[key] = args.opt(key)
        }
        return map
    }

    private data class Selection(
        val owner: String, val window: Int, val bubble: Bubble, val order: String,
        val signature: String, val expires: Long, val dialog: Boolean = false,
    )
    private var lastHomeApp: LastHomeApp? = null
    private var selection: Selection? = null
    private val dismissed = linkedSetOf<String>()

    private suspend fun selectMessage(call: ToolCall, acc: GlidewishAccessibilityService): ActionResult {
        selection = null
        val screen = acc.chatScreen() ?: return ActionResult(false, "Chat unavailable")
        val order = call.args.optString("order").uppercase(Locale.ROOT)
        val text = call.args.optString("text")
        if (!ChatChecks.consistentOrder(currentUserRequest, order)) {
            return ActionResult(false, "Message order conflicts with the request. No selection made.")
        }
        val (target, row) = screen.pick(text, order)
            ?: return ActionResult(false, "No unambiguous long-clickable message. Inspect the chat. Do not delete.")
        if (!acc.clickNode(row, hold = true)) {
            return ActionResult(false, "Message selection rejected. Do not delete.")
        }
        delay(550)
        val after = if (screenIsHidden()) null else acc.chatScreen()
        if (after == null || screen.owner != after.owner || screen.window != after.window ||
            !after.verified(target) || screen.rows(text) != after.rows(text).map { it.copy(selected = false) }) {
            return ActionResult(false, "Could not verify the exact selected message. Stop. Do not delete or retry.")
        }
        selection = Selection(screen.owner, screen.window, target, order, acc.screenSignature(),
            SystemClock.elapsedRealtime() + 90000)
        return ActionResult(true, "Verified one $order visible exact match selected. Check sender, timestamp and chat order before deletion.")
    }

    private suspend fun deleteForMe(
        call: ToolCall, acc: GlidewishAccessibilityService, ticket: Selection, label: String
    ): ActionResult {
        fun active() = if (GlidewishAccessibilityService.instance !== acc || stopping ||
            SystemClock.elapsedRealtime() >= ticket.expires || screenIsHidden()) null
            else acc.chatScreen()?.takeIf { it.whatsapp && it.owner == ticket.owner }
        fun toolbar() = active()?.takeIf {
            it.window == ticket.window && it.verified(ticket.bubble) &&
                ticket.signature != "no-root" && ticket.signature == acc.screenSignature() &&
                it.button("delete for me") == null
        }?.button(label)
        fun dialog(): DeleteDialog? {
            val screen = active() ?: return null
            if (screen.button("delete for me") == null) return null
            if (screen.window == ticket.window && screen.button("cancel") == null &&
                screen.button("delete for everyone") == null) return null
            return DeleteDialog(screen.owner, screen.window, acc.screenSignature())
        }
        var denied: ActionResult? = null
        val done = try {
            LocalDeleteFlow.run(
                approve = {
                    if (toolbar() == null) false else {
                        denied = maybeConfirmRisky(call, acc, true)
                        denied == null
                    }
                },
                open = {
                    selection = null
                    delay(100L)
                    toolbar()?.let { acc.clickNode(it) } == true
                },
                read = ::dialog,
                clickLocal = { matched ->
                    val current = active()
                    val approval = LocalDeleteApproval(matched.owner, matched.window, matched.signature, ticket.expires)
                    current != null && approval.covers("delete for me", current.owner, current.window,
                        acc.screenSignature(), SystemClock.elapsedRealtime()) &&
                        current.button("delete for me")?.let { acc.clickNode(it) } == true
                },
                pause = { delay(150L) }
            )
        } finally {
            selection = null
        }
        return denied ?: if (done) ActionResult(true,
            "Delete and Delete for me both tapped once. No further taps or approval. Verify the message in the chat before reporting success.")
        else ActionResult(false, "Local deletion could not be safely completed. Stop. Do not retry or tap another deletion button.")
    }

    private data class Attachment(val target: DocumentTarget, val expires: Long)
    private var attachment: Attachment? = null

    private fun chooseDocument(call: ToolCall, acc: GlidewishAccessibilityService): ActionResult {
        attachment = null
        val target = DocumentTarget(call.args.optString("filename").trim(), call.args.optString("recipient").trim())
        if (!target.valid()) return ActionResult(false, "Need a complete filename and recipient. Ask if unclear.")
        val row = acc.chatScreen()?.fileRow(target.filename)
            ?: return ActionResult(false, "No unique, exact file in this picker. Check Downloads or ask which file. Do not guess.")
        if (!acc.clickNode(row)) return ActionResult(false, "File selection was rejected.")
        attachment = Attachment(target, SystemClock.elapsedRealtime() + 120000L)
        return ActionResult(true, "File row tapped. Inspect the preview and recipient. If Android shows Open or Select use it first. Nothing sent.", 650L)
    }

    private suspend fun sendAttachment(pending: Attachment, acc: GlidewishAccessibilityService): ActionResult {
        attachment = null
        val target = pending.target
        fun preview() = if (SystemClock.elapsedRealtime() >= pending.expires ||
            GlidewishAccessibilityService.instance !== acc || screenIsHidden()) null
            else acc.chatScreen()?.takeIf { it.documentSend(target) != null }
        val before = preview()
            ?: return ActionResult(false, "Cannot verify one matching file and recipient in a caption-free WhatsApp preview. Nothing sent. Ask the user to check.")
        val signature = acc.screenSignature()
        val overlay = confirmOverlay ?: return ActionResult(false, "Enable floating controls to confirm the attachment.")
        SessionBus.setStatus("Review the file and recipient")
        val detail = "Send “${target.filename}” to “${target.recipient}” on WhatsApp?"
        when (review(overlay, acc, "Send document?", detail, signature)) {
            ReviewResult.CANCELLED -> return ActionResult(false, "User cancelled. Stop without retrying.")
            ReviewResult.CHANGED -> return ActionResult(false, "Preview changed. Nothing sent.")
            ReviewResult.ALLOWED -> Unit
        }
        val after = preview()
        val button = after?.documentSend(target)
        if (after == null || button == null || after.owner != before.owner || after.window != before.window ||
            signature == "no-root" || acc.screenSignature() != signature) {
            return ActionResult(false, "Preview changed. Nothing sent.")
        }
        if (!acc.clickNode(button)) return ActionResult(false, "Send rejected. Do not retry automatically.")
        return ActionResult(true, "Send tapped once. Verify a new outgoing document bubble in the same chat. Never resend on uncertainty.", 850L)
    }

    private suspend fun chatTap(
        label: String,
        acc: GlidewishAccessibilityService,
        resolved: ResolvedTarget? = null,
    ): ActionResult {
        val screen = acc.chatScreen()
            ?: return if (resolved != null) acc.tapResolved(resolved)
            else ActionResult(false, "Active window unavailable")
        val send = label == "send" || label == "send message"
        val delete = label.startsWith("delete")
        val ticket = selection
        if (!screen.whatsapp && !(send && screen.messageField) && !(delete && ticket != null)) {
            return if (resolved != null) acc.tapResolved(resolved)
            else acc.tapText(label)
        }
        if (screen.whatsapp && !send && !delete && Regex("""\b(send|delete)\b""").containsMatchIn(label)) {
            return ActionResult(false, "Inspect the exact Send or Delete control. No fuzzy matching.")
        }
        if (!send && !delete) {
            return if (resolved != null) acc.tapResolved(resolved)
            else acc.tapText(label)
        }
        val button = screen.button(label) ?: return ActionResult(false, "No unique enabled exact button. Stop.")
        if (send) {
            val draft = screen.draft?.takeIf { it.isNotBlank() }
                ?: return ActionResult(false, "Cannot verify a single nonempty draft. Do not send.")
            val before = screen.rows(draft)
            if (!acc.clickNode(button)) return ActionResult(false, "Send button rejected click.")
            delay(700)
            val after = if (screenIsHidden()) null else acc.chatScreen()
            val appeared = after != null && after.owner == screen.owner && after.window == screen.window &&
                ChatChecks.appeared(draft, after.draft, before, after.rows(draft))
            return if (appeared) ActionResult(true, "Draft cleared and one additional matching bubble appeared. Check outgoing status. Delivery unknown.")
                else ActionResult(false, "Send tapped once. Sending unverified. Do not retry. Inspect the conversation.")
        }
        selection = null
        if (ticket == null || ticket.owner != screen.owner || ticket.window != screen.window ||
            ticket.expires < SystemClock.elapsedRealtime() || ticket.signature != acc.screenSignature() ||
            (!ticket.dialog && !screen.verified(ticket.bubble))) {
            return ActionResult(false, "No current verified message selection. No deletion attempted.")
        }
        if (!acc.clickNode(button)) return ActionResult(false, "Delete button rejected click.")
        delay(550)
        val next = if (screenIsHidden()) null else acc.chatScreen()
        if (!ticket.dialog && next != null && next.owner == ticket.owner && next.hasDelete &&
            (next.window != ticket.window || next.button("delete for me") != null || next.button("delete for everyone") != null)) {
            val signature = acc.screenSignature()
            selection = ticket.copy(window = next.window, signature = signature, dialog = true)
            return ActionResult(true, "Delete options opened. Nothing verified deleted. Confirm exact scope.")
        }
        return ActionResult(false, "Delete control activated once. Deletion unverified. Inspect timestamp and neighboring messages with get_ui_tree. Never retry.")
    }

    private data class GateCheck(
        val call: GateCall,
        val target: GateTarget,
        val resolved: ResolvedTarget? = null,
    )

    private fun buildGateCall(call: ToolCall): GateCall {
        val x1 = call.numberArg("x1") ?: 0f
        val y1 = call.numberArg("y1") ?: 0f
        val x2 = call.numberArg("x2") ?: 0f
        val y2 = call.numberArg("y2") ?: 0f
        val distancePx = if (call.name == "swipe") {
            val size = GlidewishAccessibilityService.instance?.screenSizePx() ?: (1080 to 2400)
            hypot(((x2 - x1) / 1000f) * size.first, ((y2 - y1) / 1000f) * size.second)
        } else 0f
        return GateCall(
            name = call.name,
            text = call.args.optString("text", ""),
            url = call.args.optString("url", "").trim(),
            key = call.args.optString("key", "").trim(),
            toggleName = call.args.optString("name", "").trim(),
            toggleState = call.args.optString("state", "").trim().uppercase(Locale.ROOT),
            distancePx = distancePx,
            x1 = x1, y1 = y1, x2 = x2, y2 = y2,
        )
    }

    /**
     * Resolves what a tool call would really act on (real node labels, focused field,
     * toggle, URL) so the Kotlin gate never relies on the model's description.
     */
    private fun resolveGate(
        call: ToolCall,
        gc: GateCall,
        acc: GlidewishAccessibilityService,
        blockedApps: Set<String>,
    ): GateCheck {
        val topPkg = try {
            acc.topPackageName()
        } catch (_: Exception) {
            ""
        }
        val x = call.numberArg("x")
        val y = call.numberArg("y")
        var resolved: ResolvedTarget? = null
        val target = when (call.name) {
            "tap", "double_tap", "long_press" -> {
                if (x != null && y != null) resolved = acc.resolvePointTarget(x, y, blockedApps)
                val pkg = resolved?.packageName?.takeIf { it.isNotEmpty() } ?: topPkg
                GateTarget(
                    packageName = pkg,
                    appLabel = acc.appLabel(pkg),
                    labels = resolved?.labels.orEmpty(),
                    detail = resolved?.detail ?: "screen position (${x?.toInt() ?: 0}, ${y?.toInt() ?: 0})",
                    key = resolved?.key.orEmpty(),
                    ambiguous = resolved?.ambiguous == true,
                    partialRisky = resolved?.partialRisky == true,
                )
            }
            "tap_text" -> {
                val q = gc.text.trim()
                if (q.isNotEmpty()) resolved = acc.resolveTextTarget(q, blockedApps)
                val pkg = resolved?.packageName?.takeIf { it.isNotEmpty() } ?: topPkg
                GateTarget(
                    packageName = pkg,
                    appLabel = acc.appLabel(pkg),
                    labels = resolved?.labels.orEmpty(),
                    detail = resolved?.detail ?: "text target \"${q.take(80)}\"",
                    key = resolved?.key.orEmpty(),
                    ambiguous = resolved?.ambiguous == true,
                    partialRisky = resolved?.partialRisky == true,
                )
            }
            "swipe" -> {
                resolved = acc.resolvePointTarget(gc.x1, gc.y1, blockedApps)
                val pkg = resolved?.packageName?.takeIf { it.isNotEmpty() } ?: topPkg
                val startLabels = resolved?.labels.orEmpty()
                GateTarget(
                    packageName = pkg,
                    appLabel = acc.appLabel(pkg),
                    labels = startLabels,
                    detail = "swipe from (${gc.x1.toInt()}, ${gc.y1.toInt()}) to (${gc.x2.toInt()}, ${gc.y2.toInt()})" +
                        if (startLabels.isNotEmpty()) " over \"${startLabels.first().take(60)}\"" else "",
                    key = resolved?.key.orEmpty(),
                    sliderRisky = startLabels.any { RiskyActions.isRisky(it) },
                )
            }
            "set_toggle" -> {
                val toggle: ToggleInfo? = if (gc.toggleName.isNotEmpty()) {
                    try {
                        acc.inspectToggle(gc.toggleName)
                    } catch (_: Exception) {
                        null
                    }
                } else null
                val pkg = toggle?.packageName.orEmpty()
                val system = toggle == null || pkg.contains("systemui", true)
                GateTarget(
                    packageName = pkg,
                    appLabel = if (system) "Quick Settings" else acc.appLabel(pkg),
                    labels = listOfNotNull(toggle?.label?.takeIf { it.isNotBlank() }),
                    detail = "quick setting \"${gc.toggleName}\" to ${gc.toggleState}" +
                        (toggle?.isOn?.let { " (currently ${if (it) "On" else "Off"})" } ?: ""),
                    isSystemUi = system,
                    isQuickTile = PolicyRules.isQuickTile(gc.toggleName),
                    key = toggle?.key.orEmpty(),
                )
            }
            "type_text", "press_key" -> {
                val field: FieldState? = if (call.name == "type_text" || gc.isEnter) {
                    try {
                        acc.fieldState()
                    } catch (_: Exception) {
                        null
                    }
                } else null
                val pkg = field?.packageName?.takeIf { it.isNotEmpty() } ?: topPkg
                GateTarget(
                    packageName = pkg,
                    appLabel = acc.appLabel(pkg),
                    labels = listOfNotNull(field?.hint?.takeIf { it.isNotBlank() }),
                    detail = field?.let { "focused field \"${it.hint.ifBlank { "text field" }}\"" } ?: "focused field",
                    isAddressBar = field?.isAddressBar == true,
                    isSearchField = field?.isSearchField == true,
                    fieldText = field?.fieldText.orEmpty(),
                    key = field?.let { "field~${it.packageName}~${it.hint}~${it.isAddressBar}~${it.isSearchField}" }.orEmpty(),
                )
            }
            "open_url" -> GateTarget(
                packageName = topPkg,
                appLabel = acc.appLabel(topPkg),
                detail = "URL",
                url = gc.url,
            )
            "open_app" -> GateTarget(
                packageName = topPkg,
                appLabel = acc.appLabel(topPkg),
                detail = "app \"${call.args.optString("app").trim().take(80)}\"",
            )
            else -> GateTarget(packageName = topPkg, appLabel = acc.appLabel(topPkg))
        }
        return GateCheck(gc, target, resolved)
    }

    /** Speaker-only media could be an attacker's audio (H3). Headphones make it personal. */
    private fun audioUntrusted(): Boolean {
        return try {
            val audio = getSystemService(AudioManager::class.java) ?: return false
            if (!audio.isMusicActive) return false
            val headsetTypes = setOf(
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_USB_HEADSET,
            )
            val headset = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in headsetTypes }
            !headset
        } catch (_: Exception) {
            false
        }
    }

    /** Shows the local confirmation overlay for a gate CONFIRM verdict and verifies the target. */
    private suspend fun confirmGate(
        acc: GlidewishAccessibilityService,
        call: ToolCall,
        gc: GateCall,
        target: GateTarget,
        blockedApps: Set<String>,
        prompt: String,
    ): Pair<ActionResult?, ResolvedTarget?> {
        val overlay = confirmOverlay
            ?: return ActionResult(
                false,
                "Confirmation is required, but the safety overlay permission is not granted. Ask the user to allow \"Display over other apps\" in Glidewish.",
                0L
            ) to null
        val foreground = acc.foregroundSummary()
        val signature = acc.screenSignature()
        SessionBus.setStatus("Waiting for your confirmation…")
        SessionBus.log("Confirm action: ${call.name} ${target.promptLabel(gc.text).take(48)}")
        when (review(overlay, acc, "Confirm action", prompt, signature)) {
            ReviewResult.CANCELLED -> {
                SessionBus.log("Cancelled action: ${call.name}")
                return ActionResult(false, "The user cancelled the action. Do not retry unless they ask.", 0L) to null
            }
            ReviewResult.CHANGED -> return ActionResult(
                false,
                "The original screen could not be verified after approval. No action taken. Do not retry.",
                0L
            ) to null
            ReviewResult.ALLOWED -> Unit
        }
        if (GlidewishAccessibilityService.instance !== acc || screenIsHidden()) {
            return ActionResult(false, "The screen changed after approval. Inspect it again before acting.", 0L) to null
        }
        if (foreground != acc.foregroundSummary()) {
            return ActionResult(false, "The screen changed after approval. Inspect it again before acting.", 0L) to null
        }
        val fresh = resolveGate(call, gc, acc, blockedApps)
        if (target.key.isNotEmpty() && fresh.target.key != target.key) {
            return ActionResult(false, "The target control changed after approval. No action taken. Inspect the screen.", 0L) to null
        }
        requests.touch(SystemClock.elapsedRealtime())
        SessionBus.log("Approved action: ${call.name} ${target.promptLabel(gc.text).take(48)}")
        SessionBus.setStatus("Working on it…")
        return null to fresh.resolved
    }

    private suspend fun executeTool(call: ToolCall): ActionResult {
        val acc = GlidewishAccessibilityService.instance
            ?: return ActionResult(false, "The Glidewish accessibility service is not running", 0L)
        val readOnlyTool = call.name == "wait" || call.name == "get_ui_tree"
        // Live tool calls can precede the final user transcription chunks.
        // Wait briefly for the transcript, never infer authorization from tool arguments.
        if (!readOnlyTool) {
            // The model can start speaking a tool call a moment before the input
            // transcription chunk arrives; give the transcript a short chance to land.
            for (i in 0 until 20) {
                if (stopping || voiceStopped) break
                if (requests.isActive(SystemClock.elapsedRealtime()) && requests.text.isNotBlank()) break
                delay(90L)
            }
            if (stopping || voiceStopped) return ActionResult(false, "Cancelled. No action taken.", 0L)
            if (!requests.isActive(SystemClock.elapsedRealtime()) || requests.text.isBlank()) {
                SessionBus.log("Blocked: no active user request (${call.name})")
                return ActionResult(false, "Blocked: there is no active user request. Wait for the user's instruction.", 0L)
            }
        }
        val activeNow = SystemClock.elapsedRealtime()
        if (requests.isActive(activeNow)) requests.touch(activeNow)
        val policyRequest = requests.text.ifBlank { currentUserRequest }
        val proposed = if (call.name == "close_recent_task") {
            acc.recentAppName(call.args.optString("app").trim())
        } else null
        if (proposed != null && turnAwaitingReply) {
            for (attempt in 0 until 10) {
                if (stopping || voiceStopped) return ActionResult(false, "Cancelled. No card removed.")
                val text = currentUserRequest
                val named = TaskSafety.resolve(text, proposed, lastHomeApp, SystemClock.elapsedRealtime()) != null
                delay(if (named) 180L else 90L)
                if (named && text == currentUserRequest) break
            }
        }
        val request = policyRequest
        if (PrivacyRules.protectedCommand(request) && call.name in SCREEN_CHANGING_TOOLS) {
            dialogGrant = null
            return ActionResult(false, "Possible credential input. Let the user authenticate privately.")
        }
        val grant = dialogGrant
        if (call.name !in setOf("wait", "get_ui_tree")) dialogGrant = null
        val label = if (call.name == "tap_text") call.args.optString("text").trim().lowercase() else ""

        // Cheap eligibility checks run before any approval prompt so the user is never
        // asked to approve an action that the existing safety rules will refuse anyway.
        // Private screens are checked before resolution so hidden labels never reach a prompt.
        if (screenIsHidden() && isBlockedOnPrivateScreen(call)) {
            return ActionResult(
                false,
                "Protected screen. Stop until the user leaves it.",
                0L
            )
        }
        if (call.name in setOf("swipe", "scroll", "scroll_to", "long_press", "double_tap", "pinch") &&
            (acc.isRecentsVisible() || Regex("""(?i)\b(close|dismiss|remove)\b.*\b(background|recents|recent apps)\b""").containsMatchIn(currentUserRequest))) {
            return ActionResult(false, "Use close_recent_task for each requested app. Manual Recents gestures blocked.")
        }
        if (call.name in setOf("tap", "tap_text") && acc.isRecentsVisible() &&
            Regex("""(?i)\b(close|exit|quit|remove|dismiss)\b""").containsMatchIn(request)) {
            return ActionResult(false, "Manual task dismissal blocked. Use HOME for ordinary close.", 0L)
        }
        if (call.name == "tap" && acc.chatScreen()?.let { it.whatsapp || it.messageField } == true) {
            val x = call.numberArg("x")
            val y = call.numberArg("y")
            if (x != null && y != null && RiskyActions.isRisky(acc.labelAtNormalized(x, y).orEmpty()))
                return ActionResult(false, "Use tap_text with the exact visible button.")
        }
        if (label.startsWith("delete") && acc.chatScreen()?.whatsapp == true) {
            val ticketNow = selection
            if (ticketNow == null || ticketNow.expires <= SystemClock.elapsedRealtime()) {
                return ActionResult(false, "No active selection. Do not repeat a delete action.", 0L)
            }
        }

        // Central Kotlin security gate: every tool call is checked locally against what it
        // would really act on. Prompt wording alone can never bypass this.
        val gateLabel = label
        var gateResolved: ResolvedTarget? = null
        val gateBlockedApps = AppSettings.blockedApps(this)
        val gateCall = buildGateCall(call)
        val gateCheck = if (readOnlyTool) null else resolveGate(call, gateCall, acc, gateBlockedApps)
        val gateOwn = gateCheck != null && acc.ownAppInFront() && ToolGate.isOwnGesture(gateCall)
        val gateTarget = gateCheck?.let {
            if (gateOwn) it.target.copy(packageName = acc.packageName, appLabel = "Glidewish") else it.target
        }
        val gateLimitHit = if (!readOnlyTool && call.name in SCREEN_CHANGING_TOOLS && call.name != "wait") {
            requests.overActionLimit()
        } else false
        if (gateCheck != null && gateTarget != null) {
            val untrustedAudio = audioUntrusted()
            val confirmRisky = AppSettings.confirmRiskyActions(this)
            val verdict = ToolGate.verdict(
                gateCall, gateTarget, policyRequest, acc.packageName,
                audioUntrusted = untrustedAudio,
                overActionLimit = gateLimitHit,
                userBlocked = gateBlockedApps,
                confirmRiskyEnabled = confirmRisky,
            )
            if (verdict == Verdict.BLOCK) {
                SessionBus.log("Blocked unsafe ${call.name}")
                return ActionResult(
                    false,
                    "Blocked by Glidewish safety policy: this control is protected or does not match the checked target. Do not retry; inspect the screen or ask the user.",
                    0L
                )
            }
            gateResolved = gateCheck.resolved
            if (verdict == Verdict.CONFIRM) {
                val chatNow = try {
                    acc.chatScreen()
                } catch (_: Exception) {
                    null
                }
                val pendingAttach = attachment
                val attachmentSend = pendingAttach != null &&
                    gateLabel in setOf("send", "send message", "send document", "send file")
                val ticketNow = selection
                val everyone = call.args.optString("delete_scope").equals("everyone", true) ||
                    policyRequest.contains("for everyone", true)
                val willDeleteForMe = call.name == "tap_text" && gateLabel.startsWith("delete") &&
                    chatNow?.whatsapp == true && ticketNow != null && confirmRisky && !ticketNow.dialog &&
                    !everyone && gateLabel in setOf("delete", "delete message", "delete messages")
                val pendingGrant = grant != null && call.name == "tap_text" && grant.label == gateLabel
                // These specialized flows show their own, more detailed approval prompt.
                val specializedApproval = attachmentSend || willDeleteForMe || pendingGrant
                if (!specializedApproval) {
                    val prompt = ToolGate.prompt(gateCall, gateTarget, acc.packageName, untrustedAudio, gateLimitHit)
                    val (denied, fresh) = confirmGate(acc, call, gateCall, gateTarget, gateBlockedApps, prompt)
                    if (denied != null) return denied
                    if (fresh != null) gateResolved = fresh
                }
            }
        }
        val resolvedApp = if (proposed != null) {
            TaskSafety.resolve(request, proposed, lastHomeApp, SystemClock.elapsedRealtime())
                ?: return ActionResult(false, "No unambiguous removal target. Ask for the app name if removal was requested. Ordinary close uses HOME.", 0L)
        } else null
        if (call.name in setOf("open_app", "open_url", "type_text", "select_message", "tap", "tap_text")) lastHomeApp = null
        if (call.name in SCREEN_CHANGING_TOOLS && call.name != "wait" && !label.startsWith("delete")) selection = null
        val pending = attachment
        if (pending != null && label in setOf("send", "send message", "send document", "send file")) {
            return sendAttachment(pending, acc)
        }
        if (call.name in setOf("open_app", "open_url", "select_message", "type_text") ||
            (call.name == "press_key" && call.args.optString("key").uppercase() in setOf("HOME", "BACK", "RECENTS"))) {
            attachment = null
        }
        val sensitive = call.name == "tap_text" && RiskyActions.isRisky(label)
        val signature = if (sensitive) acc.screenSignature() else null
        val ticket = selection
        val requireConfirmation = AppSettings.confirmRiskyActions(this)
        if (grant != null && grant.label == label && signature != null) {
            val dialog = acc.chatScreen()
            val button = dialog?.button(label)
            if (dialog == null || button == null || !grant.consume(dialog.owner, dialog.window,
                    signature, label, SystemClock.elapsedRealtime()) || screenIsHidden() ||
                signature != acc.screenSignature() || !acc.clickNode(button))
                return ActionResult(false, "Confirmation no longer matches. Stop and inspect.")
            return ActionResult(true, "Approved final button activated once. Verify outcome. Never repeat.")
        }
        val prior = if (requireConfirmation && sensitive) acc.chatScreen() else null
        val priorLabels = prior?.contextLabels().orEmpty()
        if (ticket != null && label.startsWith("delete") && acc.chatScreen()?.whatsapp == true) {
            val everyone = call.args.optString("delete_scope").equals("everyone", true) ||
                request.contains("for everyone", true)
            if (requireConfirmation && !ticket.dialog && !everyone && label in setOf("delete", "delete message", "delete messages")) {
                return deleteForMe(call, acc, ticket, label)
            }
        }
        // Risky taps are confirmed once by the central gate above; dialog grants and local
        // deletion flows keep using their specialized verification.
        // Glidewish's Stop button is a touchable overlay: hide it (and any caption) while a
        // gesture runs so a tap/swipe on a control underneath reaches the app, not the pill.
        // Keep Stop available during long scroll batches when it is clear of the swipe path.
        val clearOfScroll = if (call.name == "scroll" || call.name == "scroll_to") {
            val metrics = resources.displayMetrics
            hud?.bounds()?.let {
                it.bottom < metrics.heightPixels * 0.25f || it.top > metrics.heightPixels * 0.75f ||
                    it.right < metrics.widthPixels * 0.15f || it.left > metrics.widthPixels * 0.85f
            } == true
        } else false
        val hidesOverlays = call.name in OVERLAY_HIDING_TOOLS && !clearOfScroll
        if (hidesOverlays) {
            hideOverlaysForAction()
            // Give WindowManager a moment to remove the touchable overlay window before
            // the gesture is dispatched, so the touch reaches the app underneath.
            delay(50L)
        }
        return try {
            kotlin.coroutines.coroutineContext.ensureActive()
            if (screenIsHidden() && isBlockedOnPrivateScreen(call)) {
                return ActionResult(false, "The screen became private before the action.", 0L)
            }
            if (signature != null && signature != acc.screenSignature()) {
                return ActionResult(false, "Screen changed before action. Stop and inspect.", 0L)
            }
            if (gateCheck != null && gateTarget != null && gateTarget.key.isNotEmpty() &&
                call.name in setOf("tap", "tap_text", "long_press", "double_tap")
            ) {
                val recheck = resolveGate(call, gateCall, acc, gateBlockedApps)
                if (recheck.target.key != gateTarget.key) {
                    return ActionResult(false, "The target control changed before acting. Stop and inspect.", 0L)
                }
                if (recheck.resolved != null) gateResolved = recheck.resolved
            }
            val outcome = when (call.name) {
                "point_at" -> {
                    val x = call.numberArg("x")
                    val y = call.numberArg("y")
                    if (x == null || y == null || x !in 0f..1000f || y !in 0f..1000f)
                        ActionResult(false, "Point needs visible screen coordinates", 0L)
                    else acc.pointAt(x, y)
                }
                "choose_document" -> chooseDocument(call, acc)
                "select_message" -> selectMessage(call, acc)
                "tap" -> {
                    val x = call.numberArg("x")
                    val y = call.numberArg("y")
                    if (x == null || y == null) ActionResult(false, "tap needs numeric x and y", 0L)
                    else if (acc.chatScreen()?.let { it.whatsapp || it.messageField } == true && RiskyActions.isRisky(acc.labelAtNormalized(x, y).orEmpty()))
                        ActionResult(false, "Use tap_text with the exact visible button after approval.")
                    else acc.tapNormalized(x, y)
                }

                "long_press" -> {
                    val x = call.numberArg("x")
                    val y = call.numberArg("y")
                    if (x == null || y == null) ActionResult(false, "long_press needs numeric x and y", 0L)
                    else if (acc.chatScreen()?.whatsapp == true)
                        ActionResult(false, "Use select_message with exact bubble text and order. Do not guess coordinates.")
                    else acc.longPressNormalized(x, y, call.numberArg("duration_ms")?.toLong() ?: 600L)
                }

                "double_tap" -> {
                    val x = call.numberArg("x")
                    val y = call.numberArg("y")
                    if (x == null || y == null) ActionResult(false, "double_tap needs numeric x and y", 0L)
                    else acc.doubleTapNormalized(x, y)
                }

                "pinch" -> {
                    val direction = call.args.optString("direction", "").trim().uppercase(Locale.ROOT)
                    if (direction != "IN" && direction != "OUT") {
                        ActionResult(false, "pinch direction must be IN or OUT", 0L)
                    } else {
                        acc.pinchNormalized(
                            call.numberArg("x") ?: 500f,
                            call.numberArg("y") ?: 500f,
                            direction == "IN"
                        )
                    }
                }

                "swipe" -> {
                    val x1 = call.numberArg("x1")
                    val y1 = call.numberArg("y1")
                    val x2 = call.numberArg("x2")
                    val y2 = call.numberArg("y2")
                    if (x1 == null || y1 == null || x2 == null || y2 == null) {
                        ActionResult(false, "swipe needs numeric x1, y1, x2, y2", 0L)
                    } else {
                        acc.swipeNormalized(x1, y1, x2, y2, call.numberArg("duration_ms")?.toLong() ?: 300L)
                    }
                }

                "scroll" -> {
                    val direction = call.args.optString("direction", "").trim().uppercase(Locale.ROOT)
                    val times = (call.numberArg("times")?.toInt() ?: 1).coerceIn(1, 10)
                    scrollTimes(acc, direction, times)
                }

                "scroll_to" -> {
                    val edge = call.args.optString("edge", "").trim().uppercase(Locale.ROOT)
                    scrollToEdge(acc, edge)
                }

                "tap_text" -> chatTap(label, acc, gateResolved)

                "set_toggle" -> {
                    val name = call.args.optString("name", "").trim()
                    val state = call.args.optString("state", "").trim().uppercase(Locale.ROOT)
                    if (name.isEmpty()) {
                        ActionResult(false, "set_toggle needs a toggle name", 0L)
                    } else if (state != "ON" && state != "OFF") {
                        ActionResult(false, "set_toggle state must be ON or OFF", 0L)
                    } else {
                        acc.setToggle(name, state == "ON")
                    }
                }

                "type_text" -> acc.typeText(call.args.optString("text", ""))

                "clear_text" -> acc.clearText()

                "press_key" -> {
                    val key = call.args.optString("key").trim()
                    val home = key.equals("HOME", true)
                    val leaving = if (home && !screenIsHidden()) acc.appBeforeHome() else null
                    val back = key.equals("BACK", true)
                    val snapshot = if (back && !screenIsHidden()) acc.screenSignature() else null
                    if (back && snapshot != null && !backGuard.allow(snapshot))
                        return ActionResult(false, "Back already attempted here. Inspect the current screen before navigating.", 0L)
                    val result = acc.pressKey(key)
                    if (back && result.ok) backGuard.record(snapshot)
                    if (home) {
                        lastHomeApp = leaving?.takeIf { result.ok }?.let { LastHomeApp(it, SystemClock.elapsedRealtime()) }
                    }
                    result
                }

                "volume" -> {
                    val direction = call.args.optString("direction", "").trim().uppercase(Locale.ROOT)
                    val steps = (call.numberArg("steps")?.toInt() ?: 2).coerceIn(1, 10)
                    acc.adjustVolume(direction, steps)
                }

                "open_app" -> acc.openApp(call.args.optString("app", ""))

                "open_url" -> acc.openUrl(call.args.optString("url", ""))

                "close_recent_task" -> {
                    val app = proposed ?: return ActionResult(false, "Missing target")
                    if (!turnAwaitingReply || request != currentUserRequest) return ActionResult(false, "Request changed. No card removed.", 0L)
                    val result = acc.closeRecentTask(app, request, lastHomeApp) {
                        !stopping && !voiceStopped && currentUserRequest == request
                    }
                    if (result.ok && resolvedApp != null) {
                        dismissed.add(resolvedApp.take(80))
                        lastHomeApp = null
                    }
                    result
                }

                "get_ui_tree" -> ActionResult(true, acc.dumpUiTree(), 0L)

                "wait" -> {
                    val seconds = (call.numberArg("seconds") ?: 1f).coerceIn(0.2f, 10f)
                    delay((seconds * 1000f).toLong())
                    ActionResult(true, "Waited ${"%.1f".format(seconds)}s", 100L)
                }

                else -> ActionResult(false, "Unknown tool: ${call.name}", 0L)
            }
            if (prior != null && outcome.ok && !(prior.whatsapp && label.startsWith("delete")) && prior.button(label) != null) {
                delay(350L)
                val dialog = if (screenIsHidden()) null else acc.chatScreen()
                if (dialog != null && dialog.owner == prior.owner && dialog.window != prior.window &&
                    request == currentUserRequest && turnAwaitingReply && !stopping) {
                    val target = dialog.confirmation(label, priorLabels)
                    if (target != null) {
                        dialogGrant = DialogGrant(dialog.owner, dialog.window, acc.screenSignature(),
                            target, SystemClock.elapsedRealtime() + 12000L)
                        return ActionResult(true, "Same action confirmation visible. Use tap_text $target once. Already approved locally.")
                    }
                }
            }
            outcome
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ActionResult(false, "Action failed: ${e.javaClass.simpleName}", 0L)
        } finally {
            if (hidesOverlays) restoreOverlaysAfterAction()
        }
    }

    private fun hideOverlaysForAction() {
        try {
            hud?.hide()
        } catch (_: Exception) {
        }
        try {
            captionOverlay?.hide()
        } catch (_: Exception) {
        }
        cancelCaptionHide()
    }

    private fun restoreOverlaysAfterAction() {
        if (stopping) return
        try {
            hud?.avoid(GlidewishAccessibilityService.instance?.recentTarget())
            hud?.show()
        } catch (_: Exception) {
        }
    }

    private fun isBlockedOnPrivateScreen(call: ToolCall): Boolean = when (call.name) {
        "tap", "choose_document", "select_message", "long_press", "double_tap", "pinch", "swipe", "scroll", "scroll_to",
        "tap_text", "set_toggle", "type_text", "clear_text", "get_ui_tree", "point_at", "close_recent_task" -> true
        "press_key" -> {
            val key = call.args.optString("key").trim().uppercase(Locale.ROOT)
            // System navigation/status actions can leave a private screen; content keys cannot.
            key !in PRIVATE_SCREEN_ALLOWED_KEYS
        }
        else -> false
    }

    private suspend fun scrollTimes(
        acc: GlidewishAccessibilityService,
        direction: String,
        times: Int,
    ): ActionResult {
        if (direction !in setOf("UP", "DOWN", "LEFT", "RIGHT")) {
            return ActionResult(false, "Unknown scroll direction: $direction. Use UP, DOWN, LEFT or RIGHT.", 150L)
        }
        return scrollBatch(acc, direction, times, null)
    }

    private suspend fun scrollToEdge(acc: GlidewishAccessibilityService, edge: String): ActionResult {
        val direction = when (edge) {
            "TOP" -> "DOWN"
            "BOTTOM" -> "UP"
            "START" -> "RIGHT"
            "END" -> "LEFT"
            else -> return ActionResult(false, "Unknown edge: $edge", 150L)
        }
        val limit = if (acc.hasScrollableContainer()) MAX_SCROLL_A11Y_STEPS else MAX_SCROLL_GESTURE_STEPS
        return scrollBatch(acc, direction, limit, edge)
    }

    private suspend fun scrollBatch(
        acc: GlidewishAccessibilityService, direction: String, limit: Int, edge: String?
    ): ActionResult {
        val initial = acc.chatScreen() ?: return ActionResult(false, "No active window")
        fun sample(): FeedFrame? {
            if (stopping || screenIsHidden() || GlidewishAccessibilityService.instance !== acc) return null
            val current = acc.chatScreen() ?: return null
            if (current.owner != initial.owner || current.window != initial.window) return null
            val signature = acc.screenSignature().takeUnless { it == "no-root" } ?: return null
            return FeedFrame(signature, current.loading)
        }
        var steps = 0
        fun incomplete(reason: String) = ActionResult(steps > 0,
            "$reason. $steps accepted scroll input(s). Edge unverified. Inspect current content.", 320L)
        for (i in 0 until limit) {
            var before = sample() ?: return incomplete("Window unavailable or changed")
            if (before.loading) {
                if (awaitFeed(null, read = ::sample) != FeedState.MOVED) return incomplete("Loading or window changed")
                before = sample() ?: return incomplete("Window unavailable or changed")
                if (before.loading) return incomplete("Still loading")
            }
            val accepted = if (edge != null && acc.hasScrollableContainer()) {
                acc.accessibilityScroll(edge == "BOTTOM" || edge == "END", edge == "START" || edge == "END")
            } else {
                acc.scrollDirection(direction).ok
            }
            if (accepted) steps++
            when (awaitFeed(before.signature, read = ::sample)) {
                FeedState.LOADING -> return incomplete("Still loading. Wait for new rows")
                FeedState.STALLED -> return incomplete("No movement after waiting")
                FeedState.STOP -> return incomplete("Window unavailable or changed")
                FeedState.MOVED -> if (!accepted) return incomplete("Content changed during a rejected input")
            }
        }
        return ActionResult(true, "Scrolled $direction $steps time(s). Check visible content before claiming an edge.", 320L)
    }

    private enum class ReviewResult { CANCELLED, CHANGED, ALLOWED }

    private suspend fun review(
        overlay: ConfirmOverlay, acc: GlidewishAccessibilityService,
        title: String, detail: String, signature: String
    ): ReviewResult {
        val original = acc.chatScreen() ?: return ReviewResult.CHANGED
        if (signature == "no-root" || screenIsHidden()) return ReviewResult.CHANGED
        val id = sessionId
        reviewing = true
        try {
            if (!overlay.confirm(title, detail)) return ReviewResult.CANCELLED
            val restored = awaitReviewReturn {
                if (stopping || sessionId != id || GlidewishAccessibilityService.instance !== acc)
                    return@awaitReviewReturn ReviewState.CHANGED
                if (screenIsHidden()) return@awaitReviewReturn ReviewState.PENDING
                val current = acc.chatScreen() ?: return@awaitReviewReturn ReviewState.PENDING
                if (current.owner == packageName && original.owner != packageName)
                    return@awaitReviewReturn ReviewState.PENDING
                if (current.owner != original.owner || current.window != original.window)
                    return@awaitReviewReturn ReviewState.CHANGED
                when (acc.screenSignature()) {
                    "no-root" -> ReviewState.PENDING
                    signature -> ReviewState.MATCH
                    else -> ReviewState.CHANGED
                }
            }
            if (restored) requests.touch(SystemClock.elapsedRealtime())
            return if (restored) ReviewResult.ALLOWED else ReviewResult.CHANGED
        } finally {
            if (id == sessionId) {
                reviewing = false
                screenCapture?.requestFrame()
            }
        }
    }

    private suspend fun maybeConfirmRisky(call: ToolCall, acc: GlidewishAccessibilityService, local: Boolean): ActionResult? {
        val label = when (call.name) {
            "tap_text" -> call.args.optString("text", "").trim()
            "tap" -> {
                val x = call.numberArg("x")
                val y = call.numberArg("y")
                if (x != null && y != null) acc.labelAtNormalized(x, y)?.trim().orEmpty() else ""
            }
            else -> ""
        }
        if (label.isEmpty() || !RiskyActions.isRisky(label)) return null
        val overlay = confirmOverlay
            ?: return ActionResult(
                false,
                "Confirmation is required for \"$label\", but the safety overlay permission is not granted. Ask the user to allow \"Display over other apps\" in Glidewish.",
                0L
            )
        val foreground = acc.foregroundSummary()
        val signature = acc.screenSignature()
        SessionBus.setStatus("Waiting for your confirmation…")
        SessionBus.log("Confirm action: $label")
        val scope = selection?.takeIf { label.startsWith("delete", true) }?.let {
            " (${it.order.lowercase()} visible match)"
        }.orEmpty()
        val prompt = if (local) "Delete this selected message for me only? Includes WhatsApp’s Delete for me step."
            else "Allow \"$label\" once, including its matching final confirmation in this app?"
        when (review(overlay, acc, "Confirm action$scope", prompt, signature)) {
            ReviewResult.CANCELLED -> {
                SessionBus.log("Cancelled action: $label")
                return ActionResult(false, "The user cancelled the action. Do not retry unless they ask.", 0L)
            }
            ReviewResult.CHANGED -> return ActionResult(false,
                "The original screen could not be verified after approval. No action taken. Do not retry.", 0L)
            ReviewResult.ALLOWED -> Unit
        }
        if (GlidewishAccessibilityService.instance !== acc || screenIsHidden()
            || foreground != acc.foregroundSummary() || signature != acc.screenSignature()
        ) {
            return ActionResult(false, "The screen changed. Inspect it again before requesting confirmation.", 0L)
        }
        SessionBus.log("Approved action: $label")
        SessionBus.setStatus("Working on it…")
        return null
    }

    private fun ToolCall.numberArg(name: String): Float? {
        if (!args.has(name)) return null
        val value = (args.opt(name) as? Number)?.toFloat() ?: return null
        return value.takeIf { it.isFinite() }
    }

    private fun describe(call: ToolCall): String = when (call.name) {
        "type_text" -> "type_text (${call.args.optString("text").length} chars)"
        "tap_text" -> "tap_text (${call.args.optString("text").length} chars)"
        "set_toggle" -> "set_toggle ${call.args.optString("name")} ${call.args.optString("state")}"
        "press_key" -> "press_key (${call.args.optString("key")})"
        "volume" -> "volume ${call.args.optString("direction")}"
        "pinch" -> "pinch ${call.args.optString("direction")}"
        "scroll" -> "scroll ${call.args.optString("direction")} x${call.numberArg("times")?.toInt() ?: 1}"
        "scroll_to" -> "scroll_to ${call.args.optString("edge")}"
        "close_recent_task" -> "close_recent_task (${call.args.optString("app")})"
        "get_ui_tree" -> "get_ui_tree"
        else -> call.name
    }

    private fun stopSession(finalStatus: String) {
        stopping = true
        finishHistory()
        SessionBus.finishSession(finalStatus)
        cleanup()
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun cleanup() {
        finishHistory()
        GlidewishAccessibilityService.instance?.clearPointer()
        sessionId++
        toolJob?.cancel()
        batches.clear()
        requests.reset()
        mainHandler.removeCallbacks(idleCheck)
        voiceStopped = false
        whileActing = ""
        attachment = null
        toolJob = null
        try {
            client?.close()
        } catch (_: Exception) {
        }
        client = null
        mainHandler.removeCallbacks(micGate)
        acting = false
        lastModelAudioAt = 0L
        unmuteNotBefore = 0L
        mic?.muted = !input.voice
        try {
            mic?.stop()
        } catch (_: Exception) {
        }
        mic = null
        repeatGuard.clear()
        backGuard.clear()
        loopGuard.clear()
        selection = null
        try {
            player?.stop()
        } catch (_: Exception) {
        }
        player = null
        try {
            screenCapture?.stop()
        } catch (_: Exception) {
        }
        screenCapture = null
        cancelCaptionHide()
        try {
            captionOverlay?.hide()
        } catch (_: Exception) {
        }
        captionOverlay?.release()
        captionOverlay = null
        synchronized(captionLock) {
            speaking = false
            captionBuffer.setLength(0)
        }
        try {
            hud?.hide()
        } catch (_: Exception) {
        }
        hud = null
        dialogGrant = null
        confirmOverlay = null
        reviewing = false
        privateScreenActive = false
    }

    override fun onDestroy() {
        stopping = true
        try {
            unregisterReceiver(screenOffReceiver)
        } catch (_: Exception) {
        }
        cleanup()
        scope.cancel()
        if (SessionBus.state.value.running) SessionBus.finishSession("Idle")
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSession("Idle")
        super.onTaskRemoved(rootIntent)
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Voice sessions",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shown while Glidewish is listening and controlling your phone."
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, VoiceAgentService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Glidewish")
            .setContentText(text)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun startForegroundCompat(text: String): Boolean {
        val notification = buildNotification(text)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        } else 0
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun updateNotification(text: String) {
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, buildNotification(text))
        } catch (_: Exception) {
        }
    }

    companion object {
        const val ACTION_START = "com.glidewish.app.action.START"
        const val ACTION_STOP = "com.glidewish.app.action.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "glidewish_session"
        private const val NOTIFICATION_ID = 1001
        private const val PRIVACY_HIDDEN_NOTICE =
            "Privacy notice: the user's current screen is marked private and has been hidden locally. " +
                "Do not guess its contents and do not try to interact with it. Sharing resumes automatically " +
                "once the user leaves it. Only if the user asks about the current screen, say you cannot see " +
                "it right now."
        private const val PRIVACY_RESUMED_NOTICE =
            "Privacy notice resolved: the user's screen is visible and being shared normally again. " +
                "Disregard the earlier private-screen notice; you can read and control the current screen."
        private const val TAG = "GlidewishService"
        private const val CAPTION_LINGER_MS = 1800L
        private const val LOOP_WINDOW_MS = 8000L
        private const val MAX_FRESH_FRAME_WAIT_MS = 900L
        private const val FRAME_POLL_MS = 120L
        private const val VISUAL_CHANGE_THRESHOLD = 4f
        private const val MIC_GATE_POLL_MS = 80L
        private const val MIC_AUDIO_TAIL_MS = 350L
        private const val SPEECH_DECISION_MAX_CHARS = 120
        private const val MIC_TURN_GRACE_MS = 120L
        private const val MIC_INTERRUPT_GRACE_MS = 250L
        private const val MAX_SCROLL_A11Y_STEPS = 12
        private const val MAX_SCROLL_GESTURE_STEPS = 10
        private const val BATCH_SKIPPED_NOTE =
            "This extra action was NOT executed: only one action runs per step so its result can be checked first. " +
                "Look at the fresh screenshot from the previous action, then call this action only if it is still needed."
        private const val UNCHANGED_NOTE =
            "The screen did not change after this action, so the tap probably missed or hit something inactive. " +
                "Do not claim it worked and do NOT repeat the same tap: re-check the screenshot and visible_controls (or get_ui_tree), then try a different target or report failure."
        private const val UNCHANGED_SWIPE_NOTE =
            "No movement verified. Check loading and wait for new content before deciding what to do. No edge confirmed."
        private const val DUPLICATE_NOTE =
            "This was an accidental duplicate of an action that just ran; it was skipped and not executed again. " +
                "Do not repeat it. Report the result of the first action only."
        private val SCREEN_CHANGING_TOOLS = setOf(
            "tap", "choose_document", "select_message", "long_press", "double_tap", "pinch", "swipe", "scroll", "scroll_to",
            "tap_text", "set_toggle", "type_text", "clear_text", "press_key", "open_app",
            "open_url", "close_recent_task", "wait"
        )
        // Actions that must never run twice for a single request (excludes read-only/polling tools).
        private val DEDUPED_TOOLS = SCREEN_CHANGING_TOOLS - "wait"
        private val SCROLL_TOOLS = setOf("swipe", "scroll", "scroll_to")
        private val PRIVATE_SCREEN_ALLOWED_KEYS = setOf(
            "HOME", "BACK", "RECENTS", "NOTIFICATIONS", "QUICK_SETTINGS",
            "DISMISS_SHADE", "POWER_MENU", "SPLIT_SCREEN", "LOCK_SCREEN",
            "MEDIA_PLAY_PAUSE"
        )
        // Tools that dispatch touch gestures: hide the touchable Stop button while they run
        // so controls underneath the pill can still be tapped/swiped (and so a long
        // scroll_to does not accidentally hit the overlay).
        private val OVERLAY_HIDING_TOOLS = setOf(
            "tap", "choose_document", "select_message", "long_press", "double_tap", "pinch", "swipe", "scroll", "scroll_to",
            "tap_text", "set_toggle", "type_text", "press_key", "close_recent_task"
        )

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, VoiceAgentService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, VoiceAgentService::class.java).setAction(ACTION_STOP)
            try {
                context.startService(intent)
            } catch (_: Exception) {
                context.stopService(Intent(context, VoiceAgentService::class.java))
            }
        }
    }
}
