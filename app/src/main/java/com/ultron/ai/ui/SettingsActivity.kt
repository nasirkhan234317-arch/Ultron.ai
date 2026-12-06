package com.ultron.ai.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ultron.ai.R
import com.ultron.ai.UltronApplication
import com.ultron.ai.data.UltronPreferences
import com.ultron.ai.databinding.ActivitySettingsBinding
import com.ultron.ai.model.AvatarStyle
import com.ultron.ai.model.AvatarTheme
import com.ultron.ai.model.CustomCommandType
import com.ultron.ai.model.UltronState
import com.ultron.ai.service.UltronCoreService
import com.ultron.ai.voice.VoicePrintManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private var recordingBusy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val app = UltronApplication.instance
        val prefs = app.prefs

        binding.btnBack.setOnClickListener { finish() }

        setupAvatarStudio(prefs)
        setupVoiceBiometricSection(app)
        setupCustomCommandsSection(app)
        setupBrainAndVoiceSection(prefs)
        setupMemoryBank(app)
    }

    private fun setupAvatarStudio(prefs: UltronPreferences) {
        val styleNames = AvatarStyle.values().map { it.displayName }
        binding.spinnerAvatarStyle.adapter =
            ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, styleNames)
        binding.spinnerAvatarStyle.setSelection(AvatarStyle.values().indexOf(prefs.avatarStyle).coerceAtLeast(0))

        val themeNames = AvatarTheme.values().map { it.displayName }
        binding.spinnerAvatarTheme.adapter =
            ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, themeNames)
        binding.spinnerAvatarTheme.setSelection(AvatarTheme.values().indexOf(prefs.avatarTheme).coerceAtLeast(0))

        val refreshPreview = {
            val style = AvatarStyle.values()[binding.spinnerAvatarStyle.selectedItemPosition]
            val theme = AvatarTheme.values()[binding.spinnerAvatarTheme.selectedItemPosition]
            binding.avatarPreview.setAvatarConfig(style, theme)
        }
        refreshPreview()

        val itemSelected = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p0: AdapterView<*>?, p1: View?, p2: Int, p3: Long) = refreshPreview()
            override fun onNothingSelected(p0: AdapterView<*>?) = Unit
        }
        binding.spinnerAvatarStyle.onItemSelectedListener = itemSelected
        binding.spinnerAvatarTheme.onItemSelectedListener = itemSelected
    }

    private fun setupVoiceBiometricSection(app: UltronApplication) {
        val prefs = app.prefs
        val vp = app.voicePrintManager

        binding.switchVoiceLock.isChecked = prefs.voiceLockEnabled
        binding.seekVoiceThreshold.progress = (prefs.voiceMatchThreshold - 55).coerceIn(0, 35)
        updateVoiceThresholdLabel()
        refreshVoiceEnrollStatus(vp)

        binding.seekVoiceThreshold.setOnSeekBarChangeListener(simpleSeekListener {
            updateVoiceThresholdLabel()
        })

        binding.btnRecordVoiceSample.setOnClickListener {
            if (recordingBusy) return@setOnClickListener
            if (!hasMicPerm()) {
                Toast.makeText(this, "Pehle Dashboard par Mic permission allow karo.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            recordEnrollmentSample(app)
        }

        binding.btnTestVoiceLock.setOnClickListener {
            if (recordingBusy) return@setOnClickListener
            if (!vp.isEnrolled()) {
                Toast.makeText(this, "Pehle 3 baar 'Hey Ultron' record karke voice enroll karo.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (!hasMicPerm()) {
                Toast.makeText(this, "Mic permission allow karo.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            testVoiceMatch(app)
        }

        binding.btnResetVoicePrint.setOnClickListener {
            vp.resetEnrollment()
            prefs.voiceLockEnabled = false
            binding.switchVoiceLock.isChecked = false
            refreshVoiceEnrollStatus(vp)
            UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_SYNC_CONFIG)
            Toast.makeText(this, "Voiceprint reset kar diya gaya.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun recordEnrollmentSample(app: UltronApplication) {
        val vp = app.voicePrintManager
        recordingBusy = true
        val sampleNumber = if (vp.isEnrolled()) 1 else (vp.pendingSampleCount() + 1)
        if (vp.isEnrolled()) vp.resetEnrollment()

        binding.btnRecordVoiceSample.isEnabled = false
        binding.btnRecordVoiceSample.text = "SPEAK NOW..."
        binding.tvVoiceEnrollStatus.text =
            "🎙️ Recording Sample $sampleNumber/${VoicePrintManager.REQUIRED_SAMPLES} — Abhi bolo: \"Hey Ultron\""
        binding.avatarPreview.setUltronState(UltronState.LISTENING)

        UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_HOLD_MIC_FOR_ENROLL)

        lifecycleScope.launch {
            try {
                delay(220L) // allow core service to release mic cleanly
                val pcm = vp.recordClip(2200L) { level ->
                    runOnUiThread { binding.avatarPreview.setAudioRms(level) }
                }
                if (pcm == null) {
                    binding.tvVoiceEnrollStatus.text = "Mic busy ya permission error. Dobara try karo."
                } else {
                    val (ok, msg) = vp.addEnrollmentSample(pcm)
                    binding.tvVoiceEnrollStatus.text = msg
                    if (ok && vp.isEnrolled()) {
                        app.prefs.voiceLockEnabled = true
                        binding.switchVoiceLock.isChecked = true
                        Toast.makeText(this@SettingsActivity, "Voice Lock Activated!", Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                binding.avatarPreview.setAudioRms(0f)
                binding.avatarPreview.setUltronState(UltronState.IDLE)
                binding.btnRecordVoiceSample.isEnabled = true
                refreshVoiceEnrollStatus(vp, keepMessage = true)
                recordingBusy = false
                UltronCoreService.dispatchAction(this@SettingsActivity, UltronCoreService.ACTION_RELEASE_MIC_AFTER_ENROLL)
            }
        }
    }

    private fun testVoiceMatch(app: UltronApplication) {
        val vp = app.voicePrintManager
        recordingBusy = true
        binding.btnTestVoiceLock.isEnabled = false
        binding.tvVoiceEnrollStatus.text = "🎙️ Testing Voice Lock — Bolo: \"Hey Ultron\" (apni ya kisi aur ki awaaz mein)"
        binding.avatarPreview.setUltronState(UltronState.LISTENING)

        UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_HOLD_MIC_FOR_ENROLL)

        lifecycleScope.launch {
            try {
                delay(220L)
                val pcm = vp.recordClip(2200L) { level ->
                    runOnUiThread { binding.avatarPreview.setAudioRms(level) }
                }
                if (pcm == null) {
                    binding.tvVoiceEnrollStatus.text = "Audio record nahi ho paya."
                } else {
                    val threshold = 55 + binding.seekVoiceThreshold.progress
                    val res = vp.verifyOwner(pcm, threshold)
                    val verdict = if (res.matched) "✅ OWNER VERIFIED!" else "⛔ UNKNOWN VOICE BLOCKED"
                    binding.tvVoiceEnrollStatus.text =
                        "$verdict — Total: ${res.combinedScore}% (Voice: ${res.speakerScore}%, Pitch: ${res.pitchScore}%, Required: $threshold%)"
                }
            } finally {
                binding.avatarPreview.setAudioRms(0f)
                binding.avatarPreview.setUltronState(UltronState.IDLE)
                binding.btnTestVoiceLock.isEnabled = true
                recordingBusy = false
                UltronCoreService.dispatchAction(this@SettingsActivity, UltronCoreService.ACTION_RELEASE_MIC_AFTER_ENROLL)
            }
        }
    }

    private fun refreshVoiceEnrollStatus(vp: VoicePrintManager, keepMessage: Boolean = false) {
        if (vp.isEnrolled()) {
            binding.btnRecordVoiceSample.text = "RE-ENROLL (3/3)"
            if (!keepMessage) {
                binding.tvVoiceEnrollStatus.text =
                    "✅ Owner Voiceprint Enrolled! Enable switch below & turn ON 'Hey Ultron' on Dashboard."
            }
        } else {
            val pending = vp.pendingSampleCount()
            binding.btnRecordVoiceSample.text = "RECORD (${pending + 1}/3)"
            if (!keepMessage) {
                binding.tvVoiceEnrollStatus.text =
                    "Status: $pending/3 samples recorded — Tap RECORD & say \"Hey Ultron\" 3 times."
            }
        }
    }

    private fun updateVoiceThresholdLabel() {
        val threshold = 55 + binding.seekVoiceThreshold.progress
        binding.tvThresholdLabel.text = "Voice Lock Strictness: $threshold% (Higher = Stricter)"
    }

    private fun setupCustomCommandsSection(app: UltronApplication) {
        val typeLabels = CustomCommandType.values().map { it.label }
        binding.spinnerCustomType.adapter =
            ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, typeLabels)

        binding.btnAddCustomCommand.setOnClickListener {
            val trigger = binding.etCustomTrigger.text.toString().trim()
            val payload = binding.etCustomPayload.text.toString().trim()
            val type = CustomCommandType.values()[binding.spinnerCustomType.selectedItemPosition]
            if (trigger.isEmpty() || payload.isEmpty()) {
                Toast.makeText(this, "Trigger phrase aur action dono daalo.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            app.customCommandManager.addCommand(trigger, type, payload)
            binding.etCustomTrigger.setText("")
            binding.etCustomPayload.setText("")
            renderCustomCommands(app)
            Toast.makeText(this, "Custom command '$trigger' add ho gaya!", Toast.LENGTH_SHORT).show()
        }

        renderCustomCommands(app)
    }

    private fun renderCustomCommands(app: UltronApplication) {
        val container = binding.customCommandsContainer
        container.removeAllViews()
        val list = app.customCommandManager.getAll()
        if (list.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Abhi koi custom command nahi hai. Upar apna pehla shortcut banao!"
                textSize = 12f
                setTextColor(getColor(R.color.ultron_text_secondary))
            }
            container.addView(emptyTv)
            return
        }

        val inflater = LayoutInflater.from(this)
        for (cmd in list) {
            val row = inflater.inflate(R.layout.item_custom_command, container, false)
            row.findViewById<TextView>(R.id.tvCmdTrigger).text =
                "\"${cmd.triggerPhrase}\"  •  ${cmd.type.name}"
            row.findViewById<TextView>(R.id.tvCmdPayload).text = cmd.payload
            row.findViewById<Button>(R.id.btnRunCmd).setOnClickListener {
                UltronCoreService.dispatchAction(
                    this,
                    UltronCoreService.ACTION_EXECUTE_TEXT,
                    cmd.triggerPhrase
                )
                Toast.makeText(this, "Running '${cmd.triggerPhrase}'...", Toast.LENGTH_SHORT).show()
            }
            row.findViewById<ImageButton>(R.id.btnDeleteCmd).setOnClickListener {
                app.customCommandManager.removeById(cmd.id)
                renderCustomCommands(app)
            }
            container.addView(row)
        }
    }

    private fun setupBrainAndVoiceSection(prefs: UltronPreferences) {
        binding.spinnerModel.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            UltronPreferences.SUPPORTED_MODELS
        )
        binding.spinnerModel.setSelection(
            UltronPreferences.SUPPORTED_MODELS.indexOf(prefs.geminiModel).coerceAtLeast(0)
        )

        val langLabels = UltronPreferences.SUPPORTED_LANGUAGES.map { it.second }
        binding.spinnerLanguage.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            langLabels
        )
        binding.spinnerLanguage.setSelection(
            UltronPreferences.SUPPORTED_LANGUAGES.indexOfFirst { it.first == prefs.languageTag }.coerceAtLeast(0)
        )

        binding.etApiKey.setText(prefs.geminiApiKey)
        binding.etUserName.setText(prefs.userName)
        binding.etWakeWords.setText(prefs.wakeWordsRaw)
        binding.switchVision.isChecked = prefs.visionFallbackEnabled
        binding.switchPaymentConfirm.isChecked = prefs.paymentConfirmRequired
        binding.switchAutoAnnounce.isChecked = prefs.autoAnnounceNotifications

        binding.seekPitch.progress = ((prefs.voicePitch - 0.5f) * 100f).toInt().coerceIn(0, 150)
        binding.seekRate.progress = ((prefs.voiceRate - 0.5f) * 100f).toInt().coerceIn(0, 150)
        updateVoiceLabels()

        binding.seekPitch.setOnSeekBarChangeListener(simpleSeekListener { updateVoiceLabels() })
        binding.seekRate.setOnSeekBarChangeListener(simpleSeekListener { updateVoiceLabels() })

        binding.btnSaveSettings.setOnClickListener {
            saveConfig()
            Toast.makeText(this, "Ultron 2.0 Core configuration saved!", Toast.LENGTH_SHORT).show()
        }

        binding.btnTestVoice.setOnClickListener {
            saveConfig()
            UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_TEST_VOICE)
        }
    }

    private fun setupMemoryBank(app: UltronApplication) {
        binding.btnAddMemory.setOnClickListener {
            val fact = binding.etNewMemory.text.toString().trim()
            if (fact.isNotEmpty()) {
                app.memoryManager.addMemory(fact)
                binding.etNewMemory.setText("")
                renderMemoryBank(app)
            }
        }
        renderMemoryBank(app)
    }

    private fun saveConfig() {
        val prefs = UltronApplication.instance.prefs
        prefs.avatarStyle = AvatarStyle.values()[binding.spinnerAvatarStyle.selectedItemPosition]
        prefs.avatarTheme = AvatarTheme.values()[binding.spinnerAvatarTheme.selectedItemPosition]
        prefs.voiceLockEnabled = binding.switchVoiceLock.isChecked
        prefs.voiceMatchThreshold = 55 + binding.seekVoiceThreshold.progress
        prefs.geminiApiKey = binding.etApiKey.text.toString()
        prefs.geminiModel = UltronPreferences.SUPPORTED_MODELS[binding.spinnerModel.selectedItemPosition]
        prefs.languageTag = UltronPreferences.SUPPORTED_LANGUAGES[binding.spinnerLanguage.selectedItemPosition].first
        prefs.userName = binding.etUserName.text.toString()
        prefs.wakeWordsRaw = binding.etWakeWords.text.toString()
        prefs.visionFallbackEnabled = binding.switchVision.isChecked
        prefs.paymentConfirmRequired = binding.switchPaymentConfirm.isChecked
        prefs.autoAnnounceNotifications = binding.switchAutoAnnounce.isChecked
        prefs.voicePitch = 0.5f + (binding.seekPitch.progress / 100f)
        prefs.voiceRate = 0.5f + (binding.seekRate.progress / 100f)

        UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_SYNC_CONFIG)
    }

    private fun updateVoiceLabels() {
        val pitch = 0.5f + (binding.seekPitch.progress / 100f)
        val rate = 0.5f + (binding.seekRate.progress / 100f)
        binding.tvPitchLabel.text = String.format(Locale.US, "Ultron Voice Pitch: %.2f", pitch)
        binding.tvRateLabel.text = String.format(Locale.US, "Speech Speed: %.2f", rate)
    }

    private fun renderMemoryBank(app: UltronApplication) {
        val container = binding.memoryListContainer
        container.removeAllViews()

        val memories = app.memoryManager.getAllMemories()
        if (memories.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Koi personal memory ya UPI payee saved nahi hai. Upar add karo ya voice se bolo 'Ultron yaad rakhna...'"
                textSize = 12f
                setTextColor(getColor(R.color.ultron_text_secondary))
            }
            container.addView(emptyTv)
            return
        }

        val inflater = LayoutInflater.from(this)
        for (item in memories) {
            val row = inflater.inflate(R.layout.item_memory, container, false)
            row.findViewById<TextView>(R.id.tvMemoryText).text = item.fact
            row.findViewById<ImageButton>(R.id.btnDeleteMemory).setOnClickListener {
                app.memoryManager.removeMemoryById(item.id)
                renderMemoryBank(app)
            }
            container.addView(row)
        }
    }

    private fun hasMicPerm(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun simpleSeekListener(onChanged: () -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = onChanged()
        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
    }
}
