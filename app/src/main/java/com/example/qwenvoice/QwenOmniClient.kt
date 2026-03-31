package com.example.qwenvoice

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

// ---------------------------------------------------------------------------
// Events emitted by QwenOmniClient to the ViewModel
// ---------------------------------------------------------------------------
sealed class QwenEvent {
    object SessionStarted : QwenEvent()
    data class InputTranscript(val text: String) : QwenEvent()
    data class AssistantTextDelta(val delta: String) : QwenEvent()
    data class AudioDelta(val pcm: ByteArray) : QwenEvent()
    object TurnFinished : QwenEvent()
    data class SessionError(val message: String) : QwenEvent()
    object SessionClosed : QwenEvent()
}

/**
 * Manages one WebSocket session with DashScope Qwen Omni Realtime API.
 *
 * One instance per user turn:
 *  1. connect()
 *  2. sendAudio(chunk) while user speaks
 *  3. commitUserInput() when user stops speaking
 *  4. collect events until TurnFinished
 *  5. disconnect()
 *
 * DashScope WebSocket endpoint:
 *   wss://dashscope.aliyuncs.com/api-ws/v1/inference/
 *
 * See: https://help.aliyun.com/document_detail/2712523.html
 */
class QwenOmniClient(
    private val apiKey: String,
    private val model: String = DEFAULT_MODEL,
    private val voice: String = DEFAULT_VOICE,
    private val systemPrompt: String = DEFAULT_SYSTEM_PROMPT
) {
    companion object {
        const val DEFAULT_MODEL = "qwen-omni-turbo"
        const val DEFAULT_VOICE = "Chelsie"
        const val DEFAULT_SYSTEM_PROMPT = "你是一个友好的AI助手，请尽量用简洁口语化的语言回答问题。"

        // Input audio spec
        const val INPUT_SAMPLE_RATE = 16000

        // Output audio spec (DashScope TTS default)
        const val OUTPUT_SAMPLE_RATE = 24000
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)   // no read timeout for streaming
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private var ws: WebSocket? = null
    private var taskId: String = ""

    private val _events = Channel<QwenEvent>(capacity = Channel.UNLIMITED)
    val events: Flow<QwenEvent> = _events.receiveAsFlow()

    /** Establish WebSocket and send run-task to start a conversation turn. */
    fun connect(history: List<ConversationMessage> = emptyList()) {
        taskId = UUID.randomUUID().toString()

        val request = Request.Builder()
            .url("wss://dashscope.aliyuncs.com/api-ws/v1/inference/")
            .addHeader("Authorization", "Bearer $apiKey")
            .build()

        ws = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                sendRunTask(history)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                parseTextFrame(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val data = bytes.toByteArray()
                if (data.isNotEmpty()) {
                    _events.trySend(QwenEvent.AudioDelta(data))
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val msg = response?.let { "${it.code} ${it.message}: " }.orEmpty() + (t.message ?: "unknown error")
                _events.trySend(QwenEvent.SessionError(msg))
                _events.trySend(QwenEvent.SessionClosed)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                _events.trySend(QwenEvent.SessionClosed)
            }
        })
    }

    private fun sendRunTask(history: List<ConversationMessage>) {
        val messages = JSONArray()
        // System prompt
        messages.put(JSONObject().apply {
            put("role", "system")
            put("content", systemPrompt)
        })
        // Prior turns
        for (msg in history) {
            messages.put(JSONObject().apply {
                put("role", if (msg.role == ConversationMessage.Role.USER) "user" else "assistant")
                put("content", msg.text)
            })
        }

        val payload = JSONObject().apply {
            put("task_group", "audio")
            put("task", "omni-realtime")
            put("function", "chat")
            put("model", model)
            put("parameters", JSONObject().apply {
                put("audio", JSONObject().apply {
                    put("format", "pcm")
                    put("sample_rate", OUTPUT_SAMPLE_RATE)
                    put("voice", voice)
                })
                // Let the model detect end of speech after commit
                put("auto_end_of_speech", false)
            })
            put("input", JSONObject().apply {
                put("messages", messages)
            })
        }

        val frame = JSONObject().apply {
            put("header", JSONObject().apply {
                put("action", "run-task")
                put("task-id", taskId)
                put("streaming", "duplex")
            })
            put("payload", payload)
        }
        ws?.send(frame.toString())
    }

    /** Send a raw PCM16 audio chunk (16 kHz mono) to the model. */
    fun sendAudio(pcm: ByteArray) {
        ws?.send(pcm.toByteString())
    }

    /**
     * Commit the user's audio input – signals end of user speech for this turn.
     * After this call, wait for TurnFinished before calling disconnect().
     */
    fun commitUserInput() {
        val frame = JSONObject().apply {
            put("header", JSONObject().apply {
                put("action", "input-task")
                put("task-id", taskId)
                put("streaming", "duplex")
            })
            put("payload", JSONObject().apply {
                put("input", JSONObject())
            })
        }
        ws?.send(frame.toString())
    }

    /** Gracefully close the session. */
    fun disconnect() {
        val frame = JSONObject().apply {
            put("header", JSONObject().apply {
                put("action", "stop-task")
                put("task-id", taskId)
                put("streaming", "duplex")
            })
            put("payload", JSONObject().apply {
                put("input", JSONObject())
            })
        }
        ws?.send(frame.toString())
        ws?.close(1000, "session ended")
        ws = null
    }

    // ------------------------------------------------------------------
    // Frame parsing
    // ------------------------------------------------------------------

    private fun parseTextFrame(raw: String) {
        try {
            val json = JSONObject(raw)
            val header = json.optJSONObject("header") ?: return
            val event = header.optString("event")
            val payload = json.optJSONObject("payload")

            when (event) {
                "task-started" -> _events.trySend(QwenEvent.SessionStarted)

                "result-generated" -> {
                    payload?.optJSONObject("output")?.let { output ->
                        output.optJSONArray("choices")?.let { choices ->
                            if (choices.length() > 0) {
                                val choice = choices.getJSONObject(0)
                                // Support both "delta" (streaming) and "message" (non-streaming)
                                val msg = choice.optJSONObject("delta")
                                    ?: choice.optJSONObject("message")
                                msg?.let { parseMessageContent(it) }
                            }
                        }
                    }
                }

                "task-finished" -> _events.trySend(QwenEvent.TurnFinished)

                "task-failed" -> {
                    val code = header.optString("error_code", "ERR")
                    val message = header.optString("error_message", "Task failed")
                    _events.trySend(QwenEvent.SessionError("[$code] $message"))
                    _events.trySend(QwenEvent.TurnFinished)
                }
            }
        } catch (e: Exception) {
            _events.trySend(QwenEvent.SessionError("Parse error: ${e.message}"))
        }
    }

    private fun parseMessageContent(message: JSONObject) {
        // Content may be a JSON array of typed parts, or a plain string
        val contentArray = message.optJSONArray("content")
        if (contentArray != null) {
            for (i in 0 until contentArray.length()) {
                val part = contentArray.optJSONObject(i) ?: continue
                when (val type = part.optString("type")) {
                    "text" -> {
                        val text = part.optString("text")
                        if (text.isNotEmpty()) _events.trySend(QwenEvent.AssistantTextDelta(text))
                    }
                    "input_transcript" -> {
                        val text = part.optString("text")
                        if (text.isNotEmpty()) _events.trySend(QwenEvent.InputTranscript(text))
                    }
                    // "audio" type signals audio coming as binary frames; nothing to do here
                    else -> { /* ignore other types */ }
                }
            }
        } else {
            // Plain string content
            val text = message.optString("content")
            if (text.isNotEmpty() && text != "null") {
                _events.trySend(QwenEvent.AssistantTextDelta(text))
            }
        }
    }
}
