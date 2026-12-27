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
import com.glidewish.app.agent.ChatConfirmation
import com.glidewish.app.agent.TodayChatScope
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
import com.glidewish.app.agent.GestureHistory
import com.glidewish.app.agent.OutcomeChecks
import com.glidewish.app.access.checkedOnDevice
import com.glidewish.app.agent.Calculation
import com.glidewish.app.agent.HoldTarget
import com.glidewish.app.agent.ToolSchema
import com.glidewish.app.audio.AudioPlayer
import com.glidewish.app.audio.MicCapture
import com.glidewish.app.live.GeminiLiveClient
import com.glidewish.app.live.LiveListener
import com.glidewish.app.live.ToolCall
import com.glidewish.app.overlay.CaptionOverlay
import kotlinx.coroutines.withTimeoutOrNull
import com.glidewish.app.agent.VoiceApproval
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
        input.paused -> "Paused · resume to continue"
        input.typing -> "Typing · microphone and screen uploads paused"
        input.muted -> "Mic muted · tap Aa to type"
        else -> "Listening"
    }
    private var captionOverlay: CaptionOverlay? = null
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
    private var gestures = GestureHistory()
    private var calculationStatus: ActionResult? = null
    private val loopGuard = ActionLoopGuard(LOOP_WINDOW_MS)
    @Volatile
    private var stopping = false
    @Volatile
    private var sessionId = 0L
    private var toolJob: Job? = null

    @Volatile private var queuedFrame = 0L
    private var coordinateFrameBaseline: Long? = null
    private data class PostActionCapture(val fresh: Boolean, val visualChanged: Boolean)

    // Gestures never mute input. Guard against speaker feedback on devices without AEC.
    private fun updateMic() {
        val capture = mic ?: return
        val now = SystemClock.elapsedRealtime()
        val tail = now < unmuteNotBefore || (lastModelAudioAt > 0 && now - lastModelAudioAt < MIC_AUDIO_TAIL_MS)
        val pending = pendingReview
        if (pending != null) {
            val wasListening = pending.listening
            // AudioPlayer includes a playback drain margin. An extra 350 ms here clipped short replies.
            val ready = pending.enableMic(player?.hasPendingAudio() == false && input.voice)
            if (ready && !wasListening) SessionBus.setStatus("Listening for yes or no")
            capture.muted = !ready
            return
        }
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
    @Volatile private var pendingReview: PendingReview<ToolCall>? = null
    private val reviewing get() = pendingReview != null
    private var askReview: ((String, PendingReview<ToolCall>) -> Unit)? = null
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
            ACTION_PAUSE -> setSessionPaused(true)
            ACTION_RESUME -> setSessionPaused(false)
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
        postActionFrame = false
        coordinateFrameBaseline = null
        input.muted = false
        input.typing = false
        input.paused = false
        capture.shouldEncode = {
            id == sessionId && !stopping && input.sharesScreen && client?.ready == true &&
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
            val pending = pendingReview
            if (id == sessionId && !stopping && input.voice && live?.ready == true &&
                (pending == null || pending.listening)) {
                pending?.audioSent = true
                live.sendAudio(chunk)
            }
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
                    if (muted) {
                        mic?.muted = true
                        client?.endAudioInput()
                    }
                    SessionBus.setStatus(listeningStatus())
                    updateNotification(listeningStatus())
                },
                onEditing = { editing ->
                    input.typing = editing
                    if (editing) {
                        mic?.muted = true
                        client?.endAudioInput()
                        cancelCurrentRequest()
                    } else {
                        updateMic()
                        screenCapture?.requestFrame()
                    }
                    if (!stopping) SessionBus.setStatus(if (turnAwaitingReply) "Working…" else listeningStatus())
                },
                canEdit = { client?.ready == true && !stopping && !input.paused },
                submit = { text ->
                    val accepted = id == sessionId && !acting && !stopping && !input.paused && input.typing &&
                        !PrivacyRules.protectedCommand(text) && client?.sendText(text) == true
                    if (accepted) acceptUserText(text)
                    accepted
                },
                onPause = ::setSessionPaused,
            ).also { it.show() }
            captionOverlay = CaptionOverlay(this) { hud?.bounds() }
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
        val base = Prompts.systemPrompt()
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

    @Volatile private var nextVideoAt = 0L
    @Volatile private var postActionFrame = false
    private fun handleFrame(id: Long, jpeg: ByteArray, policy: ScreenPrivacy, gate: FramePrivacyGate) {
        val live = client
        if (id != sessionId || stopping || !input.sharesScreen || live?.ready != true) return
        val now = SystemClock.elapsedRealtime()
        if (now < nextVideoAt && !postActionFrame) return
        val current = GlidewishAccessibilityService.instance?.privacy()
        val decision = gate.evaluate(now, false, current == policy, policy.blocked)
        if (decision == FrameDecision.HOLD) {
            // A window transition is not evidence that the destination is sensitive.
            // Never send pixels from a mismatched or blocked frame.
            if (policy.blocked || current?.blocked != false) live.sendVideo(privacyPlaceholder())
            nextVideoAt = now + 150L
            screenCapture?.requestFrame()
            return
        }
        if (decision == FrameDecision.PRIVATE) {
            postActionFrame = false
            nextVideoAt = now + 1000L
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
        if (input.sharesScreen && live.sendVideo(jpeg) && sessionId == id) {
            postActionFrame = false
            nextVideoAt = now + 1000L
            queuedFrame++
        }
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
        val enqueueBuffered = !reviewing && AppSettings.speakReplies(this)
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
        if (!input.acceptsTools || voiceStopped) return
        pendingReview?.let {
            if (it.asking) {
                it.played = true
                lastModelAudioAt = SystemClock.elapsedRealtime()
                player?.enqueue(pcm)
            }
            return
        }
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
        if (!input.voice) return
        acceptUserText(text)
    }

    private fun acceptUserText(text: String) {
        pendingReview?.let {
            if (input.voice) it.transcribe(text, SystemClock.elapsedRealtime())
            return
        }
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
        if (!turnAwaitingReply || gestures.localDeleteFinished) {
            // First transcription of a new request: remember it to tell answers from actions.
            gestures = GestureHistory()
            repeatGuard.clear()
            loopGuard.clear()
            requests.complete(SystemClock.elapsedRealtime())
            calculationStatus = null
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
        if (!input.acceptsTools || voiceStopped) return
        lastActivityAt = SystemClock.elapsedRealtime()
        // The model may say "sent" before the local action has even resumed.
        if (pendingReview?.asking == false) return
        pendingReview?.spoken?.append(text)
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
        if (!reviewing) commitSpeech()
    }

    override fun onTurnComplete() {
        if (!input.acceptsTools) return
        pendingReview?.let {
            synchronized(captionLock) { speaking = false }
            scheduleCaptionHide()
            if (it.asking) {
                if (it.endQuestion()) updateMic()
                else {
                    SessionBus.log("Approval stopped: could not verify the spoken question")
                    it.resolution.complete(null)
                }
            } else if (!it.resolution.isCompleted && !it.finishReplyTurn()) {
                it.resolution.complete(null)
            }
            return
        }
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

    private fun cancelCurrentRequest() {
        val unanswered = batches.filterKeys { it.isActive }.values.flatten()
        dialogGrant = null
        onInterrupted()
        voiceStopped = true
        if (unanswered.isNotEmpty()) client?.sendToolResponses(unanswered.map {
            it to JSONObject().put("ok", false).put("interrupted", true)
                .put("result", "The user took over. Stop this plan and wait for a new request.")
        })
    }

    private fun setSessionPaused(paused: Boolean) {
        if (stopping || !SessionBus.state.value.running || input.paused == paused) return
        input.paused = paused
        if (paused) {
            mic?.muted = true
            client?.endAudioInput()
            // Close an open editor before the paused state is shown.
            if (input.typing) hud?.hide()
            cancelCurrentRequest()
        } else {
            coordinateFrameBaseline = queuedFrame
            nextVideoAt = 0L
            screenCapture?.requestFrame()
            lastActivityAt = SystemClock.elapsedRealtime()
        }
        hud?.setPaused(paused)
        if (paused) hud?.show()
        updateMic()
        val status = listeningStatus()
        SessionBus.setPaused(paused, status)
        SessionBus.log(if (paused) "Paused by user" else "Resumed. Waiting for a new request.")
        updateNotification(status)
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

    private fun ToolCall.isSendRequest() = name == "tap_text" &&
        ChatChecks.actionName(args.optString("text")) == "send" && args.length() == 1

    override fun onToolCalls(calls: List<ToolCall>) {
        if (!input.acceptsTools) {
            client?.sendToolResponses(calls.map { it to JSONObject().put("ok", false)
                .put("result", "The user has control. Wait for a new request.") })
            return
        }
        // The original coroutine owns the tool mutex until consent and target revalidation finish.
        val pending = pendingReview
        if (pending != null || calls.any { it.name == "resolve_approval" }) {
            // Some Live turns repeat tap_text Send instead of using resolve_approval.
            // Treat only that exact single call as a continuation, never dispatch a second tap.
            val answer = calls.singleOrNull()?.takeIf {
                it.name == "resolve_approval" || (pending?.pendingSend == true && it.isSendRequest())
            }
            if (pending != null && answer != null && pending.resolve(answer)) return
            pending?.resolution?.complete(null)
            client?.sendToolResponses(calls.map { it to JSONObject().put("ok", false)
                .put("result", "No valid voice confirmation. Stop and wait for a new request.") })
            return
        }
        if (voiceStopped) {
            client?.sendToolResponses(calls.map { it to JSONObject().put("ok", false).put("result", "User stopped the task. Await a new request.") })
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
        for ((index, call) in calls.withIndex()) {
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
            val draftSend = call.name == "tap_text" && ChatChecks.actionName(call.args.optString("text")) == "send" &&
                attachment == null && !screenIsHidden() &&
                GlidewishAccessibilityService.instance?.chatScreen()?.let {
                    it.textChat && !it.draft.isNullOrBlank() && it.button("send") != null
                } == true
            val actionWindow = if (call.name in setOf("tap", "tap_text", "long_press", "double_tap"))
                GlidewishAccessibilityService.instance?.rootInActiveWindow?.windowId else null
            val loopReason = if (pendingDialog != null || draftSend) null else loopGuard.blockReason(
                call.name, argsMap, SystemClock.elapsedRealtime(), window = actionWindow)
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
            val dedupe = pendingDialog == null && !draftSend && call.name in DEDUPED_TOOLS && !isBack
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
            val requestHistory = gestures
            var review: PendingReview<ToolCall>? = null
            val batch = kotlin.coroutines.coroutineContext[Job]
            askReview = { prompt, pending ->
                review = pending
                pending.pendingSend = call.isSendRequest()
                responses.add(call to JSONObject().put("ok", false).put("approval_pending", true)
                    .put("question", prompt)
                    .put("result", "No action yet. Speak the question verbatim now, end your turn, then call resolve_approval alone after the user's reply."))
                for (extra in calls.drop(index + 1)) responses.add(extra to JSONObject().put("ok", false)
                    .put("result", "Skipped during approval."))
                client?.sendToolResponses(responses)
                responses.clear()
                if (batch != null) batches[batch] = emptyList()
            }
            val rawResult = try {
                executeTool(call)
            } finally {
                askReview = null
            }
            val result = if (call.name == "get_ui_tree" && screenIsHidden())
                ActionResult(false, "Protected screen. Tree withheld.") else rawResult
            kotlin.coroutines.coroutineContext.ensureActive()
            Log.i(TAG, "Executed ${call.name} -> ${result.ok}")
            if (call.name != "get_ui_tree") {
                val marker = if (result.uncertain) "?" else if (!result.ok) "✗" else if (result.verified) "✓" else "·"
                SessionBus.log("$marker ${result.message}")
            }
            val payload = JSONObject().put("ok", result.ok).put("result", result.message)
            if (attachment != null) payload.put("attachment", "Pending file selection. Never press Enter or send by coordinates. Verify preview then tap_text Send.")
            if (call.name == "open_app" && result.ok) dismissed.clear()
            if (call.name == "close_recent_task") {
                payload.put("already_dismissed", org.json.JSONArray(dismissed.toList()))
                if (!screenIsHidden() && acc != null && acc.isRecentsVisible())
                    payload.put("visible_recent_cards", org.json.JSONArray(acc.recentCardLabels()))
            }
            var observedChange: Boolean? = null
            if (tracked && result.expectScreenChange && (review == null || review?.confirmed == true) &&
                (result.ok || call.name == "select_message" || call.name == "tap_text")) {
                // Let the UI settle (keyboard, formatting toolbar, page or camera switch
                // transition), wait for a genuinely fresh frame, and push it to the model
                // together with grounded accessibility + visual screen feedback.
                val post = if (result.verified && !screenIsHidden()) {
                    // The tool verified its outcome locally. Return the new controls now,
                    // and wait for new pixels only if the next action needs coordinates.
                    coordinateFrameBaseline = queuedFrame
                    screenCapture?.requestFrame()
                    PostActionCapture(false, false)
                } else capturePostAction(beforeVisual, beforeUi, result.settleMs)
                payload.put("fresh_frame_queued", post.fresh)
                if (!post.fresh) payload.put("frame_warning", if (result.verified)
                    "Local outcome verified. Use the fresh visible controls for the next labeled action."
                    else "No new screenshot queued after settling. Inspect get_ui_tree before acting or claiming success.")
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
                                observedChange = changed
                                payload.put("screen_changed", changed)
                                payload.put("visual_changed", post.visualChanged)
                                if (!changed && !result.verified && call.name != "wait") {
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
            if (tracked && call.name != "wait") {
                val status = if (result.uncertain) "unverified"
                    else OutcomeChecks.status(result.ok, result.verified, observedChange)
                payload.put("verification", status)
                if (result.uncertain) {
                    requestHistory.pauseForVerification()
                    payload.put("note", "Stop. The required state was not confirmed. Do not submit, repeat or continue until a new user request.")
                } else if (status == "unverified") {
                    result.tapIdentity?.let(requestHistory::rememberUnverified)
                    payload.put("note", "Input dispatched, effect unknown. Inspect the screen. Do not repeat the input or claim success.")
                }
            }
            if (result.ok && !draftSend) {
                loopGuard.record(call.name, argsMap, SystemClock.elapsedRealtime(), result.point, actionWindow)
            }
            if (signature != null) {
                repeatGuard.record(signature, SystemClock.elapsedRealtime())
            }
            val pending = review
            if (pending != null) {
                val continuation = pending.resolution.await()?.call
                if (continuation != null) {
                    responses.add(continuation to payload)
                } else {
                    // No tool ID to answer. Give local feedback without injecting a synthetic
                    // user message into Gemini or allowing a second attempt.
                    turnAwaitingReply = false
                    requests.interrupt()
                    val note = when {
                        pending.asking -> "Stopped. Could not verify the spoken question."
                        !pending.answered -> "Stopped. No voice reply received."
                        !pending.confirmed -> "Stopped. No clear approval heard."
                        !result.ok && !result.uncertain -> "Action stopped. Could not verify the target."
                        result.uncertain || !result.verified -> "Action attempted. Check the result."
                        pending.pendingSend -> "New message appeared in the chat."
                        else -> "Action verified."
                    }
                    SessionBus.log(note)
                    showCaption(note)
                    scheduleCaptionHide()
                }
                break
            }
            responses.add(call to payload)
        }
        if (responses.isNotEmpty()) client?.sendToolResponses(responses)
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
        delay(minOf(100L, settleMs))
        val capture = screenCapture ?: return PostActionCapture(false, false)
        val settledAt = SystemClock.elapsedRealtime() + (settleMs - 100L).coerceAtLeast(0L)
        val beforeSeq = queuedFrame
        val deadline = settledAt + MAX_FRESH_FRAME_WAIT_MS
        var lastChangedTree: String? = null
        var visualChanged: Boolean
        postActionFrame = true
        try {
            while (true) {
                capture.requestFrame()
                delay(FRAME_POLL_MS)
                val fresh = queuedFrame > beforeSeq
                val afterUi = if (beforeUi != null) {
                    try {
                        if (screenIsHidden()) beforeUi else GlidewishAccessibilityService.instance?.screenSignature() ?: beforeUi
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
                if ((stableChange && (fresh || now >= settledAt)) || (now >= settledAt && fresh && visualChanged && !uiChanged) || now >= deadline) break
            }
        } finally {
            postActionFrame = false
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
        val signature: String, val expires: Long,
        val row: android.view.accessibility.AccessibilityNodeInfo, val dialog: Boolean = false,
        val toolbarOnly: Boolean = false,
    )
    private var lastHomeApp: LastHomeApp? = null
    private var selection: Selection? = null
    private val dismissed = linkedSetOf<String>()

    private suspend fun selectMessage(
        call: ToolCall, acc: GlidewishAccessibilityService, atomicDelete: Boolean = false,
        orderPreflighted: Boolean = false, knownRow: android.view.accessibility.AccessibilityNodeInfo? = null,
    ): ActionResult {
        selection = null
        val screen = acc.chatScreen() ?: return ActionResult(false, "Chat unavailable")
        val order = call.args.optString("order").uppercase(Locale.ROOT)
        val text = call.args.optString("text")
        if (!orderPreflighted && !ChatChecks.consistentOrder(currentUserRequest, order)) {
            return ActionResult(false, "Message order conflicts with the request. No selection made.")
        }
        val (target, row) = (if (knownRow == null) screen.pick(text, order) else screen.pickKnownRow(text, knownRow))
            ?: return ActionResult(false, "No unambiguous long-clickable message. Inspect the chat. Do not delete.")
        val before = screen.rows(text)
        if (!acc.holdChatMessage(row)) {
            return ActionResult(false, "Message selection rejected. Do not delete.")
        }
        var verifiedBubble: Bubble? = null
        var toolbarOnly = false
        val selected = OutcomeChecks.stable(true, attempts = 16) {
            val after = if (screenIsHidden()) null else acc.chatScreen()?.takeIf {
                screen.owner == it.owner && screen.window == it.window &&
                    (!it.whatsapp || it.button("delete") != null)
            }
            val marked = after?.selectionAfter(before, target, row)
            val byToolbar = if (atomicDelete && marked == null) after?.toolbarSelection(before, target, row) else null
            val current = marked ?: byToolbar
            toolbarOnly = byToolbar != null
            val stable = current != null && current == verifiedBubble
            verifiedBubble = current
            stable
        }
        if (!selected) {
            return ActionResult(false, "Could not verify the exact selected message. Stop. Do not delete or retry.")
        }
        val lifetime = if (toolbarOnly) 6000L else 90000L
        selection = Selection(screen.owner, screen.window, requireNotNull(verifiedBubble), order, acc.screenSignature(),
            SystemClock.elapsedRealtime() + lifetime, row, toolbarOnly = toolbarOnly)
        return ActionResult(true, "Verified one $order visible exact match selected. Check sender, timestamp and chat order before deletion.", verified = true)
    }

    private suspend fun deleteMyMessagesToday(
        call: ToolCall, acc: GlidewishAccessibilityService, request: String,
        history: GestureHistory, extraRisk: Boolean,
    ): ActionResult {
        val initial = acc.chatScreen()?.takeIf { it.whatsapp && it.hasChatComposer && !it.hasDelete }
            ?: return ActionResult(false, "Open the intended WhatsApp chat without a message selected.")
        if (extraRisk || !ChatConfirmation.allowsMyMessagesToday(request) ||
            !directChatStillAllowed(request, history) || history.attemptedChatAction(initial.owner, "delete"))
            return ActionResult(false, "Could not verify a new request to delete your messages from today in this chat.")

        val today = java.time.LocalDate.now()
        val header = initial.conversationHeader
        var removed = 0
        var unsupported = false
        var precedingKeys = emptySet<String>()
        fun current() = if (!directChatStillAllowed(request, history) || screenIsHidden() ||
            java.time.LocalDate.now() != today || GlidewishAccessibilityService.instance !== acc) null
            else acc.chatScreen()?.takeIf {
                it.owner == initial.owner && it.window == initial.window &&
                    (header == null || it.conversationHeader == header)
            }
        fun partial(reason: String) =
            ActionResult(false, "Verified $removed deletions for me. $reason", uncertain = removed > 0)
        fun complete() = if (unsupported) partial("Some messages with no selectable text still need review.")
            else ActionResult(true, "Verified $removed identifiable outgoing text messages from today deleted for me.",
                verified = true)
        suspend fun move(from: com.glidewish.app.access.ChatScreen, towardLatest: Boolean): Boolean {
            if (requests.overActionLimit()) return false
            val before = acc.screenSignature()
            if (!from.moveHistory(towardLatest)) return false
            return awaitFeed(before, read = {
                current()?.let { FeedFrame(acc.screenSignature(), it.loading) }
            }) == FeedState.MOVED
        }

        hideOverlaysForAction()
        return try {
            delay(50L)
            var page = current() ?: return partial("The chat or request changed.")
            // If today's divider is off-screen, start from this chat's latest edge and
            // walk toward older messages until WhatsApp exposes the date boundary.
            if (page.dayDividers(today).none { it.today }) {
                while (page.historyAtEdge(towardLatest = true) != true) {
                    if (!move(page, towardLatest = true)) return partial("Could not verify the latest end of the chat.")
                    page = current() ?: return partial("The chat or request changed.")
                }
                while (page.dayDividers(today).none { it.today }) {
                    if (page.historyAtEdge(towardLatest = true) == true &&
                        page.dayDividers(today).maxByOrNull { it.top }?.knownOlder == true)
                        return complete()
                    if (page.historyAtEdge(towardLatest = false) == true || !move(page, towardLatest = false))
                        return partial("Could not locate today's date divider.")
                    page = current() ?: return partial("The chat or request changed.")
                }
            }

            while (true) {
                val dates = page.dayDividers(today)
                val messages = page.dayMessages()
                val inScope = TodayChatScope.verifiedRows(messages.map { it.position }, dates, precedingKeys)
                if (inScope.isEmpty() && dates.none { it.today }) {
                    if (page.historyAtEdge(towardLatest = true) == true &&
                        dates.maxByOrNull { it.top }?.knownOlder == true) return complete()
                    return partial("Could not verify today's date after the chat moved.")
                }
                val outgoing = messages.filter { it.position in inScope && it.outgoing }
                unsupported = unsupported || outgoing.any { it.textTarget == null }
                val candidate = outgoing.firstOrNull { it.textTarget != null }
                precedingKeys = TodayChatScope.uniqueKeys(inScope)
                if (candidate != null) {
                    if (requests.overActionLimit()) return partial("The request reached its action limit.")
                    val (bubble, row) = requireNotNull(candidate.textTarget)
                    val wasAtLatest = page.historyAtEdge(towardLatest = true) == true
                    precedingKeys = precedingKeys - candidate.position.key
                    val select = call.copy(args = JSONObject().put("text", bubble.text).put("order", "UNIQUE"))
                    val selected = selectMessage(select, acc, atomicDelete = true, orderPreflighted = true, knownRow = row)
                    val ticket = selection
                    if (!selected.ok || ticket == null) return partial(selected.message)
                    val result = deleteForMe(
                        call, acc, ticket, "delete", direct = true, request, history, hudAlreadyHidden = true,
                        reserveTap = { removed > 0 || history.beginChatAction(initial.owner, "delete") },
                    )
                    if (!result.verified) return partial(result.message)
                    removed++
                    page = current() ?: return partial("The chat or request changed.")
                    if (wasAtLatest && inScope.size == 1 && dates.any { it.today } &&
                        page.dayDividers(today).none { it.today } && page.dayMessages().none { it.outgoing }) return complete()
                    continue
                }
                if (page.historyAtEdge(towardLatest = true) == true) return complete()
                if (!move(page, towardLatest = true))
                    return partial("Could not verify the rest of today's messages.")
                page = current() ?: return partial("The chat or request changed.")
            }
            @Suppress("UNREACHABLE_CODE")
            complete()
        } finally {
            if (history.attemptedChatAction(initial.owner, "delete")) history.finishLocalDelete()
            selection = null
            restoreOverlaysAfterAction()
        }
    }

    private suspend fun deleteMessage(
        call: ToolCall, acc: GlidewishAccessibilityService, request: String, history: GestureHistory,
        extraRisk: Boolean, continueSelection: Boolean,
    ): ActionResult {
        val chat = acc.chatScreen()?.takeIf { it.whatsapp }
            ?: return ActionResult(false, "Open the intended WhatsApp conversation before deleting a message.")
        if (AppSettings.confirmChat(this))
            return ActionResult(false, "Chat confirmation is on. Use select_message, then tap_text Delete.")
        if (!ChatConfirmation.direct(request, "delete", localDelete = true, extraRisk = extraRisk) ||
            !directChatStillAllowed(request, history)) {
            Log.i(TAG, "WhatsApp local delete stopped: request not eligible")
            return ActionResult(false, "Could not establish a clear, current Delete for me request. No deletion attempted.")
        }
        val batch = call.name == "delete_messages"
        val targetCalls = if (!batch) listOf(call) else {
            val items = call.args.optJSONArray("messages")
                ?: return ActionResult(false, "Supply the exact messages to delete.")
            if (items.length() < 2 || items.length() - 1 + requests.actions > RequestTracker.MAX_ACTIONS)
                return ActionResult(false, "This delete list exceeds the remaining action budget or needs at least two messages.")
            (0 until items.length()).map { index ->
                val item = items.optJSONObject(index)
                    ?: return ActionResult(false, "Each entry needs exact message text and an order.")
                call.copy(name = "delete_message", args = item)
            }
        }
        if (!ChatConfirmation.allowsLocalDeleteCount(request, targetCalls.size))
            return ActionResult(false, "The deletion count does not match the request. Use delete_messages for the complete requested list.")
        val conversationHeader = if (batch) chat.conversationHeader else null
        if (batch) {
            val targets = targetCalls.map {
                ChatChecks.DeleteTarget(it.args.optString("text"), it.args.optString("order").uppercase(Locale.ROOT))
            }
            val visible = targets.map { it.text }.distinct().associateWith(chat::rows)
            val duplicateOrderValid = targets.all {
                visible.getValue(it.text).size <= 1 || ChatChecks.consistentOrder(request, it.order)
            }
            if (selection != null || chat.hasDelete || !duplicateOrderValid ||
                !ChatChecks.canPlanDeletes(targets, visible))
                return ActionResult(false, "The complete list could not be verified in this chat. Nothing was deleted.")
        }
        val existing = selection?.takeIf {
            !it.dialog && it.owner == chat.owner && it.window == chat.window &&
                it.expires > SystemClock.elapsedRealtime() && ChatChecks.consistentOrder(request, it.order)
        }
        if (continueSelection && existing == null)
            return ActionResult(false, "No verified message selection to delete.")
        if (existing != null && !batch && !continueSelection && !ChatChecks.resumesSelection(
                existing.bubble, existing.order, call.args.optString("text"),
                call.args.optString("order").uppercase(Locale.ROOT),
            ))
            return ActionResult(false, "The delete request references a different message from the current selection.")
        if (existing == null && !chat.hasChatComposer)
            return ActionResult(false, "Open the chat with no message selected before choosing a new one.")
        if (history.attemptedChatAction(chat.owner, "delete"))
            return ActionResult(false, "This request already attempted deletion. Inspect the chat without repeating.")
        hideOverlaysForAction()
        return try {
            delay(50L)
            fun partial(verified: Int, result: ActionResult): ActionResult =
                if (!batch) result else result.copy(
                    message = "Verified $verified of ${targetCalls.size} deletions. ${result.message}",
                    uncertain = result.uncertain || verified > 0,
                )
            var verified = 0
            for ((index, targetCall) in targetCalls.withIndex()) {
                if (!directChatStillAllowed(request, history) || screenIsHidden() ||
                    acc.chatScreen()?.let { it.owner == chat.owner && it.window == chat.window &&
                        (conversationHeader == null || conversationHeader == it.conversationHeader) } != true ||
                    (index > 0 && requests.overActionLimit())) {
                    return partial(verified, ActionResult(false, "The chat, request or action budget changed. Stopped."))
                }
                val ticket = existing ?: run {
                    val selected = selectMessage(targetCall, acc, atomicDelete = true, orderPreflighted = batch)
                    if (!selected.ok) {
                        Log.i(TAG, "WhatsApp local delete stopped: selection failed")
                        return partial(verified, selected)
                    }
                    selection ?: return partial(verified, ActionResult(false, "Message selection expired."))
                }
                Log.i(TAG, "WhatsApp local delete: selection verified, opening toolbar action")
                val result = deleteForMe(
                    targetCall, acc, ticket, "delete", direct = true, request, history, hudAlreadyHidden = true,
                    reserveTap = { index > 0 || history.beginChatAction(chat.owner, "delete") },
                )
                if (!batch) return result
                if (!result.verified) return partial(verified, result)
                verified++
            }
            ActionResult(true, "Verified $verified messages deleted for me.", verified = true)
        } finally {
            if (history.attemptedChatAction(chat.owner, "delete")) history.finishLocalDelete()
            selection = null
            restoreOverlaysAfterAction()
        }
    }

    private suspend fun deleteForMe(
        call: ToolCall, acc: GlidewishAccessibilityService, ticket: Selection, label: String,
        direct: Boolean, request: String, history: GestureHistory, hudAlreadyHidden: Boolean = false,
        reserveTap: () -> Boolean = { true },
    ): ActionResult {
        fun requestStillAllowsDelete() = !direct || directChatStillAllowed(request, history)
        fun active() = if (GlidewishAccessibilityService.instance !== acc || stopping ||
            SystemClock.elapsedRealtime() >= ticket.expires || screenIsHidden()) null
            else acc.chatScreen()?.takeIf { it.whatsapp && it.owner == ticket.owner }
        fun selectedChat() = active()?.takeIf {
            val correctRow = it.stillSelected(ticket.bubble.text, ticket.row)
            val toolbarMatch = hudAlreadyHidden && ticket.toolbarOnly &&
                it.toolbarSelection(listOf(ticket.bubble), ticket.bubble, ticket.row) != null
            it.window == ticket.window && (correctRow || toolbarMatch) &&
                it.button("delete for me") == null
        }
        fun dialog(): DeleteDialog? {
            val screen = active() ?: return null
            if (screen.button("delete for me") == null) return null
            val signature = acc.screenSignature().takeUnless { it == "no-root" } ?: return null
            return DeleteDialog(screen.owner, screen.window, signature)
        }
        var matchesBefore = 0
        var survivors = emptySet<android.view.accessibility.AccessibilityNodeInfo>()
        var toolbarOpened = false
        var toolbarFailure = "Could not verify the selected message."
        var dialogVerified = false
        var overlaysHidden = false
        var denied: ActionResult? = null
        val done = try {
            LocalDeleteFlow.run(
                approve = {
                    if (direct) true else if (selectedChat()?.button(label) == null) false else {
                        denied = maybeConfirmRisky(call, acc, true)
                        denied == null
                    }
                },
                open = {
                    selection = null
                    if (!hudAlreadyHidden) {
                        hideOverlaysForAction()
                        overlaysHidden = true
                        delay(50L)
                    }
                    var previousButton: android.view.accessibility.AccessibilityNodeInfo? = null
                    val ready = OutcomeChecks.stable(true, attempts = 7, pause = { delay(70L) }) {
                        if (!requestStillAllowsDelete()) {
                            toolbarFailure = "The deletion request changed or expired."
                            return@stable false
                        }
                        val current = selectedChat()
                        val button = current?.button(label)
                        toolbarFailure = when {
                            current == null -> "The original message selection could not be verified."
                            button == null -> "The selected message's Delete button did not become available."
                            else -> "The Delete button did not settle after selection."
                        }
                        val same = button != null && button == previousButton
                        previousButton = button
                        same
                    }
                    val current = if (ready && requestStillAllowsDelete()) selectedChat() else null
                    val button = current?.button(label)
                    if (current != null && button != null && button == previousButton) {
                        if (!reserveTap()) {
                            toolbarFailure = "Delete was already attempted for this request."
                            return@run false
                        }
                        matchesBefore = current.rows(ticket.bubble.text).size
                        survivors = current.rowNodes(ticket.bubble.text) - ticket.row
                        toolbarOpened = acc.activateDeleteControl(button, label)
                        if (!toolbarOpened) toolbarFailure = "Android could not tap the verified Delete button."
                    }
                    toolbarOpened
                },
                read = ::dialog,
                clickLocal = { matched ->
                    dialogVerified = true
                    val current = active()
                    val approval = LocalDeleteApproval(matched.owner, matched.window, matched.signature, ticket.expires)
                    requestStillAllowsDelete() && current != null &&
                        approval.covers("delete for me", current.owner, current.window,
                        acc.screenSignature(), SystemClock.elapsedRealtime()) &&
                        current.button("delete for me")?.let { acc.activateDeleteControl(it, "delete for me") } == true
                },
                pause = { delay(150L) }
            )
        } finally {
            selection = null
            if (overlaysHidden) restoreOverlaysAfterAction()
        }
        denied?.let { return it }
        if (!done) {
            val reason = when {
                !toolbarOpened -> toolbarFailure
                !dialogVerified -> "Delete opened, but no stable Delete for me option was found."
                else -> "Delete for me could not be confirmed or activated."
            }
            Log.i(TAG, "WhatsApp local delete stopped: " + when {
                !toolbarOpened -> "toolbar action failed"
                !dialogVerified -> "local dialog missing"
                else -> "local dialog action failed"
            })
            return ActionResult(false, "$reason Stop and inspect. Do not retry.", uncertain = toolbarOpened)
        }
        val removed = OutcomeChecks.stable(true, attempts = 12) {
            val current = active()
            current != null && current.window == ticket.window && ChatChecks.localDeleteVerified(
                matchesBefore, current.rows(ticket.bubble.text).size, current.hasChatComposer, current.hasDelete,
                remainingRowsMatch = current.rowNodes(ticket.bubble.text) == survivors,
            )
        }
        return if (removed) ActionResult(true, "Verified the selected message disappeared after Delete for me.", verified = true)
        else ActionResult(true, "Delete for me was tapped once. Check the exact message before reporting deletion. Do not retry.",
            uncertain = true)
    }

    private fun directChatStillAllowed(request: String, history: GestureHistory) =
        !voiceStopped && !stopping && history === gestures && requests.text == request &&
            requests.isActive(SystemClock.elapsedRealtime()) &&
            !AppSettings.confirmChat(this) && !audioUntrusted()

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
        SessionBus.setStatus("Review the file and recipient")
        val detail = "Send “${target.filename}” to “${target.recipient}” on WhatsApp?"
        when (review(acc, detail, signature)) {
            ReviewResult.CANCELLED -> return ActionResult(false, "No voice confirmation. Stop without retrying.")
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
        pendingSend: ChatChecks.PendingSend? = null,
    ): ActionResult {
        val screen = acc.chatScreen()
            ?: return if (resolved != null && !RiskyActions.isRisky(label)) acc.tapResolved(resolved)
            else ActionResult(false, "Active window unavailable")
        if (pendingSend != null && (!pendingSend.matches(
                screen.owner, screen.window, screen.draft,
                resolved?.clickable?.let { it == screen.button(label) } == true,
            ) || (pendingSend.header != null && pendingSend.header != screen.conversationHeader) ||
                pendingSend.quote != screen.signalQuote()))
            return ActionResult(false, "Chat, draft, quote or Send control changed. No message sent.", 0L)
        val send = label == "send" || label == "send message"
        val delete = label.startsWith("delete")
        val ticket = selection
        if (!screen.whatsapp && !(send && screen.messageField) && !(delete && ticket != null)) {
            return if (resolved != null) acc.tapResolved(resolved)
            else ActionResult(false, "No unique visible target. Inspect controls.")
        }
        if (screen.whatsapp && !send && !delete && Regex("""\b(send|delete)\b""").containsMatchIn(label)) {
            return ActionResult(false, "Inspect the exact Send or Delete control. No fuzzy matching.")
        }
        if (!send && !delete) {
            return if (resolved != null) acc.tapResolved(resolved)
            else ActionResult(false, "No unique visible target. Inspect controls.")
        }
        val button = screen.button(label) ?: return ActionResult(false, "No unique enabled exact button. Stop.")
        if (send) {
            val target = pendingSend
                ?: return ActionResult(false, "Cannot verify a single nonempty draft. Do not send.")
            val draft = target.draft
            val before = screen.rows(draft)
            if (button != resolved?.clickable || !acc.activateButton(button, label))
                return ActionResult(false, "Send control unavailable or rejected. Do not repeat.")
            val appeared = OutcomeChecks.stable(true, attempts = 16) {
                val after = if (screenIsHidden()) null else acc.chatScreen()
                after != null && after.owner == screen.owner && after.window == screen.window &&
                    ChatChecks.appeared(draft, after.draft, before, after.rows(draft)) &&
                    (target.quote == null || (after.signalQuote() == null && after.signalSentWithQuote(draft, target.quote)))
            }
            if (appeared && target.quote != null) {
                gestures.finishQuotedReply()
                return ActionResult(true, "Verified the outgoing reply contains the requested quote. Delivery unknown.", verified = true)
            }
            return if (appeared) ActionResult(true, "Draft cleared and one additional matching bubble appeared. Delivery unknown.", verified = true)
                else ActionResult(false, "Send tapped once. Sending unverified. Do not retry.", uncertain = true)
        }
        selection = null
        if (ticket == null || ticket.owner != screen.owner || ticket.window != screen.window ||
            ticket.expires < SystemClock.elapsedRealtime() || ticket.signature != acc.screenSignature() ||
            (!ticket.dialog && !screen.verified(ticket.bubble))) {
            return ActionResult(false, "No current verified message selection. No deletion attempted.")
        }
        if (button != resolved?.clickable || !acc.activateButton(button, label))
            return ActionResult(false, "Delete control unavailable or rejected.")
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

    private suspend fun quoteSignalMessage(call: ToolCall, acc: GlidewishAccessibilityService): ActionResult {
        val history = gestures
        val chat = acc.chatScreen()?.takeIf { it.signal && it.textChat }
            ?: return ActionResult(false, "Open the intended Signal text chat before quoting a message.")
        val text = call.args.optString("text")
        val order = call.args.optString("order").uppercase(Locale.ROOT)
        if (order != "UNIQUE" && !ChatChecks.consistentOrder(requests.text, order))
            return ActionResult(false, "The quoted message order conflicts with the request.")
        val (_, row) = chat.signalMessage(text, order)
            ?: return ActionResult(false, "Could not identify one exact visible Signal message to quote. No reply sent.")
        if (chat.signalQuote() != text && !acc.swipeSignalReply(text, order, row))
            return ActionResult(false, "Could not swipe the verified Signal message. No reply sent.")
        val expected = ChatChecks.VerifiedQuote(chat.owner, chat.window, text)
        val attached = OutcomeChecks.stable(true, attempts = 8) {
            val current = if (screenIsHidden()) null else acc.chatScreen()
            history === gestures && current != null && expected.matches(current.owner, current.window, current.signalQuote())
        }
        if (!attached) return ActionResult(false, "Could not verify the original message in Signal's quote preview. Do not send a plain reply.")
        history.quote = expected
        return ActionResult(true, "Verified the exact Signal quote is attached. Now type the reply, then tap Send.", verified = true)
    }

    private data class GateCheck(
        val call: GateCall,
        val target: GateTarget,
        val resolved: ResolvedTarget? = null,
        val editor: FieldState? = null,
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
        if (call.name == "type_text") {
            acc.keypad()?.let { pad ->
                return GateCheck(gc, GateTarget(
                    packageName = pad.owner, appLabel = acc.appLabel(pad.owner),
                    detail = "calculator formula", key = "formula~${pad.owner}~${pad.window}~${pad.formula}"
                ))
            }
        }
        val topPkg = try {
            acc.topPackageName()
        } catch (_: Exception) {
            ""
        }
        val x = call.numberArg("x")
        val y = call.numberArg("y")
        var resolved: ResolvedTarget? = null
        var editor: FieldState? = null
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
            "delete_message", "delete_messages", "delete_my_messages_today" -> GateTarget(
                packageName = topPkg, appLabel = acc.appLabel(topPkg), labels = listOf("delete"),
            )
            "swipe" -> {
                resolved = acc.resolvePointTarget(gc.x1, gc.y1, blockedApps, adjust = false)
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
            "type_text", "clear_text", "press_key" -> {
                val field: FieldState? = if (call.name != "press_key" || gc.isEnter) {
                    try {
                        acc.fieldState()
                    } catch (_: Exception) {
                        null
                    }
                } else null
                editor = field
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
        return GateCheck(gc, target, resolved, editor)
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

    /** Asks for voice confirmation for a gate CONFIRM verdict and verifies the target. */
    private suspend fun confirmGate(
        acc: GlidewishAccessibilityService,
        call: ToolCall,
        gc: GateCall,
        target: GateTarget,
        blockedApps: Set<String>,
        prompt: String,
    ): Pair<ActionResult?, ResolvedTarget?> {
        val foreground = acc.foregroundSummary()
        val signature = acc.screenSignature()
        SessionBus.setStatus("Waiting for your confirmation…")
        SessionBus.log("Confirm action: ${call.name} ${target.promptLabel(gc.text).take(48)}")
        when (review(acc, prompt, signature)) {
            ReviewResult.CANCELLED -> {
                SessionBus.log("Cancelled action: ${call.name}")
                return ActionResult(false, "Voice confirmation was cancelled or unavailable. No action taken. Wait for a new request.", 0L) to null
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

    private data class CalculatorInput(val pad: GlidewishAccessibilityService.Keypad, val buttonId: String?)

    private suspend fun enterCalculation(
        task: Calculation, initial: GlidewishAccessibilityService.Keypad,
        acc: GlidewishAccessibilityService, request: String
    ): ActionResult {
        fun stop(reason: String) = ActionResult(false, "$reason Stop. Do not retry or clear the calculator.", 0L)
        var pad = initial
        var expected = Calculation.normalizeDisplay(pad.formula)
        var justCleared = false
        var useDigitKeys = false
        val start = gestures
        for (step in 0..task.expression.length + 1) {
            if (start !== gestures || request != requests.text || screenIsHidden()) return stop("Request or screen changed.")
            if (expected == "0") expected = ""
            val next = task.nextInput(expected, step == 0 || justCleared, step == 0 && Regex("""(?i)\bclear\b""").containsMatchIn(request))
                ?: return stop("Unexpected calculator entry.")
            val number = next.all { it.isDigit() }
            var applied = if (number && !useDigitKeys) {
                executeTool(ToolCall("", "type_text", JSONObject().put("text", next)), CalculatorInput(pad, null))
            } else null
            if (applied?.keypadFallback == true) {
                delay(350)
                if (start !== gestures || request != requests.text || screenIsHidden() || acc.keypad() != pad)
                    return stop("Calculator changed after paste refusal.")
                useDigitKeys = true
                applied = null
            }
            val key = if (number && useDigitKeys) next.take(1) else next
            if (applied == null) {
                val (id, label) = pad.buttons[key] ?: return stop("Key unavailable.")
                applied = executeTool(ToolCall("", "tap_text", JSONObject().put("text", label)), CalculatorInput(pad, id))
            }
            if (!applied.ok) return stop("Calculator input was not confirmed.")
            justCleared = key == "clear"
            expected = when (key) {
                "clear" -> ""
                "=" -> task.answer
                else -> expected + key
            }
            var confirmed = false
            for (attempt in 0..9) {
                delay(if (attempt == 0) 240L else 100L)
                if (stopping || voiceStopped || start !== gestures || request != requests.text || screenIsHidden())
                    return stop("Interrupted.")
                val updated = acc.keypad() ?: continue
                if (updated.owner != initial.owner || updated.window != initial.window) return stop("Window changed.")
                val display = Calculation.normalizeDisplay(updated.formula)
                if (display == expected || (key == "clear" && display == "0") ||
                    (key == "=" && display == task.expression && updated.result.removePrefix("=") == task.answer)) {
                    pad = updated
                    confirmed = true
                    break
                }
            }
            if (!confirmed) return stop("Display did not verify step $step.")
            if (key == "=") return ActionResult(true, "Calculator display verified: ${task.answer}. Finished. Do not repeat.", 200L, verified = true)
        }
        return stop("Step limit.")
    }

    private suspend fun executeTool(call: ToolCall, required: CalculatorInput? = null): ActionResult {
        if (!input.acceptsTools) return ActionResult(false, "The user has control. Wait for a new request.", 0L)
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
        val history = gestures
        if (!readOnlyTool && history.blocks(null)) {
            return ActionResult(false, "Previous state unconfirmed. Wait for a new user request.", 0L)
        }
        if (!readOnlyTool && history.replayDetected) {
            return ActionResult(false, "Repeated sequence stopped. Inspect the result and wait for a new user instruction.", 0L)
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
        if (call.name in POSITION_TOOLS) {
            val baseline = coordinateFrameBaseline
            if (baseline != null) {
                val fresh = withTimeoutOrNull(MAX_FRESH_FRAME_WAIT_MS) {
                    while (queuedFrame <= baseline && input.acceptsTools && !screenIsHidden()) {
                        screenCapture?.requestFrame()
                        delay(FRAME_POLL_MS)
                    }
                    queuedFrame > baseline
                } == true
                if (!fresh || !input.acceptsTools || screenIsHidden())
                    return ActionResult(false, "No fresh safe screenshot for those coordinates. Inspect the UI tree or use an exact label.", 0L)
                coordinateFrameBaseline = null
            }
        }
        if (required == null && !readOnlyTool) {
            calculationStatus?.let {
                return ActionResult(false, "No further input sent. ${it.message}", 0L, expectScreenChange = false)
            }
            if (call.name == "press_key" && Calculation.blocksNavigation(policyRequest, call.args.optString("key"))) {
                return ActionResult(false, "Stay on the calculator. Inspect the keypad and continue from the visible expression. Do not reopen or clear.", 0L)
            }
            if (Calculation.keypadAction(call.name)) {
                val task = Calculation.parse(policyRequest)
                val math = Calculation.isArithmetic(policyRequest)
                val pkg = acc.rootInActiveWindow?.packageName?.toString() ?: acc.topPackageName()
                val calculatorApp = pkg.contains("calculator", true) || acc.appLabel(pkg).equals("Calculator", true)
                val pad = if (math || calculatorApp) acc.keypad() else null
                val calculatorRequest = policyRequest.contains("calculator", true) && math
                val calculatorInput = (calculatorApp || pad != null) && math
                if ((task != null || calculatorInput || calculatorRequest) && (task == null || pad == null)) {
                    Log.i(TAG, "Calculation paused. Parsed=${task != null} keypad=${pad != null}")
                    val paused = ActionResult(false, "Could not verify the request and keypad together. No input. Stop and ask for a fresh calculation.", 0L)
                    calculationStatus = paused
                    return paused
                }
                if (task != null && pad != null) {
                    calculationStatus = ActionResult(false, "Calculation interrupted. Wait for a new request.", 0L)
                    val result = enterCalculation(task, pad, acc, policyRequest)
                    if (history === gestures) calculationStatus = result
                    return result
                }
            }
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
        val continueLocalDelete = call.name == "tap_text" && ChatChecks.localDeleteLabel(label) &&
            !AppSettings.confirmChat(this) && grant == null && selection?.dialog == false &&
            call.args.optString("delete_scope").lowercase() in setOf("", "me") &&
            !policyRequest.contains("for everyone", true) && acc.chatScreen()?.whatsapp == true
        val localDelete = call.name in setOf("delete_message", "delete_messages") || continueLocalDelete
        val gateLabel = label
        var directChat = false
        var pendingSend: ChatChecks.PendingSend? = null
        var gateResolved: ResolvedTarget? = null
        val gateBlockedApps = AppSettings.blockedApps(this)
        // A verified local-delete intent resolves inside its own flow. The generic tap
        // search can disqualify the toolbar before that flow even sees the selection.
        val gateTool = if (continueLocalDelete) call.copy(name = "delete_message") else call
        val gateCall = buildGateCall(gateTool)
        val gateCheck = if (readOnlyTool) null else resolveGate(gateTool, gateCall, acc, gateBlockedApps)
        if (required != null && (gateCheck?.resolved?.clickable?.viewIdResourceName != required.buttonId ||
                gateCheck?.target?.packageName != required.pad.owner || acc.keypad() != required.pad))
            return ActionResult(false, "Calculator key changed.")
        if (call.name in setOf("tap", "tap_text", "double_tap", "long_press") &&
            gateCheck?.resolved?.let { ChatChecks.actionName(it.matchedLabel) in setOf("send", "delete") } == true &&
            (call.name != "tap_text" || !ChatChecks.sameButton(label, gateCheck.resolved.matchedLabel)) &&
            acc.chatScreen()?.let { it.whatsapp || it.messageField } == true)
            return ActionResult(false, "Use tap_text with the exact chat action. No input sent.", 0L)
        if (!localDelete && call.name in setOf("tap", "tap_text", "long_press", "double_tap") &&
            (gateCheck?.resolved?.ambiguous == true ||
                (gateCheck?.resolved == null && call.name == "tap_text" && RiskyActions.isRisky(label)))) {
            return ActionResult(false, "Missing or ambiguous control. Inspect the latest screen and choose a unique visible target.", 0L)
        }
        val tapIdentity = gateCheck?.resolved?.takeIf {
            required == null && grant == null && call.name in setOf("tap", "tap_text", "long_press", "double_tap")
        }?.let {
            val kind = if (call.name == "tap_text") "tap" else call.name
            val control = it.clickable
            val location = if (control != null) "${control.windowId}/${control.hashCode()}" else "${it.tapX}/${it.tapY}"
            "$kind/${it.packageName}/$location"
        }
        if (!readOnlyTool && history.blocks(tapIdentity)) {
            return ActionResult(false, "This input was already dispatched with an unknown result. Inspect without repeating.", 0L)
        }
        val gateOwn = gateCheck != null && acc.ownAppInFront() && ToolGate.isOwnGesture(gateCall)
        val gateTarget = gateCheck?.let {
            if (gateOwn) it.target.copy(packageName = acc.packageName, appLabel = "Glidewish") else it.target
        }
        val gateLimitHit = if (!readOnlyTool && call.name in SCREEN_CHANGING_TOOLS && call.name != "wait") {
            requests.overActionLimit()
        } else false
        if (gateCheck != null && gateTarget != null) {
            val untrustedAudio = audioUntrusted()
            val verdict = ToolGate.verdict(
                gateCall, gateTarget, policyRequest, acc.packageName,
                audioUntrusted = untrustedAudio,
                overActionLimit = gateLimitHit,
                userBlocked = gateBlockedApps,
            )
            if (verdict == Verdict.BLOCK) {
                SessionBus.log("Blocked unsafe ${call.name}")
                return ActionResult(
                    false,
                    "Blocked by Glidewish safety policy: this control is protected or does not match the checked target. Do not retry; inspect the screen or ask the user.",
                    0L
                )
            }
            if (call.name == "delete_my_messages_today") {
                return deleteMyMessagesToday(
                    call, acc, policyRequest, history, untrustedAudio || gateLimitHit || attachment != null,
                )
            }
            if (localDelete) {
                return deleteMessage(call, acc, policyRequest, history,
                    extraRisk = untrustedAudio || gateLimitHit || attachment != null,
                    continueSelection = continueLocalDelete)
            }
            gateResolved = gateCheck.resolved
            // Validate before requesting approval. Keep this attempt consumed even if
            // the review is cancelled, the screen changes or the app rejects the input.
            val chatAction = ChatChecks.actionName(gateLabel)
            if (call.name == "tap_text" && chatAction in setOf("send", "delete") && grant?.label != gateLabel) {
                val chat = acc.chatScreen() ?: return ActionResult(false, "Active screen unavailable.", 0L)
                if (chat.whatsapp || (chatAction == "send" && chat.messageField)) {
                    val button = chat.button(gateLabel)
                    if (button == null || button != gateResolved?.clickable || chat.owner != gateResolved.packageName)
                        return ActionResult(false, "Cannot verify a unique chat control. No action taken.", 0L)
                    if (chatAction == "send" && attachment == null) {
                        val draft = chat.draft?.takeIf { it.isNotBlank() }
                            ?: return ActionResult(false, "No verified draft. Nothing sent.", 0L)
                        val quote = chat.signalQuote()
                        if (chat.signal && ChatConfirmation.needsQuotedReply(policyRequest) && !history.quotedReplySent &&
                            history.quote?.matches(chat.owner, chat.window, quote) != true)
                            return ActionResult(false, "No verified quote attached. Use quote_message for the requested Signal message before sending.", 0L,
                                expectScreenChange = false)
                        pendingSend = ChatChecks.PendingSend(chat.owner, chat.window, draft, chat.conversationHeader, quote)
                    }
                    if (chatAction == "delete" && selection?.let {
                            it.owner == chat.owner && it.window == chat.window &&
                                (it.dialog || chat.stillSelected(it.bubble.text, it.row))
                        } != true) return ActionResult(false, "Selection changed. Nothing deleted.", 0L)
                    val localDelete = chat.whatsapp && selection?.dialog == false &&
                        call.args.optString("delete_scope").lowercase() in setOf("", "me")
                    directChat = ChatConfirmation.direct(
                        policyRequest, chatAction,
                        textChat = pendingSend != null && chat.textChat,
                        localDelete = localDelete,
                        enabled = AppSettings.confirmChat(this),
                        extraRisk = untrustedAudio || gateLimitHit ||
                            !requests.isActive(SystemClock.elapsedRealtime()) || attachment != null,
                    )
                    val sendTarget = pendingSend
                    if (sendTarget != null && chat.textChat) {
                        if (!history.beginTextSend(sendTarget, policyRequest))
                            return ActionResult(false, "This draft was already attempted or another distinct message was not requested. No message sent.", 0L,
                                expectScreenChange = false)
                    } else if (!history.beginChatAction(chat.owner, gateLabel)) {
                        return ActionResult(false, "Already attempted this chat action. Do not retry. Wait for a new user request.", 0L)
                    }
                }
            }
            if (!directChat && (verdict == Verdict.CONFIRM || pendingSend != null)) {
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
                    chatNow?.whatsapp == true && ticketNow != null && !ticketNow.dialog &&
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
        if (grant != null && grant.label == label && signature != null) {
            val dialog = acc.chatScreen()
            val button = dialog?.button(label)
            if (dialog == null || button == null || !grant.consume(dialog.owner, dialog.window,
                    signature, label, SystemClock.elapsedRealtime()) || screenIsHidden() ||
                signature != acc.screenSignature() || !acc.clickNode(button))
                return ActionResult(false, "Confirmation no longer matches. Stop and inspect.")
            return ActionResult(true, "Approved final button activated once. Verify outcome. Never repeat.")
        }
        val prior = if (sensitive && !directChat) acc.chatScreen() else null
        val priorLabels = prior?.contextLabels().orEmpty()
        if (ticket != null && label.startsWith("delete") && acc.chatScreen()?.whatsapp == true) {
            val everyone = call.args.optString("delete_scope").equals("everyone", true) ||
                request.contains("for everyone", true)
            if (!ticket.dialog && !everyone && label in setOf("delete", "delete message", "delete messages")) {
                return deleteForMe(call, acc, ticket, label, directChat, policyRequest, history)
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
            if (directChat && (!directChatStillAllowed(policyRequest, history) ||
                    acc.chatScreen()?.textChat != true)) {
                return ActionResult(false, "Chat request or settings changed. No message sent.", 0L)
            }
            // Hiding the HUD is our own action; do not treat its transient window effects as an
            // app screen change. Direct chat actions have no approval wait, so skip the stale
            // pre-hide baseline (the target itself is re-resolved just below).
            if (!directChat && signature != null && signature != acc.screenSignature()) {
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
            if (required != null && (history !== gestures || requests.text != policyRequest ||
                    gateResolved?.clickable?.viewIdResourceName != required.buttonId || acc.keypad() != required.pad))
                return ActionResult(false, "Calculator changed before input.")
            val hold = gateResolved?.takeIf { call.name == "long_press" }?.let {
                HoldTarget(it.packageName, it.matchedLabel.trim(), it.point.first, it.point.second)
            }
            if (hold != null && history.blockHold(hold)) {
                return ActionResult(false, "Already held this control during this request. Do not replay the sequence. Check the current screen and report progress.", 0L)
            }
            val scrollApp = if (call.name in SCROLL_TOOLS) acc.topPackageName() else null
            val checkable = gateResolved?.clickable?.takeIf {
                required == null && call.name in setOf("tap", "tap_text") && it.isCheckable
            }
            val wasChecked = checkable?.checkedOnDevice()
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
                "quote_message" -> quoteSignalMessage(call, acc)
                "tap" -> {
                    val x = call.numberArg("x")
                    val y = call.numberArg("y")
                    if (x == null || y == null) ActionResult(false, "tap needs numeric x and y", 0L)
                    else if (acc.chatScreen()?.let { it.whatsapp || it.messageField } == true && RiskyActions.isRisky(acc.labelAtNormalized(x, y).orEmpty()))
                        ActionResult(false, "Use tap_text with the exact visible button after approval.")
                    else gateResolved?.let { acc.tapResolved(it) } ?: ActionResult(false, "Target unavailable")
                }

                "long_press" -> {
                    val x = call.numberArg("x")
                    val y = call.numberArg("y")
                    if (x == null || y == null) ActionResult(false, "long_press needs numeric x and y", 0L)
                    else if (acc.chatScreen()?.whatsapp == true)
                        ActionResult(false, "Use select_message with exact bubble text and order. Do not guess coordinates.")
                    else gateResolved?.let { acc.longPressResolved(it, call.numberArg("duration_ms")?.toLong() ?: 600L) }
                        ?: ActionResult(false, "Target unavailable")
                }

                "double_tap" -> {
                    val x = call.numberArg("x")
                    val y = call.numberArg("y")
                    if (x == null || y == null) ActionResult(false, "double_tap needs numeric x and y", 0L)
                    else gateResolved?.let { acc.doubleTapResolved(it) } ?: ActionResult(false, "Target unavailable")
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

                "tap_text" -> chatTap(label, acc, gateResolved, pendingSend)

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

                "type_text" -> when {
                    required != null -> acc.enterOperand(required.pad, call.args.optString("text"))
                    acc.keypad() != null -> ActionResult(false, "No verified arithmetic request. Stop and ask for the calculation.", 0L)
                    else -> acc.replaceText(gateCheck?.editor, call.args.optString("text", ""), clear = false)
                }

                "clear_text" -> acc.replaceText(gateCheck?.editor, "", clear = true)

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
            if (outcome.ok) {
                if (hold != null) history.held(hold)
                if (!scrollApp.isNullOrBlank()) history.scrolled(scrollApp)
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
            if (outcome.ok && checkable != null && wasChecked != null) {
                val confirmed = OutcomeChecks.stable(!wasChecked) {
                    if (screenIsHidden() || !checkable.refresh() || !checkable.isVisibleToUser ||
                        !checkable.isCheckable || acc.rootInActiveWindow?.windowId != checkable.windowId) null
                    else checkable.checkedOnDevice()
                }
                if (confirmed) return outcome.copy(verified = true, message = "Verified checked state: ${!wasChecked}.")
                tapIdentity?.let(history::rememberUnverified)
                return outcome.copy(ok = false, message = "Could not confirm this control's new state. Inspect without repeating.")
            }
            outcome.copy(tapIdentity = tapIdentity)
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
        if (stopping || input.typing) return
        try {
            hud?.avoid(GlidewishAccessibilityService.instance?.recentTarget())
            hud?.show()
        } catch (_: Exception) {
        }
    }

    private fun isBlockedOnPrivateScreen(call: ToolCall): Boolean = when (call.name) {
        "tap", "choose_document", "select_message", "quote_message", "delete_message", "delete_messages", "delete_my_messages_today",
        "long_press", "double_tap", "pinch", "swipe", "scroll", "scroll_to",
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
        val limit = if (acc.hasScrollableContainer(edge == "START" || edge == "END")) MAX_SCROLL_A11Y_STEPS else MAX_SCROLL_GESTURE_STEPS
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
        fun incomplete(reason: String) = ActionResult(false,
            "$reason. $steps accepted scroll input(s). Edge unverified. Inspect current content.", 320L)
        for (i in 0 until limit) {
            var before = sample() ?: return incomplete("Window unavailable or changed")
            if (before.loading) {
                if (awaitFeed(null, read = ::sample) != FeedState.MOVED) return incomplete("Loading or window changed")
                before = sample() ?: return incomplete("Window unavailable or changed")
                if (before.loading) return incomplete("Still loading")
            }
            val accepted = if (edge != null && acc.hasScrollableContainer(edge == "START" || edge == "END")) {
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
        acc: GlidewishAccessibilityService, detail: String, signature: String
    ): ReviewResult {
        val original = acc.chatScreen() ?: return ReviewResult.CHANGED
        if (signature == "no-root" || screenIsHidden()) return ReviewResult.CHANGED
        val id = sessionId
        val request = requests.text
        val history = gestures
        val capture = mic ?: return ReviewResult.CANCELLED
        val prompt = VoiceApproval.prompt(request, detail)
        if (prompt == null || !input.voice || reviewing) {
            history.pauseForVerification()
            return ReviewResult.CANCELLED
        }
        fun active() = !stopping && sessionId == id && history === gestures &&
            requests.text == request && !voiceStopped && input.voice &&
            GlidewishAccessibilityService.instance === acc && !screenIsHidden()
        val ask = askReview ?: return ReviewResult.CANCELLED
        val pending = PendingReview<ToolCall>(request)
        pendingReview = pending
        var approved = false
        try {
            player?.interrupt()
            capture.muted = true
            resetTurnSpeechState()
            synchronized(captionLock) { speaking = false }
            SessionBus.setStatus("Waiting for voice confirmation")
            ask(prompt, pending)
            val response = withTimeoutOrNull(30_000L) { pending.resolution.await() }
                ?: return ReviewResult.CANCELLED
            val answer = response.call
            pending.answered = true
            if (answer != null) kotlin.coroutines.coroutineContext[Job]?.let { batches[it] = listOf(answer) }
            updateMic()
            // A negative resolve_approval is a veto. A conversational turn or a repeated
            // Send request still needs an independent affirmative microphone transcript.
            val agrees = answer == null || answer.isSendRequest() || answer.args.opt("approved") == true
            if (!agrees) return ReviewResult.CANCELLED
            // Input transcription can trail the model's tool call. Never trust the model alone.
            withTimeoutOrNull(1200L) {
                while (pending.lastTextAt == 0L || SystemClock.elapsedRealtime() - pending.lastTextAt < 220L) delay(40L)
                true
            } ?: return ReviewResult.CANCELLED
            if (!active() || !pending.allows(agrees, SystemClock.elapsedRealtime())) return ReviewResult.CANCELLED
            pending.confirmed = true
            val repliedAt = SystemClock.elapsedRealtime()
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
                    // Require two exact matches after recognition, then a fresh target check.
                    else -> if (SystemClock.elapsedRealtime() - repliedAt < 400L)
                        ReviewState.PENDING else ReviewState.CHANGED
                }
            }
            if (!restored || !active() || audioUntrusted()) return ReviewResult.CHANGED
            if (!pending.allows(agrees, SystemClock.elapsedRealtime())) return ReviewResult.CANCELLED
            requests.touch(SystemClock.elapsedRealtime())
            approved = true
            return ReviewResult.ALLOWED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return ReviewResult.CANCELLED
        } finally {
            if (!approved) history.pauseForVerification()
            if (id == sessionId && !stopping) {
                pending.resolution.complete(null)
                if (!pending.answered) {
                    turnAwaitingReply = false
                    requests.interrupt()
                }
                pendingReview = null
                updateMic()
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
        val foreground = acc.foregroundSummary()
        val signature = acc.screenSignature()
        SessionBus.setStatus("Waiting for your confirmation…")
        SessionBus.log("Confirm action: $label")
        val scope = selection?.takeIf { label.startsWith("delete", true) }?.let {
            " (${it.order.lowercase()} visible match)"
        }.orEmpty()
        val prompt = if (local) "Delete this selected message for me only? Includes WhatsApp’s Delete for me step."
            else "Allow \"$label\" once, including its matching final confirmation in this app?"
        when (review(acc, "Selected$scope. $prompt", signature)) {
            ReviewResult.CANCELLED -> {
                SessionBus.log("Cancelled action: $label")
                return ActionResult(false, "Voice confirmation was cancelled or unavailable. No action taken. Wait for a new request.", 0L)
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
        pendingReview = null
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
        val pausePending = PendingIntent.getService(
            this, if (input.paused) 3 else 2,
            Intent(this, VoiceAgentService::class.java).setAction(if (input.paused) ACTION_RESUME else ACTION_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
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
            .addAction(0, if (input.paused) "Resume" else "Pause", pausePending)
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
        private const val ACTION_PAUSE = "com.glidewish.app.action.PAUSE"
        private const val ACTION_RESUME = "com.glidewish.app.action.RESUME"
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
        private const val FRAME_POLL_MS = 80L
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
            "No visible change confirmed. Inspect fresh controls and do not repeat the action."
        private const val UNCHANGED_SWIPE_NOTE =
            "No movement verified. Check loading and wait for new content before deciding what to do. No edge confirmed."
        private const val DUPLICATE_NOTE =
            "This was an accidental duplicate of an action that just ran; it was skipped and not executed again. " +
                "Do not repeat it. Report the result of the first action only."
        private val SCREEN_CHANGING_TOOLS = setOf(
            "tap", "choose_document", "select_message", "quote_message", "delete_message", "delete_messages", "delete_my_messages_today",
            "long_press", "double_tap", "pinch", "swipe", "scroll", "scroll_to",
            "tap_text", "set_toggle", "type_text", "clear_text", "press_key", "open_app",
            "open_url", "close_recent_task", "wait"
        )
        // Actions that must never run twice for a single request (excludes read-only/polling tools).
        private val DEDUPED_TOOLS = SCREEN_CHANGING_TOOLS - "wait"
        private val SCROLL_TOOLS = setOf("swipe", "scroll", "scroll_to")
        private val POSITION_TOOLS = setOf("tap", "long_press", "double_tap", "swipe", "pinch", "point_at")
        private val PRIVATE_SCREEN_ALLOWED_KEYS = setOf(
            "HOME", "BACK", "RECENTS", "NOTIFICATIONS", "QUICK_SETTINGS",
            "DISMISS_SHADE", "POWER_MENU", "SPLIT_SCREEN", "LOCK_SCREEN",
            "MEDIA_PLAY_PAUSE"
        )
        // Tools that dispatch touch gestures: hide the touchable Stop button while they run
        // so controls underneath the pill can still be tapped/swiped (and so a long
        // scroll_to does not accidentally hit the overlay).
        private val OVERLAY_HIDING_TOOLS = setOf(
            "tap", "choose_document", "select_message", "quote_message", "long_press", "double_tap", "pinch", "swipe", "scroll", "scroll_to",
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

        fun pause(context: Context, paused: Boolean) {
            context.startService(Intent(context, VoiceAgentService::class.java)
                .setAction(if (paused) ACTION_PAUSE else ACTION_RESUME))
        }
    }
}
