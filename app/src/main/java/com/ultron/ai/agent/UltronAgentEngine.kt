package com.ultron.ai.agent

import android.content.Context
import com.ultron.ai.controller.SystemController
import com.ultron.ai.data.PersonalMemoryManager
import com.ultron.ai.data.UltronPreferences
import com.ultron.ai.data.UltronStateBus
import com.ultron.ai.model.AgentAction
import com.ultron.ai.model.ChatRole
import com.ultron.ai.model.UltronState
import com.ultron.ai.service.UltronAccessibilityService
import com.ultron.ai.service.UltronNotificationListenerService
import com.ultron.ai.voice.UltronTtsEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Multi-step autonomous Android Agent engine.
 * Combines instant offline FastCommandRouter with Gemini ReAct screen-control loops.
 */
class UltronAgentEngine(
    context: Context,
    private val prefs: UltronPreferences,
    private val memoryManager: PersonalMemoryManager,
    private val ttsEngine: UltronTtsEngine
) {

    private val systemController = SystemController(context.applicationContext)
    private val fastRouter = FastCommandRouter(systemController, memoryManager)
    private val geminiClient = GeminiClient(prefs)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var activeJob: Job? = null

    fun isRunning(): Boolean = activeJob?.isActive == true

    fun abort(announce: Boolean = true) {
        activeJob?.cancel()
        activeJob = null
        UltronStateBus.setTaskActive(false)
        UltronStateBus.setState(UltronState.IDLE, "Task aborted, ${prefs.userName}.")
        if (announce) {
            UltronStateBus.appendMessage(ChatRole.SYSTEM, "Task aborted by user.")
            ttsEngine.speak("Task rok diya hai, ${prefs.userName}.")
        }
    }

    fun executeCommand(rawCommand: String) {
        val command = rawCommand.trim()
        if (command.isEmpty()) return

        // Cancel any previous running task cleanly
        activeJob?.cancel()

        UltronStateBus.appendMessage(ChatRole.USER, command)
        memoryManager.recordTurn("User", command)

        activeJob = scope.launch {
            UltronStateBus.setTaskActive(true)
            try {
                // Phase 1: Instant Offline Fast Path (<50ms)
                val fastResult = fastRouter.tryHandleFast(command)
                if (fastResult != null) {
                    UltronStateBus.setState(UltronState.SPEAKING, fastResult)
                    UltronStateBus.appendMessage(ChatRole.ULTRON, fastResult)
                    memoryManager.recordTurn("Ultron", fastResult)
                    ttsEngine.speak(fastResult)
                    return@launch
                }

                // Phase 2: Check Gemini API key before multi-step cloud loop
                if (!prefs.hasApiKey()) {
                    val msg = "Offline mode mein sirf basic commands (open app, call, torch, volume, brightness, scroll) chalte hain. Smart WhatsApp/YouTube aur AI control ke liye Settings mein free Gemini API key daal do, ${prefs.userName}."
                    UltronStateBus.setState(UltronState.ERROR, "Gemini API key required for smart AI tasks")
                    UltronStateBus.appendMessage(ChatRole.ULTRON, msg)
                    ttsEngine.speak(msg)
                    return@launch
                }

                // Phase 3: Multi-Step Gemini Autonomous Phone Control Loop
                runGeminiAgentLoop(command)
            } catch (_: CancellationException) {
                // Task intentionally cancelled
            } catch (e: Exception) {
                val errMsg = "Command execute karne mein problem aayi: ${e.message ?: "unknown error"}"
                UltronStateBus.setState(UltronState.ERROR, errMsg)
                UltronStateBus.appendMessage(ChatRole.ULTRON, errMsg)
                ttsEngine.speak("Sorry ${prefs.userName}, ek error aa gaya.")
            } finally {
                UltronStateBus.setTaskActive(false)
                if (UltronStateBus.state.value == UltronState.THINKING ||
                    UltronStateBus.state.value == UltronState.EXECUTING
                ) {
                    UltronStateBus.setState(UltronState.IDLE, "ULTRON READY")
                }
            }
        }
    }

    private suspend fun runGeminiAgentLoop(userGoal: String) {
        val maxSteps = prefs.maxAgentSteps
        val actionHistory = mutableListOf<String>()

        for (step in 1..maxSteps) {
            UltronStateBus.setState(UltronState.THINKING, "Thinking (Step $step/$maxSteps)...")

            val acc = UltronAccessibilityService.instance
            val snapshot = acc?.captureUiSnapshot()
            val uiSummary = snapshot?.toPromptSummary()
                ?: "Accessibility Service is NOT enabled. Screen elements unavailable."

            // Attach Vision screenshot automatically if screen has very few readable elements
            val screenshotBase64 = if (
                acc != null &&
                prefs.visionFallbackEnabled &&
                (snapshot?.elements?.size ?: 0) < 6 &&
                step > 1
            ) {
                acc.captureScreenshotBase64()
            } else {
                null
            }

            val decisionResult = geminiClient.requestNextStep(
                userGoal = userGoal,
                stepIndex = step,
                maxSteps = maxSteps,
                uiSummary = uiSummary,
                actionHistory = actionHistory,
                recentConversation = memoryManager.getRecentConversationSummary(),
                personalMemories = memoryManager.buildMemoryPromptBlock(),
                recentNotifications = UltronNotificationListenerService.buildPromptBlock(),
                accessibilityEnabled = acc != null,
                screenshotBase64 = screenshotBase64
            )

            val decision = decisionResult.getOrElse { err ->
                val text = err.message ?: "Gemini se connect nahi ho paya."
                UltronStateBus.setState(UltronState.ERROR, text)
                UltronStateBus.appendMessage(ChatRole.ULTRON, text)
                ttsEngine.speak(text)
                return
            }

            // Execute requested action
            val actionType = decision.action.type.lowercase()
            var actionOutcome = "No action needed"

            if (actionType != "none" && actionType.isNotEmpty()) {
                UltronStateBus.setState(
                    UltronState.EXECUTING,
                    "Step $step: ${formatActionLabel(decision.action)}"
                )
                UltronStateBus.appendMessage(
                    ChatRole.SYSTEM,
                    "⚡ Step $step • ${formatActionLabel(decision.action)}"
                )
                actionOutcome = performAction(decision.action)
                actionHistory.add("${decision.action.type}(${decision.action.params}) -> $actionOutcome")
            }

            if (decision.done) {
                val finalSpeech = decision.speak.ifBlank { actionOutcome }
                UltronStateBus.setState(UltronState.SPEAKING, finalSpeech)
                UltronStateBus.appendMessage(ChatRole.ULTRON, finalSpeech)
                memoryManager.recordTurn("Ultron", finalSpeech)
                ttsEngine.speak(finalSpeech)
                return
            } else if (decision.speak.isNotBlank() && step == 1) {
                // Brief intermediate acknowledgement on first step for responsiveness
                UltronStateBus.setTranscript(decision.speak)
                ttsEngine.speak(decision.speak)
            }

            // Wait for app launch / screen transition to settle before next observation
            val settleDelay = when (actionType) {
                "open_app", "whatsapp_open_chat", "youtube_search", "web_search" -> 1500L
                "wait" -> decision.action.intParam("ms", 1200).toLong().coerceIn(400L, 4000L)
                else -> 950L
            }
            delay(settleDelay)
        }

        val timeoutMsg = "Maximum steps complete ho gaye, ${prefs.userName}. Screen check kar lo."
        UltronStateBus.appendMessage(ChatRole.ULTRON, timeoutMsg)
        ttsEngine.speak(timeoutMsg)
    }

    private fun performAction(action: AgentAction): String {
        val acc = UltronAccessibilityService.instance
        return when (action.type.lowercase()) {
            "open_app" -> systemController.openApp(action.stringParam("app_name")).second
            "call_contact" -> systemController.callContact(action.stringParam("target")).second
            "send_sms" -> systemController.sendSms(
                action.stringParam("target"),
                action.stringParam("message")
            ).second
            "whatsapp_open_chat" -> systemController.openWhatsAppChat(
                action.stringParam("target"),
                action.stringParam("message")
            ).second
            "youtube_search" -> systemController.openYouTubeSearch(action.stringParam("query")).second
            "web_search" -> systemController.openWebSearch(action.stringParam("query")).second
            "set_flashlight" -> systemController.setFlashlight(action.boolParam("enable", true)).second
            "set_volume" -> systemController.controlVolume(
                mode = action.stringParam("mode").ifEmpty { "up" },
                levelPercent = action.intParam("level", 50),
                stream = action.stringParam("stream").ifEmpty { "media" }
            ).second
            "set_brightness" -> systemController.setBrightness(action.intParam("level", 60)).second
            "set_alarm" -> systemController.setAlarm(
                hour = action.intParam("hour", 7),
                minute = action.intParam("minute", 0),
                label = action.stringParam("label")
            ).second
            "set_timer" -> systemController.setTimer(
                seconds = action.intParam("seconds", 60),
                label = action.stringParam("label")
            ).second
            "open_settings_panel" -> systemController.openSettingsPanel(action.stringParam("panel")).second
            "media_control" -> systemController.mediaControl(action.stringParam("command")).second
            "get_device_status" -> systemController.getDeviceStatusSummary()
            "read_notifications" -> {
                if (UltronNotificationListenerService.isRunning()) {
                    UltronNotificationListenerService.buildSummaryForSpeech()
                } else {
                    "Notification Reader permission enable nahi hai."
                }
            }
            "reply_notification" -> {
                val listener = UltronNotificationListenerService.instance
                if (listener != null) {
                    listener.replyToSender(
                        action.stringParam("sender"),
                        action.stringParam("message")
                    ).second
                } else {
                    "Notification Reader service active nahi hai."
                }
            }
            "remember_fact" -> {
                val fact = action.stringParam("fact")
                if (fact.isNotBlank()) {
                    memoryManager.addMemory(fact)
                    "Memory saved: $fact"
                } else {
                    "Empty memory ignored."
                }
            }
            "forget_fact" -> {
                val count = memoryManager.forgetMatching(action.stringParam("query"))
                if (count > 0) "$count memory item delete kar diya." else "Matching memory nahi mili."
            }
            "tap_element" -> {
                val idx = action.intParam("index", -1)
                if (acc == null) "Accessibility Service not enabled"
                else if (acc.clickByIndex(idx)) "Tapped element [$idx]"
                else "Failed to tap element [$idx]"
            }
            "tap_text" -> {
                val query = action.stringParam("text")
                if (acc == null) "Accessibility Service not enabled"
                else if (acc.clickByText(query)) "Tapped \"$query\""
                else "Element \"$query\" not found"
            }
            "tap_xy" -> {
                val x = action.intParam("x", -1)
                val y = action.intParam("y", -1)
                if (acc == null) "Accessibility Service not enabled"
                else if (x >= 0 && y >= 0 && acc.tap(x.toFloat(), y.toFloat())) "Tapped ($x,$y)"
                else "Invalid tap coordinates"
            }
            "type_text" -> {
                val text = action.stringParam("text")
                val idx = action.intParam("index", -1)
                if (acc == null) "Accessibility Service not enabled"
                else if (acc.typeText(text, idx)) "Typed \"$text\""
                else "No editable input field found"
            }
            "scroll" -> {
                val dir = action.stringParam("direction").ifEmpty { "down" }
                if (acc == null) "Accessibility Service not enabled"
                else if (acc.scroll(dir)) "Scrolled $dir"
                else "Scroll failed"
            }
            "swipe" -> {
                val x1 = action.intParam("x1", 500).toFloat()
                val y1 = action.intParam("y1", 1400).toFloat()
                val x2 = action.intParam("x2", 500).toFloat()
                val y2 = action.intParam("y2", 500).toFloat()
                val dur = action.intParam("duration", 360).toLong()
                if (acc == null) "Accessibility Service not enabled"
                else if (acc.swipe(x1, y1, x2, y2, dur)) "Swiped"
                else "Swipe failed"
            }
            "global_action" -> {
                val name = action.stringParam("name")
                if (acc == null) "Accessibility Service not enabled"
                else if (acc.performGlobal(name)) "Executed global action: $name"
                else "Global action $name failed"
            }
            "wait" -> "Waited for screen update"
            else -> "Done"
        }
    }

    private fun formatActionLabel(action: AgentAction): String {
        val summary = action.params.entries.take(2).joinToString(", ") { "${it.key}=${it.value}" }
        return if (summary.isNotEmpty()) "${action.type}($summary)" else action.type
    }
}
