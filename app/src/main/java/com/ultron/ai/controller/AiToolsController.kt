package com.ultron.ai.controller

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Master AI Tools Orchestrator:
 *  - Launches and operates major AI apps & web tools (ChatGPT, Claude, Gemini, Perplexity, DeepSeek, Grok, Copilot, Canva, Notion, GitHub)
 *  - Generates AI Images and saves them straight into the phone Gallery (Pictures/UltronAI/)
 *  - Performs live Web Research & page text extraction for Gemini summarization
 *  - Fires custom automation Webhooks / APIs (n8n, Make, Zapier, Home Assistant, custom servers)
 */
class AiToolsController(private val context: Context) {

    private data class AiToolSpec(
        val name: String,
        val packageName: String,
        val webUrl: String
    )

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    fun openAiTool(toolName: String, initialQuery: String = ""): Pair<Boolean, String> {
        val clean = toolName.trim().lowercase()
        val spec = AI_TOOLS.entries.firstOrNull { (key, value) ->
            clean == key || clean.contains(key) || value.name.lowercase().contains(clean)
        }?.value

        if (spec == null) {
            // Treat as direct URL if it looks like a web tool
            if (clean.startsWith("http://") || clean.startsWith("https://") || clean.contains(".")) {
                val url = if (clean.startsWith("http")) toolName.trim() else "https://${toolName.trim()}"
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return true to "AI web tool open kar diya hai: $url"
            }
            return false to "'$toolName' AI tool catalog mein nahi mila."
        }

        // Try native installed app first
        val launchIntent = context.packageManager.getLaunchIntentForPackage(spec.packageName)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            val note = if (initialQuery.isNotBlank()) {
                "${spec.name} app khol diya hai. Ab prompt type kar raha hu."
            } else {
                "${spec.name} app open kar diya hai."
            }
            return true to note
        }

        // Seamless web fallback with query support where possible
        val finalUrl = if (initialQuery.isNotBlank() && spec.name == "Perplexity") {
            "https://www.perplexity.ai/search?q=${URLEncoder.encode(initialQuery, "UTF-8")}"
        } else {
            spec.webUrl
        }
        val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(finalUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(webIntent)
        return true to "${spec.name} app install nahi thi, isliye browser mein ${spec.name} khol diya hai."
    }

    /**
     * Generates an AI image from a text prompt and saves it directly into the Android Gallery
     * under Pictures/UltronAI/ without needing legacy storage permissions on Android 10+.
     */
    suspend fun generateAndSaveAiImage(prompt: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) return@withContext false to "Image banane ke liye description bolo."

        val encoded = URLEncoder.encode(cleanPrompt, "UTF-8")
        val imageUrl = "https://image.pollinations.ai/prompt/$encoded?width=1024&height=1024&nologo=true"

        try {
            val req = Request.Builder()
                .url(imageUrl)
                .header("User-Agent", "UltronAI-Android/2.0")
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext false to "AI Image server busy hai (HTTP ${resp.code}). Thodi der baad try karo."
                }
                val bytes = resp.body?.bytes()
                    ?: return@withContext false to "Image data empty mila."
                if (bytes.size < 2048) {
                    return@withContext false to "Valid AI image generate nahi ho payi."
                }

