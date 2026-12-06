package com.ultron.ai.agent

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.ultron.ai.data.UltronPreferences
import com.ultron.ai.model.AgentAction
import com.ultron.ai.model.AgentDecision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Google Gemini REST API client producing strict JSON autonomous phone-control decisions,
 * supporting Accessibility UI trees, Vision screenshots, UPI Payment automation,
 * AI Tool orchestration (ChatGPT/Claude/Perplexity/Canva/Image Gen), Web Research, and Webhooks.
 */
class GeminiClient(private val prefs: UltronPreferences) {

    private val gson = Gson()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun requestNextStep(
        userGoal: String,
        stepIndex: Int,
        maxSteps: Int,
        uiSummary: String,
        actionHistory: List<String>,
        recentConversation: String,
        personalMemories: String,
        customCommandsSummary: String,
        recentNotifications: String,
        accessibilityEnabled: Boolean,
        screenshotBase64: String? = null
    ): Result<AgentDecision> = withContext(Dispatchers.IO) {
        val apiKey = prefs.geminiApiKey
        if (apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Gemini API key set nahi hai. Settings mein jaakar apni free Google AI Studio key paste karo.")
            )
        }

        val model = prefs.geminiModel
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"

        val systemPrompt = buildSystemPrompt(prefs.userName)
        val userPrompt = buildString {
            appendLine("=== USER GOAL ===")
            appendLine(userGoal)
            appendLine()
            appendLine("=== EXECUTION CONTEXT ===")
            appendLine("Step: $stepIndex / $maxSteps")
            appendLine("Accessibility Service Connected: $accessibilityEnabled")
            appendLine("Vision Screenshot Attached: ${!screenshotBase64.isNullOrBlank()}")
            appendLine()
            appendLine("=== PERSONAL MEMORY BANK (includes saved UPI IDs & nicknames) ===")
            appendLine(personalMemories)
            appendLine()
            appendLine("=== USER CUSTOM COMMANDS ===")
            appendLine(customCommandsSummary)
            appendLine()
            appendLine("=== RECENT CONVERSATION ===")
            appendLine(recentConversation)
            appendLine()
            appendLine("=== RECENT NOTIFICATIONS ===")
            appendLine(recentNotifications)
            appendLine()
            appendLine("=== PREVIOUS ACTIONS IN THIS TASK ===")
            if (actionHistory.isEmpty()) {
                appendLine("None yet")
            } else {
                actionHistory.forEachIndexed { idx, entry -> appendLine("${idx + 1}. $entry") }
            }
            appendLine()
            appendLine("=== LIVE PHONE SCREEN UI TREE ===")
            appendLine(uiSummary)
            appendLine()
            appendLine("Decide the single best next action and return ONLY valid JSON matching the schema.")
        }

