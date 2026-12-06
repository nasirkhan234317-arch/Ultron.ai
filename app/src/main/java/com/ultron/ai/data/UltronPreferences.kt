package com.ultron.ai.data

import android.content.Context
import android.content.SharedPreferences
import com.ultron.ai.model.AvatarStyle
import com.ultron.ai.model.AvatarTheme

class UltronPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("ultron_core_prefs", Context.MODE_PRIVATE)

    var geminiApiKey: String
        get() = prefs.getString(KEY_API_KEY, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_API_KEY, value.trim()).apply()

    var geminiModel: String
        get() = prefs.getString(KEY_MODEL, DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(value) = prefs.edit().putString(KEY_MODEL, value).apply()

    var userName: String
        get() = prefs.getString(KEY_USER_NAME, "Boss")?.ifBlank { "Boss" } ?: "Boss"
        set(value) = prefs.edit().putString(KEY_USER_NAME, value.trim().ifBlank { "Boss" }).apply()

    var wakeWordsRaw: String
        get() = prefs.getString(KEY_WAKE_WORDS, DEFAULT_WAKE_WORDS) ?: DEFAULT_WAKE_WORDS
        set(value) = prefs.edit().putString(KEY_WAKE_WORDS, value.trim().ifBlank { DEFAULT_WAKE_WORDS }).apply()

    val wakeWords: List<String>
        get() = wakeWordsRaw
            .split(",")
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }

    var languageTag: String
        get() = prefs.getString(KEY_LANGUAGE, "en-IN") ?: "en-IN"
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value).apply()

    var voicePitch: Float
        get() = prefs.getFloat(KEY_PITCH, 0.88f)
        set(value) = prefs.edit().putFloat(KEY_PITCH, value.coerceIn(0.5f, 2.0f)).apply()

    var voiceRate: Float
        get() = prefs.getFloat(KEY_RATE, 1.08f)
        set(value) = prefs.edit().putFloat(KEY_RATE, value.coerceIn(0.5f, 2.0f)).apply()

    var hudEnabled: Boolean
        get() = prefs.getBoolean(KEY_HUD_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_HUD_ENABLED, value).apply()

    var wakeWordEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAKE_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_WAKE_ENABLED, value).apply()

    var voiceLockEnabled: Boolean
        get() = prefs.getBoolean(KEY_VOICE_LOCK_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_VOICE_LOCK_ENABLED, value).apply()

    var voiceMatchThreshold: Int
        get() = prefs.getInt(KEY_VOICE_THRESHOLD, 72)
        set(value) = prefs.edit().putInt(KEY_VOICE_THRESHOLD, value.coerceIn(55, 90)).apply()

    var avatarStyle: AvatarStyle
        get() = AvatarStyle.values().firstOrNull {
            it.name == prefs.getString(KEY_AVATAR_STYLE, AvatarStyle.CYBER_HEAD.name)
        } ?: AvatarStyle.CYBER_HEAD
        set(value) = prefs.edit().putString(KEY_AVATAR_STYLE, value.name).apply()

    var avatarTheme: AvatarTheme
        get() = AvatarTheme.values().firstOrNull {
            it.name == prefs.getString(KEY_AVATAR_THEME, AvatarTheme.CRIMSON.name)
        } ?: AvatarTheme.CRIMSON
        set(value) = prefs.edit().putString(KEY_AVATAR_THEME, value.name).apply()

    var autoAnnounceNotifications: Boolean
        get() = prefs.getBoolean(KEY_AUTO_ANNOUNCE, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_ANNOUNCE, value).apply()

    var visionFallbackEnabled: Boolean
        get() = prefs.getBoolean(KEY_VISION_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_VISION_ENABLED, value).apply()

    var paymentConfirmRequired: Boolean
        get() = prefs.getBoolean(KEY_PAYMENT_CONFIRM, true)
        set(value) = prefs.edit().putBoolean(KEY_PAYMENT_CONFIRM, value).apply()

    var liveConversationEnabled: Boolean
        get() = prefs.getBoolean(KEY_LIVE_CONVO, true)
        set(value) = prefs.edit().putBoolean(KEY_LIVE_CONVO, value).apply()

    var maxAgentSteps: Int
        get() = prefs.getInt(KEY_MAX_STEPS, 16)
        set(value) = prefs.edit().putInt(KEY_MAX_STEPS, value.coerceIn(4, 25)).apply()

    fun hasApiKey(): Boolean = geminiApiKey.length >= 16

    companion object {
        const val DEFAULT_MODEL = "gemini-2.5-flash"
        const val DEFAULT_WAKE_WORDS = "ultron, hey ultron, ok ultron, hello ultron"

        val SUPPORTED_MODELS = listOf(
            "gemini-2.5-flash",
            "gemini-2.0-flash",
            "gemini-2.5-pro",
            "gemini-1.5-flash"
        )

        val SUPPORTED_LANGUAGES = listOf(
            "en-IN" to "Hinglish + Indian English (Recommended)",
            "hi-IN" to "Hindi (Devanagari / Hinglish)",
            "en-US" to "English (US)"
        )

        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_MODEL = "gemini_model"
        private const val KEY_USER_NAME = "user_name"
        private const val KEY_WAKE_WORDS = "wake_words"
        private const val KEY_LANGUAGE = "language_tag"
        private const val KEY_PITCH = "voice_pitch"
        private const val KEY_RATE = "voice_rate"
        private const val KEY_HUD_ENABLED = "hud_enabled"
        private const val KEY_WAKE_ENABLED = "wake_word_enabled"
        private const val KEY_VOICE_LOCK_ENABLED = "voice_lock_enabled"
        private const val KEY_VOICE_THRESHOLD = "voice_match_threshold"
        private const val KEY_AVATAR_STYLE = "avatar_style"
        private const val KEY_AVATAR_THEME = "avatar_theme"
        private const val KEY_AUTO_ANNOUNCE = "auto_announce_notifications"
        private const val KEY_VISION_ENABLED = "vision_fallback_enabled"
        private const val KEY_PAYMENT_CONFIRM = "payment_confirm_required"
        private const val KEY_LIVE_CONVO = "live_conversation_enabled"
        private const val KEY_MAX_STEPS = "max_agent_steps"
    }
}
