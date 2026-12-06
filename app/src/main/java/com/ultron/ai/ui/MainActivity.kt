package com.ultron.ai.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.ultron.ai.R
import com.ultron.ai.UltronApplication
import com.ultron.ai.data.UltronStateBus
import com.ultron.ai.databinding.ActivityMainBinding
import com.ultron.ai.model.ChatMessage
import com.ultron.ai.model.ChatRole
import com.ultron.ai.service.UltronAccessibilityService
import com.ultron.ai.service.UltronCoreService
import com.ultron.ai.service.UltronNotificationListenerService
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var chatAdapter: ChatLogAdapter
    private var suppressSwitchCallbacks = false

    private val runtimePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshStatusBadges()
        UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_SYNC_CONFIG)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupChatList()
        setupControls()
        observeStateBus()

        UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_SYNC_CONFIG)
    }

    override fun onResume() {
        super.onResume()
        val prefs = UltronApplication.instance.prefs
        binding.ultronCoreOrb.setAvatarConfig(prefs.avatarStyle, prefs.avatarTheme)
        refreshStatusBadges()
        syncTogglesFromPrefs()
    }

    private fun setupChatList() {
        chatAdapter = ChatLogAdapter()
        binding.rvChatLog.apply {
            layoutManager = LinearLayoutManager(this@MainActivity).apply {
                stackFromEnd = true
            }
            adapter = chatAdapter
        }
    }

    private fun setupControls() {
        val prefs = UltronApplication.instance.prefs

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.ultronCoreOrb.setOnClickListener { triggerVoiceInput() }
        binding.btnMicCommand.setOnClickListener { triggerVoiceInput() }

        binding.btnSendCommand.setOnClickListener { sendTypedCommand() }
        binding.etCommand.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendTypedCommand()
                true
            } else {
                false
            }
        }

        binding.btnAbortTask.setOnClickListener {
            UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_ABORT)
        }

        // Quick v3.0 Power Chips
        binding.btnQuickFreeAi.setOnClickListener {
            binding.etCommand.setText("Free AI tool dhoondh kar ")
            binding.etCommand.setSelection(binding.etCommand.text.length)
            binding.etCommand.requestFocus()
            Toast.makeText(
                this,
                "Type ya Mic se bolo: e.g. 'Free AI tool dhoondh kar cyberpunk logo banao'",
                Toast.LENGTH_LONG
            ).show()
        }
        binding.btnQuickScan.setOnClickListener {
            UltronCoreService.dispatchAction(
                this,
                UltronCoreService.ACTION_EXECUTE_TEXT,
                "Screen dekho aur batao is waqt screen par kya hai"
            )
        }
        binding.btnQuickQrPay.setOnClickListener {
            UltronCoreService.dispatchAction(
                this,
                UltronCoreService.ACTION_EXECUTE_TEXT,
                "GPay QR scanner kholo"
            )
        }
        binding.btnQuickAiTool.setOnClickListener {
            UltronCoreService.dispatchAction(
                this,
                UltronCoreService.ACTION_EXECUTE_TEXT,
                "open chatgpt"
            )
        }
        binding.btnQuickCustomCmds.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // Voice Lock & Permission Badges
        binding.chipVoiceLock.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.chipPermMic.setOnClickListener { requestRuntimePermissions() }

        binding.chipPermAccessibility.setOnClickListener {
            Toast.makeText(
                this,
                "Find 'ULTRON AI Phone Controller' and turn it ON",
                Toast.LENGTH_LONG
            ).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.chipPermOverlay.setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }

        binding.chipPermNotifications.setOnClickListener {
            Toast.makeText(
                this,
                "Allow 'ULTRON AI Notification Reader' for reading & replying",
                Toast.LENGTH_LONG
            ).show()
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        // Master Floating HUD Toggle
        binding.switchHud.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallbacks) return@setOnCheckedChangeListener
            if (isChecked && !Settings.canDrawOverlays(this)) {
                suppressSwitchCallbacks = true
                binding.switchHud.isChecked = false
                suppressSwitchCallbacks = false
                Toast.makeText(this, "Pehle Floating HUD overlay permission allow karo.", Toast.LENGTH_SHORT).show()
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
                return@setOnCheckedChangeListener
            }
            prefs.hudEnabled = isChecked
            UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_SYNC_CONFIG)
        }

        // Master Live Voice Conversation Toggle (Auto-listen after speaking)
        binding.switchLiveTalk.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallbacks) return@setOnCheckedChangeListener
            if (isChecked && !hasMicPermission()) {
                suppressSwitchCallbacks = true
                binding.switchLiveTalk.isChecked = false
                suppressSwitchCallbacks = false
                requestRuntimePermissions()
                return@setOnCheckedChangeListener
            }
            prefs.liveConversationEnabled = isChecked
            if (isChecked) {
                UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_START_LIVE_TALK)
            } else {
                UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_STOP_LIVE_TALK)
            }
        }

        // Master Wake Word / Voice Lock Toggle
        binding.switchWakeWord.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallbacks) return@setOnCheckedChangeListener
            if (isChecked && !hasMicPermission()) {
                suppressSwitchCallbacks = true
                binding.switchWakeWord.isChecked = false
                suppressSwitchCallbacks = false
                requestRuntimePermissions()
                return@setOnCheckedChangeListener
            }
            prefs.wakeWordEnabled = isChecked
            UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_SYNC_CONFIG)
        }
    }

    private fun observeStateBus() {
        lifecycleScope.launch {
            UltronStateBus.state.collectLatest { state ->
                binding.ultronCoreOrb.setUltronState(state)
                binding.tvSubtitleStatus.text = "AUTONOMOUS AI CORE • ${state.name}"
            }
        }

        lifecycleScope.launch {
            UltronStateBus.liveTranscript.collectLatest { transcript ->
                binding.tvLiveTranscript.text = transcript
            }
        }

        lifecycleScope.launch {
            UltronStateBus.rmsLevel.collectLatest { rms ->
                binding.ultronCoreOrb.setAudioRms(rms)
            }
        }

        lifecycleScope.launch {
            UltronStateBus.taskActive.collectLatest { active ->
                binding.btnAbortTask.visibility = if (active) View.VISIBLE else View.GONE
            }
        }

        lifecycleScope.launch {
            UltronStateBus.messages.collectLatest { items ->
                chatAdapter.submitMessages(items)
                if (items.isNotEmpty()) {
                    binding.rvChatLog.scrollToPosition(items.size - 1)
                }
            }
        }
    }

    private fun triggerVoiceInput() {
        if (!hasMicPermission()) {
            requestRuntimePermissions()
            return
        }
        UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_START_LISTEN)
    }

    private fun sendTypedCommand() {
        val text = binding.etCommand.text.toString().trim()
        if (text.isEmpty()) return
        binding.etCommand.setText("")
        UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_EXECUTE_TEXT, text)
    }

    private fun syncTogglesFromPrefs() {
        val prefs = UltronApplication.instance.prefs
        suppressSwitchCallbacks = true
        binding.switchHud.isChecked = prefs.hudEnabled && Settings.canDrawOverlays(this)
        binding.switchLiveTalk.isChecked = prefs.liveConversationEnabled
        binding.switchWakeWord.isChecked = prefs.wakeWordEnabled && hasMicPermission()
        suppressSwitchCallbacks = false
    }

    private fun refreshStatusBadges() {
        val app = UltronApplication.instance
        val prefs = app.prefs

        if (prefs.hasApiKey()) {
            binding.tvBrainMode.text = "GEMINI ONLINE"
            binding.tvBrainMode.setBackgroundResource(R.drawable.bg_pill_ok)
            binding.tvBrainMode.setTextColor(ContextCompat.getColor(this, R.color.ultron_emerald))
        } else {
            binding.tvBrainMode.text = "OFFLINE FAST"
            binding.tvBrainMode.setBackgroundResource(R.drawable.bg_pill_warn)
            binding.tvBrainMode.setTextColor(ContextCompat.getColor(this, R.color.ultron_crimson_glow))
        }

        val voiceLockActive = prefs.voiceLockEnabled && app.voicePrintManager.isEnrolled()
        updateBadge(
            binding.chipVoiceLock,
            voiceLockActive,
            "🔒 My Voice Lock ON",
            if (app.voicePrintManager.isEnrolled()) "🔓 Voice Enrolled" else "🔒 Setup Voice Lock"
        )
        updateBadge(binding.chipPermMic, hasMicPermission(), "✓ Mic & Calls", "● Mic & Calls")
        updateBadge(
            binding.chipPermAccessibility,
            UltronAccessibilityService.isRunning(),
            "✓ Screen Control",
            "● Screen Control"
        )
        updateBadge(
            binding.chipPermOverlay,
            Settings.canDrawOverlays(this),
            "✓ Floating HUD",
            "● Floating HUD"
        )
        updateBadge(
            binding.chipPermNotifications,
            UltronNotificationListenerService.isRunning(),
            "✓ Notif Reader",
            "● Notif Reader"
        )
    }

    private fun updateBadge(tv: TextView, granted: Boolean, okLabel: String, warnLabel: String) {
        tv.text = if (granted) okLabel else warnLabel
        tv.setBackgroundResource(if (granted) R.drawable.bg_pill_ok else R.drawable.bg_pill_warn)
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestRuntimePermissions() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.SEND_SMS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        runtimePermLauncher.launch(perms.toTypedArray())
    }

    private class ChatLogAdapter : RecyclerView.Adapter<ChatLogAdapter.Holder>() {

        private val items = mutableListOf<ChatMessage>()

        fun submitMessages(list: List<ChatMessage>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_chat_message, parent, false)
            return Holder(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position])
        }

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            private val container = view.findViewById<LinearLayout>(R.id.bubbleContainer)
            private val box = view.findViewById<LinearLayout>(R.id.bubbleBox)
            private val tvSender = view.findViewById<TextView>(R.id.tvSender)
            private val tvMessage = view.findViewById<TextView>(R.id.tvMessage)

            fun bind(msg: ChatMessage) {
                tvMessage.text = msg.text
                when (msg.role) {
                    ChatRole.USER -> {
                        container.gravity = Gravity.END
                        box.setBackgroundResource(R.drawable.bg_bubble_user)
                        tvSender.text = "YOU"
                        tvSender.setTextColor(
                            ContextCompat.getColor(itemView.context, R.color.ultron_crimson_glow)
                        )
                    }
                    ChatRole.ULTRON -> {
                        container.gravity = Gravity.START
                        box.setBackgroundResource(R.drawable.bg_bubble_ultron)
                        tvSender.text = "ULTRON"
                        tvSender.setTextColor(
                            ContextCompat.getColor(itemView.context, R.color.ultron_crimson)
                        )
                    }
                    ChatRole.SYSTEM -> {
                        container.gravity = Gravity.CENTER_HORIZONTAL
                        box.setBackgroundResource(R.drawable.bg_bubble_system)
                        tvSender.text = "AGENT ACTION"
                        tvSender.setTextColor(
                            ContextCompat.getColor(itemView.context, R.color.ultron_cyan)
                        )
                    }
                }
            }
        }
    }
}