                val fileName = "ULTRON_${System.currentTimeMillis()}.jpg"
                val savedUri = saveImageToGallery(fileName, bytes)
                if (savedUri != null) {
                    // Open generated image in Gallery preview immediately
                    try {
                        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(savedUri, "image/*")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(viewIntent)
                    } catch (_: Exception) {
                    }
                    true to "AI image generate karke Gallery ke Pictures/UltronAI folder mein save kar di hai, Boss!"
                } else {
                    false to "Image generate hui par Gallery mein save nahi ho payi."
                }
            }
        } catch (e: Exception) {
            false to "AI Image error: ${e.message ?: "network issue"}"
        }
    }

    /**
     * Downloads any media URL generated inside Ultron's Autonomous AI Browser
     * and saves it directly into Pictures/UltronAI/ (for images) or Downloads/UltronAI/.
     */
    suspend fun downloadMediaToPhone(mediaUrl: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val clean = mediaUrl.trim()
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            return@withContext false to "Valid media URL nahi mila."
        }
        try {
            val req = Request.Builder()
                .url(clean)
                .header("User-Agent", "UltronAI-Android/3.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext false to "Media download error (HTTP ${resp.code})."
                }
                val bytes = resp.body?.bytes() ?: return@withContext false to "Empty file mila."
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                val isImage = contentType.contains("image") ||
                    clean.endsWith(".png", true) ||
                    clean.endsWith(".jpg", true) ||
                    clean.endsWith(".jpeg", true) ||
                    clean.endsWith(".webp", true)

                if (isImage) {
                    val fileName = "ULTRON_WEB_${System.currentTimeMillis()}.jpg"
                    val uri = saveImageToGallery(fileName, bytes)
                    if (uri != null) {
                        true to "Generated image Gallery ke Pictures/UltronAI folder mein save kar di hai!"
                    } else {
                        false to "Image save nahi ho payi."
                    }
                } else {
                    val ext = when {
                        contentType.contains("mp4") || clean.contains(".mp4") -> "mp4"
                        contentType.contains("mpeg") || clean.contains(".mp3") -> "mp3"
                        contentType.contains("wav") || clean.contains(".wav") -> "wav"
                        else -> "bin"
                    }
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "UltronAI"
                    )
                    dir.mkdirs()
                    val file = File(dir, "ULTRON_${System.currentTimeMillis()}.$ext")
                    FileOutputStream(file).use { it.write(bytes) }
                    true to "Generated file Downloads/UltronAI/${file.name} mein save kar di hai!"
                }
            }
        } catch (e: Exception) {
            false to "Download error: ${e.message ?: "network issue"}"
        }
    }

    private fun saveImageToGallery(fileName: String, bytes: ByteArray): Uri? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/UltronAI")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return null
                resolver.openOutputStream(uri)?.use { it.write(bytes) }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "UltronAI")
                dir.mkdirs()
                val file = File(dir, fileName)
                FileOutputStream(file).use { it.write(bytes) }
                Uri.fromFile(file)
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Fetches clean readable text from DuckDuckGo Instant Answer / Wikipedia / a direct URL
     * so Ultron's Gemini brain can answer live research questions accurately.
     */
    suspend fun fetchWebResearch(queryOrUrl: String): String = withContext(Dispatchers.IO) {
        val input = queryOrUrl.trim()
        if (input.isEmpty()) return@withContext "Empty search query."

        val targetUrl = if (input.startsWith("http://") || input.startsWith("https://")) {
            input
        } else {
            val encoded = URLEncoder.encode(input, "UTF-8")
            "https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1"
        }

        try {
            val req = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", "UltronAI-Android/2.0")
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext "Web fetch failed (HTTP ${resp.code})."
                val raw = resp.body?.string().orEmpty()
                val clean = raw
                    .replace(Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
                    .replace(Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
                    .replace(Regex("<[^>]+>"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                clean.take(2400).ifBlank { "No summary text returned for '$input'." }
            }
        } catch (e: Exception) {
            "Web research failed: ${e.message ?: "network error"}"
        }
    }

    /**
     * Fires an HTTP GET or POST JSON webhook for n8n, Zapier, Make.com, Home Assistant, or external AI Agents.
     */
    suspend fun triggerWebhook(url: String, jsonBody: String = ""): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val cleanUrl = url.trim()
            if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
                return@withContext false to "Valid webhook URL chahiye (https://...)."
            }
            try {
                val builder = Request.Builder()
                    .url(cleanUrl)
                    .header("User-Agent", "UltronAI-Android/2.0")

                if (jsonBody.isNotBlank()) {
                    val body = jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType())
                    builder.post(body)
                } else {
                    builder.get()
                }

                httpClient.newCall(builder.build()).execute().use { resp ->
                    val text = resp.body?.string().orEmpty().take(180)
                    if (resp.isSuccessful) {
                        true to "Automation webhook trigger ho gaya (HTTP ${resp.code}). ${text.ifBlank { "" }}".trim()
                    } else {
                        false to "Webhook error HTTP ${resp.code}: $text"
                    }
                }
            } catch (e: Exception) {
                false to "Webhook connect nahi ho paya: ${e.message ?: "error"}"
            }
        }

    companion object {
        private val AI_TOOLS = mapOf(
            "chatgpt" to AiToolSpec("ChatGPT", "com.openai.chatgpt", "https://chatgpt.com"),
            "openai" to AiToolSpec("ChatGPT", "com.openai.chatgpt", "https://chatgpt.com"),
            "gpt" to AiToolSpec("ChatGPT", "com.openai.chatgpt", "https://chatgpt.com"),
            "claude" to AiToolSpec("Claude", "com.anthropic.claude", "https://claude.ai"),
            "gemini" to AiToolSpec("Gemini", "com.google.android.apps.bard", "https://gemini.google.com"),
            "perplexity" to AiToolSpec("Perplexity", "ai.perplexity.app.android", "https://www.perplexity.ai"),
            "deepseek" to AiToolSpec("DeepSeek", "com.deepseek.chat", "https://chat.deepseek.com"),
            "copilot" to AiToolSpec("Copilot", "com.microsoft.copilot", "https://copilot.microsoft.com"),
            "grok" to AiToolSpec("Grok", "ai.x.grok", "https://grok.com"),
            "canva" to AiToolSpec("Canva", "com.canva.editor", "https://www.canva.com"),
            "notion" to AiToolSpec("Notion", "notion.id", "https://www.notion.so"),
            "github" to AiToolSpec("GitHub", "com.github.android", "https://github.com"),
            "capcut" to AiToolSpec("CapCut", "com.lemon.lvoverseas", "https://www.capcut.com")
        )
    }
}
