package com.lapp.unlockai.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.layout.ToolbarLayout
import java.util.Locale

class LocalChatTestActivity : AppCompatActivity() {

    private lateinit var toolbarLayout: ToolbarLayout
    private lateinit var recyclerView: RecyclerView
    private lateinit var inputEditText: EditText
    private lateinit var inputCounterText: TextView
    private lateinit var sendButton: ImageButton
    private lateinit var chatAdapter: ChatBubbleAdapter
    private lateinit var modelClient: LocalModelClient

    private lateinit var currentAdapter: String
    private var isInferring: Boolean = false
    private var connState: LocalModelClient.ConnectionState =
        LocalModelClient.ConnectionState.DISCONNECTED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_local_chat_test)

        currentAdapter = UnlockAiPrefs.getLocalChatAdapter(this)

        toolbarLayout = findViewById(R.id.toolbar_layout)
        toolbarLayout.showNavigationButtonAsBack = true
        toolbarLayout.setNavigationButtonOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }

        recyclerView = findViewById(R.id.chat_recycler_view)
        inputEditText = findViewById(R.id.input_edit_text)
        inputCounterText = findViewById(R.id.tv_input_counter)
        sendButton = findViewById(R.id.btn_send)

        modelClient = LocalModelClient(this)

        setupRecyclerView()
        setupComposer()
        updateSubtitle()

        modelClient.bind { state, _ ->
            connState = state
            updateSubtitle()
        }
    }

    override fun onResume() {
        super.onResume()
        currentAdapter = UnlockAiPrefs.getLocalChatAdapter(this)
        updateSubtitle()
    }

    override fun onDestroy() {
        modelClient.unbind()
        super.onDestroy()
    }

    private fun buildStarterMessage(): ChatMessage {
        return ChatMessage(
            isUser = false,
            text = "当前为本机 MiniCPM 1B 自由对话测试页，不套用任何通知提示词模板。直接发送消息即可验证端侧推理连通性与响应速度；点击右上角「⋮」可切换 LoRA 适配器或清空记录。",
            label = "MiniCPM 1B · 自由对话就绪",
            meta = "长按或点击右下角按钮可复制模型回复"
        )
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        menu.findItem(R.id.action_chat_settings)?.title = getString(R.string.action_local_chat_settings)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val enabled = !isInferring
        menu.findItem(R.id.action_chat_settings)?.isEnabled = enabled
        menu.findItem(R.id.action_clear_chat)?.isEnabled = enabled
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_chat_settings -> {
                val intent = Intent(this, TestChatSettingsActivity::class.java).apply {
                    putExtra(
                        TestChatSettingsActivity.EXTRA_CHAT_MODE,
                        TestChatSettingsActivity.MODE_LOCAL_CHAT
                    )
                }
                startActivity(intent)
                true
            }
            R.id.action_clear_chat -> {
                handleClearChatClick()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun handleClearChatClick() {
        if (isInferring) {
            Toast.makeText(this, "推理进行中，请稍候再清空", Toast.LENGTH_SHORT).show()
            return
        }
        if (!chatAdapter.hasConversationMessages()) {
            Toast.makeText(this, "当前没有需要清空的对话", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("清空对话记录")
            .setMessage("确定要清空当前所有聊天记录吗？（已选适配器设置不会受影响）")
            .setPositiveButton("清空") { _, _ ->
                chatAdapter.resetToStarter(buildStarterMessage())
                recyclerView.scrollToPosition(0)
                Toast.makeText(this, "已清空对话记录", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun setupRecyclerView() {
        chatAdapter = ChatBubbleAdapter(
            headerLayoutRes = 0,
            messages = mutableListOf(buildStarterMessage()),
            onBindHeader = null,
            onCopyReply = { replyText ->
                copyToClipboard("model_reply", replyText, "已复制模型回复")
            }
        )
        recyclerView.layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = false
        }
        recyclerView.adapter = chatAdapter
    }

    private fun setupComposer() {
        updateSendButtonState()
        updateInputCounter()

        inputEditText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                updateSendButtonState()
                updateInputCounter()
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })

        sendButton.setOnClickListener {
            if (isInferring) return@setOnClickListener
            val raw = inputEditText.text?.toString()?.trim().orEmpty()
            if (raw.isEmpty()) return@setOnClickListener
            sendFreeChat(raw)
        }
    }

    private fun updateSendButtonState() {
        val hasText = !inputEditText.text?.toString().isNullOrBlank()
        val enabled = !isInferring && hasText
        sendButton.isEnabled = enabled
        sendButton.alpha = if (enabled) 1.0f else 0.42f
        invalidateOptionsMenu()
    }

    private fun updateInputCounter() {
        val len = inputEditText.text?.length ?: 0
        when {
            len < WARN_INPUT_CHARS -> {
                inputCounterText.visibility = View.GONE
            }
            len <= MAX_INPUT_CHARS -> {
                inputCounterText.visibility = View.VISIBLE
                inputCounterText.setTextColor(ContextCompat.getColor(this, R.color.notisum_warn_amber))
                inputCounterText.text = "已输入 ${len} 字 · 接近 1B 上限（超过 ${MAX_INPUT_CHARS} 字将截断）"
            }
            else -> {
                inputCounterText.visibility = View.VISIBLE
                inputCounterText.setTextColor(ContextCompat.getColor(this, R.color.notisum_error_red))
                inputCounterText.text = "已输入 ${len} 字 · 超出 ${len - MAX_INPUT_CHARS} 字将在模型端被截断"
            }
        }
    }

    private fun updateSubtitle() {
        val adapterName = UnlockAiPrefs.adapterLabelFor(currentAdapter)
        val text = when {
            isInferring -> getString(R.string.ui_subtitle_inferring)
            connState == LocalModelClient.ConnectionState.CONNECTING ->
                getString(R.string.ui_subtitle_connecting)
            connState == LocalModelClient.ConnectionState.FAILED ||
                connState == LocalModelClient.ConnectionState.DISCONNECTED ->
                getString(R.string.ui_subtitle_disconnected)
            else -> "${getString(R.string.ui_subtitle_free)} · $adapterName"
        }
        toolbarLayout.setSubtitle(text)
    }

    private fun sendFreeChat(userText: String) {
        val adapterSnapshot = currentAdapter

        chatAdapter.appendMessage(
            ChatMessage(
                isUser = true,
                text = userText,
                label = "",
                meta = "自由对话 · 输入 ${userText.length} 字 · $adapterSnapshot"
            )
        )
        val pendingMsgIndex = chatAdapter.appendMessage(
            ChatMessage(
                isUser = false,
                text = "正在调用本机 MiniCPM 1B 生成回复，请稍候…",
                label = "MiniCPM 1B · 端侧推理中",
                meta = "适配器：$adapterSnapshot · 等待响应…"
            )
        )

        inputEditText.text?.clear()
        isInferring = true
        updateInputCounter()
        updateSendButtonState()
        updateSubtitle()
        scrollToBottom()

        modelClient.infer(
            mode = MODE_FREE,
            promptTemplate = "",
            userText = userText,
            adapter = adapterSnapshot,
            callback = object : LocalModelClient.Callback {
                override fun onSuccess(reply: String, elapsedMs: Long) {
                    if (isFinishing || isDestroyed) return
                    val clean = reply.trim()
                    val elapsedSec = elapsedMs / 1000.0
                    val meta = String.format(
                        Locale.US,
                        "%d字 · %.2fs · %s",
                        clean.length,
                        elapsedSec,
                        adapterSnapshot
                    )
                    chatAdapter.updateMessage(
                        pendingMsgIndex,
                        ChatMessage(
                            isUser = false,
                            text = clean,
                            label = "MiniCPM 1B · 端侧对话",
                            meta = meta,
                            canCopy = true
                        )
                    )
                    isInferring = false
                    updateSendButtonState()
                    updateSubtitle()
                    scrollToBottom()
                }

                override fun onError(message: String, elapsedMs: Long) {
                    if (isFinishing || isDestroyed) return
                    val elapsedSec = elapsedMs / 1000.0
                    val meta = String.format(
                        Locale.US,
                        "耗时 %.2fs · %s · 失败",
                        elapsedSec,
                        adapterSnapshot
                    )
                    chatAdapter.updateMessage(
                        pendingMsgIndex,
                        ChatMessage(
                            isUser = false,
                            text = "⚠️ 推理未成功：$message",
                            label = "MiniCPM 1B · 调用异常",
                            meta = meta
                        )
                    )
                    isInferring = false
                    updateSendButtonState()
                    updateSubtitle()
                    scrollToBottom()
                }
            }
        )
    }

    private fun copyToClipboard(label: String, text: String, toastMessage: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, toastMessage, Toast.LENGTH_SHORT).show()
    }

    private fun scrollToBottom() {
        val lastIndex = chatAdapter.itemCount - 1
        if (lastIndex >= 0) {
            recyclerView.post {
                recyclerView.smoothScrollToPosition(lastIndex)
            }
        }
    }

    companion object {
        private const val MODE_FREE = "free"
        private const val WARN_INPUT_CHARS = 800
        private const val MAX_INPUT_CHARS = 1200
    }
}
