package com.ultron.ai.agent

import android.content.Context
import com.ultron.ai.controller.AiToolsController
import com.ultron.ai.controller.FreeAiToolDiscovery
import com.ultron.ai.controller.PaymentController
import com.ultron.ai.controller.SystemController
import com.ultron.ai.controller.UltronWebBridge
import com.ultron.ai.data.CustomCommandManager
import com.ultron.ai.data.PersonalMemoryManager
import com.ultron.ai.data.UltronPreferences
import com.ultron.ai.data.UltronStateBus
import com.ultron.ai.model.AgentAction
import com.ultron.ai.model.ChatRole
import com.ultron.ai.model.CustomCommand
import com.ultron.ai.model.CustomCommandType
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
 * ULTRON v3.0 Multi-Step Autonomous Agent & Live Voice Companion Engine.
 * Orchestrates:
 *  - Autonomous Free AI Tool Discovery (Curated + Live Hugging Face Spaces + Web)
 *  - Built-in Autonomous AI Browser with Surgical JS DOM Typing/Clicking/Media Saving
 *  - Safe Voice-Confirmed UPI Payments (GPay, PhonePe, Paytm, BHIM)
 *  - User Custom Voice Commands & Macros
 *  - Instant Offline Fast Commands
 *  - Full Android Accessibility + Vision Screen Control & Natural Hinglish Voice Chat
 */
