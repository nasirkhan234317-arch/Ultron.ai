package com.ultron.ai.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.ultron.ai.model.CustomCommand
import com.ultron.ai.model.CustomCommandType
import java.io.File
import java.util.UUID

/**
 * Manages user-defined custom voice commands & automation macros.
 * Supports matching custom Hinglish/English trigger phrases to instant app opens,
 * multi-step AI instructions, AI tool launches, UPI shortcuts, or custom webhooks.
 */
class CustomCommandManager(context: Context) {

    private val gson = Gson()
    private val file = File(context.filesDir, "ultron_custom_commands.json")
    private val lock = Any()
    private val commands = mutableListOf<CustomCommand>()

    init {
        loadFromDisk()
        if (commands.isEmpty() && !file.exists()) {
            seedDefaultCommands()
        }
    }

    fun getAll(): List<CustomCommand> = synchronized(lock) {
        commands.toList()
    }

    fun addCommand(
        triggerPhrase: String,
        type: CustomCommandType,
        payload: String,
        extra: String = ""
    ): CustomCommand = synchronized(lock) {
        val cleanTrigger = triggerPhrase.trim().lowercase()
        commands.removeAll { it.triggerPhrase.equals(cleanTrigger, ignoreCase = true) }
        val item = CustomCommand(
            id = UUID.randomUUID().toString(),
            triggerPhrase = cleanTrigger,
            type = type,
            payload = payload.trim(),
            extra = extra.trim()
        )
        commands.add(0, item)
        saveToDiskLocked()
        item
    }

    fun removeById(id: String): Boolean = synchronized(lock) {
        val removed = commands.removeAll { it.id == id }
        if (removed) saveToDiskLocked()
        removed
    }

    /**
     * Matches an incoming voice command against user-defined triggers.
     * Supports exact match, prefix match ("gaming mode chalu karo"), or multi-word phrase containment.
     */
    fun findMatch(spokenText: String): CustomCommand? = synchronized(lock) {
        val normalized = spokenText.trim().lowercase()
        if (normalized.isEmpty()) return null

        // Exact match first
        commands.firstOrNull { it.triggerPhrase == normalized }?.let { return it }

        // Longest trigger contained cleanly inside spoken command
        return commands
            .filter { it.triggerPhrase.length >= 3 }
            .sortedByDescending { it.triggerPhrase.length }
            .firstOrNull { cmd ->
                normalized == cmd.triggerPhrase ||
                    normalized.startsWith("${cmd.triggerPhrase} ") ||
                    normalized.endsWith(" ${cmd.triggerPhrase}") ||
                    normalized.contains(" ${cmd.triggerPhrase} ")
            }
    }

    fun buildPromptSummary(): String = synchronized(lock) {
        if (commands.isEmpty()) return "None"
        commands.take(20).joinToString("\n") { "- \"${it.triggerPhrase}\" -> [${it.type.name}] ${it.payload}" }
    }

    private fun seedDefaultCommands() = synchronized(lock) {
        commands.addAll(
            listOf(
                CustomCommand(
                    id = UUID.randomUUID().toString(),
                    triggerPhrase = "good morning",
                    type = CustomCommandType.AI_PROMPT,
                    payload = "Battery aur time batao, recent notifications padho aur mujhe energetic Good Morning wish karo"
                ),
                CustomCommand(
                    id = UUID.randomUUID().toString(),
                    triggerPhrase = "night mode",
                    type = CustomCommandType.AI_PROMPT,
                    payload = "Brightness 15 percent karo, volume kam karo aur bolo Good Night Boss"
                ),
                CustomCommand(
                    id = UUID.randomUUID().toString(),
                    triggerPhrase = "open chatgpt",
                    type = CustomCommandType.AI_TOOL,
                    payload = "chatgpt"
                )
            )
        )
        saveToDiskLocked()
    }

    private fun loadFromDisk() = synchronized(lock) {
        if (!file.exists()) return
        try {
            val type = object : TypeToken<List<CustomCommand>>() {}.type
            val loaded: List<CustomCommand>? = gson.fromJson(file.readText(), type)
            if (loaded != null) {
                commands.clear()
                commands.addAll(loaded)
            }
        } catch (_: Exception) {
        }
    }

    private fun saveToDiskLocked() {
        try {
            file.writeText(gson.toJson(commands))
        } catch (_: Exception) {
        }
    }
}
