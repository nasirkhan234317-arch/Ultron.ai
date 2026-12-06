package com.ultron.ai.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.ultron.ai.data.UltronPreferences
import com.ultron.ai.data.UltronStateBus
import com.ultron.ai.model.UltronState

/**
 * Dual-mode Android SpeechRecognizer engine upgraded for v3.0 Live Voice Conversation:
 *  - Passive Wake Mode: listens continuously for "Hey Ultron" / "Ultron"
 *  - Active Command / Live Talk Mode: captures Hinglish/English voice naturally, supports
 *    hands-free back-and-forth follow-up replies right after Ultron finishes speaking,
 *    and gracefully sleeps after silence or exit phrases ("chup ho jao", "bye ultron", "bas").
 */
class UltronVoiceEngine(
    private val context: Context,
    private val prefs: UltronPreferences,
    private val onWakeDetectedOnly: () -> Unit,
    private val onCommandCaptured: (String) -> Unit,
    private val onConversationEnded: () -> Unit
) {

    private enum class ListenMode { NONE, WAKE_PASSIVE, ACTIVE_COMMAND }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var mode = ListenMode.NONE
    private var wakeLoopDesired = false
    private var liveSessionActive = false
    private var pausedForTts = false
    private var consecutiveSilentTimeouts = 0
    private var toneGenerator: ToneGenerator? = null

    private val restartRunnable = Runnable {
        if (!pausedForTts && wakeLoopDesired && mode == ListenMode.NONE && !liveSessionActive) {
            startInternal(ListenMode.WAKE_PASSIVE)
        }
    }

    private val followUpListenRunnable = Runnable {
        if (!pausedForTts && liveSessionActive && mode == ListenMode.NONE) {
            startInternal(ListenMode.ACTIVE_COMMAND)
        }
    }

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun isLiveSessionActive(): Boolean = liveSessionActive

    fun setWakeWordEnabled(enabled: Boolean) {
        mainHandler.post {
            wakeLoopDesired = enabled
            if (enabled) {
                if (!pausedForTts && mode == ListenMode.NONE && !liveSessionActive) {
                    startInternal(ListenMode.WAKE_PASSIVE)
                }
            } else {
                mainHandler.removeCallbacks(restartRunnable)
                if (mode == ListenMode.WAKE_PASSIVE) {
                    stopListeningInternal()
                    UltronStateBus.setState(UltronState.IDLE, "ULTRON READY")
                }
            }
        }
    }

    fun startActiveCommandListening(playTone: Boolean = true, enterLiveSession: Boolean = prefs.liveConversationEnabled) {
        mainHandler.post {
            if (!hasMicPermission()) {
                UltronStateBus.setState(UltronState.ERROR, "Microphone permission allow karo.")
                return@post
            }
            mainHandler.removeCallbacks(restartRunnable)
            mainHandler.removeCallbacks(followUpListenRunnable)
            consecutiveSilentTimeouts = 0
            if (enterLiveSession) {
                liveSessionActive = true
            }
            if (playTone) playChime()
            startInternal(ListenMode.ACTIVE_COMMAND)
        }
    }

    fun endLiveSession() {
        mainHandler.post {
            liveSessionActive = false
            consecutiveSilentTimeouts = 0
            mainHandler.removeCallbacks(followUpListenRunnable)
            if (mode == ListenMode.ACTIVE_COMMAND) {
                stopListeningInternal()
            }
            onConversationEnded()
            if (wakeLoopDesired && !pausedForTts) {
                scheduleWakeRestart(600L)
            } else {
                UltronStateBus.setState(UltronState.IDLE, "ULTRON READY")
            }
        }
    }

    /**
     * Called by UltronCoreService whenever TTS starts or finishes speaking.
     * In Live Conversation Mode, finishing speech automatically re-opens the mic for natural follow-up!
     */
    fun onTtsSpeakingChanged(isSpeaking: Boolean, agentStillWorking: Boolean) {
        mainHandler.post {
            pausedForTts = isSpeaking
            if (isSpeaking) {
                mainHandler.removeCallbacks(restartRunnable)
                mainHandler.removeCallbacks(followUpListenRunnable)
                if (mode != ListenMode.NONE) {
                    stopListeningInternal()
                }
            } else if (!agentStillWorking) {
                if (liveSessionActive && prefs.liveConversationEnabled) {
                    mainHandler.removeCallbacks(followUpListenRunnable)
                    mainHandler.postDelayed(followUpListenRunnable, 420L)
                } else if (wakeLoopDesired && mode == ListenMode.NONE) {
                    mainHandler.postDelayed(restartRunnable, 550L)
                }
            }
        }
    }

    fun stopAll() {
        mainHandler.post {
            wakeLoopDesired = false
            liveSessionActive = false
            consecutiveSilentTimeouts = 0
            mainHandler.removeCallbacks(restartRunnable)
            mainHandler.removeCallbacks(followUpListenRunnable)
            stopListeningInternal()
            UltronStateBus.setRms(-2f)
            UltronStateBus.setState(UltronState.IDLE, "ULTRON READY")
        }
    }

    fun destroy() {
        mainHandler.post {
            mainHandler.removeCallbacksAndMessages(null)
            stopListeningInternal()
            try {
                toneGenerator?.release()
            } catch (_: Exception) {
            }
            toneGenerator = null
        }
    }

    private fun startInternal(targetMode: ListenMode) {
        if (!hasMicPermission() || !SpeechRecognizer.isRecognitionAvailable(context)) {
            UltronStateBus.setState(UltronState.ERROR, "Speech recognition unavailable.")
            return
        }

        stopListeningInternal()
        mode = targetMode

        val sr = SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
        recognizer = sr
        sr.setRecognitionListener(createListener(targetMode))

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, prefs.languageTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, prefs.languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            if (targetMode == ListenMode.WAKE_PASSIVE) {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            } else {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1900L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1400L)
            }
        }

        if (targetMode == ListenMode.ACTIVE_COMMAND) {
            val label = if (liveSessionActive) {
                "🎙️ Live Talk Active — Sun raha hu, ${prefs.userName}..."
            } else {
                "Sun raha hu, ${prefs.userName}..."
            }
            UltronStateBus.setState(UltronState.LISTENING, label)
        } else if (UltronStateBus.state.value == UltronState.IDLE) {
            UltronStateBus.setState(UltronState.WAKE_LISTENING, "Listening for \"Hey Ultron\"...")
        }

        try {
            sr.startListening(intent)
        } catch (_: Exception) {
            mode = ListenMode.NONE
            scheduleWakeRestart(1200L)
        }
    }

    private fun stopListeningInternal() {
        mode = ListenMode.NONE
        try {
            recognizer?.stopListening()
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }

    private fun scheduleWakeRestart(delayMs: Long) {
        if (!wakeLoopDesired || pausedForTts || liveSessionActive) return
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.postDelayed(restartRunnable, delayMs)
    }

    private fun playChime() {
        try {
            if (toneGenerator == null) {
                toneGenerator = ToneGenerator(AudioManager.STREAM_MUSIC, 65)
            }
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 100)
        } catch (_: Exception) {
        }
    }

    private fun createListener(activeMode: ListenMode) = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) {
            if (activeMode == ListenMode.ACTIVE_COMMAND) {
                UltronStateBus.setRms(rmsdB)
            }
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            UltronStateBus.setRms(-2f)
        }

        override fun onError(error: Int) {
            val wasActive = (mode == ListenMode.ACTIVE_COMMAND)
            stopListeningInternal()
            UltronStateBus.setRms(-2f)

            if (wasActive) {
                if (liveSessionActive &&
                    (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                ) {
                    consecutiveSilentTimeouts++
                    if (consecutiveSilentTimeouts < 2) {
                        UltronStateBus.setState(UltronState.IDLE, "Kuch aur puchna hai, ${prefs.userName}?")
                        mainHandler.postDelayed(followUpListenRunnable, 550L)
                        return
                    } else {
                        // Quiet for 2 cycles -> smoothly return to standby / Voice Lock
                        liveSessionActive = false
                        consecutiveSilentTimeouts = 0
                        onConversationEnded()
                        UltronStateBus.setState(UltronState.IDLE, "ULTRON STANDBY — Tap orb or say \"Hey Ultron\"")
                    }
                } else {
                    liveSessionActive = false
                    onConversationEnded()
                    UltronStateBus.setState(UltronState.IDLE, "Mic ready.")
                }
            }

            val backoff = when (error) {
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 1400L
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> 2500L
                else -> 650L
            }
            scheduleWakeRestart(backoff)
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val topText = matches.firstOrNull()?.trim().orEmpty()
            val finishedMode = mode
            stopListeningInternal()
            UltronStateBus.setRms(-2f)

            if (topText.isEmpty()) {
                if (finishedMode == ListenMode.ACTIVE_COMMAND) {
                    liveSessionActive = false
                    onConversationEnded()
                    UltronStateBus.setState(UltronState.IDLE, "ULTRON READY")
                }
                scheduleWakeRestart(600L)
                return
            }

            if (finishedMode == ListenMode.ACTIVE_COMMAND) {
                consecutiveSilentTimeouts = 0
                val lower = topText.lowercase()
                if (EXIT_PHRASES.any { lower == it || lower.startsWith("$it ") }) {
                    liveSessionActive = false
                    onConversationEnded()
                    UltronStateBus.setTranscript("Standby mode active, ${prefs.userName}.")
                    onCommandCaptured("__ULTRON_SLEEP__")
                    scheduleWakeRestart(1800L)
                    return
                }
                UltronStateBus.setTranscript(topText)
                onCommandCaptured(topText)
                if (!liveSessionActive) {
                    scheduleWakeRestart(1800L)
                }
            } else if (finishedMode == ListenMode.WAKE_PASSIVE) {
                val wakeResult = matchWakeWord(matches)
                if (wakeResult != null) {
                    playChime()
                    if (prefs.liveConversationEnabled) {
                        liveSessionActive = true
                    }
                    if (wakeResult.isNotBlank()) {
                        UltronStateBus.setTranscript(wakeResult)
                        onCommandCaptured(wakeResult)
                    } else {
                        onWakeDetectedOnly()
                        mainHandler.postDelayed({ startActiveCommandListening(playTone = false) }, 750L)
                    }
                } else {
                    scheduleWakeRestart(450L)
                }
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (partial.isNotEmpty() && mode == ListenMode.ACTIVE_COMMAND) {
                UltronStateBus.setTranscript(partial)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun matchWakeWord(candidates: List<String>): String? {
        val triggers = (prefs.wakeWords + PHONETIC_VARIANTS).distinct()
            .sortedByDescending { it.length }

        for (candidate in candidates) {
            val lower = candidate.lowercase().trim()
            for (trigger in triggers) {
                val idx = lower.indexOf(trigger)
                if (idx >= 0) {
                    return candidate.substring((idx + trigger.length).coerceAtMost(candidate.length))
                        .trimStart(',', '.', ':', ' ', '-', '!')
                        .trim()
                }
            }
        }
        return null
    }

    companion object {
        private val EXIT_PHRASES = listOf(
            "chup ho jao",
            "stop listening",
            "stop talking",
            "bye ultron",
            "goodbye ultron",
            "goodbye",
            "bas kar",
            "bas karo",
            "standby",
            "so jao"
        )

        private val PHONETIC_VARIANTS = listOf(
            "hey ultron",
            "ok ultron",
            "hello ultron",
            "ultron",
            "altron",
            "ultran",
            "ultra on",
            "electron",
            "अल्ट्रॉन",
            "अल्ट्रान",
            "हे अल्ट्रॉन"
        )
    }
}
