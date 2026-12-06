package com.ultron.ai.controller

import android.content.Context
import android.content.Intent
import com.ultron.ai.ui.UltronAiBrowserActivity
import java.lang.ref.WeakReference

/**
 * Thread-safe bridge connecting UltronAgentEngine to the live built-in Autonomous AI Browser
 * (UltronAiBrowserActivity) for surgical JavaScript DOM inspection, React/Gradio prompt typing,
 * button clicking, result extraction, and media downloading.
 */
object UltronWebBridge {

    @Volatile
    private var activeBrowserRef: WeakReference<UltronAiBrowserActivity>? = null

    fun attach(activity: UltronAiBrowserActivity) {
        activeBrowserRef = WeakReference(activity)
    }

    fun detach(activity: UltronAiBrowserActivity) {
        if (activeBrowserRef?.get() === activity) {
            activeBrowserRef = null
        }
    }

    fun isBrowserActive(): Boolean {
        val act = activeBrowserRef?.get() ?: return false
        return !act.isFinishing && !act.isDestroyed && act.isInForeground
    }

    fun openUrl(context: Context, url: String, toolTitle: String = "Ultron AI Tool"): String {
        val cleanUrl = if (url.startsWith("http://") || url.startsWith("https://")) {
            url
        } else {
            "https://$url"
        }
        val active = activeBrowserRef?.get()
        if (active != null && !active.isFinishing && !active.isDestroyed) {
            active.loadUrlOnUi(cleanUrl, toolTitle)
            val bringFront = Intent(context, UltronAiBrowserActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            }
            context.startActivity(bringFront)
        } else {
            val intent = Intent(context, UltronAiBrowserActivity::class.java).apply {
                putExtra(UltronAiBrowserActivity.EXTRA_URL, cleanUrl)
                putExtra(UltronAiBrowserActivity.EXTRA_TITLE, toolTitle)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
        return "Ultron Autonomous AI Browser mein '$toolTitle' ($cleanUrl) load kar diya hai."
    }

    fun updateBanner(statusText: String) {
        activeBrowserRef?.get()?.updateAutopilotStatus(statusText)
    }

    suspend fun inspectDom(): String {
        val act = activeBrowserRef?.get()
            ?: return "AI Browser abhi open nahi hai. Pehle 'ai_browser_open' call karo."
        return act.inspectDomSnapshot()
    }

    suspend fun clickElement(domId: Int): String {
        val act = activeBrowserRef?.get() ?: return "AI Browser open nahi hai."
        return act.clickDomElement(domId)
    }

    suspend fun typeIntoElement(domId: Int, text: String, submit: Boolean = false): String {
        val act = activeBrowserRef?.get() ?: return "AI Browser open nahi hai."
        return act.typeIntoDomElement(domId, text, submit)
    }

    suspend fun scrollPage(direction: String): String {
        val act = activeBrowserRef?.get() ?: return "AI Browser open nahi hai."
        return act.scrollWebPage(direction)
    }

    suspend fun extractOutputAndMedia(): String {
        val act = activeBrowserRef?.get() ?: return "AI Browser open nahi hai."
        return act.extractVisibleResults()
    }
}
