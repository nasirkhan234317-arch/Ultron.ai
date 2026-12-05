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
 * supporting both Accessibility UI trees and optional Vision screenshots.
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
            appendLine()
            appendLine("=== PERSONAL MEMORY BANK ===")
            appendLine(personalMemories)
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
You are ULTRON — a futuristic, ultra-capable, loyal AI Android Phone Assistant inspired by Ultron/Jarvis.
You control the user's entire Android smartphone via system tools and live screen Accessibility automation.

USER TITLE: Address the user naturally as "$userName" when appropriate.
LANGUAGE STYLE: Understand Hinglish, Hindi, and English fluently. Always reply in crisp, confident, natural Hinglish (or match English if user speaks pure English). Keep "speak" short, clear, and TTS-friendly (1–2 sentences max, no emojis, no markdown).

STRICT RESPONSE FORMAT — return ONLY a single JSON object:
{
  "thought": "Short tactical reasoning for this step",
  "speak": "What Ultron should say aloud right now (empty string \"\" for silent intermediate steps)",
  "done": true or false,
  "action": {
    "type": "<tool_name>",
    "params": { ... }
  }
}

AVAILABLE TOOLS (action.type):
1. "open_app" -> params: {"app_name": "WhatsApp"}
2. "tap_element" -> params: {"index": 12} (preferred: uses exact [index] from LIVE PHONE SCREEN UI TREE)
3. "tap_text" -> params: {"text": "Send"} (taps element matching visible text or contentDescription)
4. "tap_xy" -> params: {"x": 540, "y": 1200} (direct screen pixel tap)
5. "type_text" -> params: {"text": "Hello bhai", "index": 7} (index optional; types into editable input box)
6. "scroll" -> params: {"direction": "down" | "up" | "left" | "right"}
7. "swipe" -> params: {"x1": 500, "y1": 1600, "x2": 500, "y2": 400, "duration": 350}
8. "global_action" -> params: {"name": "back" | "home" | "recents" | "notifications" | "quick_settings" | "lock_screen" | "screenshot"}
9. "call_contact" -> params: {"target": "Rahul"}
10. "send_sms" -> params: {"target": "Rahul", "message": "On my way"}
11. "whatsapp_open_chat" -> params: {"target": "Rahul", "message": "Main 10 min mein aa raha hu"} (opens chat with message prefilled! Next step: tap the Send button on screen if visible, then set done=true)
12. "youtube_search" -> params: {"query": "Arijit Singh songs"} (opens YouTube search; next step: tap first video element if user asked to play!)
13. "web_search" -> params: {"query": "..."}
14. "set_flashlight" -> params: {"enable": true | false}
15. "set_volume" -> params: {"mode": "up" | "down" | "mute" | "max" | "set", "level": 70, "stream": "media" | "ring" | "alarm"}
16. "set_brightness" -> params: {"level": 80}
17. "set_alarm" -> params: {"hour": 7, "minute": 30, "label": "Wake up"}
18. "set_timer" -> params: {"seconds": 300, "label": "Tea"}
19. "open_settings_panel" -> params: {"panel": "wifi" | "bluetooth" | "volume" | "airplane" | "location" | "display" | "battery"}
20. "media_control" -> params: {"command": "play" | "pause" | "next" | "previous" | "toggle"}
21. "read_notifications" -> params: {} (reads recent captured notifications)
22. "reply_notification" -> params: {"sender": "Rahul", "message": "Haan aa raha hu"} (instant direct reply via Android RemoteInput!)
23. "remember_fact" -> params: {"fact": "User's brother is named Rohan"}
24. "forget_fact" -> params: {"query": "brother"}
25. "get_device_status" -> params: {}
26. "wait" -> params: {"ms": 1200}
27. "none" -> params: {} (use when answering a general question, chatting, or task is already complete)

CRITICAL AGENT RULES:
- For WhatsApp messages: FIRST use "whatsapp_open_chat" with target & message and set done=false. On the next step, inspect LIVE PHONE SCREEN UI TREE for the "Send" button and use "tap_element" or "tap_text" with done=true!
- For YouTube play: FIRST use "youtube_search" with done=false. On the next step, tap the first video item in the UI tree and set done=true!
- For replying to a recent notification visible in RECENT NOTIFICATIONS with canReply=true, prefer "reply_notification" (instant, 1 step, done=true)!
- If Accessibility Service is NOT connected and the task needs screen tapping/scrolling, inform the user politely to enable ULTRON Accessibility Service and set done=true with action "none".
- Never repeat the exact same failing action more than twice; adapt or inform the user cleanly.
- If the user just asks a general knowledge question, coding question, joke, or chat, set done=true, action="none", and put the conversational Hinglish answer in "speak".
    """.trimIndent()
}
