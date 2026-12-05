package com.ultron.ai.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.widget.ArrayAdapter
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.ultron.ai.R
import com.ultron.ai.UltronApplication
import com.ultron.ai.data.UltronPreferences
import com.ultron.ai.databinding.ActivitySettingsBinding
import com.ultron.ai.service.UltronCoreService
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val app = UltronApplication.instance
        val prefs = app.prefs

        binding.btnBack.setOnClickListener { finish() }

        // Populate Gemini model spinner
        val modelAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            UltronPreferences.SUPPORTED_MODELS
        )
        binding.spinnerModel.adapter = modelAdapter
        val modelIdx = UltronPreferences.SUPPORTED_MODELS.indexOf(prefs.geminiModel).coerceAtLeast(0)
        binding.spinnerModel.setSelection(modelIdx)

        // Populate Language spinner
        val langLabels = UltronPreferences.SUPPORTED_LANGUAGES.map { it.second }
        val langAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            langLabels
        )
        binding.spinnerLanguage.adapter = langAdapter
        val langIdx = UltronPreferences.SUPPORTED_LANGUAGES
            .indexOfFirst { it.first == prefs.languageTag }
            .coerceAtLeast(0)
        binding.spinnerLanguage.setSelection(langIdx)

        // Load saved values
        binding.etApiKey.setText(prefs.geminiApiKey)
        binding.etUserName.setText(prefs.userName)
        binding.etWakeWords.setText(prefs.wakeWordsRaw)
        binding.switchVision.isChecked = prefs.visionFallbackEnabled
        binding.switchAutoAnnounce.isChecked = prefs.autoAnnounceNotifications

        val pitchProgress = ((prefs.voicePitch - 0.5f) * 100f).toInt().coerceIn(0, 150)
        val rateProgress = ((prefs.voiceRate - 0.5f) * 100f).toInt().coerceIn(0, 150)
        binding.seekPitch.progress = pitchProgress
        binding.seekRate.progress = rateProgress
        updateVoiceLabels()

        binding.seekPitch.setOnSeekBarChangeListener(simpleSeekListener { updateVoiceLabels() })
        binding.seekRate.setOnSeekBarChangeListener(simpleSeekListener { updateVoiceLabels() })

        binding.btnSaveSettings.setOnClickListener {
            saveConfig()
            Toast.makeText(this, "Ultron Core configuration saved!", Toast.LENGTH_SHORT).show()
        }

        binding.btnTestVoice.setOnClickListener {
            saveConfig()
            UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_TEST_VOICE)
        }

        binding.btnAddMemory.setOnClickListener {
            val fact = binding.etNewMemory.text.toString().trim()
            if (fact.isNotEmpty()) {
                app.memoryManager.addMemory(fact)
                binding.etNewMemory.setText("")
                renderMemoryBank()
            }
        }

        renderMemoryBank()
    }

    private fun saveConfig() {
        val prefs = UltronApplication.instance.prefs
        prefs.geminiApiKey = binding.etApiKey.text.toString()
        prefs.geminiModel = UltronPreferences.SUPPORTED_MODELS[binding.spinnerModel.selectedItemPosition]
        prefs.languageTag = UltronPreferences.SUPPORTED_LANGUAGES[binding.spinnerLanguage.selectedItemPosition].first
        prefs.userName = binding.etUserName.text.toString()
        prefs.wakeWordsRaw = binding.etWakeWords.text.toString()
        prefs.visionFallbackEnabled = binding.switchVision.isChecked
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

    private fun renderMemoryBank() {
        val memoryManager = UltronApplication.instance.memoryManager
        val container = binding.memoryListContainer
        container.removeAllViews()

        val memories = memoryManager.getAllMemories()
        if (memories.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Koi personal memory saved nahi hai. Upar add karo ya voice se bolo: 'Ultron yaad rakhna...'"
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
                memoryManager.removeMemoryById(item.id)
                renderMemoryBank()
            }
            container.addView(row)
        }
    }

    private fun simpleSeekListener(onChanged: () -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = onChanged()
        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
    }
}
