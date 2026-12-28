package com.glidewish.app.live

import android.util.Base64
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ToolCall(val id: String, val name: String, val args: JSONObject)

interface LiveListener {
    fun onReady()
    fun onAudio(pcm: ByteArray)
    fun onUserText(text: String)
    fun onInterimUserText(text: String) {}
    fun onModelText(text: String)
    fun onTurnComplete()
    fun onCancelled(ids: Set<String>)
    fun onInterrupted()
    fun onToolCalls(calls: List<ToolCall>)
    fun onClosed(reason: String)
}

class GeminiLiveClient(
    private val apiKey: String,
    private val systemPrompt: String,
    private val declarations: JSONArray,
    private val listener: LiveListener,
) {
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val lock = Any()
    private val url = buildWebSocketUrl(apiKey)

    private var webSocket: WebSocket? = null

    @Volatile
    var ready: Boolean = false
        private set

    @Volatile
    private var closed = false

    @Volatile
    private var suppressCloseCallback = false

    fun connect() {
        val target = url
        if (target == null) {
            listener.onClosed("Invalid API endpoint")
            return
        }
        val request = Request.Builder()
            .url(target)
            .header("x-goog-api-key", normalizeApiKey(apiKey))
            .build()
        synchronized(lock) {
            webSocket = client.newWebSocket(request, socketListener)
        }
    }

    private fun send(message: JSONObject): Boolean = synchronized(lock) {
        webSocket?.send(message.toString()) == true
    }

    fun sendAudio(pcm: ByteArray) {
        if (!ready || closed || pcm.isEmpty()) return
        val encoded = Base64.encodeToString(pcm, Base64.NO_WRAP)
        val message = JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "audio",
                JSONObject()
                    .put("data", encoded)
                    .put("mimeType", "audio/pcm;rate=16000")
            )
        )
        send(message)
    }

    fun sendVideo(jpeg: ByteArray): Boolean {
        if (!ready || closed || jpeg.isEmpty()) return false
        val encoded = Base64.encodeToString(jpeg, Base64.NO_WRAP)
        val message = JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "video",
                JSONObject()
                    .put("data", encoded)
                    .put("mimeType", "image/jpeg")
            )
        )
        return send(message)
    }

    fun endAudioInput() {
        if (ready && !closed) send(JSONObject().put("realtimeInput", JSONObject().put("audioStreamEnd", true)))
    }

    fun sendText(text: String): Boolean {
        if (!ready || closed) return false
        return send(JSONObject().put("realtimeInput", JSONObject().put("text", text)))
    }

    fun sendToolResponses(responses: List<Pair<ToolCall, JSONObject>>) {
        if (closed) return
        val array = JSONArray()
        for ((call, response) in responses) {
            array.put(
                JSONObject()
                    .put("id", call.id)
                    .put("name", call.name)
                    .put("response", response)
            )
        }
        send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", array)))
    }

    fun close() {
        suppressCloseCallback = true
        closed = true
        ready = false
        // (closed is checked in handleServerMessage so stale frames are ignored)
        synchronized(lock) {
            try {
                webSocket?.close(1000, "session ended")
            } catch (_: Exception) {
            }
            webSocket = null
        }
        try {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        } catch (_: Exception) {
        }
    }

    private fun setupMessage(): JSONObject {
        val setup = JSONObject()
            .put("model", LIVE_MODEL)
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    // Keep more detail from each screenshot so small buttons and labels are readable.
                    .put("mediaResolution", "MEDIA_RESOLUTION_HIGH")
            )
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            )
            .put("realtimeInputConfig", JSONObject().put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS"))
            .put("outputAudioTranscription", JSONObject())
            .put("inputAudioTranscription", JSONObject())
            .apply {
                if (declarations.length() > 0) {
                    put("tools", JSONArray().put(JSONObject().put("functionDeclarations", declarations)))
                }
            }
            // Keep long sessions alive: drop the oldest context when screenshots fill the window.
            .put(
                "contextWindowCompression",
                JSONObject().put(
                    "slidingWindow",
                    JSONObject().put("targetTokens", 64000)
                )
            )
        return JSONObject().put("setup", setup)
    }

    private val socketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            synchronized(lock) {
                if (closed) {
                    webSocket.close(1000, "closed")
                    return
                }
                webSocket.send(setupMessage().toString())
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            handleServerMessage(text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
            handleServerMessage(bytes.utf8())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            try {
                webSocket.close(1000, null)
            } catch (_: Exception) {
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (suppressCloseCallback || closed) return
            closed = true
            ready = false
            val cleaned = reason.trim().replace(Regex("\\s+"), " ").take(180)
            listener.onClosed(
                if (cleaned.isEmpty()) "Session closed (code $code)"
                else "Session closed (code $code): $cleaned"
            )
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (suppressCloseCallback || closed) return
            closed = true
            ready = false
            val code = response?.code
            val serverDetail = response?.let { readErrorDetail(it) }
            Log.w(TAG, "LIVE_CONNECTION_FAILED")
            val message = when {
                code == 400 || code == 401 || code == 403 -> buildString {
                    append("API key rejected by Gemini (HTTP $code)")
                    if (!serverDetail.isNullOrBlank()) append(": $serverDetail")
                }
                code == 404 -> buildString {
                    append("Gemini 4 Live (models/gemini-4-live) was not found for this key (HTTP 404)")
                    if (!serverDetail.isNullOrBlank()) append(": $serverDetail")
                }
                code == 429 -> "Gemini rate limit reached (HTTP 429). Wait a moment and try again."
                code != null -> buildString {
                    append("Connection failed (HTTP $code)")
                    if (!serverDetail.isNullOrBlank()) append(": $serverDetail")
                }
                else -> buildString {
                    append("Connection failed: ${t.javaClass.simpleName}")
                    val message = t.message?.trim()?.take(140)
                    if (!message.isNullOrEmpty()) append(" — $message")
                }
            }
            listener.onClosed(message)
        }
    }

    private fun readErrorDetail(response: Response): String? {
        return try {
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return null
            val message = try {
                JSONObject(body).optJSONObject("error")?.optString("message")
                    ?: JSONObject(body).optString("message")
            } catch (_: Exception) {
                body
            }
            message?.trim()?.replace(Regex("\\s+"), " ")?.take(160)?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private fun handleServerMessage(text: String) {
        // Ignore anything arriving on a socket we already closed/replaced.
        if (closed) return
        val json = try {
            JSONObject(text)
        } catch (_: Exception) {
            return
        }
        if (json.has("setupComplete")) {
            ready = true
            listener.onReady()
            return
        }
        json.optJSONObject("error")?.let { error ->
            val detail = error.optString("message").trim().replace(Regex("\\s+"), " ").take(160)
            listener.onClosed(if (detail.isEmpty()) "Gemini returned an error" else "Gemini error: $detail")
            return
        }
        if (json.has("goAway")) {
            listener.onClosed("Server is ending the session")
            return
        }
        if (json.has("toolCall")) {
            val calls = mutableListOf<ToolCall>()
            val array = json.optJSONObject("toolCall")?.optJSONArray("functionCalls")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val name = item.optString("name")
                    if (name.isEmpty()) continue
                    calls.add(
                        ToolCall(
                            id = item.optString("id"),
                            name = name,
                            args = item.optJSONObject("args") ?: JSONObject()
                        )
                    )
                }
            }
            if (calls.isNotEmpty()) {
                listener.onToolCalls(calls)
            }
            return
        }
        val cancelled = json.optJSONObject("toolCallCancellation") ?: json.optJSONObject("tool_call_cancellation")
        cancelled?.optJSONArray("ids")?.let { ids ->
            listener.onCancelled((0 until ids.length()).map { ids.optString(it) }.filter { it.isNotBlank() }.toSet())
        }
        val content = json.optJSONObject("serverContent") ?: return
        if (content.optBoolean("interrupted", false)) listener.onInterrupted()

        val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                val inline = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
                if (inline != null) {
                    val data = inline.optString("data")
                    if (data.isNotEmpty()) {
                        val pcm = try {
                            Base64.decode(data, Base64.DEFAULT)
                        } catch (_: Exception) {
                            null
                        }
                        if (pcm != null && pcm.isNotEmpty()) listener.onAudio(pcm)
                    }
                }
            }
        }
        val input = content.optJSONObject("inputTranscription")
            ?: content.optJSONObject("input_transcription")
        val interim = content.optJSONObject("interimInputTranscription")
            ?: content.optJSONObject("interim_input_transcription")
        interim?.optString("text")?.let { if (it.isNotBlank()) listener.onInterimUserText(it) }
        input?.optString("text")?.let { if (it.isNotEmpty()) listener.onUserText(it) }

        val output = content.optJSONObject("outputTranscription")
            ?: content.optJSONObject("output_transcription")
        output?.optString("text")?.let { if (it.isNotEmpty()) listener.onModelText(it) }

        val turnComplete = content.optBoolean("turnComplete", false) ||
            content.optBoolean("turn_complete", false)
        if (turnComplete) listener.onTurnComplete()
    }

    companion object {
        private const val TAG = "GlidewishLive"

        internal const val LIVE_MODEL = "models/gemini-4-live"

        // OkHttp's HttpUrl only accepts http/https; for WebSocket requests it
        // performs the upgrade itself, so an https:// URL becomes wss:// on the wire.
        // Passing a wss:// URL to toHttpUrlOrNull() returns null in OkHttp 4.
        internal const val LIVE_WEBSOCKET_URL =
            "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

        internal fun normalizeApiKey(raw: String): String {
            val trimmed = raw.trim().trim('"', '\'', '`')
            return trimmed.filterNot { it.isWhitespace() || it == '\u200B' || it == '\uFEFF' }
        }

        // The API key is sent in the x-goog-api-key header so it never appears in URLs/logs.
        @Suppress("UNUSED_PARAMETER")
        internal fun buildWebSocketUrl(apiKey: String): okhttp3.HttpUrl? =
            LIVE_WEBSOCKET_URL.toHttpUrlOrNull()
        internal const val API_KEY_HEADER = "x-goog-api-key"
    }
}
