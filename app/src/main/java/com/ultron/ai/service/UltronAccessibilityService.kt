package com.ultron.ai.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.ultron.ai.model.UiElement
import com.ultron.ai.model.UiSnapshot
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * Full-phone UI automation engine powered by Android AccessibilityService.
 * Reads live screen hierarchies, performs taps/swipes/scrolls/typing across any app,
 * executes system navigation actions, and captures Vision screenshots on Android 11+.
 */
class UltronAccessibilityService : AccessibilityService() {

    private var cachedNodes: MutableMap<Int, AccessibilityNodeInfo> = mutableMapOf()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Active package tracking handled cleanly on demand via rootInActiveWindow
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        clearCachedNodes()
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    private fun clearCachedNodes() {
        cachedNodes.clear()
    }

    /**
     * Walks the active window's accessibility hierarchy and produces an indexed list
     * of meaningful interactive and visible text elements for the AI agent.
     */
    fun captureUiSnapshot(): UiSnapshot {
        val dm = resources.displayMetrics
        val width = dm.widthPixels
        val height = dm.heightPixels
        val root = rootInActiveWindow ?: return UiSnapshot("unknown", emptyList(), width, height)

        clearCachedNodes()
        val elements = mutableListOf<UiElement>()
        val pkgName = root.packageName?.toString() ?: "unknown"
        var indexCounter = 1

        fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 28 || elements.size >= 85) return
            if (!node.isVisibleToUser) return

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val viewId = node.viewIdResourceName?.substringAfterLast("/")?.trim().orEmpty()
            val cls = node.className?.toString().orEmpty()

            val isInteresting = node.isClickable ||
                node.isEditable ||
                node.isScrollable ||
                text.isNotEmpty() ||
                desc.isNotEmpty()

