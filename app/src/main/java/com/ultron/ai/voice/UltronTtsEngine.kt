package com.ultron.ai.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.ultron.ai.data.UltronPreferences
import java.util.Locale
import java.util.UUID

/**
 * Ultron Text-to-Speech engine configured for natural Hinglish/Indian English voice
 * with slightly deeper cinematic pitch and speaking-state synchronization so the mic
 * pauses automatically while Ultron talks.
 */
class UltronTtsEngine(
    context: Context,
    private val prefs: UltronPreferences,
    private val onSpeakingChanged: (Boolean) -> Unit
) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var initialized = false
    private var pendingSpeech: String? = null

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        initialized = true
        applyVoiceConfig()

        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                onSpeakingChanged(true)
            }

            override fun onDone(utteranceId: String?) {
                onSpeakingChanged(false)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                onSpeakingChanged(false)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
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
        engine.setPitch(prefs.voicePitch)
        engine.setSpeechRate(prefs.voiceRate)
    }

    fun speak(text: String, flush: Boolean = true) {
        val clean = text.replace(Regex("[*_`#]"), "").trim()
        if (clean.isEmpty()) return

        if (!initialized) {
            pendingSpeech = clean
            return
        }

        applyVoiceConfig()
        val queueMode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        tts?.speak(clean, queueMode, null, UUID.randomUUID().toString())
    }

    fun stop() {
        tts?.stop()
        onSpeakingChanged(false)
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        initialized = false
    }
}
