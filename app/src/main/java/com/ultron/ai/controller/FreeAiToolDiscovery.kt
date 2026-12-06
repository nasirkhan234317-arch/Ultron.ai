package com.ultron.ai.controller

import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class DiscoveredAiTool(
    val name: String,
    val url: String,
    val category: String,
    val noLoginLikely: Boolean,
    val description: String
)

/**
 * Autonomous Free AI Tool Discovery Engine:
 * Combines:
 *  1. Curated database of top free / free-tier AI web tools across 14+ categories
 *  2. LIVE Hugging Face Spaces API discovery (finds real, free, no-login Gradio AI apps for any task!)
 *  3. LIVE DuckDuckGo search fallback for newly trending free web tools
 */
class FreeAiToolDiscovery {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    suspend fun discoverFreeTools(taskQuery: String, categoryHint: String = ""): String =
        withContext(Dispatchers.IO) {
            val query = taskQuery.trim()
            val combined = "$query $categoryHint".lowercase()
            val results = mutableListOf<DiscoveredAiTool>()

            // 1. Match from curated high-reliability FREE AI tools catalog
            val curatedMatches = CURATED_FREE_TOOLS.filter { tool ->
                val haystack = "${tool.name} ${tool.category} ${tool.description}".lowercase()
                combined.split(Regex("\\s+")).any { word ->
                    word.length >= 3 && haystack.contains(word)
                }
            }
            results.addAll(curatedMatches.take(5))

            // 2. LIVE Hugging Face Spaces API Search (Real free runnable Gradio AI apps!)
            val hfSpaces = searchHuggingFaceSpaces(query.ifBlank { categoryHint })
            results.addAll(hfSpaces)

            // 3. LIVE DuckDuckGo Web Search for additional free AI websites
            val webHits = searchDuckDuckGoFreeTools(query)

            buildString {
                appendLine("=== DISCOVERED FREE AI TOOLS FOR: \"$query\" ===")
                if (results.isEmpty()) {
                    appendLine("Top general free AI workspaces:")
                    CURATED_FREE_TOOLS.take(4).forEachIndexed { i, t ->
                        appendLine("${i + 1}. ${t.name} | URL: ${t.url} | Free/NoLogin=${t.noLoginLikely} | ${t.description}")
                    }
                } else {
                    results.distinctBy { it.url }.take(9).forEachIndexed { i, t ->
                        appendLine("${i + 1}. ${t.name} | URL: ${t.url} | Category: ${t.category} | NoLogin=${t.noLoginLikely} | ${t.description}")
                    }
                }
                if (webHits.isNotBlank()) {
                    appendLine()
                    appendLine("=== LIVE WEB DISCOVERY SNIPPETS ===")
                    appendLine(webHits)
                }
                appendLine()
                appendLine("TIP: Open the best NoLogin=true tool using 'ai_browser_open', inspect its DOM, type the user's prompt, click Generate/Submit, and if a tool asks for login or fails, immediately open the next alternative tool!")
            }
        }

