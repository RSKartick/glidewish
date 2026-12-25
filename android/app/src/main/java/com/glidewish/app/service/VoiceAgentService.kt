package com.glidewish.app.service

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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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

    private var client: GeminiLiveClient? = null
    private var mic: MicCapture? = null
    private var player: AudioPlayer? = null
    private var screenCapture: ScreenCapture? = null
    private var hud: HudOverlay? = null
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
    private var heldSince = 0L
    private val toolMutex = Mutex()
    private val repeatGuard = ToolRepeatGuard(700L)
    private val loopGuard = ActionLoopGuard(LOOP_WINDOW_MS)
    private val recentResults = ArrayDeque<Pair<String, JSONObject>>()
    private var stopping = false

    private data class PostActionCapture(val uiChanged: Boolean, val visualChanged: Boolean)

    /**
     * Half-duplex mic gate, polled on the main thread: the microphone is muted locally
     * while Glidewish is acting on tools, while its reply audio is playing, and for a
     * short tail after each audio chunk / turn completion. This stops the tail of a voice
     * command or Glidewish's own voice from being buffered and re-triggering the request.
     */
    private val micGate = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val busy = acting || player?.hasPendingAudio() == true ||
                now < unmuteNotBefore ||
                (lastModelAudioAt > 0L && now - lastModelAudioAt < MIC_AUDIO_TAIL_MS)
            if (busy) {
                if (heldSince == 0L) heldSince = now
                // Safety net for a stuck speaking/audio state (never triggered by acting).
                val stuck = !acting && now - heldSince > MIC_MAX_HOLD_MS
                mic?.muted = !stuck
            } else {
                heldSince = 0L
                mic?.muted = false
            }
            mainHandler.postDelayed(this, MIC_GATE_POLL_MS)
        }
    }
    @Volatile
    private var privateScreenActive = false
    @Volatile
    private var placeholderJpeg: ByteArray? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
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
        stopping = false
        acting = false
        lastModelAudioAt = 0L
        unmuteNotBefore = 0L
        heldSince = 0L
        synchronized(captionLock) {
            speaking = false
            captionBuffer.setLength(0)
        }
        resetTurnSpeechState()
        repeatGuard.clear()
        loopGuard.clear()
        recentResults.clear()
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

        val capture = ScreenCapture(this) { jpeg, _, _ -> handleFrame(jpeg) }
        capture.onStopped = {
            mainHandler.post {
                if (!stopping) stopSession("Screen sharing was stopped")
            }
        }
        if (!capture.start(resultCode, resultData)) {
            stopSession("Could not start screen capture")
            return
        }
        screenCapture = capture

        val micCapture = MicCapture { chunk ->
            if (!stopping && client?.ready == true) client?.sendAudio(chunk)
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
            hud = HudOverlay(this) { stopSession("Idle") }.also { it.show() }
            captionOverlay = CaptionOverlay(this)
            confirmOverlay = ConfirmOverlay(this)
        }

        SessionBus.setStatus("Connecting to Gemini…")
        val liveClient = GeminiLiveClient(
            apiKey = apiKey,
            systemPrompt = buildSystemPrompt(),
            declarations = ToolSchema.declarations(),
            listener = this
        )
        client = liveClient
        liveClient.connect()
    }

    override fun onReady() {
        mainHandler.post {
            if (stopping) return@post
            lastModelAudioAt = 0L
            unmuteNotBefore = 0L
            heldSince = 0L
            mic?.muted = false
            SessionBus.setStatus("Listening — say what you want")
            updateNotification("Listening — speak now")
            screenCapture?.latestFrame?.let { handleFrame(it) }
                ?: screenCapture?.requestFrame()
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
            - Your tools and overlays (accessibility service, screen capture, voice session service, floating stop pill, captions) are also Glidewish. They are not separate apps the user is asking about.
            - When the user says "your tab", "Glidewish's tab", "your app", "your task", "close your tab/app", or "close Glidewish" and you are in a browser (or anywhere with app tasks), they mean the Glidewish task/entry in Recents (package $packageName), NOT the currently open browser tab or the most recent task. If the user is on the Glidewish screen and says "close this/your tab", the same applies: close the Glidewish task in Recents.
            - To close only your (Glidewish) task from the background: call close_recent_task with app="Glidewish" (or "yourself"). It opens Recents, finds the "$ownApp" card (scrolling the Recents carousel if needed), swipes ONLY that card up, and reports which label was actually closed - never accept a result that says a different app was closed. Never use "Clear all" for a single task and never swipe another app's card. If the tool says the card was not found, say briefly you couldn't find your task instead of guessing.
            - More generally, for "close <app>'s tab/background/task" (any app, e.g. Chrome, YouTube, Notes), open Recents and find that app's card by its visible label/screenshot; do not close the first/most recent card unless it is really that app. "Close all tabs" in a browser means browser tabs, while "close ... from background" / "from recents" means Recents task cards.
            - When the user asks "what can you do?" or "who are you?", answer briefly as Glidewish: a voice assistant that can see the screen and operate apps, settings, quick settings and searches on this phone.
            - Your settings screen is Glidewish itself: if the user asks to open or change Glidewish settings, press_key HOME then open_app "$ownApp" (or tap RECENTS and pick "$ownApp" if present).
        """.trimIndent()
        return base + "\n\n" + self
    }

    private fun screenIsHidden(): Boolean {
        if (AppSettings.allowPrivateScreens(this)) return false
        return try {
            GlidewishAccessibilityService.instance?.isSensitiveScreen() == true
        } catch (_: Exception) {
            // Privacy gate fails closed if the screen cannot be inspected.
            true
        }
    }

    private fun handleFrame(jpeg: ByteArray) {
        if (stopping || client?.ready != true) return
        if (screenIsHidden()) {
            if (!privateScreenActive) {
                privateScreenActive = true
                SessionBus.log("Private screen hidden from Gemini")
                SessionBus.setStatus("Private screen hidden — screen not shared")
                client?.sendText(PRIVACY_HIDDEN_NOTICE)
            }
            client?.sendVideo(privacyPlaceholder())
            return
        }
        if (privateScreenActive) {
            privateScreenActive = false
            SessionBus.log("Screen sharing resumed")
            if (SessionBus.state.value.running) {
                SessionBus.setStatus("Listening — say what you want")
            }
        }
        client?.sendVideo(jpeg)
    }

    private fun privacyPlaceholder(): ByteArray {
        placeholderJpeg?.let { return it }
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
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
                mic?.muted = true
                player?.enqueue(pending)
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
            mainHandler.post { commitSpeech() }
            return
        }
        if (!speak) return
        lastModelAudioAt = SystemClock.elapsedRealtime()
        mic?.muted = true
        player?.enqueue(pcm)
    }

    override fun onUserText(text: String) {
        SessionBus.appendUserText(text)
        if (!turnAwaitingReply) {
            // First transcription of a new request: remember it to tell answers from actions.
            currentUserRequest = text
            turnAwaitingReply = true
            resetTurnSpeechState()
        } else {
            currentUserRequest = (currentUserRequest + text).takeLast(400)
        }
        // A new user utterance starts; clear any lingering reply caption.
        val shouldHide = synchronized(captionLock) {
            if (speaking) return@synchronized false
            captionBuffer.setLength(0)
            true
        }
        if (shouldHide) {
            mainHandler.post {
                cancelCaptionHide()
                captionOverlay?.hide()
            }
        }
    }

    override fun onModelText(text: String) {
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
        mainHandler.post {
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
        loopGuard.clear()
        turnAwaitingReply = false
        unmuteNotBefore = SystemClock.elapsedRealtime() +
            if (speakNow && AppSettings.speakReplies(this)) MIC_TURN_GRACE_MS else 0L
        scheduleCaptionHide()
        if (!stopping && SessionBus.state.value.running) {
            SessionBus.setStatus("Listening — say what you want")
        }
    }

    override fun onInterrupted() {
        player?.interrupt()
        synchronized(captionLock) {
            speaking = false
            captionBuffer.setLength(0)
        }
        lastModelAudioAt = 0L
        loopGuard.clear()
        resetTurnSpeechState()
        turnAwaitingReply = false
        unmuteNotBefore = SystemClock.elapsedRealtime() + MIC_INTERRUPT_GRACE_MS
        mainHandler.post {
            cancelCaptionHide()
            captionOverlay?.hide()
        }
    }

    private fun showCaption(text: String) {
        if (!AppSettings.showCaptions(this)) {
            captionOverlay?.hide()
            return
        }
        val keyboardOpen = try {
            (GlidewishAccessibilityService.instance?.imeTopInsetPx() ?: 0) > 0
        } catch (_: Exception) {
            false
        }
        captionOverlay?.show(text, keyboardOpen)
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
        scope.launch {
            // Serialize tool batches so two overlapping calls can never both run gestures.
            toolMutex.withLock {
                if (!stopping) handleToolCalls(calls)
            }
        }
    }

    override fun onClosed(reason: String) {
        mainHandler.post {
            if (!stopping) stopSession(reason)
        }
    }

    private suspend fun handleToolCalls(calls: List<ToolCall>) {
        // While acting, the mic gate keeps microphone audio muted: the tail of the user's
        // command or noise could otherwise be buffered and re-trigger the same action.
        acting = true
        mic?.muted = true
        try {
            runToolCalls(calls)
        } finally {
            acting = false
            unmuteNotBefore = SystemClock.elapsedRealtime() + MIC_AFTER_ACTION_GRACE_MS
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
            val loopReason = loopGuard.blockReason(call.name, argsMap, SystemClock.elapsedRealtime())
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
            val dedupe = call.name in DEDUPED_TOOLS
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
                    val cached = recentResults.lastOrNull { it.first == signature }?.second
                    val payload = if (cached != null) {
                        JSONObject(cached.toString())
                    } else {
                        JSONObject().put("ok", true).put("result", "Skipped duplicate action.")
                    }
                    payload.put("note", DUPLICATE_NOTE)
                    responses.add(call to payload)
                    continue
                }
            }
            SessionBus.setStatus("Working on it…")
            SessionBus.log("Action: ${describe(call)}")
            val tracked = call.name in SCREEN_CHANGING_TOOLS
            val acc = GlidewishAccessibilityService.instance
            var beforeUi: String? = null
            val beforeSeq = screenCapture?.frameSeq ?: 0L
            val beforeVisual = screenCapture?.latestVisualSignature
            if (tracked && acc != null && !screenIsHidden()) {
                beforeUi = try {
                    acc.screenSignature()
                } catch (_: Exception) {
                    null
                }
            }
            val result = executeTool(call)
            Log.i(TAG, "Executed ${call.name} -> ${result.ok}")
            SessionBus.log(if (result.ok) "✓ ${result.message}" else "✗ ${result.message}")
            val payload = JSONObject().put("ok", result.ok).put("result", result.message)
            if (result.ok && tracked && result.expectScreenChange) {
                // Let the UI settle (keyboard, formatting toolbar, page or camera switch
                // transition), wait for a genuinely fresh frame, and push it to the model
                // together with grounded accessibility + visual screen feedback.
                val post = capturePostAction(beforeSeq, beforeVisual, beforeUi, result.settleMs)
                if (screenIsHidden()) {
                    payload.put("screen_hidden", true)
                } else {
                    val afterAcc = GlidewishAccessibilityService.instance
                    if (afterAcc != null) {
                        try {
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
                recentResults.addLast(signature to JSONObject(payload.toString()))
                while (recentResults.size > 8) recentResults.removeFirst()
            }
            responses.add(call to payload)
        }
        client?.sendToolResponses(responses)
        if (!stopping && SessionBus.state.value.running) {
            SessionBus.setStatus("Listening — say what you want")
        }
    }

    /**
     * Waits until a new screen frame has arrived and either the accessibility UI changed or
     * the screen visibly changed (a camera preview switched, a page painted, etc.), then
     * sends that fresh frame to the model. Falls back to the latest frame at the deadline.
     */
    private suspend fun capturePostAction(
        beforeSeq: Long,
        beforeVisual: IntArray?,
        beforeUi: String?,
        settleMs: Long,
    ): PostActionCapture {
        delay(settleMs)
        val capture = screenCapture ?: return PostActionCapture(false, false)
        val deadline = SystemClock.elapsedRealtime() + MAX_FRESH_FRAME_WAIT_MS
        var fresh: ByteArray? = null
        var uiChanged = false
        var visualChanged = false
        while (true) {
            capture.requestFrame()
            delay(FRAME_POLL_MS)
            if (capture.frameSeq > beforeSeq) {
                capture.latestFrame?.let { fresh = it }
            }
            val afterUi = if (beforeUi != null) {
                try {
                    GlidewishAccessibilityService.instance?.screenSignature() ?: beforeUi
                } catch (_: Exception) {
                    beforeUi
                }
            } else {
                beforeUi
            }
            uiChanged = beforeUi != null && afterUi != null && afterUi != beforeUi
            visualChanged = VisualDiff.changed(beforeVisual, capture.latestVisualSignature, VISUAL_CHANGE_THRESHOLD)
            val now = SystemClock.elapsedRealtime()
            if (fresh != null && (uiChanged || visualChanged || now >= deadline)) break
            if (now >= deadline) break
        }
        if (uiChanged || visualChanged) {
            // Give transitions/keyboard/camera preview one more moment to finish drawing.
            delay(EXTRA_SETTLE_MS)
            capture.requestFrame()
            delay(FRAME_POLL_MS)
        }
        val frame = fresh ?: capture.latestFrame
        frame?.let { handleFrame(it) }
        return PostActionCapture(uiChanged, visualChanged)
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

    private suspend fun executeTool(call: ToolCall): ActionResult {
        val acc = GlidewishAccessibilityService.instance
            ?: return ActionResult(false, "The Glidewish accessibility service is not running", 0L)
        if (screenIsHidden() && isBlockedOnPrivateScreen(call)) {
            return ActionResult(
                false,
                "The current screen is private and hidden by the user's privacy setting. Action blocked. Ask the user to leave the private screen or enable private-screen viewing in Glidewish.",
                0L
            )
        }
        maybeConfirmRisky(call, acc)?.let { return it }
        // Glidewish's stop pill is a touchable overlay: hide it (and any caption) while a
        // gesture runs so a tap/swipe on a control underneath reaches the app, not the pill.
        val hidesOverlays = call.name in OVERLAY_HIDING_TOOLS
        if (hidesOverlays) {
            hideOverlaysForAction()
            // Give WindowManager a moment to remove the touchable overlay window before
            // the gesture is dispatched, so the touch reaches the app underneath.
            delay(50L)
        }
        return try {
            when (call.name) {
                "tap" -> {
                    val x = call.numberArg("x")
                    val y = call.numberArg("y")
                    if (x == null || y == null) ActionResult(false, "tap needs numeric x and y", 0L)
                    else acc.tapNormalized(x, y)
                }

                "long_press" -> {
                    val x = call.numberArg("x")
                    val y = call.numberArg("y")
                    if (x == null || y == null) ActionResult(false, "long_press needs numeric x and y", 0L)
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

                "tap_text" -> acc.tapText(call.args.optString("text", ""))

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

                "press_key" -> acc.pressKey(call.args.optString("key", ""))

                "volume" -> {
                    val direction = call.args.optString("direction", "").trim().uppercase(Locale.ROOT)
                    val steps = (call.numberArg("steps")?.toInt() ?: 2).coerceIn(1, 10)
                    acc.adjustVolume(direction, steps)
                }

                "open_app" -> acc.openApp(call.args.optString("app", ""))

                "open_url" -> acc.openUrl(call.args.optString("url", ""))

                "close_recent_task" -> acc.closeRecentTask(call.args.optString("app", ""))

                "get_ui_tree" -> ActionResult(true, acc.dumpUiTree(), 0L)

                "wait" -> {
                    val seconds = (call.numberArg("seconds") ?: 1f).coerceIn(0.2f, 10f)
                    delay((seconds * 1000f).toLong())
                    ActionResult(true, "Waited ${"%.1f".format(seconds)}s", 100L)
                }

                else -> ActionResult(false, "Unknown tool: ${call.name}", 0L)
            }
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
            hud?.show()
        } catch (_: Exception) {
        }
    }

    private fun isBlockedOnPrivateScreen(call: ToolCall): Boolean = when (call.name) {
        "tap", "long_press", "double_tap", "pinch", "swipe", "scroll", "scroll_to",
        "tap_text", "set_toggle", "type_text", "clear_text", "get_ui_tree" -> true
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
        var last: ActionResult? = null
        var done = 0
        for (i in 0 until times) {
            if (stopping) break
            val r = acc.scrollDirection(direction)
            last = r
            if (!r.ok) break
            done++
            if (i < times - 1) delay(150L)
        }
        return if (done > 0) {
            ActionResult(true, if (done == 1) "Scrolled $direction" else "Scrolled $direction ${done}x", 420L)
        } else {
            ActionResult(false, last?.message ?: "Scroll gesture failed", 150L)
        }
    }

    /**
     * Move to the edge of the current content: TOP/BOTTOM for vertical pages and feeds,
     * START/END for horizontal home-screen pages and carousels. Prefers accessibility scroll
     * actions on scrollable containers (which never trigger pull-to-refresh), falling back
     * to repeated swipes and stopping as soon as the screen stops changing.
     */
    private suspend fun scrollToEdge(acc: GlidewishAccessibilityService, edge: String): ActionResult {
        val fingerDirection = when (edge) {
            "TOP" -> "DOWN"
            "BOTTOM" -> "UP"
            "START" -> "RIGHT"
            "END" -> "LEFT"
            else -> return ActionResult(false, "Unknown edge: $edge. Use TOP, BOTTOM, START or END.", 150L)
        }
        val forward = edge == "BOTTOM" || edge == "END"
        var prev = try {
            acc.screenSignature()
        } catch (_: Exception) {
            ""
        }

        // 1. Accessibility scroll actions on a scrollable container (no touch gesture).
        if (acc.hasScrollableContainer()) {
            var steps = 0
            var reached = false
            var moved = false
            for (i in 0 until MAX_SCROLL_A11Y_STEPS) {
                if (stopping) break
                val ok = acc.accessibilityScroll(forward)
                if (!ok) {
                    reached = true
                    break
                }
                steps++
                moved = true
                delay(180L)
                val cur = try {
                    acc.screenSignature()
                } catch (_: Exception) {
                    prev
                }
                if (cur == prev) {
                    reached = true
                    break
                }
                prev = cur
            }
            if (moved || reached) {
                val msg = when {
                    reached && steps == 0 -> "Already at $edge"
                    reached -> "Reached $edge after $steps scroll step(s)"
                    else -> "Scrolled toward $edge $steps time(s); edge not confirmed yet"
                }
                return ActionResult(true, msg, 350L)
            }
        }

        // 2. Gesture fallback: swipe repeatedly until the UI stops changing.
        var steps = 0
        var reached = false
        for (i in 0 until MAX_SCROLL_GESTURE_STEPS) {
            if (stopping) break
            val r = acc.scrollDirection(fingerDirection)
            if (!r.ok) break
            steps++
            delay(170L)
            val cur = try {
                acc.screenSignature()
            } catch (_: Exception) {
                prev
            }
            if (cur == prev) {
                reached = true
                break
            }
            prev = cur
        }
        val msg = when {
            steps == 0 -> "Could not scroll toward $edge"
            reached -> "Reached $edge after $steps swipe(s)"
            else -> "Scrolled toward $edge $steps time(s); edge not confirmed yet"
        }
        return ActionResult(steps > 0, msg, 320L)
    }

    private suspend fun maybeConfirmRisky(call: ToolCall, acc: GlidewishAccessibilityService): ActionResult? {
        if (!AppSettings.confirmRiskyActions(this)) return null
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
        SessionBus.setStatus("Waiting for your confirmation…")
        SessionBus.log("Confirm action: $label")
        val allowed = overlay.confirm("Confirm action", "Allow Glidewish to act on \"$label\"?")
        if (!allowed) {
            SessionBus.log("Cancelled action: $label")
            return ActionResult(false, "The user cancelled the action. Do not retry unless they ask.", 0L)
        }
        SessionBus.log("Approved action: $label")
        SessionBus.setStatus("Working on it…")
        return null
    }

    private fun ToolCall.numberArg(name: String): Float? {
        if (!args.has(name)) return null
        val value = args.optDouble(name, Double.NaN)
        return if (value.isFinite()) value.toFloat() else null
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
        SessionBus.finishSession(finalStatus)
        cleanup()
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun cleanup() {
        try {
            client?.close()
        } catch (_: Exception) {
        }
        client = null
        mainHandler.removeCallbacks(micGate)
        acting = false
        lastModelAudioAt = 0L
        unmuteNotBefore = 0L
        heldSince = 0L
        mic?.muted = false
        try {
            mic?.stop()
        } catch (_: Exception) {
        }
        mic = null
        repeatGuard.clear()
        loopGuard.clear()
        recentResults.clear()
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
        confirmOverlay = null
        privateScreenActive = false
    }

    override fun onDestroy() {
        stopping = true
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
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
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
                "Do not guess its contents and do not try to interact with it. Briefly tell the user you cannot see " +
                "this screen; they can leave it or enable private-screen viewing in Glidewish."
        private const val TAG = "GlidewishService"
        private const val CAPTION_LINGER_MS = 1800L
        private const val LOOP_WINDOW_MS = 8000L
        private const val MAX_FRESH_FRAME_WAIT_MS = 900L
        private const val FRAME_POLL_MS = 120L
        private const val EXTRA_SETTLE_MS = 180L
        private const val VISUAL_CHANGE_THRESHOLD = 4f
        private const val MIC_GATE_POLL_MS = 80L
        private const val MIC_AUDIO_TAIL_MS = 350L
        private const val SPEECH_DECISION_MAX_CHARS = 120
        private const val MIC_TURN_GRACE_MS = 120L
        private const val MIC_INTERRUPT_GRACE_MS = 250L
        private const val MIC_AFTER_ACTION_GRACE_MS = 600L
        private const val MIC_MAX_HOLD_MS = 20_000L
        private const val MAX_SCROLL_A11Y_STEPS = 12
        private const val MAX_SCROLL_GESTURE_STEPS = 10
        private const val BATCH_SKIPPED_NOTE =
            "This extra action was NOT executed: only one action runs per step so its result can be checked first. " +
                "Look at the fresh screenshot from the previous action, then call this action only if it is still needed."
        private const val UNCHANGED_NOTE =
            "The screen did not change after this action, so the tap probably missed or hit something inactive. " +
                "Do not claim it worked and do NOT repeat the same tap: re-check the screenshot and visible_controls (or get_ui_tree), then try a different target or report failure."
        private const val UNCHANGED_SWIPE_NOTE =
            "The screen did not change after this swipe. If you swiped down to reach the top of a feed, you are probably already at the top - that is where pull-to-refresh starts. For a refresh, pull down once more from near the top (or use the app's refresh control) and check for a spinner or new content; never claim it refreshed unless the fresh screenshot shows a change. If you swiped to scroll, try the other direction or a different area."
        private const val DUPLICATE_NOTE =
            "This was an accidental duplicate of an action that just ran; it was skipped and not executed again. " +
                "Do not repeat it. Report the result of the first action only."
        private val SCREEN_CHANGING_TOOLS = setOf(
            "tap", "long_press", "double_tap", "pinch", "swipe", "scroll", "scroll_to",
            "tap_text", "set_toggle", "type_text", "clear_text", "press_key", "open_app",
            "open_url", "close_recent_task", "wait"
        )
        // Actions that must never run twice for a single request (excludes read-only/polling tools).
        private val DEDUPED_TOOLS = SCREEN_CHANGING_TOOLS - "wait"
        private val SCROLL_TOOLS = setOf("swipe", "scroll", "scroll_to")
        private val PRIVATE_SCREEN_ALLOWED_KEYS = setOf(
            "HOME", "BACK", "RECENTS", "NOTIFICATIONS", "QUICK_SETTINGS",
            "DISMISS_SHADE", "POWER_MENU", "SPLIT_SCREEN", "LOCK_SCREEN",
            "SCREENSHOT", "MEDIA_PLAY_PAUSE"
        )
        // Tools that dispatch touch gestures: hide the touchable stop pill while they run
        // so controls underneath the pill can still be tapped/swiped (and so a long
        // scroll_to does not accidentally hit the overlay).
        private val OVERLAY_HIDING_TOOLS = setOf(
            "tap", "long_press", "double_tap", "pinch", "swipe", "scroll", "scroll_to",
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
