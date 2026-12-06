package com.ultron.ai

import android.app.Application
import com.ultron.ai.data.CustomCommandManager
import com.ultron.ai.data.PersonalMemoryManager
import com.ultron.ai.data.UltronPreferences
import com.ultron.ai.voice.VoicePrintManager

class UltronApplication : Application() {

    lateinit var prefs: UltronPreferences
        private set

    lateinit var memoryManager: PersonalMemoryManager
        private set

    lateinit var customCommandManager: CustomCommandManager
        private set

    lateinit var voicePrintManager: VoicePrintManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = UltronPreferences(this)
        memoryManager = PersonalMemoryManager(this)
        customCommandManager = CustomCommandManager(this)
        voicePrintManager = VoicePrintManager(this)
    }

    companion object {
        lateinit var instance: UltronApplication
            private set
    }
}
