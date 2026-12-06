package com.ultron.ai.model

enum class UltronState {
    IDLE,
    WAKE_LISTENING,
    LISTENING,
    THINKING,
    EXECUTING,
    SPEAKING,
    ERROR
}

enum class ChatRole {
    USER,
    ULTRON,
    SYSTEM
}

enum class AvatarStyle(val displayName: String) {
    CYBER_HEAD("Ultron Cyber Avatar"),
    ARC_REACTOR("Arc Reactor Core"),
    HOLOGRAM_VISOR("Tactical Visor HUD")
}

enum class AvatarTheme(val displayName: String, val primaryHex: String, val accentHex: String) {
    CRIMSON("Ultron Crimson", "#FF1E38", "#FF5C77"),
    CYAN("Jarvis Cyber Cyan", "#00E5FF", "#64FFDA"),
    VIOLET("Quantum Violet", "#B388FF", "#FF4081"),
    EMERALD("Matrix Emerald", "#00E676", "#18FFFF")
}

enum class CustomCommandType(val label: String) {
    AI_PROMPT("Smart AI Multi-Step Command"),
    OPEN_APP("Open App Instantly"),
    AI_TOOL("Run External AI Tool (ChatGPT/Perplexity/etc.)"),
    UPI_PAYMENT("UPI Payment Shortcut"),
    WEBHOOK("Call Automation Webhook / API"),
    SPEAK_ONLY("Custom Voice Reply")
}

data class CustomCommand(
    val id: String,
    val triggerPhrase: String,
    val type: CustomCommandType = CustomCommandType.AI_PROMPT,
    val payload: String,
    val extra: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

data class VoiceVerifyResult(
    val matched: Boolean,
    val speakerScore: Int,
    val pitchScore: Int,
    val phraseScore: Int,
    val combinedScore: Int,
    val reason: String = ""
)

data class PendingPayment(
    val recipient: String,
    val upiId: String,
    val amount: String,
    val app: String,
    val note: String,
    val createdAt: Long = System.currentTimeMillis()
)

data class ChatMessage(
    val id: Long = System.nanoTime(),
    val role: ChatRole,
    val text: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class UiElement(
    val index: Int,
    val text: String,
    val contentDesc: String,
    val viewId: String,
    val className: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val centerX: Int,
    val centerY: Int,
    val bounds: String
) {
    fun toCompactLine(): String {
        val label = buildString {
            if (text.isNotBlank()) append("\"$text\"")
            if (contentDesc.isNotBlank() && contentDesc != text) {
                if (isNotEmpty()) append(" ")
                append("desc=\"$contentDesc\"")
            }
            if (isEmpty() && viewId.isNotBlank()) append("id=$viewId")
        }.ifBlank { className.substringAfterLast('.') }

        val flags = buildList {
            if (clickable) add("click")
            if (editable) add("edit")
            if (scrollable) add("scroll")
        }.joinToString(",")

        return "[$index] $label ($flags) @($centerX,$centerY)"
    }
}

data class UiSnapshot(
    val packageName: String,
    val elements: List<UiElement>,
    val screenWidth: Int,
    val screenHeight: Int
) {
    fun toPromptSummary(maxItems: Int = 70): String {
        val header = "Active App: $packageName | Screen: ${screenWidth}x${screenHeight} | Elements: ${elements.size}"
        if (elements.isEmpty()) return "$header\n(No accessible UI nodes detected)"
        val body = elements.take(maxItems).joinToString("\n") { it.toCompactLine() }
        return "$header\n$body"
    }
}

data class CapturedNotification(
    val key: String,
    val packageName: String,
    val appName: String,
    val sender: String,
    val text: String,
    val timestamp: Long,
    val canReply: Boolean
)

data class MemoryItem(
    val id: String,
    val fact: String,
    val createdAt: Long = System.currentTimeMillis()
)

data class ConversationTurn(
    val role: String,
    val content: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class AgentAction(
    val type: String = "none",
    val params: Map<String, Any?> = emptyMap()
) {
    fun stringParam(key: String): String = params[key]?.toString()?.trim().orEmpty()

    fun intParam(key: String, default: Int = -1): Int {
        val value = params[key] ?: return default
        return when (value) {
            is Number -> value.toInt()
            is String -> value.trim().toDoubleOrNull()?.toInt() ?: default
            else -> default
        }
    }

    fun boolParam(key: String, default: Boolean = false): Boolean {
        val value = params[key] ?: return default
        return when (value) {
            is Boolean -> value
            is String -> value.equals("true", ignoreCase = true) || value.equals("on", ignoreCase = true)
            else -> default
        }
    }
}

data class AgentDecision(
    val thought: String = "",
    val speak: String = "",
    val done: Boolean = true,
    val action: AgentAction = AgentAction()
)