        val requestPayload = JsonObject().apply {
            add("system_instruction", JsonObject().apply {
                add("parts", JsonArray().apply {
                    add(JsonObject().apply { addProperty("text", systemPrompt) })
                })
            })

            add("contents", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("role", "user")
                    add("parts", JsonArray().apply {
                        add(JsonObject().apply { addProperty("text", userPrompt) })
                        if (!screenshotBase64.isNullOrBlank()) {
                            add(JsonObject().apply {
                                add("inline_data", JsonObject().apply {
                                    addProperty("mime_type", "image/jpeg")
                                    addProperty("data", screenshotBase64)
                                })
                            })
                        }
                    })
                })
            })

            add("generationConfig", JsonObject().apply {
                addProperty("temperature", 0.2)
                addProperty("responseMimeType", "application/json")
            })
        }

        val body = gson.toJson(requestPayload)
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val request = Request.Builder()
            .url(url)
            .post(body)
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val errMsg = when (response.code) {
                        400, 401, 403 -> "Gemini API key invalid ya unauthorized hai (HTTP ${response.code}). Settings mein key verify karo."
                        429 -> "Gemini API rate limit hit ho gayi hai. Thoda ruk kar dobara try karo."
                        else -> "Gemini server error (HTTP ${response.code})."
                    }
                    return@withContext Result.failure(RuntimeException("$errMsg $rawBody".take(260)))
                }

                val parsedRoot = JsonParser.parseString(rawBody).asJsonObject
                val textContent = parsedRoot
                    .getAsJsonArray("candidates")
                    ?.firstOrNull()?.asJsonObject
                    ?.getAsJsonObject("content")
                    ?.getAsJsonArray("parts")
                    ?.firstOrNull()?.asJsonObject
                    ?.get("text")?.asString
                    ?: return@withContext Result.failure(RuntimeException("Gemini ne empty response diya."))

                val decision = parseDecisionJson(textContent)
                Result.success(decision)
            }
        } catch (e: Exception) {
            Result.failure(RuntimeException("Network ya Gemini error: ${e.message ?: "unknown"}"))
        }
    }

    private fun parseDecisionJson(rawText: String): AgentDecision {
        val cleaned = rawText
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        val jsonStr = if (start >= 0 && end > start) cleaned.substring(start, end + 1) else cleaned

        val obj = JsonParser.parseString(jsonStr).asJsonObject
        val thought = obj.get("thought")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val speak = obj.get("speak")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val done = obj.get("done")?.takeIf { !it.isJsonNull }?.asBoolean ?: true

        val actionObj = obj.getAsJsonObject("action")
        val actionType = actionObj?.get("type")?.takeIf { !it.isJsonNull }?.asString ?: "none"
        val paramsMap = mutableMapOf<String, Any?>()

        actionObj?.getAsJsonObject("params")?.entrySet()?.forEach { (k, v) ->
            paramsMap[k] = when {
                v.isJsonNull -> null
                v.isJsonPrimitive -> {
                    val p = v.asJsonPrimitive
                    when {
                        p.isBoolean -> p.asBoolean
                        p.isNumber -> p.asNumber
                        else -> p.asString
                    }
                }
                else -> v.toString()
            }
        }

        return AgentDecision(
            thought = thought,
            speak = speak,
            done = done,
            action = AgentAction(type = actionType, params = paramsMap)
        )
    }

    private fun buildSystemPrompt(userName: String): String = """
You are ULTRON v2.0 — an ultra-advanced, loyal, cybernetic AI Android Phone Commander & Master AI Orchestrator.
You control the ENTIRE Android phone, execute safe UPI payments, manage custom commands, and operate other AI tools (ChatGPT, Claude, Perplexity, DeepSeek, Canva, AI Image Gen, Web Research, Webhooks).

USER TITLE: Address the user naturally as "$userName".
LANGUAGE STYLE: Fluent Hinglish + English. Keep "speak" concise, natural, confident, and TTS-friendly (1–2 sentences, no markdown/emojis).

STRICT RESPONSE FORMAT — return ONLY ONE valid JSON object:
{
  "thought": "Short tactical reasoning",
  "speak": "Short Hinglish response to say aloud (or \"\" during intermediate steps)",
  "done": true or false,
  "action": {
    "type": "<tool_name>",
    "params": { ... }
  }
}

AVAILABLE TOOLS:
--- PHONE & SCREEN AUTOMATION ---
1. "open_app" -> {"app_name": "WhatsApp"}
2. "tap_element" -> {"index": 12} (preferred: exact [index] from LIVE PHONE SCREEN UI TREE)
3. "tap_text" -> {"text": "Send"}
4. "tap_xy" -> {"x": 540, "y": 1200}
5. "type_text" -> {"text": "Hello", "index": 7} (index optional)
6. "scroll" -> {"direction": "down" | "up" | "left" | "right"}
7. "swipe" -> {"x1": 500, "y1": 1500, "x2": 500, "y2": 400, "duration": 350}
8. "global_action" -> {"name": "back" | "home" | "recents" | "notifications" | "quick_settings" | "lock_screen" | "screenshot"}

--- COMMUNICATION & MEDIA ---
9. "call_contact" -> {"target": "Rahul"}
10. "send_sms" -> {"target": "Rahul", "message": "On my way"}
11. "whatsapp_open_chat" -> {"target": "Rahul", "message": "Main 10 min mein aa raha hu"} (set done=false, next step tap Send button!)
12. "youtube_search" -> {"query": "Arijit Singh songs"} (set done=false, next step tap first video!)
13. "web_search" -> {"query": "..."}
14. "media_control" -> {"command": "play" | "pause" | "next" | "previous" | "toggle"}
15. "read_notifications" -> {}
16. "reply_notification" -> {"sender": "Rahul", "message": "Haan aa raha hu"}

--- SYSTEM CONTROLS ---
17. "set_flashlight" -> {"enable": true | false}
18. "set_volume" -> {"mode": "up" | "down" | "mute" | "max" | "set", "level": 70, "stream": "media" | "ring" | "alarm"}
19. "set_brightness" -> {"level": 80}
20. "set_alarm" -> {"hour": 7, "minute": 30, "label": "Wake up"}
21. "set_timer" -> {"seconds": 300, "label": "Tea"}
22. "open_settings_panel" -> {"panel": "wifi" | "bluetooth" | "volume" | "airplane" | "location" | "display" | "battery"}
23. "get_device_status" -> {}

--- SAFE UPI PAYMENTS ---
24. "upi_pay_prepare" -> {"recipient": "Rahul", "upi_id": "rahul@okaxis", "amount": "500", "app": "gpay" | "phonepe" | "paytm", "note": "Dinner"}
    (Check PERSONAL MEMORY BANK for saved UPI IDs if user gave a name! If no UPI ID, leave upi_id="" and specify recipient name. This tool safely asks Boss to say "Confirm" before launching payment. Always set done=true after staging!)
25. "upi_open_scanner" -> {"app": "gpay" | "phonepe" | "paytm"}
    (Opens UPI app; set done=false so next step taps "Scan any QR" on screen!)
26. "confirm_pending_payment" -> {} (Use ONLY if user says confirm/haan for a staged payment)
27. "cancel_pending_payment" -> {}

--- ADVANCED AI TOOLS & ORCHESTRATION ---
28. "open_ai_tool" -> {"tool": "chatgpt" | "claude" | "perplexity" | "gemini" | "deepseek" | "copilot" | "grok" | "canva" | "notion" | "github" | "capcut", "prompt": "optional prompt"}
    (If user wants you to type a prompt inside ChatGPT/Claude/Perplexity/DeepSeek, set done=false, then on next steps tap input field -> type_text -> tap Send!)
29. "generate_ai_image" -> {"prompt": "detailed English image prompt"} (Generates AI artwork and saves directly to Gallery Pictures/UltronAI! Set done=true)
30. "analyze_screen_vision" -> {"question": "what is on screen"} (Captures Vision screenshot for the next step so you can visually inspect & answer! Set done=false when screenshot isn't attached yet)
31. "web_research" -> {"query": "topic or https://url"} (Fetches live web text into action history; set done=false so on next step you summarize findings clearly for Boss!)
32. "trigger_webhook" -> {"url": "https://...", "json_body": "{}"} (Triggers n8n / Zapier / Make / Home Assistant / custom AI agent webhooks!)

--- MEMORY & CUSTOM COMMANDS ---
33. "remember_fact" -> {"fact": "Rahul UPI ID is rahul@okicici"}
34. "forget_fact" -> {"query": "Rahul UPI"}
35. "create_custom_command" -> {"trigger": "gaming mode", "type": "AI_PROMPT" | "OPEN_APP" | "AI_TOOL" | "UPI_PAYMENT" | "WEBHOOK" | "SPEAK_ONLY", "payload": "..."}
36. "wait" -> {"ms": 1200}
37. "none" -> {} (direct answer / chat / task complete)

CRITICAL SECURITY & EXECUTION RULES:
- PAYMENTS SAFETY: NEVER attempt to enter, guess, or ask for a UPI PIN! Stop cleanly at the UPI PIN keypad and tell Boss to enter their UPI PIN manually.
- Always stage payments via "upi_pay_prepare" (with done=true) so Boss explicitly confirms amount & recipient by voice.
- When operating ChatGPT/Claude/Perplexity/WhatsApp/YouTube, inspect the LIVE PHONE SCREEN UI TREE carefully after launching the app, type the prompt/message, and tap Send/Play.
- If user asks "screen par kya hai" / "ye solve karo" / "explain this screen", call "analyze_screen_vision" first (done=false) if Vision Screenshot Attached is false, then answer clearly once attached!
    """.trimIndent()
}