    private fun searchHuggingFaceSpaces(query: String): List<DiscoveredAiTool> {
        val clean = query
            .replace(Regex("\\b(free|best|ai|tool|website|online|make|create|banao|dhoondho|karo)\\b", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifBlank { query }
        if (clean.isBlank()) return emptyList()

        val encoded = URLEncoder.encode(clean, "UTF-8")
        val url = "https://huggingface.co/api/spaces?search=$encoded&sort=likes&direction=-1&limit=6"

        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "UltronAI-Android/3.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val body = resp.body?.string().orEmpty()
                val arr = JsonParser.parseString(body).asJsonArray
                val list = mutableListOf<DiscoveredAiTool>()
                for (elem in arr) {
                    val obj = elem.asJsonObject
                    val id = obj.get("id")?.asString ?: continue
                    val sdk = obj.get("sdk")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    val likes = obj.get("likes")?.takeIf { !it.isJsonNull }?.asInt ?: 0
                    val runtimeStage = obj.getAsJsonObject("runtime")
                        ?.get("stage")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    // Skip explicitly paused/broken spaces
                    if (runtimeStage.equals("PAUSED", true) || runtimeStage.equals("RUNTIME_ERROR", true)) {
                        continue
                    }
                    // Direct .hf.space URL loads clean full-screen Gradio UI without HuggingFace wrapper chrome!
                    val subdomain = id.lowercase().replace("/", "-").replace("_", "-")
                    val directUrl = "https://$subdomain.hf.space"
                    list.add(
                        DiscoveredAiTool(
                            name = "HF Space: $id ($likes likes)",
                            url = directUrl,
                            category = "HuggingFace Live Free App ($sdk)",
                            noLoginLikely = true,
                            description = "Live free runnable AI web app discovered on Hugging Face Spaces (fallback page: https://huggingface.co/spaces/$id)"
                        )
                    )
                }
                list.take(4)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun searchDuckDuckGoFreeTools(query: String): String {
        val encoded = URLEncoder.encode("best free online AI tool $query no signup", "UTF-8")
        val url = "https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1"
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "UltronAI-Android/3.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return ""
                val json = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                val abstractText = json.get("AbstractText")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                val abstractUrl = json.get("AbstractURL")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                val related = json.getAsJsonArray("RelatedTopics")
                    ?.take(4)
                    ?.mapNotNull { el ->
                        val o = el.asJsonObject
                        val txt = o.get("Text")?.takeIf { !it.isJsonNull }?.asString
                        val firstUrl = o.get("FirstURL")?.takeIf { !it.isJsonNull }?.asString
                        if (!txt.isNullOrBlank()) "- $txt (${firstUrl.orEmpty()})" else null
                    }?.joinToString("\n").orEmpty()
                listOfNotNull(
                    if (abstractText.isNotBlank()) "$abstractText ($abstractUrl)" else null,
                    related.ifBlank { null }
                ).joinToString("\n").take(900)
            }
        } catch (_: Exception) {
            ""
        }
    }

    companion object {
        private val CURATED_FREE_TOOLS = listOf(
            // Image Generation & Art
            DiscoveredAiTool(
                "Perchance Free AI Image Generator",
                "https://perchance.org/ai-text-to-image-generator",
                "image art logo wallpaper photo generator",
                true,
                "100% free unlimited no-login AI image generator right in browser"
            ),
            DiscoveredAiTool(
                "FLUX.1 Schnell Free Space",
                "https://black-forest-labs-flux-1-schnell.hf.space",
                "image art photo realistic logo poster generator",
                true,
                "High quality FLUX.1 AI image generator (free HuggingFace Gradio app)"
            ),
            DiscoveredAiTool(
                "Craiyon Free AI Art",
                "https://www.craiyon.com/",
                "image drawing art illustration generator",
                true,
                "Free no-login AI image generator"
            ),
            // Background Remover & Photo Editing
            DiscoveredAiTool(
                "RMBG-1.4 Free Background Remover",
                "https://briaai-bria-rmbg-1-4.hf.space",
                "background remove remover cutout png photo edit",
                true,
                "Free no-login HD AI background remover"
            ),
            DiscoveredAiTool(
                "Remove.bg",
                "https://www.remove.bg/",
                "background remove remover photo cutout",
                true,
                "Instant one-click free photo background remover"
            ),
            DiscoveredAiTool(
                "Upscale.media Free AI Upscaler",
                "https://www.upscale.media/",
                "upscale enhance hd photo quality blur fix",
                true,
                "Free AI image resolution enhancer and upscaler"
            ),
            // AI Chat, Search & Research
            DiscoveredAiTool(
                "Duck.ai Private Free AI Chat",
                "https://duck.ai/",
                "chat llm assistant writing coding question research",
                true,
                "Free no-login access to GPT-4o-mini, Claude Haiku, Llama, Mistral"
            ),
            DiscoveredAiTool(
                "Perplexity AI Search",
                "https://www.perplexity.ai/",
                "search research news answer fact citation",
                true,
                "Real-time AI answer engine with web citations"
            ),
            DiscoveredAiTool(
                "ChatGPT Web",
                "https://chatgpt.com/",
                "chat coding writing brainstorm assistant",
                true,
                "OpenAI ChatGPT free web chat (works without signup for quick queries)"
            ),
            DiscoveredAiTool(
                "HuggingChat Free Open AI",
                "https://huggingface.co/chat/",
                "chat coding llama qwen deepseek assistant",
                true,
                "Free open-source frontier AI models chat"
            ),
            // Coding & Websites
            DiscoveredAiTool(
                "Blackbox AI Code Generator",
                "https://www.blackbox.ai/",
                "code coding python html website app developer programming",
                true,
                "Free no-login AI code and website generator"
            ),
            DiscoveredAiTool(
                "CodePen / HTML Live Sandbox",
                "https://codepen.io/pen/",
                "code website html css js preview",
                true,
                "Instant free web code playground"
            ),
            // Voice, Audio & Music
            DiscoveredAiTool(
                "TTSMaker Free AI Voice Generator",
                "https://ttsmaker.com/",
                "voice tts speech audio narration dubbing hindi english",
                true,
                "Free no-login realistic AI voiceover generator supporting Hindi & English"
            ),
            DiscoveredAiTool(
                "MusicGen Free AI Music Space",
                "https://facebook-musicgen.hf.space",
                "music song beat track audio lo-fi rap generator",
                true,
                "Meta MusicGen free AI music & beat generator"
            ),
            DiscoveredAiTool(
                "Suno AI Music",
                "https://suno.com/",
                "music song lyrics vocal track generator",
                false,
                "Leading free-tier AI full song generator with vocals"
            ),
            // Video & Animation
            DiscoveredAiTool(
                "LTX-Video / Free AI Video Space",
                "https://lightricks-ltx-video-distilled.hf.space",
                "video animation clip reel movie generator",
                true,
                "Fast free AI text-to-video generator on HuggingFace"
            ),
            DiscoveredAiTool(
                "Clipchamp / CapCut Online",
                "https://www.capcut.com/tools",
                "video edit reel caption subtitle cutter",
                false,
                "Free web AI video editing & auto-captions tools"
            ),
            // Writing, Paraphrase, Grammar, Study, Slides & Resume
            DiscoveredAiTool(
                "QuillBot Free Paraphraser & Summarizer",
                "https://quillbot.com/summarize",
                "summarize rewrite paraphrase grammar essay writing text",
                true,
                "Free no-login text summarizer and grammar tool"
            ),
            DiscoveredAiTool(
                "Gamma Free AI Presentation Maker",
                "https://gamma.app/",
                "ppt presentation slides deck powerpoint document",
                false,
                "Generates full presentation decks & documents from a prompt"
            ),
            DiscoveredAiTool(
                "FlowCV Free Resume Builder",
                "https://flowcv.com/",
                "resume cv bio job portfolio maker",
                true,
                "Free modern resume builder"
            ),
            DiscoveredAiTool(
                "Photopea Free Online Photoshop",
                "https://www.photopea.com/",
                "photoshop edit design thumbnail banner poster",
                true,
                "Free no-login browser Photoshop alternative"
            ),
            DiscoveredAiTool(
                "WolframAlpha Math & Science Solver",
                "https://www.wolframalpha.com/",
                "math solve equation physics chemistry homework calculator",
                true,
                "Step-by-step computational math & science engine"
            ),
            DiscoveredAiTool(
                "Smallpdf Free PDF Tools",
                "https://smallpdf.com/",
                "pdf convert compress merge edit summarize document",
                true,
                "Free browser PDF utilities"
            )
        )
    }
}
