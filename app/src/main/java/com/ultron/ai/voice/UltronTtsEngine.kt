package com.ultron.ai.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.ultron.ai.data.UltronPreferences
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ultron v3.0 Natural Neural Text-to-Speech Engine.
 * Automatically picks the highest-quality Indian English / Hindi voice available on the device,
 * cleans technical symbols/URLs before speaking, supports instant barge-in interrupt,
 * and signals completion for seamless hands-free back-and-forth voice conversations.
 */
class UltronTtsEngine(
    context: Context,
    private val prefs: UltronPreferences,
    private val onSpeakingChanged: (Boolean) -> Unit
) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var initialized = false
    private var pendingSpeech: String? = null
    private val speakingNow = AtomicBoolean(false)

    fun isSpeaking(): Boolean = speakingNow.get()

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        initialized = true
        applyVoiceConfig()

        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                speakingNow.set(true)
                onSpeakingChanged(true)
            }

            override fun onDone(utteranceId: String?) {
                speakingNow.set(false)
                onSpeakingChanged(false)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                speakingNow.set(false)
                onSpeakingChanged(false)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                speakingNow.set(false)
                onSpeakingChanged(false)
            }
        })

        pendingSpeech?.let {
            pendingSpeech = null
            speak(it)
        }
    }

    fun applyVoiceConfig() {
        val engine = tts ?: return
        val locale = Locale.forLanguageTag(prefs.languageTag)
        val res = engine.setLanguage(locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.setLanguage(Locale("en", "IN"))
        }

        // Prefer highest-quality installed local voice for crisp low-latency Hinglish speech
        try {
            val matchingVoices = engine.voices
                ?.filter { v ->
                    v.locale.language.equals(locale.language, ignoreCase = true) &&
                        (locale.country.isEmpty() || v.locale.country.equals(locale.country, ignoreCase = true)) &&
                        !v.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
                }
                .orEmpty()

            val bestVoice = matchingVoices
                .sortedWith(
                    compareByDescending<Voice> { it.quality }
                        .thenBy { it.isNetworkConnectionRequired }
                        .thenByDescending { it.name.contains("neural", true) || it.name.contains("local", true) }
                )
                .firstOrNull()

            if (bestVoice != null) {
                engine.voice = bestVoice
            }
        } catch (_: Exception) {
        }

        engine.setPitch(prefs.voicePitch)
        engine.setSpeechRate(prefs.voiceRate)
    }

    fun speak(text: String, flush: Boolean = true) {
        val clean = sanitizeForSpeech(text)
        if (clean.isEmpty()) return

        if (!initialized) {
            pendingSpeech = clean
            return
        }

        applyVoiceConfig()
        val queueMode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        speakingNow.set(true)
        tts?.speak(clean, queueMode, null, UUID.randomUUID().toString())
    }

    private fun sanitizeForSpeech(raw: String): String {
        return raw
            .replace(Regex("https?://\\S+"), "link")
            .replace(Regex("[*_`#~\\[\\]{}|]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(650)
    }

    fun stop() {
        tts?.stop()
        if (speakingNow.getAndSet(false)) {
            onSpeakingChanged(false)
        }
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        initialized = false
        speakingNow.set(false)
    }
}
