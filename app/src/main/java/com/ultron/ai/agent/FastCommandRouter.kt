package com.ultron.ai.agent

import com.ultron.ai.controller.SystemController
import com.ultron.ai.data.PersonalMemoryManager
import com.ultron.ai.service.UltronAccessibilityService
import com.ultron.ai.service.UltronNotificationListenerService

/**
 * Ultra-fast (<50ms) offline Hinglish + English router for direct, unambiguous system commands.
 * Complex, multi-step, or conversational requests return null and flow into the Gemini Agent.
 */
class FastCommandRouter(
    private val systemController: SystemController,
    private val memoryManager: PersonalMemoryManager
) {

    fun tryHandleFast(rawCommand: String): String? {
        val text = rawCommand.trim()
        val lower = text.lowercase()
        if (lower.isEmpty()) return null

        // Do NOT intercept multi-step / payment / AI tool / compound requests
        if (lower.contains(" aur ") || lower.contains(" and ") || lower.contains(" then ") ||
            lower.contains(" message ") || lower.contains(" bhejo") || lower.contains(" send ") ||
            lower.contains(" reply ") || lower.contains(" play ") || lower.contains(" chalao") ||
            lower.contains(" pay ") || lower.contains(" rupay") || lower.contains(" rupee") ||
            lower.contains(" upi ") || lower.contains(" image ") || lower.contains(" photo bana") ||
            lower.contains(" chatgpt") || lower.contains(" perplexity") || lower.contains(" claude") ||
            lower.contains(" deepseek") || lower.contains(" custom command") || lower.contains(" screen dekho") ||
            lower.contains(" free ") || lower.contains(" ai tool") || lower.contains(" dhoondh") ||
            lower.contains(" dhundh") || lower.contains(" find ") || lower.contains(" website") ||
            lower.contains(" video bana") || lower.contains(" music bana") || lower.contains(" resume") ||
            lower.contains(" background remove") || lower.contains(" logo bana")
        ) {
            return null
        }

        // 1. Remember fact ("yaad rakhna ..." / "remember that ...")
        val rememberRegex = Regex("^(?:yaad rakhna|yaad rakho|remember(?: that)?)\\s+(.+)$", RegexOption.IGNORE_CASE)
        rememberRegex.find(text)?.let { match ->
            val fact = match.groupValues[1].trim()
            if (fact.length >= 3) {
                memoryManager.addMemory(fact)
                return "Memory bank mein save kar liya hai, Boss: $fact"
            }
        }

        // 2. Flashlight / Torch
        if (lower.contains("torch") || lower.contains("flashlight") || lower.contains("flash light")) {
            val enable = when {
                lower.contains("off") || lower.contains("band") || lower.contains("close") -> false
                lower.contains("on") || lower.contains("chalu") || lower.contains("jala") || lower.contains("open") -> true
                else -> null
            }
            return systemController.setFlashlight(enable).second
        }

        // 3. Volume controls
        if (lower.contains("volume") || lower.contains("awaz") || lower.contains("awaaz") || lower.contains("sound")) {
            val pctMatch = Regex("(\\d{1,3})\\s*%?").find(lower)
            return when {
                pctMatch != null && (lower.contains("set") || lower.contains("kar") || lower.contains("%")) -> {
                    val pct = pctMatch.groupValues[1].toIntOrNull() ?: 50
                    systemController.controlVolume("set", pct).second
                }
                lower.contains("mute") || lower.contains("silent") || lower.contains("band") -> {
                    systemController.controlVolume("mute").second
                }
                lower.contains("full") || lower.contains("max") -> {
                    systemController.controlVolume("max").second
                }
                lower.contains("up") || lower.contains("badha") || lower.contains("increase") || lower.contains("zyada") || lower.contains("tez") -> {
                    systemController.controlVolume("up").second
                }
                lower.contains("down") || lower.contains("kam") || lower.contains("decrease") || lower.contains("slow") -> {
                    systemController.controlVolume("down").second
                }
                else -> null
            }
        }

        // 4. Brightness controls
        if (lower.contains("brightness") || lower.contains("roshni")) {
            val pctMatch = Regex("(\\d{1,3})").find(lower)
            val pct = when {
                pctMatch != null -> pctMatch.groupValues[1].toIntOrNull() ?: 50
                lower.contains("full") || lower.contains("max") || lower.contains("high") -> 100
                lower.contains("low") || lower.contains("kam") || lower.contains("min") -> 15
                lower.contains("medium") || lower.contains("half") -> 50
                else -> return null
            }
            return systemController.setBrightness(pct).second
        }

        // 5. Device time & battery status
        if ((lower.contains("time") && (lower.contains("kya") || lower.contains("what") || lower.contains("batao"))) ||
            (lower.contains("battery") && (lower.contains("kitni") || lower.contains("status") || lower.contains("level") || lower.contains("percent")))
        ) {
            return systemController.getDeviceStatusSummary()
        }

        // 6. Read Notifications directly
        if ((lower.contains("notification") || lower.contains("notifications")) &&
            (lower.contains("read") || lower.contains("padh") || lower.contains("batao") || lower.contains("check") || lower.contains("sunao"))
        ) {
            return if (UltronNotificationListenerService.isRunning()) {
                UltronNotificationListenerService.buildSummaryForSpeech()
            } else {
                "Notification Reader permission abhi enable nahi hai. Dashboard par 'Notif Reader' tap karke allow karo."
            }
        }

        // 7. Accessibility Global Navigation & Scroll (when Accessibility is active)
        val acc = UltronAccessibilityService.instance
        if (acc != null) {
            when {
                lower in setOf("back", "go back", "piche jao", "peeche jao", "wapas jao") -> {
                    acc.performGlobal("back")
                    return "Back kar diya hai."
                }
                lower in setOf("home", "go home", "home screen", "home jao", "home par jao") -> {
                    acc.performGlobal("home")
                    return "Home screen par aa gaye hain."
                }
                lower in setOf("recents", "recent apps", "recent apps kholo") -> {
                    acc.performGlobal("recents")
                    return "Recent apps open kar diye hain."
                }
                lower in setOf("screenshot", "take screenshot", "screenshot lo", "screenshot le lo") -> {
                    acc.performGlobal("screenshot")
                    return "Screenshot capture kar liya hai."
                }
                lower in setOf("lock screen", "lock phone", "phone lock karo", "screen lock karo") -> {
                    acc.performGlobal("lock_screen")
                    return "Phone lock kar diya hai."
                }
                lower in setOf("scroll down", "niche scroll karo", "neeche scroll karo", "niche karo") -> {
                    acc.scroll("down")
                    return "Niche scroll kar diya hai."
                }
                lower in setOf("scroll up", "upar scroll karo", "oopar scroll karo", "upar karo") -> {
                    acc.scroll("up")
                    return "Upar scroll kar diya hai."
                }
            }
        }

        // 8. Media playback quick keys
        when (lower) {
            "pause music", "music pause karo", "gaana roko", "pause song" -> {
                return systemController.mediaControl("pause").second
            }
            "play music", "resume music", "gaana chalao" -> {
                return systemController.mediaControl("play").second
            }
            "next song", "agla gaana", "next track" -> {
                return systemController.mediaControl("next").second
            }
            "previous song", "pichla gaana", "previous track" -> {
                return systemController.mediaControl("previous").second
            }
        }

        // 9. Settings Panels (Wi-Fi / Bluetooth / Hotspot / Airplane)
        if (lower.contains("wifi") || lower.contains("wi-fi") || lower.contains("internet setting")) {
            if (lower.contains("open") || lower.contains("kholo") || lower.contains("setting") || lower.contains("on") || lower.contains("off")) {
                return systemController.openSettingsPanel("wifi").second
            }
        }
        if (lower.contains("bluetooth") && (lower.contains("open") || lower.contains("kholo") || lower.contains("setting"))) {
            return systemController.openSettingsPanel("bluetooth").second
        }

        // 10. Simple Direct App Open ("open instagram" / "youtube kholo")
        val openEn = Regex("^(?:open|launch|start)\\s+([a-zA-Z0-9 .]+)$", RegexOption.IGNORE_CASE)
        val openHi = Regex("^([a-zA-Z0-9 .]+?)\\s+(?:kholo|khol do|open karo|chalu karo)$", RegexOption.IGNORE_CASE)
        val appName = openEn.find(text)?.groupValues?.get(1)?.trim()
            ?: openHi.find(text)?.groupValues?.get(1)?.trim()

        if (!appName.isNullOrEmpty() && appName.split(" ").size <= 3) {
            val (ok, msg) = systemController.openApp(appName)
            if (ok) return msg
        }

        // 11. Direct Call ("call Rahul" / "Rahul ko call karo")
        val callEn = Regex("^call\\s+([a-zA-Z0-9 +]+)$", RegexOption.IGNORE_CASE)
        val callHi = Regex("^([a-zA-Z0-9 +]+?)\\s+ko\\s+(?:call|phone)\\s+(?:karo|laga do|lagao)$", RegexOption.IGNORE_CASE)
        val callTarget = callEn.find(text)?.groupValues?.get(1)?.trim()
            ?: callHi.find(text)?.groupValues?.get(1)?.trim()
        if (!callTarget.isNullOrEmpty()) {
            return systemController.callContact(callTarget).second
        }

        return null
    }
}
