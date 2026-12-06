package com.ultron.ai.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ultron.ai.R
import com.ultron.ai.UltronApplication
import com.ultron.ai.agent.UltronAgentEngine
import com.ultron.ai.data.UltronStateBus
import com.ultron.ai.model.ChatRole
import com.ultron.ai.model.UltronState
import com.ultron.ai.ui.MainActivity
import com.ultron.ai.voice.UltronTtsEngine
import com.ultron.ai.voice.UltronVoiceEngine
import com.ultron.ai.voice.VoiceBiometricWakeListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Persistent foreground core orchestrating Ultron v2.0:
 *  - Biometric Owner Voice Lock Wake Listener OR Standard Wake-Word Engine
 *  - Animated Cyber Avatar Floating HUD Overlay
 *  - TTS Voice with lip-sync state propagation
 *  - Autonomous Gemini Agent + Payments + Custom Commands + AI Tools
 */
class UltronCoreService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var ttsEngine: UltronTtsEngine
    private lateinit var voiceEngine: UltronVoiceEngine
    private lateinit var biometricWakeListener: VoiceBiometricWakeListener
    private lateinit var agentEngine: UltronAgentEngine
    private lateinit var overlayManager: UltronOverlayManager

    private var enrollmentMicHold = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
        startAsForeground()

        val app = UltronApplication.instance
        val prefs = app.prefs

        ttsEngine = UltronTtsEngine(this, prefs) { isSpeaking ->
            if (::voiceEngine.isInitialized) {
                voiceEngine.onTtsSpeakingChanged(isSpeaking)
            }
            if (::biometricWakeListener.isInitialized && !enrollmentMicHold) {
                biometricWakeListener.setPaused(isSpeaking)
            }
            if (!isSpeaking && UltronStateBus.state.value == UltronState.SPEAKING) {
                val idleState = if (prefs.wakeWordEnabled) UltronState.WAKE_LISTENING else UltronState.IDLE
                val idleMsg = when {
                    prefs.wakeWordEnabled && prefs.voiceLockEnabled && app.voicePrintManager.isEnrolled() ->
                        "🔒 Voice Lock Active — Say \"Hey Ultron\""
                    prefs.wakeWordEnabled -> "Listening for \"Hey Ultron\"..."
                    else -> "ULTRON READY"
                }
                UltronStateBus.setState(idleState, idleMsg)
            }
        }

        agentEngine = UltronAgentEngine(
            context = this,
            prefs = prefs,
            memoryManager = app.memoryManager,
            customCommandManager = app.customCommandManager,
            ttsEngine = ttsEngine
        )

        voiceEngine = UltronVoiceEngine(
            context = this,
            prefs = prefs,
            onWakeDetectedOnly = {
                UltronStateBus.setState(UltronState.SPEAKING, "Ji ${prefs.userName}, boliye...")
                ttsEngine.speak("Ji ${prefs.userName}, boliye.")
            },
            onCommandCaptured = { command ->
                agentEngine.executeCommand(command)
                scheduleResumeBiometricGate(2200L)
            }
        )

        biometricWakeListener = VoiceBiometricWakeListener(
            context = this,
            prefs = prefs,
            voicePrintManager = app.voicePrintManager,
            onOwnerVoiceVerified = { verifyResult ->
                mainHandler.post {
                    val badge = "✓ ${prefs.userName} Voice Verified (${verifyResult.combinedScore}%)"
                    UltronStateBus.appendMessage(ChatRole.SYSTEM, "🔓 $badge")
                    UltronStateBus.setState(UltronState.LISTENING, "$badge — Boliye...")
                    voiceEngine.startActiveCommandListening(playTone = true)
                    // Safety resume in case speech recognizer returns NO_MATCH
                    scheduleResumeBiometricGate(8500L)
                }
            },
            onUnknownVoiceBlocked = { verifyResult ->
                mainHandler.post {
                    UltronStateBus.setTranscript(
                        "🔒 Voice Lock: Unknown voice blocked (${verifyResult.combinedScore}%)"
                    )
                }
            }
        )

        overlayManager = UltronOverlayManager(
            context = this,
            onOrbTapped = {
                if (agentEngine.isRunning()) {
                    agentEngine.abort(announce = true)
                } else {
                    startActiveListeningWithGatePause()
                }
            },
            onStopTapped = {
                ttsEngine.stop()
                agentEngine.abort(announce = false)
            }
        )

        UltronNotificationListenerService.onImportantNotificationCallback = { notif ->
            if (!agentEngine.isRunning() && UltronStateBus.state.value != UltronState.LISTENING) {
                val announce = "${notif.appName} par ${notif.sender} ka message aaya hai: ${notif.text.take(90)}"
                UltronStateBus.appendMessage(ChatRole.SYSTEM, "🔔 $announce")
                ttsEngine.speak(announce, flush = false)
            }
        }

        serviceScope.launch {
            UltronStateBus.state.collectLatest { st ->
                overlayManager.updateState(st, UltronStateBus.liveTranscript.value)
            }
        }
        serviceScope.launch {
            UltronStateBus.liveTranscript.collectLatest { txt ->
                overlayManager.updateState(UltronStateBus.state.value, txt)
            }
        }
        serviceScope.launch {
            UltronStateBus.rmsLevel.collectLatest { rms ->
                overlayManager.updateRms(rms)
            }
        }

        applyPreferences()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        when (intent?.action) {
            ACTION_START_LISTEN -> startActiveListeningWithGatePause()
            ACTION_EXECUTE_TEXT -> {
                val cmd = intent.getStringExtra(EXTRA_COMMAND).orEmpty()
                if (cmd.isNotBlank()) agentEngine.executeCommand(cmd)
            }
            ACTION_ABORT -> {
                ttsEngine.stop()
                agentEngine.abort(announce = true)
            }
            ACTION_SYNC_CONFIG -> applyPreferences()
            ACTION_TEST_VOICE -> {
                val user = UltronApplication.instance.prefs.userName
                ttsEngine.speak("Greetings $user. Ultron v2 Cyber Avatar, Voice Lock, and AI Tools core fully operational.")
            }
            ACTION_HOLD_MIC_FOR_ENROLL -> {
                enrollmentMicHold = true
                biometricWakeListener.stop()
                voiceEngine.stopAll()
            }
            ACTION_RELEASE_MIC_AFTER_ENROLL -> {
                enrollmentMicHold = false
                applyPreferences()
            }
            ACTION_STOP_SERVICE -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    private fun startActiveListeningWithGatePause() {
        biometricWakeListener.setPaused(true)
        mainHandler.postDelayed({
            voiceEngine.startActiveCommandListening(playTone = true)
            scheduleResumeBiometricGate(8500L)
        }, 120L)
    }

    private fun scheduleResumeBiometricGate(delayMs: Long) {
        val app = UltronApplication.instance
        val prefs = app.prefs
        if (!prefs.wakeWordEnabled || !prefs.voiceLockEnabled || !app.voicePrintManager.isEnrolled()) return
        mainHandler.postDelayed({
            if (!enrollmentMicHold &&
                UltronStateBus.state.value != UltronState.LISTENING &&
                UltronStateBus.state.value != UltronState.SPEAKING
            ) {
                biometricWakeListener.setPaused(false)
            }
        }, delayMs)
    }

    private fun applyPreferences() {
        val app = UltronApplication.instance
        val prefs = app.prefs
        ttsEngine.applyVoiceConfig()

        if (prefs.hudEnabled) {
            overlayManager.show()
            overlayManager.updateAvatarStyle(prefs.avatarStyle, prefs.avatarTheme)
        } else {
            overlayManager.hide()
        }

        if (enrollmentMicHold) return

        val useBiometricLock = prefs.wakeWordEnabled &&
            prefs.voiceLockEnabled &&
            app.voicePrintManager.isEnrolled()

        if (useBiometricLock) {
            voiceEngine.setWakeWordEnabled(false)
            biometricWakeListener.start()
            biometricWakeListener.setPaused(false)
        } else {
            biometricWakeListener.stop()
            voiceEngine.setWakeWordEnabled(prefs.wakeWordEnabled)
        }
    }

    private fun startAsForeground() {
        val openDashboardIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val listenIntent = PendingIntent.getService(
            this, 1,
            Intent(this, UltronCoreService::class.java).setAction(ACTION_START_LISTEN),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 2,
            Intent(this, UltronCoreService::class.java).setAction(ACTION_STOP_SERVICE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ultron_notif)
            .setContentTitle("ULTRON AI v2.0 CORE ACTIVE")
            .setContentText("Voice Lock, AI Avatar & Phone Control ready")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openDashboardIntent)
            .addAction(R.drawable.ic_mic, "Listen", listenIntent)
            .addAction(R.drawable.ic_stop, "Shutdown", stopIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val hasMic = ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val fgsType = if (hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            startForeground(NOTIFICATION_ID, notification, fgsType)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val hasMic = ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (hasMic) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ULTRON AI Core Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps Ultron voice assistant, Voice Lock, and floating avatar active"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        UltronNotificationListenerService.onImportantNotificationCallback = null
        mainHandler.removeCallbacksAndMessages(null)
        biometricWakeListener.stop()
        overlayManager.hide()
        voiceEngine.destroy()
        ttsEngine.shutdown()
        agentEngine.abort(announce = false)
        serviceScope.cancel()
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_START_LISTEN = "com.ultron.ai.action.START_LISTEN"
        const val ACTION_EXECUTE_TEXT = "com.ultron.ai.action.EXECUTE_TEXT"
        const val ACTION_ABORT = "com.ultron.ai.action.ABORT"
        const val ACTION_SYNC_CONFIG = "com.ultron.ai.action.SYNC_CONFIG"
        const val ACTION_TEST_VOICE = "com.ultron.ai.action.TEST_VOICE"
        const val ACTION_HOLD_MIC_FOR_ENROLL = "com.ultron.ai.action.HOLD_MIC_FOR_ENROLL"
        const val ACTION_RELEASE_MIC_AFTER_ENROLL = "com.ultron.ai.action.RELEASE_MIC_AFTER_ENROLL"
        const val ACTION_STOP_SERVICE = "com.ultron.ai.action.STOP_SERVICE"
        const val EXTRA_COMMAND = "extra_command"

        private const val CHANNEL_ID = "ultron_core_channel"
        private const val NOTIFICATION_ID = 7001

        @Volatile
        var instance: UltronCoreService? = null
            private set

        fun dispatchAction(context: Context, action: String, command: String? = null) {
            val intent = Intent(context, UltronCoreService::class.java).apply {
                this.action = action
                if (command != null) putExtra(EXTRA_COMMAND, command)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
