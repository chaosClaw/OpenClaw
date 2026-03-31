package com.example.qwenvoice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.qwenvoice.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private val adapter = ConversationAdapter()

    private val requestMicPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startSpeaking()
        } else {
            Toast.makeText(this, "需要麦克风权限才能使用语音功能", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupRecyclerView()
        setupMicButton()
        setupSettingsButton()
        setupClearButton()
        observeViewModel()

        // Load config from SharedPreferences
        loadConfig()

        // Prompt for API key on first launch
        if (viewModel.apiKey.isBlank()) {
            showApiKeyDialog()
        }
    }

    // ------------------------------------------------------------------
    // Setup
    // ------------------------------------------------------------------

    private fun setupRecyclerView() {
        val layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        binding.recyclerView.layoutManager = layoutManager
        binding.recyclerView.adapter = adapter
    }

    private fun setupMicButton() {
        binding.btnMic.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    checkPermissionAndStartSpeaking()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    viewModel.stopSpeaking()
                    true
                }
                else -> false
            }
        }
    }

    private fun setupSettingsButton() {
        binding.btnSettings.setOnClickListener {
            showSettingsDialog()
        }
    }

    private fun setupClearButton() {
        binding.btnClear.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("清空对话")
                .setMessage("确认清空所有对话记录吗？")
                .setPositiveButton("确认") { _, _ -> viewModel.clearHistory() }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    // ------------------------------------------------------------------
    // ViewModel observation
    // ------------------------------------------------------------------

    private fun observeViewModel() {
        viewModel.messages.observe(this) { messages ->
            adapter.submitList(messages.toList()) {
                if (messages.isNotEmpty()) {
                    binding.recyclerView.smoothScrollToPosition(messages.size - 1)
                }
            }
        }

        viewModel.state.observe(this) { state ->
            updateMicButton(state)
        }

        viewModel.statusText.observe(this) { text ->
            binding.tvStatus.text = text
        }

        viewModel.errorEvent.observe(this) { error ->
            error ?: return@observe
            Toast.makeText(this, error, Toast.LENGTH_LONG).show()
            viewModel.errorEvent.value = null
        }
    }

    private fun updateMicButton(state: AppState) {
        when (state) {
            AppState.IDLE -> {
                binding.btnMic.setImageResource(R.drawable.ic_mic)
                binding.btnMic.backgroundTintList = ContextCompat.getColorStateList(this, R.color.mic_idle)
                binding.btnMic.isEnabled = true
                binding.waveAnimation.visibility = View.GONE
            }
            AppState.RECORDING -> {
                binding.btnMic.setImageResource(R.drawable.ic_mic_active)
                binding.btnMic.backgroundTintList = ContextCompat.getColorStateList(this, R.color.mic_recording)
                binding.btnMic.isEnabled = true
                binding.waveAnimation.visibility = View.VISIBLE
            }
            AppState.PROCESSING -> {
                binding.btnMic.setImageResource(R.drawable.ic_mic)
                binding.btnMic.backgroundTintList = ContextCompat.getColorStateList(this, R.color.mic_processing)
                binding.btnMic.isEnabled = false
                binding.waveAnimation.visibility = View.GONE
            }
            AppState.PLAYING -> {
                binding.btnMic.setImageResource(R.drawable.ic_mic)
                binding.btnMic.backgroundTintList = ContextCompat.getColorStateList(this, R.color.mic_playing)
                binding.btnMic.isEnabled = true
                binding.waveAnimation.visibility = View.GONE
            }
            AppState.ERROR -> {
                binding.btnMic.setImageResource(R.drawable.ic_mic)
                binding.btnMic.backgroundTintList = ContextCompat.getColorStateList(this, R.color.mic_idle)
                binding.btnMic.isEnabled = true
                binding.waveAnimation.visibility = View.GONE
            }
        }
    }

    // ------------------------------------------------------------------
    // Permission & speaking
    // ------------------------------------------------------------------

    private fun checkPermissionAndStartSpeaking() {
        when {
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED -> startSpeaking()
            else -> requestMicPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    @androidx.annotation.RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun startSpeaking() {
        viewModel.startSpeaking()
    }

    // ------------------------------------------------------------------
    // Config persistence
    // ------------------------------------------------------------------

    private fun loadConfig() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        viewModel.apiKey = prefs.getString(KEY_API_KEY, "") ?: ""
        viewModel.model = prefs.getString(KEY_MODEL, QwenOmniClient.DEFAULT_MODEL) ?: QwenOmniClient.DEFAULT_MODEL
        viewModel.voice = prefs.getString(KEY_VOICE, QwenOmniClient.DEFAULT_VOICE) ?: QwenOmniClient.DEFAULT_VOICE
        viewModel.systemPrompt = prefs.getString(KEY_SYSTEM_PROMPT, QwenOmniClient.DEFAULT_SYSTEM_PROMPT) ?: QwenOmniClient.DEFAULT_SYSTEM_PROMPT
    }

    private fun saveConfig() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
            putString(KEY_API_KEY, viewModel.apiKey)
            putString(KEY_MODEL, viewModel.model)
            putString(KEY_VOICE, viewModel.voice)
            putString(KEY_SYSTEM_PROMPT, viewModel.systemPrompt)
            apply()
        }
    }

    // ------------------------------------------------------------------
    // Dialogs
    // ------------------------------------------------------------------

    private fun showApiKeyDialog() {
        val input = EditText(this).apply {
            hint = "sk-xxxxxxxxxxxxxxxx"
            setText(viewModel.apiKey)
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("设置 DashScope API Key")
            .setMessage("请前往 https://dashscope.aliyuncs.com 获取 API Key")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val key = input.text.toString().trim()
                if (key.isNotBlank()) {
                    viewModel.apiKey = key
                    saveConfig()
                    Toast.makeText(this, "API Key 已保存", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSettingsDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_settings, null)
        val etApiKey = view.findViewById<EditText>(R.id.etApiKey)
        val etModel = view.findViewById<EditText>(R.id.etModel)
        val etVoice = view.findViewById<EditText>(R.id.etVoice)
        val etSystemPrompt = view.findViewById<EditText>(R.id.etSystemPrompt)

        etApiKey.setText(viewModel.apiKey)
        etModel.setText(viewModel.model)
        etVoice.setText(viewModel.voice)
        etSystemPrompt.setText(viewModel.systemPrompt)

        AlertDialog.Builder(this)
            .setTitle("设置")
            .setView(view)
            .setPositiveButton("保存") { _, _ ->
                viewModel.apiKey = etApiKey.text.toString().trim()
                viewModel.model = etModel.text.toString().trim().ifBlank { QwenOmniClient.DEFAULT_MODEL }
                viewModel.voice = etVoice.text.toString().trim().ifBlank { QwenOmniClient.DEFAULT_VOICE }
                viewModel.systemPrompt = etSystemPrompt.text.toString().trim().ifBlank { QwenOmniClient.DEFAULT_SYSTEM_PROMPT }
                saveConfig()
                Toast.makeText(this, "设置已保存", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    companion object {
        private const val PREFS_NAME = "qwen_voice_prefs"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_MODEL = "model"
        private const val KEY_VOICE = "voice"
        private const val KEY_SYSTEM_PROMPT = "system_prompt"
    }
}
