package com.example.qwenvoice

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

class ConversationAdapter :
    ListAdapter<ConversationMessage, ConversationAdapter.MessageViewHolder>(DIFF_CALLBACK) {

    companion object {
        private const val VIEW_TYPE_USER = 0
        private const val VIEW_TYPE_ASSISTANT = 1

        val DIFF_CALLBACK = object : DiffUtil.ItemCallback<ConversationMessage>() {
            override fun areItemsTheSame(a: ConversationMessage, b: ConversationMessage) = a.id == b.id
            override fun areContentsTheSame(a: ConversationMessage, b: ConversationMessage) = a == b
        }
    }

    override fun getItemViewType(position: Int): Int {
        return if (getItem(position).role == ConversationMessage.Role.USER) VIEW_TYPE_USER else VIEW_TYPE_ASSISTANT
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MessageViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val view = inflater.inflate(R.layout.item_message, parent, false)
        return MessageViewHolder(view, viewType == VIEW_TYPE_USER)
    }

    override fun onBindViewHolder(holder: MessageViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class MessageViewHolder(itemView: View, private val isUser: Boolean) :
        RecyclerView.ViewHolder(itemView) {

        private val userContainer: View = itemView.findViewById(R.id.userContainer)
        private val assistantContainer: View = itemView.findViewById(R.id.assistantContainer)
        private val userText: TextView = itemView.findViewById(R.id.tvUserText)
        private val assistantText: TextView = itemView.findViewById(R.id.tvAssistantText)
        private val streamingIndicator: View = itemView.findViewById(R.id.streamingIndicator)

        fun bind(msg: ConversationMessage) {
            if (isUser) {
                userContainer.visibility = View.VISIBLE
                assistantContainer.visibility = View.GONE
                userText.text = msg.text
            } else {
                userContainer.visibility = View.GONE
                assistantContainer.visibility = View.VISIBLE
                assistantText.text = if (msg.text.isEmpty() && msg.isStreaming) "..." else msg.text
                streamingIndicator.visibility = if (msg.isStreaming) View.VISIBLE else View.GONE
            }
        }
    }
}
