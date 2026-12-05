package com.ultron.ai

import android.app.Application
import com.ultron.ai.data.PersonalMemoryManager
import com.ultron.ai.data.UltronPreferences

class UltronApplication : Application() {

    lateinit var prefs: UltronPreferences
        private set

    lateinit var memoryManager: PersonalMemoryManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = UltronPreferences(this)
        memoryManager = PersonalMemoryManager(this)
    }

    companion object {
        lateinit var instance: UltronApplication
            private set
    }
}
