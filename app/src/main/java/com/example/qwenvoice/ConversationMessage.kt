package com.example.qwenvoice

data class ConversationMessage(
    val id: String,
    val role: Role,
    var text: String,
    var isStreaming: Boolean = false
) {
    enum class Role { USER, ASSISTANT }
}
