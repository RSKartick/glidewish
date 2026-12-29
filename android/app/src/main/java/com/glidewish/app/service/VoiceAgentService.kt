package com.glidewish.app.service

import com.glidewish.app.session.SessionHistory
import com.glidewish.app.agent.ActionApproval
import com.glidewish.app.agent.ActionRisk
import com.glidewish.app.agent.PlayStoreSearch
import com.glidewish.app.agent.ApprovedEffect
import com.glidewish.app.agent.Risk
import com.glidewish.app.agent.RiskDeclaration
import com.glidewish.app.agent.GateCall
import com.glidewish.app.agent.GateTarget
import com.glidewish.app.agent.PolicyRules
import com.glidewish.app.agent.PrivacyRules
import com.glidewish.app.agent.RequestTracker
import com.glidewish.app.agent.ToolGate
import com.glidewish.app.agent.Verdict
import com.glidewish.app.access.ScreenPrivacy
import com.glidewish.app.access.ScreenPosition
import com.glidewish.app.agent.PermissionChoice
import com.glidewish.app.agent.RuntimePermission
import com.glidewish.app.overlay.MarkKind
import com.glidewish.app.access.FieldState
import com.glidewish.app.access.ResolvedTarget
import com.glidewish.app.access.ToggleInfo
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import kotlin.math.hypot
import androidx.core.graphics.createBitmap
import com.glidewish.app.agent.FeedFrame
import com.glidewish.app.agent.FeedState
import com.glidewish.app.agent.awaitFeed
import com.glidewish.app.agent.Bubble
import com.glidewish.app.agent.TaskSafety
import com.glidewish.app.agent.ChatChecks
import com.glidewish.app.agent.ChatConfirmation
import com.glidewish.app.agent.EarlyLaunch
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
import com.glidewish.app.audio.LaunchSpeech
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
    private var approvals = ActionApproval()
    @Volatile private var outsideText = false
    @Volatile private var latestScreenOutsideText = false
    private var observedScreen: String? = null
    private var observedFrame = 0L
    private data class DispatchedApproval(val effect: ApprovedEffect, val stage: String, val explicitlyApproved: Boolean)
    private var dispatchedApproval: DispatchedApproval? = null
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
    private var earlyApps: List<EarlyLaunch.App>? = null
    private var earlyTarget: EarlyLaunch.App? = null
    private var earlyJob: Job? = null
    private var earlyLaunched = false
    @Volatile private var launchSpeech: LaunchSpeech? = null
    private val requests = RequestTracker()
    @Volatile
    private var lastActivityAt = 0L
    private val repeatGuard = ToolRepeatGuard(700L)
    private var gestures = GestureHistory()
    private var calculatorShortcutTried = false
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
            launchSpeech?.listen(false)
            val wasListening = pending.listening
            // AudioPlayer includes a playback drain margin. An extra 350 ms here clipped short replies.
            val ready = pending.enableMic(player?.hasPendingAudio() == false && input.voice)
            if (ready && !wasListening) SessionBus.setStatus("Listening for yes or no")
            capture.muted = !ready
            return
        }
        val playing = player?.hasPendingAudio() == true
        capture.muted = !input.listen(acting, playing, capture.echoCancelled, tail)
        launchSpeech?.listen(!capture.muted && !playing && !tail && !acting && !stopping && client?.ready == true)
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
    // An on-screen answer can arrive while the spoken approval question is still streaming.
    // Ignore that stale question turn until it completes, and hold any post-action status text
    // until the server has finished the old turn.
    private data class DeferredApprovalStatus(val status: String, val verified: Boolean)
    @Volatile private var staleApprovalTurn: PendingReview<ToolCall>? = null
    private var deferredApprovalStatus: DeferredApprovalStatus? = null
    private val approvalTurnTimeout = Runnable {
        if (staleApprovalTurn == null) {
            flushDeferredApprovalStatus()
        } else if (acting || pendingReview != null) {
            // Never drop suppression while the approved action or its review is still running.
            scheduleStaleApprovalDrain()
        } else {
            // The server went quiet without closing the old question turn. Stop waiting so
            // the deferred action status (and future turns) are not held hostage.
            staleApprovalTurn = null
            flushDeferredApprovalStatus()
        }
    }
    @Volatile
    private var placeholderJpeg: ByteArray? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        scope.launch {
            SessionBus.state.collect { hud?.setStatus(it.status) }
        }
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
        approvals.clearChain()
        currentUserRequest = ""
        approvals = ActionApproval()
        outsideText = false
        latestScreenOutsideText = false
        observedScreen = null
        observedFrame = 0L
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
            id == sessionId && !stopping && !reviewing && input.sharesScreen && client?.ready == true &&
                GlidewishAccessibilityService.instance?.let { it.pointerShowing() || it.marksShowing() } != true
        }
        screenCapture = capture
        capture.onStopped = {
            postForSession(id) { stopSession("Screen sharing was stopped") }
        }
        if (!capture.start(resultCode, resultData)) {
            stopSession("Could not start screen capture")
            return
        }
        launchSpeech = LaunchSpeech.create(this, ::onInterimUserText)
        val micCapture = MicCapture { chunk ->
            val live = client
            val pending = pendingReview
            if (id == sessionId && !stopping && input.voice && live?.ready == true &&
                (pending == null || pending.listening)) {
                pending?.audioSent = true
                live.sendAudio(chunk)
                if (pending == null) launchSpeech?.offerAudio(chunk)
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
            ).also {
                it.setStatus(SessionBus.state.value.status)
                it.show()
            }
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
        override fun onInterimUserText(text: String) = postForSession(id) {
            this@VoiceAgentService.onInterimUserText(text)
        }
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
        val decision = gate.evaluate(now, reviewing, current == policy, policy.blocked)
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
                logReason("SCREEN_PRIVATE")
                SessionBus.setStatus("Private screen hidden — screen not shared")
                live.sendText(PRIVACY_HIDDEN_NOTICE)
            }
            live.sendVideo(privacyPlaceholder())
            return
        }
        if (privateScreenActive) {
            privateScreenActive = false
            logReason("SCREEN_VISIBLE")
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
        if (!reviewing && input.sharesScreen && live.sendVideo(jpeg) && sessionId == id) {
            latestScreenOutsideText = policy.outsideText
            if (policy.outsideText) outsideText = true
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

    private fun scheduleStaleApprovalDrain() {
        mainHandler.removeCallbacks(approvalTurnTimeout)
        mainHandler.postDelayed(approvalTurnTimeout, APPROVAL_TURN_DRAIN_MS)
    }

    private fun noteStaleApprovalActivity() {
        if (staleApprovalTurn != null) scheduleStaleApprovalDrain()
    }

    private fun sendApprovedActionStatus(status: String, verified: Boolean) {
        if (staleApprovalTurn != null) {
            deferredApprovalStatus = DeferredApprovalStatus(status, verified)
            scheduleStaleApprovalDrain()
            return
        }
        deliverApprovedActionStatus(DeferredApprovalStatus(status, verified))
    }

    private fun flushDeferredApprovalStatus() {
        mainHandler.removeCallbacks(approvalTurnTimeout)
        val pending = deferredApprovalStatus ?: return
        deferredApprovalStatus = null
        deliverApprovedActionStatus(pending)
    }

    private fun clearStaleApprovalTurn(dropStatus: Boolean = true) {
        mainHandler.removeCallbacks(approvalTurnTimeout)
        staleApprovalTurn = null
        if (dropStatus) deferredApprovalStatus = null
    }

    private fun deliverApprovedActionStatus(pending: DeferredApprovalStatus) {
        if (client?.sendText(pending.status) != true) {
            requests.interrupt()
            showCaption(if (pending.verified) "Action verified." else "Action attempted. Check the result.")
            scheduleCaptionHide()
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
    }

    override fun onAudio(pcm: ByteArray) {
        if (!input.acceptsTools || voiceStopped) return
        if (staleApprovalTurn != null) {
            // A long spoken approval question keeps streaming after the panel answer.
            // Each chunk proves that old turn is still active, so extend the drain window.
            noteStaleApprovalActivity()
            return
        }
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
        if (!reviewing && !acting) onInterimUserText(requests.text)
    }

    override fun onInterimUserText(text: String) {
        if (!input.voice || stopping || voiceStopped || reviewing || acting || earlyLaunched) return
        val acc = GlidewishAccessibilityService.instance ?: return
        val catalog = earlyApps ?: acc.earlyLaunchApps().also { earlyApps = it }
        val candidate = EarlyLaunch.match(PolicyRules.stripAddressing(text), catalog)?.takeUnless {
            it.packageName == packageName || PrivacyRules.protectedApp(it.packageName, AppSettings.blockedApps(this)) ||
                PrivacyRules.protectedApp(it.label, AppSettings.blockedApps(this))
        }
        if (candidate == earlyTarget) return
        cancelEarlyLaunch()
        val parent = toolJob ?: return
        earlyTarget = candidate ?: return
        earlyJob = scope.launch(parent) {
            delay(160L)
            toolMutex.withLock {
                if (earlyTarget != candidate || earlyLaunched || !input.voice || stopping || voiceStopped ||
                    reviewing || acting || audioUntrusted() || screenIsHidden() ||
                    GlidewishAccessibilityService.instance !== acc) return@withLock
                earlyLaunched = true
                SessionBus.setStatus("Opening app…")
                val opened = try {
                    acc.openApp(candidate.packageName)
                } finally {
                    if (!stopping && pendingReview == null) SessionBus.setStatus(listeningStatus())
                }
                if (opened.verified) {
                    if (opened.expectScreenChange) {
                        logReason("EARLY_LAUNCH_VERIFIED")
                    }
                    screenCapture?.requestFrame()
                }
            }
        }
    }

    private fun cancelEarlyLaunch() {
        earlyJob?.cancel()
        earlyJob = null
        earlyTarget = null
    }

    private fun acceptUserText(text: String) {
        pendingReview?.let {
            if (input.voice) it.transcribe(text, SystemClock.elapsedRealtime())
            return
        }
        // A new user utterance supersedes any old spoken question turn we were draining.
        if (staleApprovalTurn != null) clearStaleApprovalTurn()
        if (!turnAwaitingReply && !acting) voiceStopped = false
        GlidewishAccessibilityService.instance?.clearMarks()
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
        SessionBus.appendUserText(text)
        if (!turnAwaitingReply || gestures.localDeleteFinished) {
            // First transcription of a new request: remember it to tell answers from actions.
            gestures = GestureHistory()
            repeatGuard.clear()
            loopGuard.clear()
            requests.complete(SystemClock.elapsedRealtime())
            approvals = ActionApproval()
            outsideText = latestScreenOutsideText
            calculatorShortcutTried = false
            turnAwaitingReply = true
            resetTurnSpeechState()
        }
        val nowText = SystemClock.elapsedRealtime()
        // A "stop/cancel" control phrase cancels the active request; it must not become a
        // new tool-authorizing request.
        if (controlOnly) requests.interrupt() else requests.onUserText(text, nowText)
        // Keep the raw request string identical to the policy tracker: same chunk joining,
        // wake-word stripping and truncation, so dispatch-time equality checks cannot drift.
        currentUserRequest = if (controlOnly) text else requests.text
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
        if (staleApprovalTurn != null) {
            noteStaleApprovalActivity()
            return
        }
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
        cancelEarlyLaunch()
        earlyLaunched = false
        if (!input.acceptsTools) return
        pendingReview?.let {
            it.markTurnDone()
            if (staleApprovalTurn === it) staleApprovalTurn = null
            if (it.localOnly) return
            synchronized(captionLock) { speaking = false }
            scheduleCaptionHide()
            if (it.questionDismissed) {
                flushDeferredApprovalStatus()
                return
            }
            if (it.asking) {
                if (it.endQuestion()) updateMic()
                else {
                    logReason("APPROVAL_QUESTION_UNVERIFIED")
                    if (!it.localAvailable) it.resolution.complete(null)
                }
            } else if (!it.resolution.isCompleted && !it.finishReplyTurn()) {
                if (!it.localAvailable) it.resolution.complete(null)
            }
            return
        }
        staleApprovalTurn?.let {
            it.markTurnDone()
            staleApprovalTurn = null
            synchronized(captionLock) { speaking = false }
            scheduleCaptionHide()
            flushDeferredApprovalStatus()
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
        cancelEarlyLaunch()
        earlyLaunched = false
        clearStaleApprovalTurn()
        GlidewishAccessibilityService.instance?.clearPointer()
        selection = null
        attachment = null
        approvals.clearChain()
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
        GlidewishAccessibilityService.instance?.clearMarks()
        val unanswered = batches.filterKeys { it.isActive }.values.flatten()
        approvals.clearChain()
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
        logReason(if (paused) "SESSION_PAUSED" else "SESSION_RESUMED")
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
        ChatChecks.actionName(args.optString("text")) == "send" && RiskDeclaration.parse(args::opt) != null

    override fun onToolCalls(calls: List<ToolCall>) {
        cancelEarlyLaunch()
        if (!input.acceptsTools) {
            client?.sendToolResponses(calls.map { it to JSONObject().put("ok", false)
                .put("result", "The user has control. Wait for a new request.") })
            return
        }
        // The original coroutine owns the tool mutex until consent and target revalidation finish.
        val pending = pendingReview
        val stale = staleApprovalTurn
        if (pending != null || calls.any { it.name == "resolve_approval" }) {
            val alreadyAnswered = (pending ?: stale)?.takeIf {
                it.answered && it.questionDismissed
            }
            if (alreadyAnswered != null) {
                // A late resolve_approval from the stale spoken-question turn must not re-ask
                // or cancel the answer the user already gave on the phone.
                client?.sendToolResponses(calls.map {
                    it to JSONObject().put("ok", alreadyAnswered.confirmed)
                        .put("already_handled", true)
                        .put("result", if (alreadyAnswered.confirmed)
                            "The user already approved on the phone. Do not ask again; wait for the device status."
                        else "The phone already answered this approval. Do not ask again or repeat the action.")
                })
                return
            }
            // Some Live turns repeat tap_text Send instead of using resolve_approval.
            // Treat only that exact single call as a continuation, never dispatch a second tap.
            val answer = calls.singleOrNull()?.takeIf {
                it.name == "resolve_approval" || (pending?.pendingSend == true && it.isSendRequest())
            }
            if (pending != null && answer != null && pending.resolve(answer)) return
            if (pending != null && !pending.localOnly && !pending.localAvailable && answer != null)
                pending.resolution.complete(null)
            client?.sendToolResponses(calls.map { it to JSONObject().put("ok", false)
                .put("result", if (pending?.localAvailable == true)
                    "Approval is still pending on the phone. Wait for the user."
                else if (pending == null)
                    "No voice approval is pending. If the device status says the approved action ran, continue without repeating or asking again."
                else "No valid voice confirmation. Wait for the user.") })
            return
        }
        if (acting && calls.any { it.name in ActionRisk.tools }) {
            client?.sendToolResponses(calls.map { it to JSONObject().put("ok", false)
                .put("result", "Wait for the last action's screenshot and controls before sending another action.") })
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
        var observationSeenInBatch = false
        for ((index, call) in calls.withIndex()) {
            if (stopping) return
            val isAction = call.name in ActionRisk.tools
            if (isAction && RiskDeclaration.parse(call.args::opt) == null) {
                logReason("RISK_DECLARATION_INVALID")
                responses.add(call to JSONObject().put("ok", false).put("reason", "RISK_DECLARATION_INVALID")
                    .put("result", "Provide valid risk, effect, user_asked and scope. No action taken."))
                continue
            }
            if (isAction) {
                if (actionSeenInBatch || observationSeenInBatch) {
                    logReason("BATCH_ACTION_SKIPPED")
                    val payload = JSONObject()
                        .put("ok", false)
                        .put("skipped", true)
                        .put("result", BATCH_SKIPPED_NOTE)
                    responses.add(call to payload)
                    continue
                }
                actionSeenInBatch = true
            }
            if (call.name == "get_ui_tree" || call.name == "wait") observationSeenInBatch = true
            val argsMap = callArgsMap(call.args)
            val tracked = isAction || call.name == "wait"
            val acc = GlidewishAccessibilityService.instance
            val beforeVisual = screenCapture?.latestVisualSignature
            val beforeUi = if (tracked && acc != null && !screenIsHidden())
                runCatching { acc.screenSignature() }.getOrNull()?.takeUnless { it == "no-root" } else null
            val state = beforeUi?.hashCode()
            val pendingDialog = acc?.let {
                approvals.pending(it.dialogKey(it.topPackageName()))
            } == true
            val draftSend = call.name == "tap_text" && ChatChecks.actionName(call.args.optString("text")) == "send" &&
                attachment == null && !screenIsHidden() &&
                GlidewishAccessibilityService.instance?.chatScreen()?.let {
                    it.textChat && !it.draft.isNullOrBlank() && it.button("send") != null
                } == true
            val actionWindow = if (call.name in setOf("tap", "tap_text", "long_press", "double_tap"))
                acc?.rootInActiveWindow?.windowId else null
            val loopReason = if (pendingDialog || draftSend) null else loopGuard.blockReason(
                call.name, argsMap, SystemClock.elapsedRealtime(), window = actionWindow, state = state)
            if (loopReason != null) {
                logReason("LOOP_PREVENTED")
                val payload = JSONObject()
                    .put("ok", false)
                    .put("loop_prevented", true)
                    .put("result", loopReason)
                responses.add(call to payload)
                continue
            }
            val isBack = call.name == "press_key" && call.args.optString("key").trim().equals("BACK", true)
            val dedupe = !pendingDialog && !draftSend && call.name in DEDUPED_TOOLS && !isBack
            val signature = if (dedupe) {
                ToolRepeatGuard.signature(call.name, argsMap) + "@" + state
            } else {
                null
            }
            if (signature != null) {
                val now = SystemClock.elapsedRealtime()
                if (repeatGuard.isDuplicate(signature, now)) {
                    logReason("DUPLICATE_ACTION")
                    val payload = JSONObject().put("ok", false).put("skipped", true)
                        .put("result", DUPLICATE_NOTE)
                    responses.add(call to payload)
                    continue
                }
            }
            SessionBus.setStatus(if (call.name == "clear_annotations") "Working on it…" else "Checking privacy…")
            logReason("ACTION_CHECK")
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
            dispatchedApproval = null
            val rawResult = try {
                executeTool(call)
            } finally {
                askReview = null
            }
            val result = if (call.name == "get_ui_tree" && screenIsHidden())
                ActionResult(false, "Protected screen. Tree withheld.") else rawResult
            kotlin.coroutines.coroutineContext.ensureActive()
            if (call.name != "get_ui_tree") {
                logReason(if (result.uncertain) "ACTION_UNVERIFIED" else if (result.verified) "ACTION_VERIFIED" else if (result.ok) "ACTION_ACCEPTED" else "ACTION_REJECTED")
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
            if (tracked && (isAction || result.expectScreenChange) && (review == null || review?.confirmed == true)) {
                val post = capturePostAction(beforeVisual, beforeUi, result.settleMs)
                payload.put("fresh_frame_queued", post.fresh)
                if (!post.fresh) payload.put("frame_warning", if (result.verified)
                    "Local outcome verified. Use the fresh visible controls for the next labeled action."
                    else "No new screenshot queued after settling. Inspect get_ui_tree before acting or claiming success.")
                if (!awaitVisibleFeedback { screenIsHidden() }) {
                    payload.put("fresh_frame_queued", false)
                    if (isAction) approvals.clearChain()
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
                            publishObservation(afterAcc, post.fresh)?.let { payload.put("visible_controls", it) }
                            val dispatch = dispatchedApproval
                            if (dispatch != null && result.ok && !result.uncertain) {
                                approvals.advance(dispatch.effect, dispatch.stage, afterAcc.dialogKey(dispatch.effect.app),
                                    dispatch.explicitlyApproved)
                            } else if (isAction && (result.ok || result.uncertain || dispatch != null)) {
                                approvals.clearChain()
                            }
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
            if (result.ok && !draftSend && dispatchedApproval == null) {
                loopGuard.record(call.name, argsMap, SystemClock.elapsedRealtime(), result.point, actionWindow, state)
            }
            if (signature != null && (result.ok || result.uncertain) && dispatchedApproval == null) {
                repeatGuard.record(signature, SystemClock.elapsedRealtime())
            }
            val pending = review
            if (pending != null) {
                val continuation = pending.resolution.await()?.call
                if (continuation != null) {
                    responses.add(continuation to payload)
                } else if (pending.confirmed && result.ok && !result.uncertain && requestHistory === gestures) {
                    // Gemini has already received the initial pending response. A tap in the
                    // approval panel or a spoken yes without a function call has no response ID.
                    val status = if (result.verified) "ACTION_VERIFIED" else "ACTION_DISPATCHED"
                    sendApprovedActionStatus(
                        "Glidewish device status: $status. The original approved action ran once. " +
                            "Observe the current screen and continue only the same user request. Do not repeat the action.",
                        result.verified,
                    )
                } else {
                    turnAwaitingReply = false
                    requests.interrupt()
                    val note = when {
                        !pending.answered -> "Stopped. No approval received."
                        !pending.confirmed -> "Stopped. Approval was not confirmed."
                        !result.uncertain -> "Action stopped. Could not verify the target."
                        else -> "Action attempted. Check the result."
                    }
                    logReason("APPROVAL_TURN_ENDED")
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
                val frameEnough = fresh && now >= settledAt && (beforeUi == null || (visualChanged && !uiChanged))
                if (frameEnough || (stableChange && (fresh || now >= settledAt)) || now >= deadline) break
            }
        } finally {
            postActionFrame = false
        }
        return PostActionCapture(queuedFrame > beforeSeq, visualChanged)
    }

    private fun publishObservation(acc: GlidewishAccessibilityService, hasFrame: Boolean): String? {
        val policy = acc.privacy()
        if (policy.blocked) return null
        val scene = acc.actionScene() ?: return null
        val ids = acc.indexedControls()
        val summary = acc.controlsSummary()
        val after = acc.privacy()
        if (after.blocked || scene != acc.actionScene() || after.windows != policy.windows || after.masks != policy.masks) {
            acc.invalidateControls()
            logReason("OBSERVATION_CHANGED")
            return null
        }
        if (policy.outsideText || after.outsideText) outsideText = true
        observedScreen = scene
        observedFrame = if (hasFrame) queuedFrame else 0L
        return listOf(ids, summary).filter(String::isNotBlank).joinToString("\n")
    }

    private fun callArgsMap(args: JSONObject): Map<String, Any?> {
        val map = HashMap<String, Any?>()
        val keys = args.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in RiskDeclaration.fields) map[key] = args.opt(key)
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
        if (screen.fixtureChat)
            return ActionResult(false, "Target Lab chat has no selection toolbar. Use delete_message or delete_messages to handle deletion for me.")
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
                        acc, ticket, request, history,
                        reserveTap = { removed > 0 || history.beginChatAction(initial.owner, "delete") },
                    )
                    if (!result.verified) return if (result.ok && !result.uncertain)
                        result.copy(message = "Verified $removed deletions for me. ${result.message}") else partial(result.message)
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
        extraRisk: Boolean,
    ): ActionResult {
        val chat = acc.chatScreen()?.takeIf { it.whatsapp || it.fixtureChat }
            ?: return ActionResult(false, "Open the intended chat conversation before deleting a message.")
        if (!ChatConfirmation.direct(request, "delete", localDelete = true, extraRisk = extraRisk) ||
            !directChatStillAllowed(request, history)) {
            logReason("CHAT_REQUEST_NOT_ELIGIBLE")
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
        val reference = ChatChecks.previousReference(request)
        val previous = reference?.let { ref ->
            if (batch || targetCalls.size != 1)
                return ActionResult(false, "Only the one message immediately before \"$ref\" was requested. Nothing deleted.")
            val resolved = ChatChecks.resolvePrevious(request, chat.allMessages())
                ?: return ActionResult(false, "Could not identify one unambiguous visible message immediately before \"$ref\". Nothing deleted.")
            val asked = targetCalls.single().args.optString("text").trim()
            if (!asked.equals(resolved.text, true) && !asked.equals(ref, true))
                return ActionResult(false, "The requested target is not the message immediately before \"$ref\". Nothing deleted.")
            resolved
        }
        if (chat.fixtureChat)
            return deleteFixtureMessages(acc, request, history, chat, targetCalls, previous)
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
        if (existing != null && previous != null)
            return ActionResult(false, "A previous message selection is active. Stop and inspect before deleting the referenced message.")
        if (existing != null && !batch && !ChatChecks.resumesSelection(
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
                    uncertain = result.uncertain || (!result.ok && verified > 0),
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
                    val selected = if (previous != null) {
                        val current = acc.chatScreen()?.takeIf {
                            it.owner == chat.owner && it.window == chat.window && it.whatsapp
                        }
                        val currentPrevious = current?.allMessages()?.let {
                            ChatChecks.resolvePrevious(request, it)
                        } ?: return partial(verified, ActionResult(false, "The referenced message changed or disappeared. Nothing deleted."))
                        val row = current.messageRows().singleOrNull { it.first == currentPrevious.bubble }?.second
                            ?: return partial(verified, ActionResult(false, "Could not locate the exact message before the reference. Nothing deleted."))
                        val effective = targetCall.copy(args = JSONObject().put("text", currentPrevious.text).put("order", "UNIQUE"))
                        selectMessage(effective, acc, atomicDelete = true, orderPreflighted = true, knownRow = row)
                    } else {
                        selectMessage(targetCall, acc, atomicDelete = true, orderPreflighted = batch)
                    }
                    if (!selected.ok) {
                        logReason("CHAT_SELECTION_FAILED")
                        return partial(verified, selected)
                    }
                    selection ?: return partial(verified, ActionResult(false, "Message selection expired."))
                }
                logReason("CHAT_SELECTION_VERIFIED")
                val result = deleteForMe(
                    acc, ticket, request, history,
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
        acc: GlidewishAccessibilityService, ticket: Selection, request: String, history: GestureHistory,
        reserveTap: () -> Boolean,
    ): ActionResult {
        val initialDialog = acc.dialogKey(ticket.owner)
        val label = "delete"
        fun requestStillAllowsDelete() = directChatStillAllowed(request, history)
        fun active() = if (GlidewishAccessibilityService.instance !== acc || stopping ||
            SystemClock.elapsedRealtime() >= ticket.expires || screenIsHidden()) null
            else acc.chatScreen()?.takeIf { it.whatsapp && it.owner == ticket.owner }
        fun selectedChat() = active()?.takeIf {
            val correctRow = it.stillSelected(ticket.bubble.text, ticket.row)
            val toolbarMatch = ticket.toolbarOnly &&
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
        val done = try {
            LocalDeleteFlow.run(
                approve = ::requestStillAllowsDelete,
                open = {
                    selection = null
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
        }
        if (!done && !toolbarOpened) {
            logReason("DELETE_CONTROL_FAILED")
            return ActionResult(false, "$toolbarFailure Inspect the current screen and choose a visible control.")
        }
        val removed = OutcomeChecks.stable(true, attempts = 12) {
            val current = active()
            current != null && current.window == ticket.window && ChatChecks.localDeleteVerified(
                matchesBefore, current.rows(ticket.bubble.text).size, current.hasChatComposer, current.hasDelete,
                remainingRowsMatch = current.rowNodes(ticket.bubble.text) == survivors,
            )
        }
        if (removed) return ActionResult(true, "Verified the selected message disappeared after Delete for me.", verified = true)
        if (acc.dialogKey(ticket.owner)?.let { it != initialDialog } == true) {
            return ActionResult(true, "A deletion dialog is still open. Read its current controls and continue only the same action.")
        }
        if (!done) {
            val reason = when {
                !toolbarOpened -> toolbarFailure
                !dialogVerified -> "Delete opened, but no stable Delete for me option was found."
                else -> "Delete for me could not be confirmed or activated."
            }
            logReason(when {
                !toolbarOpened -> "DELETE_CONTROL_FAILED"
                !dialogVerified -> "DELETE_DIALOG_UNVERIFIED"
                else -> "DELETE_DIALOG_ACTION_FAILED"
            })
            return ActionResult(false, "$reason Stop and inspect. Do not retry.", uncertain = toolbarOpened)
        }
        return ActionResult(true, "Delete for me was tapped once. Check the exact message before reporting deletion. Do not retry.",
            uncertain = true)
    }

    private suspend fun deleteFixtureMessages(
        acc: GlidewishAccessibilityService, request: String, history: GestureHistory,
        initial: com.glidewish.app.access.ChatScreen, targetCalls: List<ToolCall>,
        previous: ChatChecks.PreviousTarget?,
    ): ActionResult {
        if (initial.hasDelete || initial.hasTitle("Message actions") || initial.hasTitle("Delete message"))
            return ActionResult(false, "Close the open menu before deleting a message.")
        if (!initial.hasChatComposer)
            return ActionResult(false, "Open the chat with no message selected before choosing a new one.")
        if (history.attemptedChatAction(initial.owner, "delete"))
            return ActionResult(false, "This request already attempted deletion. Inspect the chat without repeating.")
        if (previous == null && targetCalls.size > 1) {
            val targets = targetCalls.map {
                ChatChecks.DeleteTarget(it.args.optString("text").trim(), it.args.optString("order").uppercase(Locale.ROOT))
            }
            val visible = targets.map { it.text }.distinct().associateWith(initial::rows)
            val duplicateOrderValid = targets.all {
                visible.getValue(it.text).size <= 1 || ChatChecks.consistentOrder(request, it.order)
            }
            if (!duplicateOrderValid || !ChatChecks.canPlanDeletes(targets, visible))
                return ActionResult(false, "The complete list could not be verified in this chat. Nothing was deleted.")
        }
        hideOverlaysForAction()
        return try {
            delay(50L)
            var verified = 0
            fun partial(result: ActionResult): ActionResult =
                if (targetCalls.size <= 1) result else ActionResult(
                    false, "Verified $verified of ${targetCalls.size} deletions. ${result.message}",
                    uncertain = result.uncertain || verified > 0,
                )
            for ((index, targetCall) in targetCalls.withIndex()) {
                if (!directChatStillAllowed(request, history) || screenIsHidden() ||
                    (index > 0 && requests.overActionLimit()))
                    return partial(ActionResult(false, "The chat, request or action budget changed. Stopped."))
                val thread = acc.chatScreen()?.takeIf {
                    it.fixtureChat && it.owner == initial.owner && it.window == initial.window &&
                        it.hasChatComposer && !it.hasDelete &&
                        !it.hasTitle("Message actions") && !it.hasTitle("Delete message")
                } ?: return partial(ActionResult(false, "The chat changed or a dialog is open. No deletion attempted."))
                val text = targetCall.args.optString("text").trim()
                val order = targetCall.args.optString("order").uppercase(Locale.ROOT)
                val pair = if (previous != null) {
                    val currentPrevious = ChatChecks.resolvePrevious(request, thread.allMessages())
                        ?: return partial(ActionResult(false, "The referenced message changed or disappeared. Nothing deleted."))
                    val reference = ChatChecks.previousReference(request)
                    if (!text.equals(currentPrevious.text, true) && !text.equals(reference, true))
                        return partial(ActionResult(false, "The target is not the message before the reference. Nothing deleted."))
                    thread.messageRows().singleOrNull { it.first == currentPrevious.bubble }
                        ?: return partial(ActionResult(false, "Could not locate the exact message before the reference. Nothing deleted."))
                } else {
                    if (!ChatChecks.consistentOrder(request, order))
                        return partial(ActionResult(false, "Message order conflicts with the request. No deletion attempted."))
                    thread.pick(text, order)
                        ?: return partial(ActionResult(false, "No unambiguous long-clickable message. Inspect the chat. Do not delete."))
                }
                val (targetBubble, targetRow) = pair
                val rowsBefore = thread.messageRows()
                val beforeOrdered = rowsBefore.map { it.first.text }
                val targetIndex = rowsBefore.indexOfFirst { it.second == targetRow && it.first == targetBubble }
                if (targetIndex < 0)
                    return partial(ActionResult(false, "Could not identify the exact message row. Nothing deleted."))
                if (!acc.holdChatMessage(targetRow))
                    return partial(ActionResult(false, "Message long-press was rejected. Nothing deleted."))
                var actionDialog: com.glidewish.app.access.ChatScreen? = null
                var deleteOption: android.view.accessibility.AccessibilityNodeInfo? = null
                val actionsReady = OutcomeChecks.stable(true, attempts = 16, pause = { delay(80L) }) {
                    if (!directChatStillAllowed(request, history) || screenIsHidden()) return@stable false
                    val dialog = acc.chatScreen()?.takeIf {
                        it.fixtureChat && it.owner == initial.owner && it.window != initial.window &&
                            it.hasTitle("Message actions")
                    } ?: return@stable false
                    val option = dialog.button("delete") ?: return@stable false
                    actionDialog = dialog
                    deleteOption = option
                    true
                }
                if (!actionsReady || actionDialog == null || deleteOption == null)
                    return partial(ActionResult(false, "The message actions menu did not show a unique Delete option. No deletion attempted."))
                if (!directChatStillAllowed(request, history) || screenIsHidden())
                    return partial(ActionResult(false, "The request or screen changed before Delete. Nothing deleted."))
                if (index == 0 && !history.beginChatAction(initial.owner, "delete"))
                    return partial(ActionResult(false, "Delete was already attempted for this request."))
                if (!acc.activateButton(deleteOption!!, "delete"))
                    return partial(ActionResult(false, "The Delete menu item was rejected. Nothing deleted."))
                var scopeDialog: com.glidewish.app.access.ChatScreen? = null
                var localOption: android.view.accessibility.AccessibilityNodeInfo? = null
                val scopeReady = OutcomeChecks.stable(true, attempts = 16, pause = { delay(80L) }) {
                    if (!directChatStillAllowed(request, history) || screenIsHidden()) return@stable false
                    val dialog = acc.chatScreen()?.takeIf {
                        it.fixtureChat && it.owner == initial.owner && it.window != initial.window &&
                            it.hasTitle("Delete message")
                    } ?: return@stable false
                    val option = dialog.button("delete for me") ?: return@stable false
                    scopeDialog = dialog
                    localOption = option
                    true
                }
                if (!scopeReady || scopeDialog == null || localOption == null)
                    return partial(ActionResult(false, "Delete opened, but no stable Delete for me option was found. Stop and inspect. Do not retry.",
                        uncertain = true))
                if (!directChatStillAllowed(request, history) || screenIsHidden())
                    return partial(ActionResult(false, "The request or screen changed before Delete for me. Stop and inspect.",
                        uncertain = true))
                if (!acc.activateButton(localOption!!, "delete for me"))
                    return partial(ActionResult(false, "Delete for me could not be activated. Stop and inspect. Do not retry.",
                        uncertain = true))
                val removed = OutcomeChecks.stable(true, attempts = 16, pause = { delay(100L) }) {
                    if (!directChatStillAllowed(request, history) || screenIsHidden()) return@stable false
                    val after = acc.chatScreen()?.takeIf {
                        it.fixtureChat && it.owner == initial.owner && it.window == initial.window &&
                            it.hasChatComposer && !it.hasDelete &&
                            !it.hasTitle("Message actions") && !it.hasTitle("Delete message")
                    } ?: return@stable false
                    ChatChecks.removedOne(beforeOrdered, after.allMessages().map { it.text }, targetIndex)
                }
                if (!removed)
                    return partial(ActionResult(false, "Delete for me was tapped once, but the exact message disappearance was not verified. Stop and inspect. Do not retry.",
                        uncertain = true))
                verified++
            }
            ActionResult(
                true,
                if (targetCalls.size == 1 && previous != null) "Verified the message before the reference disappeared after Delete for me."
                else "Verified $verified messages deleted for me.",
                verified = true,
            )
        } finally {
            if (history.attemptedChatAction(initial.owner, "delete")) history.finishLocalDelete()
            selection = null
            restoreOverlaysAfterAction()
        }
    }

    private fun directChatStillAllowed(request: String, history: GestureHistory) =
        !voiceStopped && !stopping && history === gestures && requests.text == request &&
            requests.isActive(SystemClock.elapsedRealtime()) &&
            !audioUntrusted()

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
        val button = before.documentSend(target)
        if (button == null || !button.refresh() || !button.isVisibleToUser || !button.isEnabled) {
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
        singleDispatch: Boolean = false,
    ): ActionResult {
        suspend fun genericTap() = resolved?.let { acc.tapResolved(it, allowTouchFallback = !singleDispatch) }
            ?: ActionResult(false, "No unique visible target. Inspect controls.")
        val screen = acc.chatScreen() ?: return genericTap()
        if (pendingSend != null && (!pendingSend.matches(
                screen.owner, screen.window, screen.draft,
                resolved?.clickable?.let { it == screen.button(label) } == true,
            ) || (pendingSend.header != null && pendingSend.header != screen.conversationHeader) ||
                pendingSend.quote != screen.signalQuote()))
            return ActionResult(false, "Chat, draft, quote or Send control changed. No message sent.", 0L)
        val send = label == "send" || label == "send message"
        val delete = label.startsWith("delete")
        val ticket = selection
        if (!(send && pendingSend != null) && !(delete && ticket != null)) return genericTap()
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
        val beforeDialog = acc.dialogKey(screen.owner)
        val beforeRows = screen.rowNodes(ticket.bubble.text)
        val activated = button == resolved?.clickable && if (screen.whatsapp)
            acc.activateDeleteControl(button, label) else acc.activateButton(button, label)
        if (!activated)
            return ActionResult(false, "Delete control unavailable or rejected.")
        delay(550)
        val next = if (screenIsHidden()) null else acc.chatScreen()
        if (next != null && next.owner == ticket.owner && next.hasDelete &&
            acc.dialogKey(ticket.owner)?.let { it != beforeDialog } == true) {
            val signature = acc.screenSignature()
            selection = ticket.copy(window = next.window, signature = signature, dialog = true)
            return ActionResult(true, "Delete options opened. Nothing verified deleted. Confirm exact scope.")
        }
        if (!ticket.dialog && next != null && next.owner == ticket.owner && next.window == ticket.window &&
            ticket.row in beforeRows && next.rowNodes(ticket.bubble.text) == beforeRows - ticket.row && next.hasChatComposer) {
            return ActionResult(true, "Verified the selected message disappeared.", verified = true)
        }
        return ActionResult(false, "Delete control activated once. Inspect the exact message. Never retry.", uncertain = true)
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
        val storeSearchText: String? = null,
    ) {
        fun isStoreSearch(controls: List<String>, request: String, inDialog: Boolean): Boolean =
            resolved?.clickable?.isCheckable != true &&
                PlayStoreSearch.authorizes(call, target, controls, request, storeSearchText, inDialog)
    }

    private fun buildGateCall(call: ToolCall, controlId: String? = null): GateCall {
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
            controlId = controlId,
        )
    }

    private fun exactChange(
        call: ToolCall, target: GateTarget, resolved: ResolvedTarget?, request: String, recent: String?,
    ): Boolean = when (call.name) {
        "set_toggle" -> target.labels.isNotEmpty() && ActionRisk.exactChange(request,
            call.args.optString("name"), call.args.optString("state"))
        "close_recent_task" -> recent != null && TaskSafety.resolve(request, recent, lastHomeApp,
            SystemClock.elapsedRealtime()) != null
        "draw_on_canvas" -> DRAW_REQUEST.containsMatchIn(request) && !DRAW_NEGATION.containsMatchIn(request)
        "clear_text" -> target.labels.any { ActionRisk.exactChange(request, it) }
        "type_text" -> ActionRisk.spokenText(request, call.args.optString("text")) ||
            (target.labels.any { ActionRisk.exactChange(request, it) } &&
                call.args.optString("text").let { it.isNotBlank() && request.contains(it) })
        else -> resolved?.clickable?.takeIf { it.isCheckable }?.let { node ->
            ActionRisk.exactChange(request, resolved.matchedLabel, if (node.checkedOnDevice()) "off" else "on")
        } == true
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
                ), editor = acc.fieldState())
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
                if (x != null && y != null) resolved = acc.resolvePointTarget(x, y, blockedApps,
                    adjust = call.name != "tap")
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
                resolved = if (gc.controlId != null) acc.resolveIndexedControl(gc.controlId)
                    else q.takeIf(String::isNotEmpty)?.let { acc.resolveTextTarget(it, blockedApps) }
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
        val storeSearchText = if (PlayStoreSearch.isStore(target.packageName)) {
            when (call.name) {
                "tap", "tap_text" -> if (resolved?.clickable == null) null else {
                    acc.searchEditorText(target.packageName, runCatching { acc.fieldState() }.getOrNull())
                }
                "type_text", "press_key" -> acc.searchEditorText(target.packageName, editor)
                else -> null
            }
        } else null
        return GateCheck(gc, target, resolved, editor, storeSearchText)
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
        logReason("APPROVAL_REQUIRED")
        when (review(acc, prompt, signature)) {
            ReviewResult.CANCELLED -> {
                logReason("APPROVAL_CANCELLED")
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
        logReason("APPROVAL_GRANTED")
        SessionBus.setStatus("Working on it…")
        return null to fresh.resolved
    }

    private data class CalculatorInput(val pad: GlidewishAccessibilityService.Keypad, val buttonId: String?)

    private suspend fun enterCalculation(
        task: Calculation, initial: GlidewishAccessibilityService.Keypad,
        acc: GlidewishAccessibilityService, request: String
    ): ActionResult {
        fun stop(reason: String) = ActionResult(false,
            "$reason Inspect the current calculator display and continue with one visible key at a time. Do not replay entered keys.", 0L)
        fun calculatorArgs(text: String) = JSONObject().put("risk", "NONE").put("effect", "Enter calculator input")
            .put("user_asked", true).put("scope", "one").put("text", text)
        var pad = initial
        var expected = Calculation.normalizeDisplay(pad.formula)
        var justCleared = false
        var useDigitKeys = initial.owner == "com.vivo.calculator"
        val start = gestures
        for (step in 0..task.expression.length + 1) {
            if (start !== gestures || request != requests.text || screenIsHidden()) return stop("Request or screen changed.")
            if (expected == "0" && (step == 0 || justCleared)) expected = ""
            val next = task.nextInput(expected, step == 0 || justCleared, step == 0 && Regex("""(?i)\bclear\b""").containsMatchIn(request))
                ?: return stop("Unexpected calculator entry.")
            val number = next.all { it.isDigit() }
            var applied = if (number && !useDigitKeys) {
                executeTool(ToolCall("", "type_text", calculatorArgs(next)), CalculatorInput(pad, null))
            } else null
            if (applied?.keypadFallback == true) {
                delay(220)
                if (start !== gestures || request != requests.text || screenIsHidden() || acc.keypad() != pad)
                    return stop("Calculator changed after paste refusal.")
                useDigitKeys = true
                applied = null
            }
            val key = if (number && useDigitKeys) next.take(1) else next
            if (applied == null) {
                val (id, label) = pad.buttons[key] ?: return stop("Key unavailable.")
                applied = executeTool(ToolCall("", "tap_text", calculatorArgs(label)), CalculatorInput(pad, id))
            }
            if (!applied.ok) return stop("Calculator input was not confirmed.")
            justCleared = key == "clear"
            expected = when (key) {
                "clear" -> ""
                "=" -> task.answer
                else -> expected + key
            }
            var confirmed = false
            for (attempt in 0..7) {
                delay(if (attempt == 0) 160L else 70L)
                if (stopping || voiceStopped || start !== gestures || request != requests.text || screenIsHidden())
                    return stop("Interrupted.")
                val updated = acc.keypad() ?: continue
                if (updated.owner != initial.owner || updated.window != initial.window) return stop("Window changed.")
                val display = Calculation.normalizeDisplay(updated.formula)
                if (display == expected || (key == "clear" && display == "0") ||
                    (key == "=" && display == task.expression && Calculation.normalizeDisplay(updated.result).removePrefix("=") == task.answer)) {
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

    private suspend fun executeTool(
        call: ToolCall, required: CalculatorInput? = null, controlId: String? = null,
    ): ActionResult {
        if (!input.acceptsTools) return ActionResult(false, "The user has control. Wait for a new request.", 0L)
        val acc = GlidewishAccessibilityService.instance
            ?: return ActionResult(false, "The Glidewish accessibility service is not running", 0L)
        val readOnlyTool = call.name == "wait" || call.name == "get_ui_tree"
        val declared = RiskDeclaration.parse(call.args::opt)
        if (call.name in ActionRisk.tools && declared == null)
            return ActionResult(false, "RISK_DECLARATION_INVALID", 0L, expectScreenChange = false)
        if (call.name !in ActionRisk.tools && !readOnlyTool) return ActionResult(false, "Unknown tool.", 0L)
        // Live tool calls can precede the final user transcription chunks.
        // Wait briefly for the transcript, never infer authorization from tool arguments.
        if (!readOnlyTool) {
            // The model can start speaking a tool call a moment before the input
            // transcription chunk arrives; give the transcript a short chance to land.
            for (i in 0 until 12) {
                if (stopping || voiceStopped) break
                if (requests.isActive(SystemClock.elapsedRealtime()) && requests.text.isNotBlank() &&
                    !PolicyRules.isOnlyAddressing(requests.text)) break
                delay(60L)
            }
            if (stopping || voiceStopped) return ActionResult(false, "Cancelled. No action taken.", 0L)
            if (!requests.isActive(SystemClock.elapsedRealtime()) || requests.text.isBlank() ||
                PolicyRules.isOnlyAddressing(requests.text)) {
                logReason("NO_USER_REQUEST")
                return ActionResult(false, "Blocked: there is no active user request. Wait for the user's instruction.", 0L)
            }
            // The turn is still open, so more transcript chunks can still land. Gating on
            // a request prefix ("glide" instead of "glide install telegram") produced
            // approval prompts the user had already answered in advance. Wait for the
            // request text to stop changing, or for the turn to close, before gating.
            if (turnAwaitingReply) {
                var stable = requests.text
                for (i in 0 until 10) {
                    delay(100L)
                    if (stopping || voiceStopped || !requests.isActive(SystemClock.elapsedRealtime())) break
                    if (requests.text == stable) break
                    stable = requests.text
                }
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
        val policyRequest = requests.text.ifBlank { PolicyRules.stripAddressing(currentUserRequest) }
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
            approvals.clearChain()
            return ActionResult(false, "Possible credential input. Let the user authenticate privately.")
        }
        val label = if (call.name == "tap_text") call.args.optString("text").trim().lowercase() else ""

        // Cheap eligibility checks run before any approval prompt so the user is never
        // asked to approve an action that the existing safety rules will refuse anyway.
        // Private screens are checked before resolution so hidden labels never reach a prompt.
        if (screenIsHidden() && isBlockedOnPrivateScreen(call)) {
            acc.clearMarks()
            SessionBus.setStatus("Private screen hidden")
            if (call.name == "handle_permission") {
                logReason("PERMISSION_WITHHELD")
                return ActionResult(false, "The permission prompt is unavailable through Glidewish on this screen. Make the choice in Android.", 0L)
            }
            return ActionResult(
                false,
                "Protected screen. Stop until the user leaves it.",
                0L
            )
        }
        SessionBus.setStatus(when (call.name) {
            "get_ui_tree" -> "Reading controls…"
            "open_app" -> "Opening app…"
            "scroll_to" -> "Searching screen…"
            "open_url" -> if (call.args.optString("url").contains("/search?")) "Searching web…" else "Opening page…"
            "type_text" -> "Typing…"
            "annotate_screen", "point_at" -> "Marking screen…"
            "draw_on_canvas" -> "Drawing…"
            "handle_permission" -> "Checking permission…"
            else -> "Working on it…"
        })
        if (required == null && call.name in OBSERVED_INPUT_TOOLS &&
            (observedScreen == null || observedScreen != acc.actionScene())) {
            logReason("OBSERVATION_REQUIRED")
            return ActionResult(false, "Observe the current screen with get_ui_tree before acting.", 0L)
        }
        if (call.name == "tap_control") {
            val id = call.args.optString("id")
            val target = acc.resolveIndexedControl(id)
                ?: return ActionResult(false, "That control is stale, hidden or covered. Read get_ui_tree again.", 0L)
            val args = JSONObject(call.args.toString()).put("text", target.matchedLabel)
            return executeTool(call.copy(name = "tap_text", args = args), required, controlId = id)
        }
        if (call.name == "handle_permission" ||
            call.name in PERMISSION_INPUT_TOOLS && acc.permissionPromptActive()) {
            val dialog = acc.permissionDialog()
                ?: return ActionResult(false, "No supported Android runtime permission dialog is visible.", 0L)
            val proposedChoice = when (call.name) {
                "handle_permission" -> PermissionChoice.forTool(call.args.optString("choice"))
                "tap_text" -> PermissionChoice.forLabel(label)
                else -> null
            }
            if (proposedChoice == null)
                return ActionResult(false, "Use handle_permission with a visible permission choice.", 0L)
            val explicit = RuntimePermission.authorize(policyRequest, dialog.message, dialog.choices.keys)
            if (explicit != null && explicit != proposedChoice)
                return ActionResult(false, "The requested permission choice differs from this control. Inspect and choose again.", 0L)
            val choice = proposedChoice
            run {
                if (explicit == null && !RuntimePermission.reviewOption(choice, dialog.choices.keys))
                    return ActionResult(false, "Use the visible one-time option, or ask the user to specify a different choice.", 0L)
                val button = dialog.choices[choice]?.label?.takeIf { it.isNotBlank() }
                    ?: return ActionResult(false, "Android permission option unavailable.", 0L)
                // The user's own request names this exact visible choice; do not ask again.
                if (explicit == null) {
                    val detail = "Android prompt: “${dialog.message.take(240)}”. Choose “$button” once?"
                    if (review(acc, detail, acc.screenSignature()) != ReviewResult.ALLOWED)
                        return ActionResult(false, "Permission choice was not confirmed. No input sent.", 0L)
                }
                val permitKey = acc.screenSignature()
                if (!approvals.reserve(permitKey, "permission/$choice"))
                    return ActionResult(false, "Permission input already attempted.", 0L)
            }
            hideOverlaysForAction()
            try {
                delay(50L)
                if (!input.acceptsTools || requests.text != policyRequest || screenIsHidden())
                    return ActionResult(false, "The request or screen changed. Permission choice cancelled.", 0L)
                return acc.choosePermission(dialog, choice)
            } finally {
                restoreOverlaysAfterAction()
            }
        }
        if (call.name == "clear_annotations") {
            acc.clearMarks()
            screenCapture?.requestFrame()
            return ActionResult(true, "Screen marks cleared.", 0L, expectScreenChange = false)
        }
        if (call.name in SCREEN_CHANGING_TOOLS && call.name != "wait") acc.clearMarks()
        val markById = call.name == "annotate_screen" && call.args.optString("control_id").isNotBlank() &&
            !call.args.has("start")
        if (call.name in POSITION_TOOLS && !markById) {
            if (observedFrame == 0L && queuedFrame == 0L)
                return ActionResult(false, "No safe screenshot yet. Read get_ui_tree before using positions.", 0L)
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
        // Central Kotlin security gate: every tool call is checked locally against what it
        // would really act on. Prompt wording alone can never bypass this.
        val localDelete = call.name in setOf("delete_message", "delete_messages", "delete_my_messages_today")
        val gateLabel = label
        var pendingSend: ChatChecks.PendingSend? = null
        var gateResolved: ResolvedTarget? = null
        val gateBlockedApps = AppSettings.blockedApps(this)
        val gateCall = buildGateCall(call, controlId)
        val gateCheck = if (readOnlyTool) null else resolveGate(call, gateCall, acc, gateBlockedApps)
        if (controlId != null && gateCheck?.resolved == null)
            return ActionResult(false, "The chosen control changed. Read get_ui_tree again.", 0L)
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
            required == null && call.name in setOf("tap", "tap_text", "long_press", "double_tap")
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
        var verifiedStoreSearch = false
        if (gateCheck != null && gateTarget != null) {
            val untrustedAudio = audioUntrusted()
            val verdict = ToolGate.verdict(
                gateCall, gateTarget, policyRequest, acc.packageName,
                audioUntrusted = untrustedAudio,
                overActionLimit = gateLimitHit,
                userBlocked = gateBlockedApps,
            )
            if (verdict == Verdict.BLOCK) {
                logReason("TOOL_GATE_BLOCKED")
                return ActionResult(
                    false,
                    "Blocked by Glidewish safety policy: this control is protected or does not match the checked target. Do not retry; inspect the screen or ask the user.",
                    0L
                )
            }
            gateResolved = gateCheck.resolved
            // Validate before requesting approval. Keep this attempt consumed even if
            // the review is cancelled, the screen changes or the app rejects the input.
            val chatAction = ChatChecks.actionName(gateLabel)
            if (call.name == "tap_text" && chatAction in setOf("send", "delete") ) {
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
                    if (chatAction == "delete" && selection != null && selection?.let {
                            it.owner == chat.owner && it.window == chat.window &&
                                (it.dialog || chat.stillSelected(it.bubble.text, it.row))
                        } != true) return ActionResult(false, "Selection changed. Nothing deleted.", 0L)
                    val reference = ChatChecks.previousReference(policyRequest)
                    if (chatAction == "delete" && selection?.dialog != true && reference != null &&
                        selection?.bubble?.text?.trim().equals(reference, true) == true)
                        return ActionResult(false, "The reference message itself is not the message before it. Nothing deleted.", 0L)
                    val sendTarget = pendingSend
                    if (sendTarget != null && chat.textChat) {
                        if (!history.beginTextSend(sendTarget, policyRequest))
                            return ActionResult(false, "This draft was already attempted or another distinct message was not requested. No message sent.", 0L,
                                expectScreenChange = false)
                    } else if (selection?.dialog != true && !history.beginChatAction(chat.owner, gateLabel)) {
                        return ActionResult(false, "Already attempted this chat action. Do not retry. Wait for a new user request.", 0L)
                    }
                }
            }
            val controls = acc.riskLabels(gateResolved)
            val labels = if (call.name == "set_toggle") gateTarget.labels else controls
            val isAttachmentSend = attachment != null && gateLabel in ATTACHMENT_SEND_LABELS
            val intrinsic = when {
                localDelete -> Risk.DELETE
                pendingSend != null || isAttachmentSend || (gateCall.isEnter && !gateTarget.isSearchField) -> Risk.SEND
                call.name == "press_key" && gateCall.key.uppercase() in setOf("POWER_MENU", "LOCK_SCREEN") -> Risk.SECURITY
                call.name in setOf("volume", "clear_text", "draw_on_canvas", "close_recent_task") ||
                    (call.name == "set_toggle" && gateTarget.key.isNotEmpty()) -> Risk.CHANGE
                else -> Risk.NONE
            }
            val controlFloor = ActionRisk.floor(labels, gateResolved?.clickable?.isCheckable == true)
            val targetApp = gateTarget.packageName
            val stage = acc.dialogKey(targetApp, gateResolved?.windowId)
            val storeQuery = if (!untrustedAudio && !gateLimitHit) {
                PlayStoreSearch.installQuery(
                    gateCall, gateTarget, controls, policyRequest, call.args.optString("app"), acc.topPackageName(),
                    inDialog = stage != null,
                )
            } else null
            if (storeQuery != null) {
                if (history.playStoreSearch.equals(storeQuery, ignoreCase = true))
                    return ActionResult(false, "This Play Store search already opened. Inspect its results.", 0L)
                history.playStoreSearch = storeQuery
                val search = acc.openPlayStoreSearch(storeQuery)
                if (search != null) {
                    selection = null
                    attachment = null
                    lastHomeApp = null
                    logReason(if (search.verified) "PLAY_STORE_SEARCH_VERIFIED" else "PLAY_STORE_SEARCH_OPENED")
                    return search
                }
                history.playStoreSearch = null
            }
            verifiedStoreSearch = gateCheck.isStoreSearch(controls, policyRequest, stage != null)
            val risk = PlayStoreSearch.editorRisk(gateCall, requireNotNull(declared), verifiedStoreSearch)
            // Typing into a verified chat composer only edits a local draft; nothing leaves
            // the device until the separate Send tap or Enter press, which keep their own
            // SEND gate. Other editors (address bars, search fields, unknown live fields)
            // preserve the declaration and its approval requirement.
            val draftComposer = call.name == "type_text" && gateCheck.editor != null &&
                !gateTarget.isAddressBar && !gateTarget.isSearchField &&
                acc.chatScreen()?.hasChatComposer == true
            val localRisk = if (draftComposer && risk.risk == Risk.SEND) risk.copy(risk = Risk.CHANGE) else risk
            val genericButton = ActionRisk.genericConfirmation(controls)
            val prior = approvals.expectedInDialog(targetApp, stage)
            val floor = maxOf(intrinsic, controlFloor, if (genericButton) prior?.risk ?: Risk.NONE else Risk.NONE)
            val declaredScope = if (genericButton && prior != null) maxOf(localRisk.scope, prior.scope) else localRisk.scope
            val scope = if (maxOf(localRisk.risk, floor) == Risk.DELETE) ActionRisk.scope(declaredScope, labels, call.name) else declaredScope
            val unknown = call.name in CONTROL_INPUT_TOOLS &&
                ActionRisk.needsControlReview(targetApp, labels, controlFloor, verifiedStoreSearch)
            val exact = when (maxOf(localRisk.risk, floor)) {
                Risk.SEND -> ActionRisk.exactSend(policyRequest, pendingSend?.header, pendingSend?.draft)
                Risk.DELETE -> {
                    val selected = selection
                    val item = selected?.bubble?.text ?: if (localDelete) call.args.optString("text")
                        else ActionRisk.namedDeleteTarget(controls).orEmpty()
                    val reference = if (localDelete && call.name == "delete_message" && selected == null)
                        ChatChecks.previousReference(policyRequest) else null
                    val referenceExact = reference != null && run {
                        val screen = acc.chatScreen()?.takeIf { it.whatsapp || it.fixtureChat } ?: return@run false
                        val previous = ChatChecks.resolvePrevious(policyRequest, screen.allMessages()) ?: return@run false
                        val asked = item.trim()
                        (asked.equals(previous.text, true) || asked.equals(reference, true)) &&
                            ChatConfirmation.direct(policyRequest, "delete", localDelete = true) &&
                            ChatConfirmation.allowsLocalDeleteCount(policyRequest, 1)
                    }
                    ActionRisk.exactDelete(policyRequest, item) || referenceExact ||
                        (selected != null && selected.order != "UNIQUE" &&
                        ChatConfirmation.direct(policyRequest, "delete", localDelete = true) &&
                        ChatChecks.consistentOrder(policyRequest, selected.order) &&
                        Regex("""(?i)\b(newest|oldest|first|last)\b""").containsMatchIn(policyRequest))
                }
                Risk.CHANGE -> exactChange(call, gateTarget, gateResolved, policyRequest, proposed)
                else -> false
            }
            val outside = outsideText || acc.privacy().outsideText
            val decision = ActionRisk.decide(localRisk, floor, scope, unknown, outside, exact)
            if (floor > localRisk.risk) logReason("RISK_FLOOR_RAISED")
            val targetEvidence = when (decision.risk) {
                Risk.DELETE -> selection?.bubble?.text ?: ActionRisk.namedDeleteTarget(controls)
                Risk.SEND -> pendingSend?.let { "${it.header}/${it.draft}" }
                Risk.MONEY -> ActionRisk.paymentAmount(controls)
                else -> null
            }
            val effect = ApprovedEffect(targetApp, localRisk.effect, decision.risk, decision.scope, targetEvidence)
            val eligible = gateResolved?.clickable != null &&
                (genericButton || (controlFloor != Risk.NONE && controlFloor == decision.risk))
            val control = gateResolved?.let(acc::actionControlKey) ?: gateTarget.key.ifBlank { call.name }
            val dispatchedKey = pendingSend?.let { "$control/${it.header}/${it.draft}/${it.quote}" } ?: control
            val beforeStage = stage ?: "initial"
            if (approvals.wasPressed(beforeStage, dispatchedKey))
                return ActionResult(false, "This control was already activated for this action. Inspect the current screen.", 0L)
            val alreadyApproved = approvals.covers(effect, stage, dispatchedKey, eligible)
            // Keep genuine asks for unverified URLs, address-bar input and Enter submits.
            // An explicitly requested, exact set_toggle is authorized by the request itself.
            val legacyApproval = verdict == Verdict.CONFIRM && (call.name == "open_url" ||
                (call.name == "type_text" && gateTarget.isAddressBar) || gateCall.isEnter)
            val chatApproval = AppSettings.confirmChat(this) && (pendingSend != null || localDelete ||
                (selection != null && ChatChecks.actionName(gateLabel) == "delete"))
            val mustAsk = decision.ask || legacyApproval || chatApproval || gateLimitHit ||
                (untrustedAudio && (decision.risk != Risk.NONE || verdict == Verdict.CONFIRM))
            val reuse = alreadyApproved && !untrustedAudio &&
                (decision.risk != Risk.SEND || !outside || approvals.hasExplicitApproval(stage))
            if (call.name == "double_tap" && (mustAsk || decision.risk >= Risk.SEND))
                return ActionResult(false, "Choose one tap on the exact control for this action.", 0L)
            if (mustAsk && !reuse) {
                if (unknown) logReason("UNKNOWN_SENSITIVE_CONTROL")
                if (decision.risk == Risk.SEND && outside) logReason("SEND_AFTER_OUTSIDE_TEXT")
                val detail = ToolGate.prompt(gateCall, gateTarget, acc.packageName, untrustedAudio, gateLimitHit)
                val attachmentDetail = if (isAttachmentSend) attachment?.target?.let {
                    if (acc.chatScreen()?.documentSend(it) == null)
                        return ActionResult(false, "The attachment preview needs a verified file and recipient.", 0L)
                    "Send “${it.filename}” to “${it.recipient}”?\n"
                }.orEmpty() else ""
                val question = if (decision.risk == Risk.NONE) detail else attachmentDetail +
                    "Approve ${decision.risk.name.lowercase()} (${decision.scope.name.lowercase()})? ${risk.effect}\n$detail"
                val (denied, fresh) = confirmGate(acc, call, gateCall, gateTarget, gateBlockedApps, question)
                if (denied != null) return denied
                if (fresh != null) gateResolved = fresh
            }
            // One explicit continuation grants a fresh action budget for this request.
            if (gateLimitHit) requests.extendAfterLimitConfirmation()
            if (mustAsk || reuse || decision.risk in setOf(Risk.SEND, Risk.DELETE, Risk.MONEY, Risk.SECURITY)) {
                if (!approvals.reserve(beforeStage, dispatchedKey))
                    return ActionResult(false, "This action was already attempted. Inspect without repeating.", 0L)
                if (reuse) logReason("APPROVAL_REUSED")
                if (mustAsk || reuse || (exact && decision.risk != Risk.NONE)) {
                    val explicitApproval = (mustAsk && !reuse) || (reuse && approvals.hasExplicitApproval(stage))
                    dispatchedApproval = DispatchedApproval(effect, beforeStage, explicitApproval)
                }
            }
            if (call.name == "delete_my_messages_today") {
                return deleteMyMessagesToday(call, acc, policyRequest, history, extraRisk = attachment != null)
            }
            if (localDelete) {
                return deleteMessage(call, acc, policyRequest, history, extraRisk = attachment != null)
            }
            if (call.name in setOf("type_text", "tap_text", "tap") && required == null && !calculatorShortcutTried && decision.risk == Risk.NONE) {
                val task = Calculation.parse(policyRequest)
                val pad = task?.let { acc.keypad() }
                if (task != null && pad != null) {
                    val first = task.nextInput(pad.formula, first = true,
                        clearRequested = Regex("""(?i)\bclear\b""").containsMatchIn(policyRequest))
                    val key = first?.let { if (it.all(Char::isDigit)) it.take(1) else it }
                    val onExpectedKey = key != null && pad.buttons[key]?.first?.let {
                        gateResolved?.clickable?.viewIdResourceName == it && gateResolved?.windowId == pad.window
                    } == true
                    val enteringOperand = call.name == "type_text" && first != null &&
                        task.acceptsProposal(call.args.optString("text"), first)
                    if (onExpectedKey || enteringOperand) {
                        calculatorShortcutTried = true
                        return enterCalculation(task, pad, acc, policyRequest)
                    }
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
        val dispatchBefore = if (dispatchedApproval != null) acc.screenSignature() else null
        if (pending != null && label in ATTACHMENT_SEND_LABELS) {
            hideOverlaysForAction()
            try {
                delay(50L)
                if (history !== gestures || requests.text != policyRequest || !input.acceptsTools ||
                    screenIsHidden() || dispatchBefore != acc.screenSignature())
                    return ActionResult(false, "The file preview or request changed. Nothing sent.", 0L)
                return sendAttachment(pending, acc)
            } finally {
                restoreOverlaysAfterAction()
            }
        }
        if (call.name in setOf("open_app", "open_url", "select_message", "type_text") ||
            (call.name == "press_key" && call.args.optString("key").uppercase() in setOf("HOME", "BACK", "RECENTS"))) {
            attachment = null
        }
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
            if (!readOnlyTool && (history !== gestures || requests.text != policyRequest || !input.acceptsTools ||
                (dispatchBefore != null && dispatchBefore != acc.screenSignature()))) {
                return ActionResult(false, "The request or control changed. Inspect the current screen.", 0L)
            }
            if (gateCheck != null && gateTarget != null && gateTarget.key.isNotEmpty()) {
                val recheck = resolveGate(call, gateCall, acc, gateBlockedApps)
                if (recheck.target.key != gateTarget.key) {
                    return ActionResult(false, "The target control changed before acting. Stop and inspect.", 0L)
                }
                if (verifiedStoreSearch && (recheck.storeSearchText != gateCheck.storeSearchText ||
                        !recheck.isStoreSearch(acc.riskLabels(recheck.resolved), policyRequest,
                            acc.dialogKey(recheck.target.packageName, recheck.resolved?.windowId) != null))) {
                    return ActionResult(false, "The Play Store search changed before acting. Inspect the current screen.", 0L)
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
                "annotate_screen" -> annotateScreen(call, acc)
                "draw_on_canvas" -> drawRequestedShape(call, acc, policyRequest)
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
                    else gateResolved?.let { acc.tapResolved(it, allowTouchFallback = dispatchedApproval == null) }
                        ?: ActionResult(false, "Target unavailable")
                }

                "long_press" -> {
                    val x = call.numberArg("x")
                    val y = call.numberArg("y")
                    if (x == null || y == null) ActionResult(false, "long_press needs numeric x and y", 0L)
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

                "tap_text" -> chatTap(label, acc, gateResolved, pendingSend, singleDispatch = dispatchedApproval != null)

                "set_toggle" -> {
                    val name = call.args.optString("name", "").trim()
                    val state = call.args.optString("state", "").trim().uppercase(Locale.ROOT)
                    if (name.isEmpty()) {
                        ActionResult(false, "set_toggle needs a toggle name", 0L)
                    } else if (state != "ON" && state != "OFF") {
                        ActionResult(false, "set_toggle state must be ON or OFF", 0L)
                    } else {
                        if (acc.inspectToggle(name) == null && gateTarget?.key.isNullOrEmpty()) {
                            val opened = acc.pressKey("QUICK_SETTINGS")
                            if (opened.ok) opened.copy(message = "Quick Settings opened. Inspect the current tiles before toggling.") else opened
                        } else acc.setToggle(name, state == "ON", gateTarget?.key.orEmpty())
                    }
                }

                "type_text" -> when {
                    required != null -> acc.enterOperand(required.pad, call.args.optString("text"))
                    acc.keypad() != null -> ActionResult(false,
                        "This formula field can display unevaluated text. Use the calculator's visible keys and check each displayed change.", 0L)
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

                "get_ui_tree" -> {
                    val post = capturePostAction(null, null, 200L)
                    val tree = acc.dumpUiTree()
                    val indexed = if (!tree.startsWith("(protected)")) publishObservation(acc, post.fresh) else null
                    if (indexed.isNullOrBlank()) ActionResult(true, tree, 0L)
                    else ActionResult(true, tree + "\nVerified control IDs for tap_control:\n" + indexed, 0L)
                }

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

    private fun JSONObject.position(): ScreenPosition? {
        val x = optDouble("x").toFloat()
        val y = optDouble("y").toFloat()
        return if (x in 0f..1000f && y in 0f..1000f) ScreenPosition(x, y) else null
    }

    private fun annotateScreen(call: ToolCall, acc: GlidewishAccessibilityService): ActionResult {
        val kind = MarkKind.entries.firstOrNull { it.name.equals(call.args.optString("kind").trim(), true) }
            ?: return ActionResult(false, "Choose CIRCLE, ARROW, UNDERLINE or NOTE.", 0L)
        val origin = call.args.optJSONObject("start")?.position()
        val note = call.args.optString("text").filterNot(Char::isISOControl).trim().take(80)
        val id = call.args.optString("control_id").trim()
        if (id.isNotEmpty()) return acc.markControl(id, kind, origin, note)
        val start = origin
            ?: return ActionResult(false, "A mark needs a position on the current screenshot.", 0L)
        val end = if (kind == MarkKind.NOTE) start else call.args.optJSONObject("end")?.position()
            ?: return ActionResult(false, "This mark needs two screen positions.", 0L)
        return acc.annotate(kind, start, end, note)
    }

    private suspend fun drawRequestedShape(
        call: ToolCall, acc: GlidewishAccessibilityService, request: String,
    ): ActionResult {
        if (!DRAW_REQUEST.containsMatchIn(request) || DRAW_NEGATION.containsMatchIn(request) || audioUntrusted())
            return ActionResult(false, "Drawing needs a direct user request.", 0L)
        val items = call.args.optJSONArray("strokes")
            ?: return ActionResult(false, "Drawing needs an array of strokes.", 0L)
        if (items.length() !in 1..8) return ActionResult(false, "Send between 1 and 8 strokes.", 0L)
        val strokes = (0 until items.length()).map { index ->
            val stroke = items.optJSONArray(index)
                ?: return ActionResult(false, "Each stroke needs an array of points.", 0L)
            if (stroke.length() !in 2..48) return ActionResult(false, "Each stroke needs 2 to 48 points.", 0L)
            (0 until stroke.length()).map { i ->
                stroke.optJSONObject(i)?.position()
                    ?: return ActionResult(false, "Each point needs valid x and y coordinates.", 0L)
            }
        }
        return acc.drawOnCanvas(strokes)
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
        "tap", "tap_control", "choose_document", "select_message", "quote_message", "delete_message", "delete_messages", "delete_my_messages_today",
        "long_press", "double_tap", "pinch", "swipe", "scroll", "scroll_to",
        "tap_text", "set_toggle", "type_text", "clear_text", "get_ui_tree", "point_at", "annotate_screen",
        "draw_on_canvas", "handle_permission", "close_recent_task" -> true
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
        val original = acc.topPackageName() to acc.rootInActiveWindow?.windowId
        if (signature == "no-root" || screenIsHidden()) return ReviewResult.CHANGED
        val id = sessionId
        val request = requests.text
        val history = gestures
        val prompt = VoiceApproval.prompt(request, detail)
        val useVoice = prompt != null && input.voice && mic != null && player != null
        if (reviewing || (!useVoice && hud == null)) {
            history.pauseForVerification()
            logReason("APPROVAL_UNAVAILABLE")
            return ReviewResult.CANCELLED
        }
        fun active() = !stopping && sessionId == id && history === gestures &&
            requests.text == request && !voiceStopped && input.acceptsTools &&
            GlidewishAccessibilityService.instance === acc && !screenIsHidden()
        val ask = askReview ?: return ReviewResult.CANCELLED
        val pending = PendingReview<ToolCall>(request, prompt, localOnly = !useVoice)
        pendingReview = pending
        var approved = false
        var showingPanel = false
        var panelAttached = false
        try {
            player?.interrupt()
            mic?.muted = true
            resetTurnSpeechState()
            synchronized(captionLock) { speaking = false }
            SessionBus.setStatus("Waiting for confirmation")
            showingPanel = hud?.showApproval(detail) { pending.chooseLocally(it) } == true
            panelAttached = showingPanel
            if (showingPanel) pending.enableLocalChoice()
            if (useVoice) ask(requireNotNull(prompt), pending)
            else if (!showingPanel) {
                logReason("APPROVAL_UNAVAILABLE")
                return ReviewResult.CANCELLED
            }
            val response = withTimeoutOrNull(30_000L) { pending.resolution.await() }
            if (response == null) {
                logReason(if (pending.resolution.isCompleted) "APPROVAL_CANCELLED" else "APPROVAL_NO_ANSWER")
                return ReviewResult.CANCELLED
            }
            val answer = response.call
            pending.answered = true
            if (answer != null) kotlin.coroutines.coroutineContext[Job]?.let { batches[it] = listOf(answer) }
            val answeredByVoice = response.local == null
            if (!answeredByVoice) {
                // The user tapped Approve/Deny while the voice question was still streaming
                // or playing. Stop the local playback and swallow the rest of that stale
                // question turn so it cannot demand a second confirmation after acting.
                pending.dismissQuestion()
                if (useVoice && !pending.turnDone) {
                    staleApprovalTurn = pending
                    scheduleStaleApprovalDrain()
                }
                player?.interrupt()
            }
            updateMic()
            // A negative resolve_approval is a veto. A conversational turn or a repeated
            // Send request still needs an independent affirmative microphone transcript.
            val agrees = response.local ?: (answer == null || answer.isSendRequest() || answer.args.opt("approved") == true)
            if (!agrees) {
                logReason("APPROVAL_DECLINED")
                return ReviewResult.CANCELLED
            }
            // Input transcription can trail the model's tool call. Never trust the model alone.
            if (answeredByVoice) {
                withTimeoutOrNull(900L) {
                    while (pending.lastTextAt == 0L || SystemClock.elapsedRealtime() - pending.lastTextAt < 220L) delay(30L)
                    true
                }
                if (!pending.allows(agrees, SystemClock.elapsedRealtime())) {
                    logReason("APPROVAL_SPEECH_UNVERIFIED")
                    return ReviewResult.CANCELLED
                }
            } else player?.interrupt()
            if (showingPanel) {
                hud?.hide()
                showingPanel = false
            }
            if (!active()) return ReviewResult.CANCELLED
            pending.confirmed = true
            val repliedAt = SystemClock.elapsedRealtime()
            val restored = awaitReviewReturn {
                if (stopping || sessionId != id || GlidewishAccessibilityService.instance !== acc)
                    return@awaitReviewReturn ReviewState.CHANGED
                if (screenIsHidden()) return@awaitReviewReturn ReviewState.PENDING
                val current = acc.topPackageName() to acc.rootInActiveWindow?.windowId
                if (current.second == null || (current.first == packageName && original.first != packageName))
                    return@awaitReviewReturn ReviewState.PENDING
                if (current != original)
                    return@awaitReviewReturn ReviewState.CHANGED
                when (acc.screenSignature()) {
                    "no-root" -> ReviewState.PENDING
                    signature -> ReviewState.MATCH
                    // Require two exact matches after recognition, then a fresh target check.
                    else -> if (SystemClock.elapsedRealtime() - repliedAt < 300L)
                        ReviewState.PENDING else ReviewState.CHANGED
                }
            }
            if (!restored || !active() || (answeredByVoice && audioUntrusted())) {
                logReason("APPROVAL_TARGET_CHANGED")
                return ReviewResult.CHANGED
            }
            if (answeredByVoice && !pending.allows(agrees, SystemClock.elapsedRealtime())) return ReviewResult.CANCELLED
            if (!answeredByVoice) logReason("APPROVAL_PANEL_CONFIRMED")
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
                if (panelAttached) {
                    if (showingPanel) hud?.hide()
                    hud?.show()
                }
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

    private fun ToolCall.numberArg(name: String): Float? {
        if (!args.has(name)) return null
        val value = (args.opt(name) as? Number)?.toFloat() ?: return null
        return value.takeIf { it.isFinite() }
    }

    private fun logReason(code: String) {
        Log.i(TAG, code)
        SessionBus.log(code)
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
        cancelEarlyLaunch()
        launchSpeech?.close()
        launchSpeech = null
        earlyApps = null
        earlyLaunched = false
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
        GlidewishAccessibilityService.instance?.clearMarks()
        GlidewishAccessibilityService.instance?.invalidateControls()
        approvals.clearChain()
        pendingReview = null
        clearStaleApprovalTurn()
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
        private const val APPROVAL_TURN_DRAIN_MS = 4000L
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
            "tap", "tap_control", "choose_document", "select_message", "quote_message", "delete_message", "delete_messages", "delete_my_messages_today",
            "long_press", "double_tap", "pinch", "swipe", "scroll", "scroll_to",
            "tap_text", "set_toggle", "type_text", "clear_text", "press_key", "open_app",
            "open_url", "close_recent_task", "handle_permission", "draw_on_canvas", "wait"
        )
        // Actions that must never run twice for a single request (excludes read-only/polling tools).
        private val DEDUPED_TOOLS = SCREEN_CHANGING_TOOLS - "wait"
        private val SCROLL_TOOLS = setOf("swipe", "scroll", "scroll_to")
        private val CONTROL_INPUT_TOOLS = setOf("tap", "tap_text", "long_press", "double_tap", "swipe", "pinch", "type_text", "clear_text")
        private val OBSERVED_INPUT_TOOLS = CONTROL_INPUT_TOOLS + setOf("tap_control", "scroll", "scroll_to",
            "handle_permission", "select_message", "quote_message", "choose_document", "delete_message", "delete_messages",
            "delete_my_messages_today", "draw_on_canvas")
        private val ATTACHMENT_SEND_LABELS = setOf("send", "send message", "send document", "send file")
        private val POSITION_TOOLS = setOf("tap", "long_press", "double_tap", "swipe", "pinch", "point_at",
            "annotate_screen", "draw_on_canvas")
        private val PERMISSION_INPUT_TOOLS = setOf("tap", "tap_text", "long_press", "double_tap", "swipe", "pinch",
            "type_text", "clear_text", "draw_on_canvas", "set_toggle")
        private val DRAW_REQUEST = Regex("""(?i)^\s*(?:(?:please|can you|could you|would you)\s+)*(?:draw|sketch|doodle)\b|\b(?:and|then)\s+(?:draw|sketch|doodle)\b""")
        private val DRAW_NEGATION = Regex("""(?i)\b(?:don't|don’t|do not|never|without|cancel|rather than|instead of)\b""")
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
            "tap_text", "set_toggle", "type_text", "press_key", "draw_on_canvas", "close_recent_task"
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
