package com.glidewish.app.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SessionUiState(
    val running: Boolean = false,
    val status: String = "Idle",
    val userText: String = "",
    val modelText: String = "",
    val logs: List<String> = emptyList(),
)

object SessionBus {
    private val _state = MutableStateFlow(SessionUiState())
    val state: StateFlow<SessionUiState> = _state.asStateFlow()

    fun startSession() {
        _state.value = SessionUiState(running = true, status = "Starting voice session…")
    }

    fun setStatus(status: String) {
        _state.update { it.copy(status = status) }
    }

    fun appendUserText(chunk: String) {
        if (chunk.isEmpty()) return
        _state.update { state ->
            val combined = state.userText + chunk
            state.copy(userText = combined.takeLast(600))
        }
    }

    fun appendModelText(chunk: String) {
        if (chunk.isEmpty()) return
        _state.update { state ->
            val combined = state.modelText + chunk
            state.copy(modelText = combined.takeLast(1200))
        }
    }

    fun finishSession(status: String = "Idle") {
        _state.update { it.copy(running = false, status = status) }
    }

    fun log(message: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        _state.update { state ->
            state.copy(logs = (state.logs + "$stamp  $message").takeLast(80))
        }
    }
}
