package com.glidewish.app.voice

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.*
import com.glidewish.app.audio.AudioPlayer
import com.glidewish.app.audio.MicCapture
import com.glidewish.app.live.*
import org.json.JSONArray

class VoiceActivity : Activity() {
    private lateinit var key: EditText
    private lateinit var start: Button
    private lateinit var status: TextView
    private lateinit var transcript: TextView
    private var live: GeminiLiveClient? = null
    private var mic: MicCapture? = null
    private var speaker: AudioPlayer? = null
    private var session = 0
    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val teal = 0xff69efd1.toInt()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(32))
        }
        fun label(value: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            setPadding(0, dp(12), 0, dp(8))
            body.addView(this)
        }
        label("GLIDEWISH   /   VOICE", 13f, teal)
        label("Talk with Gemini", 30f)
        label("Voice-only preview. This version cannot see your screen or control other apps.", 17f)
        label("Starting a conversation sends microphone audio to Google Gemini. Leaving this screen ends the session. Your API key stays in memory only and is used to connect to Google.", 15f, 0xffb5c4dd.toInt())
        key = EditText(this).apply {
            hint = "Your Gemini API key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            setSingleLine()
            body.addView(this)
        }
        start = Button(this).apply {
            isAllCaps = false
            text = "Start conversation"
            textSize = 17f
            setTextColor(0xff042522.toInt())
            background = GradientDrawable().apply {
                setColor(teal)
                cornerRadius = dp(20).toFloat()
            }
            setOnClickListener {
                when {
                    live != null -> stop("Stopped")
                    key.text.isBlank() -> status.text = "Enter your own Gemini API key first."
                    checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
                    else -> connect()
                }
            }
            body.addView(this, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(16) })
        }
        status = label("Microphone off", 15f, teal)
        transcript = label("", 17f)
        val scroll = ScrollView(this).apply {
            setBackgroundColor(0xff090f1c.toInt())
            setOnApplyWindowInsetsListener { v, insets ->
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                insets
            }
            addView(body)
        }
        setContentView(scroll)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 1) status.text = if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED)
            "Microphone allowed. Tap Start when ready." else "Microphone access is needed for voice chat."
    }

    private fun connect() {
        val id = ++session
        fun ui(block: () -> Unit) = runOnUiThread { if (session == id && live != null) block() }
        val client = GeminiLiveClient(key.text.toString(),
            "You are Glidewish Voice. Have a concise spoken conversation. You cannot see a screen, use tools or perform device actions.",
            JSONArray(), object : LiveListener {
                override fun onReady() = ui {
                    val connection = live ?: return@ui
                    val audio = AudioPlayer()
                    speaker = audio
                    audio.start()
                    val input = MicCapture { connection.sendAudio(it) }
                    mic = input
                    if (input.start()) status.text = "Live • microphone on"
                    else stop("Microphone unavailable")
                }
                override fun onAudio(pcm: ByteArray) = ui { speaker?.enqueue(pcm) }
                override fun onUserText(text: String) = Unit
                override fun onModelText(text: String) = ui {
                    transcript.text = (transcript.text.toString() + text).takeLast(800)
                }
                override fun onTurnComplete() = ui { transcript.append("\n\n") }
                override fun onCancelled(ids: Set<String>) = Unit
                override fun onInterrupted() = ui { speaker?.interrupt() }
                override fun onToolCalls(calls: List<ToolCall>) = ui { stop("Device controls unavailable") }
                override fun onClosed(reason: String) = ui { stop("Connection ended. Check your key and network.") }
            })
        live = client
        key.isEnabled = false
        start.text = "End conversation"
        status.text = "Connecting…"
        transcript.text = ""
        client.connect()
        start.postDelayed({ if (id == session && !client.ready) stop("Connection timed out") }, 25000)
    }

    private fun stop(message: String) {
        session++
        live?.close()
        live = null
        mic?.stop()
        mic = null
        speaker?.stop()
        speaker = null
        status.text = message
        key.isEnabled = true
        start.text = "Start conversation"
    }

    override fun onPause() {
        if (live != null) stop("Microphone off")
        super.onPause()
    }
}
