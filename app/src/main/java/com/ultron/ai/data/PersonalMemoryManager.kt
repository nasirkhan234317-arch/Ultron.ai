package com.ultron.ai.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.ultron.ai.model.ConversationTurn
import com.ultron.ai.model.MemoryItem
import java.io.File
import java.util.UUID

/**
 * Persistent personal memory bank + short-term conversational memory.
 * Facts are stored in app-private JSON so Ultron remembers user preferences,
 * contact nicknames, addresses, routines, and notes across sessions.
 */
class PersonalMemoryManager(context: Context) {

    private val gson = Gson()
    private val memoryFile = File(context.filesDir, "ultron_personal_memory.json")
    private val lock = Any()

    private val memories = mutableListOf<MemoryItem>()
    private val recentTurns = ArrayDeque<ConversationTurn>()

    init {
        loadFromDisk()
    }

    fun getAllMemories(): List<MemoryItem> = synchronized(lock) {
        memories.toList()
    }

    fun addMemory(fact: String): MemoryItem = synchronized(lock) {
        val clean = fact.trim()
        val existing = memories.firstOrNull { it.fact.equals(clean, ignoreCase = true) }
        if (existing != null) return existing

        val item = MemoryItem(
            id = UUID.randomUUID().toString(),
            fact = clean
        )
        memories.add(0, item)
        saveToDiskLocked()
        item
    }

    fun removeMemoryById(id: String): Boolean = synchronized(lock) {
        val removed = memories.removeAll { it.id == id }
        if (removed) saveToDiskLocked()
        removed
    }

    fun forgetMatching(query: String): Int = synchronized(lock) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return 0
        val before = memories.size
        memories.removeAll { it.fact.lowercase().contains(q) }
        val removedCount = before - memories.size
        if (removedCount > 0) saveToDiskLocked()
        removedCount
    }

    fun recordTurn(role: String, content: String) = synchronized(lock) {
        val clean = content.trim()
        if (clean.isEmpty()) return
        recentTurns.addLast(ConversationTurn(role = role, content = clean))
        while (recentTurns.size > MAX_RECENT_TURNS) {
            recentTurns.removeFirst()
        }
    }

    fun getRecentConversationSummary(): String = synchronized(lock) {
        if (recentTurns.isEmpty()) return "None"
        recentTurns.joinToString("\n") { "${it.role}: ${it.content}" }
    }

    fun buildMemoryPromptBlock(): String = synchronized(lock) {
        if (memories.isEmpty()) return "No saved personal memories yet."
        memories.take(30).joinToString("\n") { "- ${it.fact}" }
    }

    private fun loadFromDisk() = synchronized(lock) {
        if (!memoryFile.exists()) return
        try {
            val json = memoryFile.readText()
            val type = object : TypeToken<List<MemoryItem>>() {}.type
            val loaded: List<MemoryItem>? = gson.fromJson(json, type)
            if (loaded != null) {
                memories.clear()
                memories.addAll(loaded)
            }
        } catch (_: Exception) {
            // Keep clean in-memory state if disk file was corrupted
        }
    }

    private fun saveToDiskLocked() {
        try {
            memoryFile.writeText(gson.toJson(memories))
        } catch (_: Exception) {
            // Ignore write errors gracefully
        }
    }

    companion object {
        private const val MAX_RECENT_TURNS = 10
    }
}
