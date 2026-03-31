package com.example.qwenvoice

import android.Manifest
import androidx.annotation.RequiresPermission
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.UUID

enum class AppState {
    IDLE,           // ready to speak
    RECORDING,      // user is speaking, streaming audio
    PROCESSING,     // audio committed, waiting for response
    PLAYING,        // playing back assistant audio
    ERROR           // something went wrong
}

class MainViewModel : ViewModel() {

    // --- Public state ---

    private val _state = MutableLiveData(AppState.IDLE)
    val state: LiveData<AppState> = _state

    private val _statusText = MutableLiveData("按住麦克风开始说话")
    val statusText: LiveData<String> = _statusText

    private val _messages = MutableLiveData<List<ConversationMessage>>(emptyList())
    val messages: LiveData<List<ConversationMessage>> = _messages

    private val _errorEvent = MutableLiveData<String?>()
    val errorEvent: LiveData<String?> = _errorEvent

    // --- Config (set from Activity via SharedPreferences) ---
    var apiKey: String = ""
    var model: String = QwenOmniClient.DEFAULT_MODEL
    var voice: String = QwenOmniClient.DEFAULT_VOICE
    var systemPrompt: String = QwenOmniClient.DEFAULT_SYSTEM_PROMPT
    var outputSampleRate: Int = QwenOmniClient.OUTPUT_SAMPLE_RATE

    // --- Private ---
    private val audioRecorder = AudioRecorder()
    private val audioPlayer = AudioPlayer(QwenOmniClient.OUTPUT_SAMPLE_RATE)

    init {
        audioPlayer.prepare()
    }

    private var currentClient: QwenOmniClient? = null
    private var recordingJob: Job? = null
    private var eventJob: Job? = null

    // Accumulate full conversation history (text only) for multi-turn context
    private val history = mutableListOf<ConversationMessage>()

    // IDs for in-progress messages
    private var currentUserMsgId: String? = null
    private var currentAssistantMsgId: String? = null

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun startSpeaking() {
        if (apiKey.isBlank()) {
            _errorEvent.value = "请先在设置中填写 DashScope API Key"
            return
        }
        if (_state.value == AppState.RECORDING) return

        // Cancel any pending previous session
        eventJob?.cancel()
        recordingJob?.cancel()
        currentClient?.disconnect()
        currentClient = null

        // Flush audio if assistant was mid-response
        if (_state.value == AppState.PLAYING || _state.value == AppState.PROCESSING) {
            audioPlayer.flush()
        }

        // Snapshot history for this turn
        val historySnapshot = history.toList()

        // Add placeholder user message
        val userMsgId = UUID.randomUUID().toString()
        currentUserMsgId = userMsgId
        val userMsg = ConversationMessage(userMsgId, ConversationMessage.Role.USER, "🎤 ...", isStreaming = true)
        appendMessage(userMsg)

        // Connect
        val client = QwenOmniClient(apiKey, model, voice, systemPrompt)
        currentClient = client
        client.connect(historySnapshot)

        // Collect events
        eventJob = viewModelScope.launch(Dispatchers.Main) {
            client.events.collect { event -> handleEvent(event) }
        }

        // Start recording
        setState(AppState.RECORDING, "正在听您说话...")
        recordingJob = viewModelScope.launch(Dispatchers.IO) {
            audioRecorder.startRecording().collect { chunk ->
                client.sendAudio(chunk)
            }
        }
    }

    fun stopSpeaking() {
        if (_state.value != AppState.RECORDING) return

        audioRecorder.stopRecording()
        recordingJob?.cancel()
        recordingJob = null

        currentClient?.commitUserInput()
        setState(AppState.PROCESSING, "处理中...")
    }

    fun clearHistory() {
        history.clear()
        _messages.value = emptyList()
        setState(AppState.IDLE, "按住麦克风开始说话")
    }

    override fun onCleared() {
        super.onCleared()
        audioRecorder.stopRecording()
        currentClient?.disconnect()
        audioPlayer.release()
    }

    // ------------------------------------------------------------------
    // Event handler
    // ------------------------------------------------------------------

    private fun handleEvent(event: QwenEvent) {
        when (event) {
            is QwenEvent.SessionStarted -> {
                // WebSocket connected and task running – nothing visible to user
            }

            is QwenEvent.InputTranscript -> {
                // Update the user message bubble with actual transcription
                updateMessage(currentUserMsgId, event.text, streaming = false)
            }

            is QwenEvent.AssistantTextDelta -> {
                if (_state.value != AppState.PLAYING) {
                    setState(AppState.PLAYING, "回复中...")
                    // Create assistant message bubble on first delta
                    if (currentAssistantMsgId == null) {
                        val id = UUID.randomUUID().toString()
                        currentAssistantMsgId = id
                        appendMessage(ConversationMessage(id, ConversationMessage.Role.ASSISTANT, "", isStreaming = true))
                    }
                }
                appendTextToMessage(currentAssistantMsgId, event.delta)
            }

            is QwenEvent.AudioDelta -> {
                audioPlayer.enqueue(event.pcm)
            }

            is QwenEvent.TurnFinished -> {
                // Freeze messages
                updateMessage(currentUserMsgId, streaming = false)
                updateMessage(currentAssistantMsgId, streaming = false)

                // Save to history
                findMessage(currentUserMsgId)?.let {
                    if (it.text.isNotBlank() && it.text != "🎤 ...") history.add(it.copy())
                }
                findMessage(currentAssistantMsgId)?.let {
                    if (it.text.isNotBlank()) history.add(it.copy())
                }

                currentUserMsgId = null
                currentAssistantMsgId = null
                currentClient = null
                eventJob?.cancel()

                setState(AppState.IDLE, "按住麦克风开始说话")
            }

            is QwenEvent.SessionError -> {
                _errorEvent.value = event.message
                setState(AppState.ERROR, "发生错误，请重试")
                cleanup()
            }

            is QwenEvent.SessionClosed -> {
                if (_state.value == AppState.RECORDING || _state.value == AppState.PROCESSING) {
                    setState(AppState.ERROR, "连接断开，请重试")
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun setState(state: AppState, text: String) {
        _state.value = state
        _statusText.value = text
    }

    private fun appendMessage(msg: ConversationMessage) {
        val current = _messages.value.orEmpty().toMutableList()
        current.add(msg)
        _messages.value = current
    }

    private fun updateMessage(id: String?, newText: String? = null, streaming: Boolean? = null) {
        id ?: return
        val current = _messages.value.orEmpty().toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx != -1) {
            val msg = current[idx]
            current[idx] = msg.copy(
                text = newText ?: msg.text,
                isStreaming = streaming ?: msg.isStreaming
            )
            _messages.value = current
        }
    }

    private fun appendTextToMessage(id: String?, delta: String) {
        id ?: return
        val current = _messages.value.orEmpty().toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx != -1) {
            val msg = current[idx]
            current[idx] = msg.copy(text = msg.text + delta)
            _messages.value = current
        }
    }

    private fun findMessage(id: String?): ConversationMessage? {
        id ?: return null
        return _messages.value?.firstOrNull { it.id == id }
    }

    private fun cleanup() {
        audioRecorder.stopRecording()
        recordingJob?.cancel()
        eventJob?.cancel()
        currentClient?.disconnect()
        currentClient = null
        currentUserMsgId = null
        currentAssistantMsgId = null
    }
}
