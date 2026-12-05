package com.ultron.ai.data

import com.ultron.ai.model.ChatMessage
import com.ultron.ai.model.ChatRole
import com.ultron.ai.model.UltronState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Thread-safe reactive bus synchronizing live Ultron status, audio RMS levels,
 * transcripts, and chat logs between background services, the floating HUD, and MainActivity.
 */
object UltronStateBus {

    private val _state = MutableStateFlow(UltronState.IDLE)
    val state: StateFlow<UltronState> = _state.asStateFlow()

    private val _liveTranscript = MutableStateFlow("ULTRON CORE ONLINE — Tap orb or say \"Hey Ultron\"")
    val liveTranscript: StateFlow<String> = _liveTranscript.asStateFlow()

    private val _rmsLevel = MutableStateFlow(0f)
    val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    private val _taskActive = MutableStateFlow(false)
    val taskActive: StateFlow<Boolean> = _taskActive.asStateFlow()

    private val _messages = MutableStateFlow(
        listOf(
            ChatMessage(
                role = ChatRole.ULTRON,
                text = "Systems online, Boss. Main Ultron hu — voice se apna pura phone control karne ke liye ready. Mic dabao ya bolo \"Hey Ultron\"."
            )
        )
    )
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    fun setState(newState: UltronState, statusText: String? = null) {
        _state.value = newState
        if (statusText != null) {
            _liveTranscript.value = statusText
        }
    }

    fun setTranscript(text: String) {
        _liveTranscript.value = text
    }

    fun setRms(rmsDb: Float) {
        // Normalize Android SpeechRecognizer RMS (-2..10 dB) into 0f..1f
        val normalized = ((rmsDb + 2f) / 12f).coerceIn(0f, 1f)
        _rmsLevel.value = normalized
    }

    fun setTaskActive(active: Boolean) {
        _taskActive.value = active
    }

    fun appendMessage(role: ChatRole, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        _messages.update { current ->
            (current + ChatMessage(role = role, text = clean)).takeLast(120)
        }
    }
}
