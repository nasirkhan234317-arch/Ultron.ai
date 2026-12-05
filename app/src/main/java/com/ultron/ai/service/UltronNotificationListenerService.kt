package com.ultron.ai.service

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.ultron.ai.UltronApplication
import com.ultron.ai.model.CapturedNotification
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Captures incoming notifications (WhatsApp, SMS, Instagram, Telegram, Gmail, etc.)
 * and retains their direct RemoteInput reply actions so Ultron can read messages aloud
 * and reply directly by voice without even opening the app.
 */
class UltronNotificationListenerService : NotificationListenerService() {

    private data class ReplyHandle(
        val key: String,
        val sender: String,
        val appName: String,
        val action: Notification.Action,
        val remoteInput: RemoteInput
    )

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        refreshActiveNotifications()
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName == packageName) return
        if (sbn.isOngoing) return

        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val text = bigText.ifEmpty {
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        }

        if (title.isEmpty() && text.isEmpty()) return

        val appName = resolveAppName(sbn.packageName)
        val replyPair = extractReplyAction(sbn.notification)

        val item = CapturedNotification(
            key = sbn.key,
            packageName = sbn.packageName,
            appName = appName,
            sender = title.ifEmpty { appName },
            text = text,
            timestamp = sbn.postTime,
            canReply = replyPair != null
        )

        recentNotifications.removeAll { it.key == sbn.key }
        recentNotifications.add(0, item)
        while (recentNotifications.size > 30) {
            recentNotifications.removeAt(recentNotifications.lastIndex)
        }

        if (replyPair != null) {
            replyHandles.removeAll { it.key == sbn.key }
            replyHandles.add(
                0,
                ReplyHandle(
                    key = sbn.key,
                    sender = item.sender,
                    appName = appName,
                    action = replyPair.first,
                    remoteInput = replyPair.second
                )
            )
            while (replyHandles.size > 20) {
                replyHandles.removeAt(replyHandles.lastIndex)
            }
        }

        // Auto-announce incoming messaging notifications if enabled in Settings
        val prefs = UltronApplication.instance.prefs
        if (prefs.autoAnnounceNotifications && isMessagingPackage(sbn.packageName)) {
            onImportantNotificationCallback?.invoke(item)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        recentNotifications.removeAll { it.key == sbn.key }
        replyHandles.removeAll { it.key == sbn.key }
    }

    private fun refreshActiveNotifications() {
        try {
            activeNotifications?.forEach { onNotificationPosted(it) }
        } catch (_: Exception) {
            // Ignore if system not ready yet
        }
    }

    private fun resolveAppName(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg.substringAfterLast('.')
        }
    }

    private fun extractReplyAction(notification: Notification): Pair<Notification.Action, RemoteInput>? {
        val actions = notification.actions ?: return null
        for (action in actions) {
            val remoteInputs = action.remoteInputs ?: continue
            val input = remoteInputs.firstOrNull() ?: continue
            return action to input
        }
        return null
    }

    private fun isMessagingPackage(pkg: String): Boolean {
        return pkg in setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "org.telegram.messenger",
            "com.instagram.android",
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "com.facebook.orca"
        )
    }

    fun replyToSender(senderQuery: String, replyMessage: String): Pair<Boolean, String> {
        val q = senderQuery.trim().lowercase()
        val handle = if (q.isEmpty() || q == "last" || q == "latest") {
            replyHandles.firstOrNull()
        } else {
            replyHandles.firstOrNull {
                it.sender.lowercase().contains(q) || it.appName.lowercase().contains(q)
            }
        } ?: return false to "Reply karne ke liye '$senderQuery' ka active notification nahi mila."

        return try {
            val intent = Intent()
            val bundle = Bundle().apply {
                putCharSequence(handle.remoteInput.resultKey, replyMessage)
            }
            RemoteInput.addResultsToIntent(arrayOf(handle.remoteInput), intent, bundle)
            handle.action.actionIntent.send(this, 0, intent)
            true to "${handle.sender} ko ${handle.appName} par reply bhej diya hai: $replyMessage"
        } catch (e: Exception) {
            false to "Auto-reply fail hua: ${e.message}"
        }
    }

    companion object {
        @Volatile
        var instance: UltronNotificationListenerService? = null
            private set

        private val recentNotifications = CopyOnWriteArrayList<CapturedNotification>()
        private val replyHandles = CopyOnWriteArrayList<ReplyHandle>()

        var onImportantNotificationCallback: ((CapturedNotification) -> Unit)? = null

        fun isRunning(): Boolean = instance != null

        fun getRecent(limit: Int = 8): List<CapturedNotification> =
            recentNotifications.take(limit)

        fun buildSummaryForSpeech(limit: Int = 5): String {
            val items = getRecent(limit)
            if (items.isEmpty()) return "Abhi koi naya notification nahi hai."
            return items.joinToString(". ") { n ->
                "${n.appName} se ${n.sender} ka message hai: ${n.text.take(100)}"
            }
        }

        fun buildPromptBlock(limit: Int = 6): String {
            val items = getRecent(limit)
            if (items.isEmpty()) return "No recent notifications."
            return items.joinToString("\n") { n ->
                "- [${n.appName}] ${n.sender}: \"${n.text.take(120)}\" (canReply=${n.canReply})"
            }
        }
    }
}