            if (isInteresting) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() > 6 && rect.height() > 6 &&
                    rect.bottom > 0 && rect.top < height &&
                    rect.right > 0 && rect.left < width
                ) {
                    val idx = indexCounter++
                    cachedNodes[idx] = node
                    elements.add(
                        UiElement(
                            index = idx,
                            text = text.take(120),
                            contentDesc = desc.take(120),
                            viewId = viewId,
                            className = cls,
                            clickable = node.isClickable,
                            editable = node.isEditable,
                            scrollable = node.isScrollable,
                            centerX = rect.centerX().coerceIn(0, width - 1),
                            centerY = rect.centerY().coerceIn(0, height - 1),
                            bounds = "${rect.left},${rect.top},${rect.right},${rect.bottom}"
                        )
                    )
                }
            }

            for (i in 0 until node.childCount) {
                traverse(node.getChild(i), depth + 1)
            }
        }

        traverse(root, 0)
        return UiSnapshot(
            packageName = pkgName,
            elements = elements,
            screenWidth = width,
            screenHeight = height
        )
    }

    fun clickByIndex(index: Int): Boolean {
        val node = cachedNodes[index] ?: return false
        // Try standard accessibility click on node or closest clickable parent
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable) {
                if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
            current = current.parent
        }
        // Fallback to direct gesture tap at center bounds
        val rect = Rect()
        node.getBoundsInScreen(rect)
        return if (rect.width() > 0 && rect.height() > 0) {
            tap(rect.centerX().toFloat(), rect.centerY().toFloat())
        } else {
            false
        }
    }

    fun clickByText(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val q = query.trim().lowercase()
        if (q.isEmpty()) return false

        val matches = root.findAccessibilityNodeInfosByText(query)
        if (!matches.isNullOrEmpty()) {
            for (node in matches) {
                if (clickNodeOrParent(node)) return true
            }
        }

        // Manual contentDescription / substring scan
        val snapshot = captureUiSnapshot()
        val found = snapshot.elements.firstOrNull {
            it.text.lowercase().contains(q) || it.contentDesc.lowercase().contains(q)
        }
        return if (found != null) clickByIndex(found.index) else false
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            current = current.parent
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        return if (rect.width() > 0 && rect.height() > 0) {
            tap(rect.centerX().toFloat(), rect.centerY().toFloat())
        } else {
            false
        }
    }

    fun typeText(text: String, targetIndex: Int = -1): Boolean {
        val root = rootInActiveWindow ?: return false

        val targetNode: AccessibilityNodeInfo? = when {
            targetIndex > 0 && cachedNodes[targetIndex] != null -> cachedNodes[targetIndex]
            else -> root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: findFirstEditableNode(root)
        }

        if (targetNode == null) return false

        // Focus & click the input box first
        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)

        // Method 1: Direct ACTION_SET_TEXT (fastest & cleanest)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }

        // Method 2: Clipboard paste fallback for apps like WhatsApp WebViews or custom editors
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("ultron_input", text))
        return targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    private fun findFirstEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val found = findFirstEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    fun tap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 80L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun longPress(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 650L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 360L): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(100L, 1500L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun scroll(direction: String): Boolean {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val cy = dm.heightPixels * 0.5f
        return when (direction.lowercase()) {
            "down", "niche" -> swipe(cx, dm.heightPixels * 0.76f, cx, dm.heightPixels * 0.24f, 380L)
            "up", "upar" -> swipe(cx, dm.heightPixels * 0.26f, cx, dm.heightPixels * 0.76f, 380L)
            "left", "baaye" -> swipe(dm.widthPixels * 0.82f, cy, dm.widthPixels * 0.18f, cy, 340L)
            "right", "daaye" -> swipe(dm.widthPixels * 0.18f, cy, dm.widthPixels * 0.82f, cy, 340L)
            else -> swipe(cx, dm.heightPixels * 0.75f, cx, dm.heightPixels * 0.25f, 380L)
        }
    }

    fun performGlobal(actionName: String): Boolean {
        val code = when (actionName.lowercase()) {
            "back", "piche" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents", "recent", "recent_apps" -> GLOBAL_ACTION_RECENTS
            "notifications", "notification_shade" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "power_dialog" -> GLOBAL_ACTION_POWER_DIALOG
            "lock", "lock_screen" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN
                else return false
            }
            "screenshot" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_TAKE_SCREENSHOT
                else return false
            }
            else -> return false
        }
        return performGlobalAction(code)
    }

    /**
     * Captures a compressed Base64 JPEG screenshot on Android 11+ (API 30+)
     * so Gemini Vision can inspect visual-only UIs (games, WebViews, icon-only screens).
     */
    suspend fun captureScreenshotBase64(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            try {
                                val hwBitmap = Bitmap.wrapHardwareBuffer(
                                    screenshot.hardwareBuffer,
                                    screenshot.colorSpace
                                )
                                screenshot.hardwareBuffer.close()
                                if (hwBitmap == null) {
                                    if (cont.isActive) cont.resume(null)
                                    return
                                }
                                val softBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                hwBitmap.recycle()

                                val maxDim = 720
                                val scale = minOf(
                                    maxDim.toFloat() / softBitmap.width,
                                    maxDim.toFloat() / softBitmap.height,
                                    1f
                                )
                                val scaled = Bitmap.createScaledBitmap(
                                    softBitmap,
                                    (softBitmap.width * scale).toInt().coerceAtLeast(1),
                                    (softBitmap.height * scale).toInt().coerceAtLeast(1),
                                    true
                                )
                                softBitmap.recycle()

                                val baos = ByteArrayOutputStream()
                                scaled.compress(Bitmap.CompressFormat.JPEG, 60, baos)
                                scaled.recycle()

                                val encoded = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                                if (cont.isActive) cont.resume(encoded)
                            } catch (_: Exception) {
                                if (cont.isActive) cont.resume(null)
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                )
            } catch (_: Exception) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    companion object {
        @Volatile
        var instance: UltronAccessibilityService? = null
            private set

        fun isRunning(): Boolean = instance != null
    }
}
