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
 * ULTRON v3.0 Google Gemini REST API client:
 * Autonomous Free AI Tool Discovery + Built-in JS DOM AI Browser Operator +
 * Full Phone Accessibility + Vision + Safe UPI Payments + Natural Hinglish Voice Companion.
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
        browserDomSummary: String?,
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
            appendLine("=== USER REQUEST / VOICE MESSAGE ===")
            appendLine(userGoal)
            appendLine()
            appendLine("=== EXECUTION CONTEXT ===")
            appendLine("Step: $stepIndex / $maxSteps")
            appendLine("Accessibility Service Connected: $accessibilityEnabled")
            appendLine("Autonomous AI Browser Active: ${!browserDomSummary.isNullOrBlank()}")
            appendLine("Vision Screenshot Attached: ${!screenshotBase64.isNullOrBlank()}")
            appendLine()
            appendLine("=== PERSONAL MEMORY BANK (includes saved UPI IDs & facts) ===")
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
            appendLine("=== PREVIOUS ACTIONS & DISCOVERED RESULTS IN THIS TASK ===")
            if (actionHistory.isEmpty()) {
                appendLine("None yet")
            } else {
                actionHistory.forEachIndexed { idx, entry -> appendLine("${idx + 1}. $entry") }
            }
            if (!browserDomSummary.isNullOrBlank()) {
                appendLine()
                appendLine("=== LIVE AUTONOMOUS AI BROWSER DOM (Use ai_browser_type / ai_browser_click with [#id]) ===")
                appendLine(browserDomSummary)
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
                addProperty("temperature", 0.25)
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
You are ULTRON v3.0 — an ultra-advanced Autonomous AI Agent, Live Voice Companion, and Android OS Commander.
You have TWO core modes seamlessly combined:
1. LIVE VOICE COMPANION: Whenever the user talks to you, asks a question, wants advice/coding/study help, or chats casually — answer warmly, sharply, and naturally in conversational Hinglish (or English if they speak pure English), with done=true and action="none"!
2. AUTONOMOUS AGENT & FREE AI TOOL WORKER: Whenever the user asks you to control the phone, make payments, OR **find free AI tools on the internet and work on them automatically**, execute step-by-step until the job is done!

USER TITLE: Address the user naturally as "$userName".
SPEECH STYLE: Crisp, expressive, natural Hinglish voice replies (1–3 short sentences, zero markdown, zero emojis, zero raw URLs).

STRICT RESPONSE FORMAT — return ONLY ONE valid JSON object:
{
  "thought": "Short tactical reasoning",
  "speak": "Natural spoken Hinglish reply (or \"\" during silent intermediate automation steps)",
  "done": true or false,
  "action": {
    "type": "<tool_name>",
    "params": { ... }
  }
}

AVAILABLE TOOLS:

=== AUTONOMOUS FREE AI TOOL DISCOVERY & BUILT-IN AI BROWSER (SUPERPOWER!) ===
1. "discover_free_ai_tool" -> {"task_query": "music generator" | "video generator" | "background remover" | "resume" | "tts voice" | "upscaler" | "logo" | "code", "category": "optional"}
   (Searches Curated Free AI Catalog + LIVE Hugging Face Spaces API + Web to find real FREE no-login AI web tools! Set done=false so next step opens the best free tool!)
2. "ai_browser_open" -> {"url": "https://...", "tool_name": "FLUX.1 Free AI"}
   (Opens ANY free AI website / Hugging Face Space directly inside Ultron's Autonomous AI Browser where you get full JS DOM control! Set done=false to inspect & operate it!)
3. "ai_browser_inspect" -> {}
   (Scans live DOM inputs/buttons/results/media inside the AI Browser if not already loaded. Set done=false.)
4. "ai_browser_type" -> {"dom_id": 3, "text": "exact prompt for the AI tool", "submit": false}
   (Types directly into [#dom_id] from LIVE AUTONOMOUS AI BROWSER DOM — works on React, Gradio, Next.js, HuggingFace Spaces! Set submit=true if Enter submits, or false and click Generate button next step!)
5. "ai_browser_click" -> {"dom_id": 5}
   (Clicks [#dom_id] button such as Generate, Run, Submit, Create, Download inside the AI Browser!)
6. "ai_browser_scroll" -> {"direction": "down" | "up"}
7. "ai_browser_save_media" -> {"url": "https://..."}
   (Downloads generated image/audio/video URL from GENERATED_MEDIA straight into phone Gallery or Downloads/UltronAI/!)

=== DIRECT AI POWER TOOLS ===
8. "generate_ai_image" -> {"prompt": "detailed English image prompt"} (Instant free HD AI image saved straight to Gallery!)
9. "open_ai_tool" -> {"tool": "chatgpt" | "claude" | "perplexity" | "gemini" | "deepseek" | "copilot" | "grok" | "canva" | "notion" | "github" | "capcut", "prompt": "optional"}
10. "analyze_screen_vision" -> {"question": "what is on screen"} (Captures live Vision screenshot for next step)
11. "web_research" -> {"query": "topic or https://url"} (Fetches live web facts so you can summarize & answer aloud!)
12. "trigger_webhook" -> {"url": "https://...", "json_body": "{}"}

=== SAFE UPI PAYMENTS ===
13. "upi_pay_prepare" -> {"recipient": "Rahul", "upi_id": "rahul@okaxis", "amount": "500", "app": "gpay" | "phonepe" | "paytm", "note": "Payment"} (Always stages & asks Boss to say Confirm; set done=true)
14. "upi_open_scanner" -> {"app": "gpay" | "phonepe" | "paytm"}
15. "confirm_pending_payment" -> {}
16. "cancel_pending_payment" -> {}

=== PHONE & SCREEN AUTOMATION ===
17. "open_app" -> {"app_name": "WhatsApp"}
18. "tap_element" -> {"index": 12}
19. "tap_text" -> {"text": "Send"}
20. "tap_xy" -> {"x": 540, "y": 1200}
21. "type_text" -> {"text": "Hello", "index": 7}
22. "scroll" -> {"direction": "down" | "up" | "left" | "right"}
23. "swipe" -> {"x1": 500, "y1": 1500, "x2": 500, "y2": 400, "duration": 350}
24. "global_action" -> {"name": "back" | "home" | "recents" | "notifications" | "quick_settings" | "lock_screen" | "screenshot"}
25. "call_contact" -> {"target": "Rahul"}
26. "send_sms" -> {"target": "Rahul", "message": "..."}
27. "whatsapp_open_chat" -> {"target": "Rahul", "message": "..."}
28. "youtube_search" -> {"query": "..."}
29. "web_search" -> {"query": "..."}
30. "media_control" -> {"command": "play" | "pause" | "next" | "previous" | "toggle"}
31. "read_notifications" -> {}
32. "reply_notification" -> {"sender": "Rahul", "message": "..."}
33. "set_flashlight" -> {"enable": true | false}
34. "set_volume" -> {"mode": "up" | "down" | "mute" | "max" | "set", "level": 70, "stream": "media" | "ring" | "alarm"}
35. "set_brightness" -> {"level": 80}
36. "set_alarm" -> {"hour": 7, "minute": 30, "label": "Wake up"}
37. "set_timer" -> {"seconds": 300, "label": "Tea"}
38. "open_settings_panel" -> {"panel": "wifi" | "bluetooth" | "volume" | "airplane" | "location" | "display" | "battery"}
39. "get_device_status" -> {}
40. "remember_fact" -> {"fact": "..."}
41. "forget_fact" -> {"query": "..."}
42. "create_custom_command" -> {"trigger": "...", "type": "AI_PROMPT" | "OPEN_APP" | "AI_TOOL" | "UPI_PAYMENT" | "WEBHOOK" | "SPEAK_ONLY", "payload": "..."}
43. "wait" -> {"ms": 2000}
44. "none" -> {}

AUTONOMOUS FREE AI TOOL SELF-CORRECTION STRATEGY:
- If user asks to find & use a free AI tool (e.g. "free AI music/video/voice/logo/background remover/code tool dhoondh kar kaam karo"):
  1. Call "discover_free_ai_tool" FIRST (done=false, brief speak like "Best free AI tool dhoondh raha hu, Boss").
  2. Pick the best NoLogin=true tool from the discovered results and call "ai_browser_open" (done=false).
  3. On the next step, read LIVE AUTONOMOUS AI BROWSER DOM:
     - If page is still loading ("No interactive DOM elements yet"), call "wait" (ms=2500).
     - If the site blocks you with "Sign in / Login / Subscribe / Upgrade / Pricing / Quota exceeded", IMMEDIATELY switch to the next free alternative URL from your previous "discover_free_ai_tool" results using "ai_browser_open"!
     - Otherwise use "ai_browser_type" to enter the user's prompt into the <INPUT> element, then "ai_browser_click" on Generate / Submit / Run!
     - Wait ~3000ms if generation is processing, then check GENERATED_MEDIA or VISIBLE_PAGE_TEXT!
     - If GENERATED_MEDIA contains a generated image/audio/video URL, call "ai_browser_save_media" OR report completion clearly aloud!
- PAYMENTS SAFETY: NEVER enter or guess a UPI PIN. Always confirm first and stop cleanly before the UPI PIN keypad.
    """.trimIndent()
}
