package com.ultron.ai.controller

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.ultron.ai.model.PendingPayment

/**
 * Safe UPI & Payment Controller supporting GPay, PhonePe, Paytm, BHIM, and universal upi://pay links.
 * Enforces mandatory confirmation and NEVER automates or stores UPI PIN entry.
 */
class PaymentController(
    private val context: Context,
    private val systemController: SystemController
) {

    @Volatile
    var pendingPayment: PendingPayment? = null
        private set

    fun stagePayment(
        recipient: String,
        upiId: String,
        amount: String,
        app: String,
        note: String
    ): PendingPayment {
        val cleanAmount = amount.replace(Regex("[^0-9.]"), "").ifBlank { "1" }
        val cleanApp = app.trim().ifBlank { "gpay" }
        val staged = PendingPayment(
            recipient = recipient.ifBlank { upiId },
            upiId = upiId.trim(),
            amount = cleanAmount,
            app = cleanApp,
            note = note.ifBlank { "Paid via Ultron AI" }
        )
        pendingPayment = staged
        return staged
    }

    fun cancelPendingPayment(): String {
        val had = pendingPayment != null
        pendingPayment = null
        return if (had) "Payment cancel kar diya hai, Boss." else "Koi pending payment nahi tha."
    }

    fun hasActivePendingPayment(): Boolean {
        val p = pendingPayment ?: return false
        // Auto-expire pending confirmation after 90 seconds for safety
        if (System.currentTimeMillis() - p.createdAt > 90_000L) {
            pendingPayment = null
            return false
        }
        return true
    }

    /**
     * Executes the confirmed UPI payment launch.
     * - If a valid UPI ID (contains '@') is available -> launches exact upi://pay deep link inside preferred UPI app!
     * - Otherwise launches GPay / PhonePe / Paytm so Accessibility can search contact & pre-fill amount,
     *   ALWAYS stopping before the secure UPI PIN screen.
     */
    fun executeConfirmedPayment(): Pair<Boolean, String> {
        val p = pendingPayment ?: return false to "Koi payment confirm karne ke liye pending nahi hai."
        pendingPayment = null

        val targetPkg = resolveUpiPackage(p.app)

        if (p.upiId.contains("@")) {
            val uri = Uri.Builder()
                .scheme("upi")
                .authority("pay")
                .appendQueryParameter("pa", p.upiId)
                .appendQueryParameter("pn", p.recipient)
                .appendQueryParameter("am", p.amount)
                .appendQueryParameter("cu", "INR")
                .appendQueryParameter("tn", p.note)
                .build()

            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                if (targetPkg != null && isInstalled(targetPkg)) {
                    setPackage(targetPkg)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            return try {
                context.startActivity(intent)
                true to "${p.recipient} ko ${p.amount} rupaye ka UPI payment screen khol diya hai. Proceed karke apna UPI PIN daal do, Boss."
            } catch (_: Exception) {
                // Retry with system UPI chooser
                val fallback = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(fallback)
                    true to "UPI app chooser khol diya hai ${p.amount} rupaye ke liye."
                } catch (_: Exception) {
                    false to "Phone mein koi UPI app install nahi mili."
                }
            }
        }

        // Contact-based payment: open preferred UPI app so the Accessibility Agent can find recipient & amount
        val appLabel = when (targetPkg) {
            PKG_GPAY -> "Google Pay"
            PKG_PHONEPE -> "PhonePe"
            PKG_PAYTM -> "Paytm"
            PKG_BHIM -> "BHIM"
            else -> p.app
        }
        val (opened, _) = if (targetPkg != null && isInstalled(targetPkg)) {
            val launch = context.packageManager.getLaunchIntentForPackage(targetPkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                true to ""
            } else {
                systemController.openApp(appLabel)
            }
        } else {
            systemController.openApp(appLabel)
        }

        return if (opened) {
            true to "$appLabel open kar diya hai. Ab ${p.recipient} ko ${p.amount} rupaye ke liye screen navigate kar raha hu — UPI PIN aapko khud dalna hoga."
        } else {
            false to "$appLabel phone mein nahi mila. GPay, PhonePe ya Paytm install check karo."
        }
    }

    fun openQrScanner(preferredApp: String = "gpay"): Pair<Boolean, String> {
        val pkg = resolveUpiPackage(preferredApp) ?: findFirstInstalledUpiApp()
            ?: return false to "Phone mein GPay, PhonePe ya Paytm install nahi mila."

        val launch = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: return false to "UPI app open nahi ho payi."
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launch)

        val name = when (pkg) {
            PKG_GPAY -> "Google Pay"
            PKG_PHONEPE -> "PhonePe"
            PKG_PAYTM -> "Paytm"
            else -> "UPI App"
        }
        return true to "$name open kar diya hai, QR scanner par tap kar raha hu."
    }

    private fun resolveUpiPackage(app: String): String? {
        val lower = app.trim().lowercase()
        return when {
            lower.contains("gpay") || lower.contains("google") -> PKG_GPAY
            lower.contains("phonepe") || lower.contains("phone pe") -> PKG_PHONEPE
            lower.contains("paytm") -> PKG_PAYTM
            lower.contains("bhim") -> PKG_BHIM
            else -> findFirstInstalledUpiApp()
        }
    }

    private fun findFirstInstalledUpiApp(): String? =
        listOf(PKG_GPAY, PKG_PHONEPE, PKG_PAYTM, PKG_BHIM).firstOrNull { isInstalled(it) }

    private fun isInstalled(pkg: String): Boolean {
        return try {
            context.packageManager.getLaunchIntentForPackage(pkg) != null
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        const val PKG_GPAY = "com.google.android.apps.nbu.paisa.user"
        const val PKG_PHONEPE = "com.phonepe.app"
        const val PKG_PAYTM = "net.one97.paytm"
        const val PKG_BHIM = "in.org.npci.upiapp"
    }
}