class UltronAgentEngine(
    context: Context,
    private val prefs: UltronPreferences,
    private val memoryManager: PersonalMemoryManager,
    private val customCommandManager: CustomCommandManager,
    private val ttsEngine: UltronTtsEngine
) {

    private val appContext = context.applicationContext
    private val systemController = SystemController(appContext)
    private val paymentController = PaymentController(appContext, systemController)
    private val aiToolsController = AiToolsController(appContext)
    private val freeAiToolDiscovery = FreeAiToolDiscovery()
    private val fastRouter = FastCommandRouter(systemController, memoryManager)
    private val geminiClient = GeminiClient(prefs)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var activeJob: Job? = null

    fun isRunning(): Boolean = activeJob?.isActive == true

    fun abort(announce: Boolean = true) {
        activeJob?.cancel()
        activeJob = null
        UltronStateBus.setTaskActive(false)
        UltronWebBridge.updateBanner("Autopilot stopped")
        UltronStateBus.setState(UltronState.IDLE, "Task aborted, ${prefs.userName}.")
        if (announce) {
            UltronStateBus.appendMessage(ChatRole.SYSTEM, "Task aborted by user.")
            ttsEngine.speak("Task rok diya hai, ${prefs.userName}.")
        }
    }

    fun executeCommand(rawCommand: String) {
        val command = rawCommand.trim()
        if (command.isEmpty()) return

        if (command == "__ULTRON_SLEEP__") {
            activeJob?.cancel()
            UltronStateBus.setTaskActive(false)
            val sleepMsg = "Theek hai ${prefs.userName}, standby mode mein ja raha hu. Jab zarurat ho bolna Hey Ultron."
            UltronStateBus.appendMessage(ChatRole.ULTRON, sleepMsg)
            ttsEngine.speak(sleepMsg)
            return
        }

        activeJob?.cancel()

        UltronStateBus.appendMessage(ChatRole.USER, command)
        memoryManager.recordTurn("User", command)

        activeJob = scope.launch {
            UltronStateBus.setTaskActive(true)
            try {
                // Phase 0: Check Pending Payment Voice Confirmation Gate
                if (paymentController.hasActivePendingPayment()) {
                    val lower = command.lowercase()
                    if (lower in CONFIRM_WORDS || lower.contains("confirm") || lower.contains("pay karo")) {
                        val pending = paymentController.pendingPayment
                        val (ok, msg) = paymentController.executeConfirmedPayment()
                        finishWithReply(msg)
                        if (ok && pending != null && !pending.upiId.contains("@") && prefs.hasApiKey()) {
                            delay(1600L)
                            runGeminiAgentLoop(
                                "UPI app open hai. ${pending.recipient} ko dhundho aur ${pending.amount} rupees amount enter karo, lekin UPI PIN screen par aate hi turant ruk jao (done=true) aur Boss ko PIN dalne bolo."
                            )
                        }
                        return@launch
                    } else if (lower in CANCEL_WORDS || lower.contains("cancel") || lower.contains("mat bhejo")) {
                        finishWithReply(paymentController.cancelPendingPayment())
                        return@launch
                    }
                }

                // Phase 1: User Custom Voice Commands
                val customMatch = customCommandManager.findMatch(command)
                if (customMatch != null) {
                    UltronStateBus.appendMessage(
                        ChatRole.SYSTEM,
                        "⚡ Custom Command matched: \"${customMatch.triggerPhrase}\""
                    )
                    handleCustomCommand(customMatch)
                    return@launch
                }

                // Phase 2: Instant Offline Fast Path (<50ms)
                val fastResult = fastRouter.tryHandleFast(command)
                if (fastResult != null) {
                    finishWithReply(fastResult)
                    return@launch
                }

                // Phase 3: Quick offline QR scanner shortcut
                val lowerCmd = command.lowercase()
                if (lowerCmd.contains("qr") && (lowerCmd.contains("scan") || lowerCmd.contains("pay") || lowerCmd.contains("kholo"))) {
                    val app = when {
                        lowerCmd.contains("phonepe") -> "phonepe"
                        lowerCmd.contains("paytm") -> "paytm"
                        else -> "gpay"
                    }
                    val (_, msg) = paymentController.openQrScanner(app)
                    if (!prefs.hasApiKey()) {
                        finishWithReply(msg)
                        return@launch
                    }
                }

                // Phase 4: Check Gemini API Key
                if (!prefs.hasApiKey()) {
                    val msg = "Offline mode mein basic phone controls aur Custom Commands chalte hain. Free AI tools khud dhoondhne, unpar kaam karne aur meri voice chat ke liye Settings mein apni free Gemini API key daal do, ${prefs.userName}."
                    UltronStateBus.setState(UltronState.ERROR, "Gemini API key required")
                    UltronStateBus.appendMessage(ChatRole.ULTRON, msg)
                    ttsEngine.speak(msg)
                    return@launch
                }

                // Phase 5: Multi-Step Autonomous Gemini + AI Browser + Accessibility Loop
                val forceVisionImmediately = lowerCmd.contains("screen dekho") ||
                    lowerCmd.contains("screen par kya") ||
                    lowerCmd.contains("what is on my screen") ||
                    lowerCmd.contains("scan screen")
                runGeminiAgentLoop(command, initialForceVision = forceVisionImmediately)
            } catch (_: CancellationException) {
                // Intentionally cancelled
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

    private suspend fun handleCustomCommand(cmd: CustomCommand) {
        when (cmd.type) {
            CustomCommandType.SPEAK_ONLY -> finishWithReply(cmd.payload)
            CustomCommandType.OPEN_APP -> finishWithReply(systemController.openApp(cmd.payload).second)
            CustomCommandType.AI_TOOL -> {
                val (_, msg) = aiToolsController.openAiTool(cmd.payload, cmd.extra)
                if (cmd.extra.isNotBlank() && prefs.hasApiKey()) {
                    delay(1400L)
                    runGeminiAgentLoop("${cmd.payload} khula hai, input box mein ye prompt type karke send karo: ${cmd.extra}")
                } else {
                    finishWithReply(msg)
                }
            }
            CustomCommandType.UPI_PAYMENT -> {
                val parts = cmd.payload.split("|").map { it.trim() }
                if (parts.size >= 3) {
                    val staged = paymentController.stagePayment(
                        recipient = parts[0],
                        upiId = parts[1],
                        amount = parts[2],
                        app = parts.getOrElse(3) { "gpay" },
                        note = "Ultron Custom Payment"
                    )
                    finishWithReply(
                        "${staged.recipient} ko ${staged.amount} rupaye ${staged.app} se bhejne ke liye ready hu, ${prefs.userName}. Aage badhne ke liye 'Confirm' ya 'Cancel' bolo."
                    )
                } else if (prefs.hasApiKey()) {
                    runGeminiAgentLoop(cmd.payload)
                } else {
                    finishWithReply("UPI custom command format 'Name|upi@id|Amount|gpay' use karo ya Gemini API key add karo.")
                }
            }
            CustomCommandType.WEBHOOK -> {
                UltronStateBus.setState(UltronState.EXECUTING, "Triggering webhook...")
                val (_, msg) = aiToolsController.triggerWebhook(cmd.payload, cmd.extra)
                finishWithReply(msg)
            }
            CustomCommandType.AI_PROMPT -> {
                val fast = fastRouter.tryHandleFast(cmd.payload)
                if (fast != null) {
                    finishWithReply(fast)
                } else if (prefs.hasApiKey()) {
                    runGeminiAgentLoop(cmd.payload)
                } else {
                    finishWithReply("Is AI custom macro ke liye Settings mein Gemini API key daal do, ${prefs.userName}.")
                }
            }
        }
    }

    private fun finishWithReply(reply: String) {
        UltronStateBus.setState(UltronState.SPEAKING, reply)
        UltronWebBridge.updateBanner("Done: ${reply.take(65)}")
        UltronStateBus.appendMessage(ChatRole.ULTRON, reply)
        memoryManager.recordTurn("Ultron", reply)
        ttsEngine.speak(reply)
    }

    private suspend fun runGeminiAgentLoop(userGoal: String, initialForceVision: Boolean = false) {
        val maxSteps = prefs.maxAgentSteps
        val actionHistory = mutableListOf<String>()
        var forceVisionNextStep = initialForceVision

        for (step in 1..maxSteps) {
            UltronStateBus.setState(UltronState.THINKING, "Thinking (Step $step/$maxSteps)...")
            UltronWebBridge.updateBanner("AI Thinking (Step $step/$maxSteps)...")

            // Capture live DOM automatically whenever Ultron's built-in AI Browser is on screen!
            val browserDom = if (UltronWebBridge.isBrowserActive()) {
                UltronWebBridge.inspectDom()
            } else {
                null
            }

            val acc = UltronAccessibilityService.instance
            val snapshot = acc?.captureUiSnapshot()
            val uiSummary = snapshot?.toPromptSummary()
                ?: "Accessibility Service is NOT enabled. Screen elements unavailable."

            val shouldAttachVision = acc != null && browserDom.isNullOrBlank() && (
                forceVisionNextStep ||
                    (prefs.visionFallbackEnabled && (snapshot?.elements?.size ?: 0) < 6 && step > 1)
                )
            val screenshotBase64 = if (shouldAttachVision) {
                forceVisionNextStep = false
                acc?.captureScreenshotBase64()
            } else {
                null
            }

            val decisionResult = geminiClient.requestNextStep(
                userGoal = userGoal,
                stepIndex = step,
                maxSteps = maxSteps,
                uiSummary = uiSummary,
                browserDomSummary = browserDom,
                actionHistory = actionHistory,
                recentConversation = memoryManager.getRecentConversationSummary(),
                personalMemories = memoryManager.buildMemoryPromptBlock(),
                customCommandsSummary = customCommandManager.buildPromptSummary(),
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

            val actionType = decision.action.type.lowercase()
            var actionOutcome = "No action needed"

            if (actionType == "analyze_screen_vision") {
                forceVisionNextStep = true
                UltronStateBus.appendMessage(ChatRole.SYSTEM, "👁️ Step $step • Capturing Screen Vision...")
                actionHistory.add("analyze_screen_vision -> screenshot requested for next step")
                delay(400L)
                continue
            }

            if (actionType != "none" && actionType.isNotEmpty()) {
                val label = formatActionLabel(decision.action)
                UltronStateBus.setState(UltronState.EXECUTING, "Step $step: $label")
                UltronWebBridge.updateBanner("Step $step: $label")
                UltronStateBus.appendMessage(ChatRole.SYSTEM, "⚡ Step $step • $label")
                actionOutcome = performAction(decision.action)
                actionHistory.add("${decision.action.type}(${decision.action.params}) -> ${actionOutcome.take(1800)}")
            }

            if (decision.done) {
                val finalSpeech = decision.speak.ifBlank { actionOutcome }
                finishWithReply(finalSpeech)
                return
            } else if (decision.speak.isNotBlank() && step <= 2) {
                UltronStateBus.setTranscript(decision.speak)
                ttsEngine.speak(decision.speak)
            }

            val settleDelay = when (actionType) {
                "discover_free_ai_tool", "web_research", "ai_browser_inspect" -> 250L
                "ai_browser_open" -> 3400L
                "ai_browser_click" -> 2400L
                "ai_browser_type" -> 900L
                "open_app", "whatsapp_open_chat", "youtube_search", "web_search", "open_ai_tool", "upi_open_scanner" -> 1600L
                "wait" -> decision.action.intParam("ms", 2000).toLong().coerceIn(500L, 6000L)
                else -> 950L
            }
            delay(settleDelay)
        }

        val timeoutMsg = "Maximum steps complete ho gaye, ${prefs.userName}. Screen par result check kar lo."
        UltronStateBus.appendMessage(ChatRole.ULTRON, timeoutMsg)
        ttsEngine.speak(timeoutMsg)
    }

    private suspend fun performAction(action: AgentAction): String {
        val acc = UltronAccessibilityService.instance
        return when (action.type.lowercase()) {
            // --- v3.0 Autonomous Free AI Tool Discovery & Built-in AI Browser ---
            "discover_free_ai_tool" -> {
                UltronStateBus.setState(UltronState.EXECUTING, "Searching best free AI tools online...")
                freeAiToolDiscovery.discoverFreeTools(
                    taskQuery = action.stringParam("task_query"),
                    categoryHint = action.stringParam("category")
                )
            }
            "ai_browser_open" -> UltronWebBridge.openUrl(
                context = appContext,
                url = action.stringParam("url"),
                toolTitle = action.stringParam("tool_name").ifBlank { "ULTRON AI TOOL" }
            )
            "ai_browser_inspect" -> UltronWebBridge.inspectDom()
            "ai_browser_type" -> UltronWebBridge.typeIntoElement(
                domId = action.intParam("dom_id", 1),
                text = action.stringParam("text"),
                submit = action.boolParam("submit", false)
            )
            "ai_browser_click" -> UltronWebBridge.clickElement(action.intParam("dom_id", 1))
            "ai_browser_scroll" -> UltronWebBridge.scrollPage(action.stringParam("direction").ifEmpty { "down" })
            "ai_browser_save_media" -> aiToolsController.downloadMediaToPhone(action.stringParam("url")).second

            // --- Phone, Apps & Direct Controls ---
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

            // --- Safe UPI Payment Tools ---
            "upi_pay_prepare" -> {
                val staged = paymentController.stagePayment(
                    recipient = action.stringParam("recipient"),
                    upiId = action.stringParam("upi_id"),
                    amount = action.stringParam("amount"),
                    app = action.stringParam("app").ifEmpty { "gpay" },
                    note = action.stringParam("note")
                )
                if (!prefs.paymentConfirmRequired) {
                    paymentController.executeConfirmedPayment().second
                } else {
                    "${staged.recipient} ko ${staged.amount} rupaye ${staged.app} se bhejne ke liye ready hu, ${prefs.userName}. Security ke liye 'Confirm' ya 'Cancel' bolo."
                }
            }
            "confirm_pending_payment" -> paymentController.executeConfirmedPayment().second
            "cancel_pending_payment" -> paymentController.cancelPendingPayment()
            "upi_open_scanner" -> paymentController.openQrScanner(
                action.stringParam("app").ifEmpty { "gpay" }
            ).second

            // --- Direct AI Tools ---
            "open_ai_tool" -> aiToolsController.openAiTool(
                toolName = action.stringParam("tool"),
                initialQuery = action.stringParam("prompt")
            ).second
            "generate_ai_image" -> {
                UltronStateBus.setState(UltronState.EXECUTING, "Generating AI Artwork...")
                aiToolsController.generateAndSaveAiImage(action.stringParam("prompt")).second
            }
            "web_research" -> {
                UltronStateBus.setState(UltronState.EXECUTING, "Researching live web...")
                aiToolsController.fetchWebResearch(action.stringParam("query"))
            }
            "trigger_webhook" -> aiToolsController.triggerWebhook(
                url = action.stringParam("url"),
                jsonBody = action.stringParam("json_body")
            ).second

            // --- Memory & Voice-Created Custom Commands ---
            "remember_fact" -> {
                val fact = action.stringParam("fact")
                if (fact.isNotBlank()) {
                    memoryManager.addMemory(fact)
                    "Memory saved: $fact"
                } else "Empty memory ignored."
            }
            "forget_fact" -> {
                val count = memoryManager.forgetMatching(action.stringParam("query"))
                if (count > 0) "$count memory item delete kar diya." else "Matching memory nahi mili."
            }
            "create_custom_command" -> {
                val trigger = action.stringParam("trigger")
                val payload = action.stringParam("payload")
                val typeStr = action.stringParam("type").uppercase()
                val cmdType = CustomCommandType.values().firstOrNull { it.name == typeStr }
                    ?: CustomCommandType.AI_PROMPT
                if (trigger.isNotBlank() && payload.isNotBlank()) {
                    customCommandManager.addCommand(trigger, cmdType, payload)
                    "Custom voice command '$trigger' save kar diya hai, ${prefs.userName}!"
                } else {
                    "Trigger aur action dono chahiye custom command banane ke liye."
                }
            }

            // --- Accessibility Screen Automation ---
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
            "wait" -> "Waited for page / AI tool processing"
            else -> "Done"
        }
    }

    private fun formatActionLabel(action: AgentAction): String {
        val summary = action.params.entries.take(2).joinToString(", ") { "${it.key}=${it.value}" }
        return if (summary.isNotEmpty()) "${action.type}($summary)" else action.type
    }

    companion object {
        private val CONFIRM_WORDS = setOf(
            "confirm", "yes", "haan", "ha", "han", "ok", "okay", "proceed", "bhej do", "kar do", "yes confirm"
        )
        private val CANCEL_WORDS = setOf(
            "cancel", "no", "nahi", "na", "stop", "ruk jao", "mat karo", "mat bhejo"
        )
    }
}
