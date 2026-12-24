package com.lapp.unlockai.ui

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.lapp.unlockai.R

data class ChatMessage(
    val isUser: Boolean,
    val text: String,
    val label: String,
    val meta: String,
    val canCopy: Boolean = false
)

class ChatBubbleAdapter(
    @param:LayoutRes private val headerLayoutRes: Int = 0,
    private val messages: MutableList<ChatMessage>,
    private val onBindHeader: ((View) -> Unit)? = null,
    private val onCopyReply: (String) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val hasHeader: Boolean
        get() = headerLayoutRes != 0

    private val headerOffset: Int
        get() = if (hasHeader) 1 else 0

    fun appendMessage(message: ChatMessage): Int {
        messages.add(message)
        val msgIndex = messages.size - 1
        notifyItemInserted(msgIndex + headerOffset)
        return msgIndex
    }

    fun updateMessage(msgIndex: Int, updated: ChatMessage) {
        if (msgIndex in messages.indices) {
            messages[msgIndex] = updated
            notifyItemChanged(msgIndex + headerOffset)
        }
    }

    fun hasConversationMessages(): Boolean = messages.size > 1

    fun resetToStarter(starter: ChatMessage) {
        messages.clear()
        messages.add(starter)
        notifyDataSetChanged()
    }

    fun refreshHeader() {
        if (hasHeader) {
            notifyItemChanged(0)
        }
    }

    override fun getItemCount(): Int = messages.size + headerOffset

    override fun getItemViewType(position: Int): Int {
        if (hasHeader && position == 0) return TYPE_HEADER
        return if (messages[position - headerOffset].isUser) TYPE_USER else TYPE_ASSISTANT
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderHolder(inflater.inflate(headerLayoutRes, parent, false))
            TYPE_USER -> UserHolder(inflater.inflate(R.layout.item_message_user, parent, false))
            else -> AssistantHolder(
                inflater.inflate(R.layout.item_message_assistant, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is HeaderHolder -> holder.bind()
            is UserHolder -> holder.bind(messages[position - headerOffset])
            is AssistantHolder -> holder.bind(messages[position - headerOffset])
        }
    }

    private inner class HeaderHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        fun bind() {
            onBindHeader?.invoke(itemView)
        }
    }

    private class UserHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvText: TextView = itemView.findViewById(R.id.tv_user_text)
        private val tvMeta: TextView = itemView.findViewById(R.id.tv_user_meta)

        fun bind(msg: ChatMessage) {
            tvText.text = msg.text
            tvMeta.text = msg.meta
        }
    }

    private inner class AssistantHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val card: View = itemView.findViewById(R.id.assistant_bubble_card)
        private val tvLabel: TextView = itemView.findViewById(R.id.tv_assistant_label)
        private val tvText: TextView = itemView.findViewById(R.id.tv_assistant_text)
        private val tvMetrics: TextView = itemView.findViewById(R.id.tv_assistant_metrics)
        private val tvCopyReply: TextView = itemView.findViewById(R.id.tv_copy_reply)

        fun bind(msg: ChatMessage) {
            tvLabel.text = msg.label
            tvText.text = msg.text
            tvMetrics.text = msg.meta

            if (msg.canCopy) {
                tvCopyReply.visibility = View.VISIBLE
                tvCopyReply.setOnClickListener { onCopyReply(msg.text) }
                card.setOnLongClickListener {
                    onCopyReply(msg.text)
                    true
                }
            } else {
                tvCopyReply.visibility = View.GONE
                tvCopyReply.setOnClickListener(null)
                card.setOnLongClickListener(null)
            }
        }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_USER = 1
        private const val TYPE_ASSISTANT = 2
    }
}

object UiChipHelper {

    fun createPillChip(
        context: Context,
        label: String,
        selected: Boolean,
        addEndMargin: Boolean
    ): TextView {
        val density = context.resources.displayMetrics.density
        val padH = (14 * density).toInt()
        val padV = (7 * density).toInt()
        val gap = (8 * density).toInt()
        val minH = (34 * density).toInt()

        return TextView(context).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            minHeight = minH
            setPadding(padH, padV, padH, padV)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                if (addEndMargin) {
                    marginEnd = gap
                }
            }
            applyChipSelected(this, selected)
        }
    }

    fun createCompactPillChip(
        context: Context,
        label: String,
        addEndMargin: Boolean
    ): TextView {
        val density = context.resources.displayMetrics.density
        val padH = (11 * density).toInt()
        val padV = (4 * density).toInt()
        val gap = (6 * density).toInt()
        val minH = (26 * density).toInt()

        return TextView(context).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            minHeight = minH
            setPadding(padH, padV, padH, padV)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                if (addEndMargin) {
                    marginEnd = gap
                }
            }
            applyChipSelected(this, selected = false)
        }
    }

    fun populatePresetChips(
        container: LinearLayout,
        presets: List<PromptPreset>,
        onClick: (PromptPreset) -> Unit
    ): List<Pair<PromptPreset, TextView>> {
        val ctx = container.context
        container.removeAllViews()
        val pairs = mutableListOf<Pair<PromptPreset, TextView>>()
        presets.forEachIndexed { index, preset ->
            val chip = createPillChip(
                context = ctx,
                label = preset.name,
                selected = false,
                addEndMargin = index < presets.size - 1
            )
            chip.setOnClickListener { onClick(preset) }
            pairs.add(preset to chip)
            container.addView(chip)
        }
        return pairs
    }

    fun applyChipSelected(chip: TextView, selected: Boolean) {
        val ctx = chip.context
        chip.typeface = if (selected) {
            Typeface.create("sec", Typeface.BOLD)
        } else {
            Typeface.create("sec", Typeface.NORMAL)
        }
        chip.setBackgroundResource(
            if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip_unselected
        )
        chip.setTextColor(
            ContextCompat.getColor(
                ctx,
                if (selected) R.color.notisum_user_bubble_text else R.color.notisum_primary_text
            )
        )
    }
}
