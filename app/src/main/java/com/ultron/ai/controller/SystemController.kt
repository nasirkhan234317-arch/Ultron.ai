package com.ultron.ai.controller

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.telephony.SmsManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ContactMatch(val name: String, val phone: String)

/**
 * Direct Android OS controller handling apps, contacts/calls, SMS, WhatsApp/YouTube intents,
 * flashlight, volume, brightness, alarms, timers, settings panels, media keys, and device status.
 */
class SystemController(private val context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var torchCurrentlyOn = false

    fun openApp(appQuery: String): Pair<Boolean, String> {
        val clean = appQuery.trim().lowercase()
        if (clean.isEmpty()) return false to "App ka naam clear nahi hua."

        val pm = context.packageManager

        // Check popular aliases first
        val aliasPkg = APP_ALIASES[clean]
        if (aliasPkg != null) {
            val aliasIntent = pm.getLaunchIntentForPackage(aliasPkg)
            if (aliasIntent != null) {
                aliasIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(aliasIntent)
                return true to "$appQuery open kar diya hai."
            }
        }

        // Scan all launchable apps and fuzzy match label or package name
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)

        var bestMatchPkg: String? = null
        var bestMatchLabel: String? = null
        var bestScore = 0

        for (resolveInfo in apps) {
            val label = resolveInfo.loadLabel(pm)?.toString().orEmpty()
            val labelLower = label.lowercase()
            val pkgLower = resolveInfo.activityInfo.packageName.lowercase()

            val score = when {
                labelLower == clean -> 100
                labelLower.startsWith(clean) -> 85
                labelLower.contains(clean) -> 70
                clean.contains(labelLower) && labelLower.length >= 3 -> 60
                pkgLower.contains(clean) -> 50
                else -> 0
            }

            if (score > bestScore) {
                bestScore = score
                bestMatchPkg = resolveInfo.activityInfo.packageName
                bestMatchLabel = label
            }
        }

        if (bestMatchPkg != null) {
            val launchIntent = pm.getLaunchIntentForPackage(bestMatchPkg)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                return true to "${bestMatchLabel ?: appQuery} open kar diya hai."
            }
        }

        return false to "Phone mein '$appQuery' naam ka app nahi mila."
    }

    fun findContact(nameOrNumber: String): ContactMatch? {
        val clean = nameOrNumber.trim()
        if (clean.isEmpty()) return null

        // Check if input is already a phone number
        val digits = clean.replace(Regex("[^+0-9]"), "")
        if (digits.length >= 7 && digits.count { it.isDigit() } >= 7) {
            return ContactMatch(name = clean, phone = digits)
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }

        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )

        var best: ContactMatch? = null
        var bestScore = 0
        val queryLower = clean.lowercase()

        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                val cName = cursor.getString(nameIdx)?.trim().orEmpty()
                val cNum = cursor.getString(numIdx)?.trim().orEmpty()
                if (cName.isEmpty() || cNum.isEmpty()) continue

                val lower = cName.lowercase()
                val score = when {
                    lower == queryLower -> 100
                    lower.startsWith(queryLower) -> 85
                    lower.split(" ").any { it == queryLower } -> 80
                    lower.contains(queryLower) -> 65
                    queryLower.contains(lower) && lower.length >= 3 -> 55
                    else -> 0
                }
                if (score > bestScore) {
                    bestScore = score
                    best = ContactMatch(cName, cNum)
                }
            }
        }
        return best
    }

    @SuppressLint("MissingPermission")
    fun callContact(target: String): Pair<Boolean, String> {
        val match = findContact(target)
            ?: return false to "'$target' contacts mein nahi mila. Contacts permission check karein."

        val hasCallPerm = ContextCompat.checkSelfPermission(
            context, Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        val action = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.parse("tel:${Uri.encode(match.phone)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)

        return if (hasCallPerm) {
            true to "${match.name} ko call laga raha hu."
        } else {
            true to "${match.name} ka number dialer mein open kar diya hai."
        }
    }

    fun sendSms(target: String, message: String): Pair<Boolean, String> {
        val match = findContact(target)
            ?: return false to "'$target' contacts mein nahi mila."

        val hasSmsPerm = ContextCompat.checkSelfPermission(
            context, Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED

        return if (hasSmsPerm) {
            try {
                val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(SmsManager::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getDefault()
                }
                val parts = smsManager.divideMessage(message)
                smsManager.sendMultipartTextMessage(match.phone, null, parts, null, null)
                true to "${match.name} ko SMS bhej diya hai."
            } catch (e: Exception) {
                false to "SMS bhejne mein error aaya: ${e.message}"
            }
        } else {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(match.phone)}")).apply {
                putExtra("sms_body", message)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true to "${match.name} ke liye SMS compose screen khol di hai."
        }
    }

    /**
     * Opens a WhatsApp direct chat with pre-filled text using wa.me deep link if the contact
     * number is found, otherwise launches WhatsApp so the accessibility agent can search & send.
     */
    fun openWhatsAppChat(target: String, message: String): Pair<Boolean, String> {
        val match = findContact(target)
        if (match != null) {
            var digits = match.phone.replace(Regex("[^0-9]"), "")
            // Add Indian country code 91 for standard 10-digit Indian mobile numbers
            if (digits.length == 10) {
                digits = "91$digits"
            } else if (digits.length == 11 && digits.startsWith("0")) {
                digits = "91${digits.substring(1)}"
            }
            val encodedMsg = URLEncoder.encode(message, "UTF-8")
            val uri = Uri.parse("https://api.whatsapp.com/send?phone=$digits&text=$encodedMsg")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return try {
                context.startActivity(intent)
                true to "WhatsApp par ${match.name} ki chat open kar di hai. Send button tap kar raha hu."
            } catch (e: Exception) {
                openApp("whatsapp")
            }
        }
        return openApp("whatsapp")
    }

    fun openYouTubeSearch(query: String): Pair<Boolean, String> {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val uri = Uri.parse("https://www.youtube.com/results?search_query=$encoded")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.google.android.youtube")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true to "YouTube par '$query' search kar diya hai."
        } catch (_: Exception) {
            val fallback = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallback)
            true to "YouTube search browser mein khol diya hai."
        }
    }

    fun openWebSearch(query: String): Pair<Boolean, String> {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$encoded")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return true to "Google par '$query' search kar diya hai."
    }

    fun setFlashlight(enable: Boolean?): Pair<Boolean, String> {
        return try {
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val isBack = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                hasFlash && isBack
            } ?: cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false to "Is device mein flashlight detect nahi hui."

            val targetState = enable ?: !torchCurrentlyOn
            cameraManager.setTorchMode(cameraId, targetState)
            torchCurrentlyOn = targetState
            true to if (targetState) "Flashlight on kar di hai." else "Flashlight band kar di hai."
        } catch (e: Exception) {
            false to "Flashlight control nahi ho payi: ${e.message}"
        }
    }

    fun controlVolume(mode: String, levelPercent: Int = -1, stream: String = "media"): Pair<Boolean, String> {
        val streamType = when (stream.lowercase()) {
            "ring", "ringer", "call" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            else -> AudioManager.STREAM_MUSIC
        }
        val maxVol = audioManager.getStreamMaxVolume(streamType)

        return when (mode.lowercase()) {
            "up", "increase", "badhao" -> {
                audioManager.adjustStreamVolume(
                    streamType, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI
                )
                audioManager.adjustStreamVolume(
                    streamType, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI
                )
                true to "Volume badha diya hai."
            }
            "down", "decrease", "kam" -> {
                audioManager.adjustStreamVolume(
                    streamType, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI
                )
                audioManager.adjustStreamVolume(
                    streamType, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI
                )
                true to "Volume kam kar diya hai."
            }
            "mute", "silent", "band" -> {
                audioManager.setStreamVolume(streamType, 0, AudioManager.FLAG_SHOW_UI)
                true to "Volume mute kar diya hai."
            }
            "max", "full" -> {
                audioManager.setStreamVolume(streamType, maxVol, AudioManager.FLAG_SHOW_UI)
                true to "Volume full kar diya hai."
            }
            "set" -> {
                val pct = levelPercent.coerceIn(0, 100)
                val target = ((pct / 100f) * maxVol).toInt().coerceIn(0, maxVol)
                audioManager.setStreamVolume(streamType, target, AudioManager.FLAG_SHOW_UI)
                true to "Volume $pct percent set kar diya hai."
            }
            else -> false to "Volume mode samajh nahi aaya."
        }
    }

    fun setBrightness(percent: Int): Pair<Boolean, String> {
        val clamped = percent.coerceIn(5, 100)
        if (!Settings.System.canWrite(context)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return false to "Brightness change karne ke liye 'Modify system settings' allow karo."
        }
        Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        )
        val value = ((clamped / 100f) * 255).toInt().coerceIn(10, 255)
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
        return true to "Screen brightness $clamped percent kar di hai."
    }

    fun setAlarm(hour: Int, minute: Int, label: String = "Ultron Alarm"): Pair<Boolean, String> {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
            putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "Ultron Alarm" })
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            val timeFormatted = String.format(Locale.US, "%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))
            true to "$timeFormatted ka alarm set kar diya hai."
        } catch (e: Exception) {
            false to "Alarm set nahi ho paya: ${e.message}"
        }
    }

    fun setTimer(seconds: Int, label: String = "Ultron Timer"): Pair<Boolean, String> {
        val safeSec = seconds.coerceAtLeast(1)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, safeSec)
            putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "Ultron Timer" })
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true to "$safeSec seconds ka timer start kar diya hai."
        } catch (e: Exception) {
            false to "Timer start nahi ho paya: ${e.message}"
        }
    }

    fun openSettingsPanel(panel: String): Pair<Boolean, String> {
        val intent = when (panel.lowercase()) {
            "wifi", "internet", "data" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                } else {
                    Intent(Settings.ACTION_WIFI_SETTINGS)
                }
            }
            "bluetooth", "bt" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "volume", "sound" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_VOLUME)
                } else {
                    Intent(Settings.ACTION_SOUND_SETTINGS)
                }
            }
            "airplane", "flight" -> Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
            "location", "gps" -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            "display", "brightness" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
            "battery" -> Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
            else -> Intent(Settings.ACTION_SETTINGS)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return true to "$panel settings open kar di hain."
    }

    fun mediaControl(command: String): Pair<Boolean, String> {
        val keyCode = when (command.lowercase()) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause", "stop" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "toggle", "play_pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next", "skip" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev", "back" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> return false to "Unknown media command: $command"
        }
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return true to "Media $command execute kar diya hai."
    }

    fun getDeviceStatusSummary(): String {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val now = SimpleDateFormat("hh:mm a, EEE dd MMM", Locale.getDefault()).format(Date())
        val chargingText = if (charging) "charging par hai" else "charging par nahi hai"
        return "Abhi time $now hai. Battery $pct percent hai aur $chargingText."
    }

    companion object {
        private val APP_ALIASES = mapOf(
            "whatsapp" to "com.whatsapp",
            "whats app" to "com.whatsapp",
            "wa" to "com.whatsapp",
            "youtube" to "com.google.android.youtube",
            "yt" to "com.google.android.youtube",
            "instagram" to "com.instagram.android",
            "insta" to "com.instagram.android",
            "chrome" to "com.android.chrome",
            "browser" to "com.android.chrome",
            "gmail" to "com.google.android.gm",
            "mail" to "com.google.android.gm",
            "maps" to "com.google.android.apps.maps",
            "google maps" to "com.google.android.apps.maps",
            "spotify" to "com.spotify.music",
            "telegram" to "org.telegram.messenger",
            "settings" to "com.android.settings",
            "setting" to "com.android.settings",
            "play store" to "com.android.vending",
            "playstore" to "com.android.vending",
            "calculator" to "com.google.android.calculator",
            "clock" to "com.google.android.deskclock",
            "photos" to "com.google.android.apps.photos",
            "gallery" to "com.google.android.apps.photos",
            "paytm" to "net.one97.paytm",
            "phonepe" to "com.phonepe.app",
            "gpay" to "com.google.android.apps.nbu.paisa.user",
            "google pay" to "com.google.android.apps.nbu.paisa.user",
            "swiggy" to "in.swiggy.android",
            "zomato" to "com.application.zomato",
            "amazon" to "in.amazon.mShop.android.shopping",
            "flipkart" to "com.flipkart.android"
        )
    }
}
