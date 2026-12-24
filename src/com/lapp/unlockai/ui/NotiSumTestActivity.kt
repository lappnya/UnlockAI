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
import android.widget.LinearLayout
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

class NotiSumTestActivity : AppCompatActivity() {

    private lateinit var toolbarLayout: ToolbarLayout
    private lateinit var recyclerView: RecyclerView
    private lateinit var sampleChipsContainer: LinearLayout
    private lateinit var inputEditText: EditText
    private lateinit var inputCounterText: TextView
    private lateinit var sendButton: ImageButton
    private lateinit var chatAdapter: ChatBubbleAdapter
    private lateinit var modelClient: LocalModelClient
    private lateinit var sampleInputs: List<SampleInput>
    private lateinit var currentEngine: TestEngineMode
    private lateinit var currentAdapter: String
    private lateinit var currentPromptTemplate: String
    private var isInferring: Boolean = false
    private var connState: LocalModelClient.ConnectionState =
        LocalModelClient.ConnectionState.DISCONNECTED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_notisum_test)

        sampleInputs = UnlockAiPrefs.notiSumSamples(this)
        loadFromPrefs()

        toolbarLayout = findViewById(R.id.toolbar_layout)
        toolbarLayout.showNavigationButtonAsBack = true
        toolbarLayout.setNavigationButtonOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }

        recyclerView = findViewById(R.id.chat_recycler_view)
        sampleChipsContainer = findViewById(R.id.sample_chips_container)
        inputEditText = findViewById(R.id.input_edit_text)
        inputCounterText = findViewById(R.id.tv_input_counter)
        sendButton = findViewById(R.id.btn_send)

        modelClient = LocalModelClient(this)

        setupRecyclerView()
        setupSampleStrip()
        setupComposer()
        updateSubtitle()

        modelClient.bind { state, _ ->
            connState = state
            updateSubtitle()
        }
    }

    override fun onResume() {
        super.onResume()
        loadFromPrefs()
        updateInputCounter()
        updateSubtitle()
    }

    override fun onDestroy() {
        modelClient.unbind()
        super.onDestroy()
    }

    private fun loadFromPrefs() {
        currentEngine = UnlockAiPrefs.getNotiSumTestEngine(this)
        currentAdapter = UnlockAiPrefs.getNotiSumTestAdapter(this)
        currentPromptTemplate = if (currentEngine == TestEngineMode.CLOUD) {
            UnlockAiPrefs.getNotiSumCloudPromptTemplate(this)
        } else {
            UnlockAiPrefs.getNotiSumPromptTemplate(this)
        }
    }

    private fun buildStarterMessage(): ChatMessage {
        return ChatMessage(
            isUser = false,
            text = "当前为 NotiSum 摘要测试对话页。点击下方小胶囊可一键填入消息样例；点击右上角「⋮」可切换本地 1B / 云端模型、选择 LoRA 适配器以及编辑并保存摘要提示词。",
            label = "NotiSum · 摘要测试就绪",
            meta = "长按或点击右下角按钮可复制模型回复"
        )
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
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
                openTestSettings()
                true
            }
            R.id.action_clear_chat -> {
                handleClearChatClick()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun openTestSettings() {
        val intent = Intent(this, TestChatSettingsActivity::class.java).apply {
            putExtra(TestChatSettingsActivity.EXTRA_CHAT_MODE, TestChatSettingsActivity.MODE_NOTISUM_TEST)
        }
        startActivity(intent)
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
            .setMessage("确定要清空当前所有摘要测试记录吗？（已保存的提示词与模型设置不会受影响）")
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

    private fun setupSampleStrip() {
        sampleChipsContainer.removeAllViews()
        sampleInputs.forEachIndexed { index, sample ->
            val chip = UiChipHelper.createCompactPillChip(
                context = this,
                label = sample.name,
                addEndMargin = index < sampleInputs.size - 1
            )
            chip.setOnClickListener {
                inputEditText.setText(sample.body)
                inputEditText.setSelection(sample.body.length)
                updateInputCounter()
                updateSendButtonState()
            }
            sampleChipsContainer.addView(chip)
        }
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
            sendSummaryTest(raw)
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
        if (currentEngine == TestEngineMode.CLOUD) {
            inputCounterText.visibility = View.GONE
            return
        }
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
        val text = if (currentEngine == TestEngineMode.CLOUD) {
            val protocol = UnlockAiPrefs.getNetworkProtocol(this)
            val modelName = UnlockAiPrefs.getNetworkModelName(this, protocol)
            if (isInferring) {
                "云端推理中 · $modelName…"
            } else {
                "云端 · ${protocol.label} · $modelName"
            }
        } else {
            val adapterName = UnlockAiPrefs.adapterLabelFor(currentAdapter)
            when {
                isInferring -> getString(R.string.ui_subtitle_inferring)
                connState == LocalModelClient.ConnectionState.CONNECTING ->
                    getString(R.string.ui_subtitle_connecting)
                connState == LocalModelClient.ConnectionState.FAILED ||
                    connState == LocalModelClient.ConnectionState.DISCONNECTED ->
                    getString(R.string.ui_subtitle_disconnected)
                else -> "${getString(R.string.ui_subtitle_prompt)} · $adapterName"
            }
        }
        toolbarLayout.setSubtitle(text)
    }

    private fun sendSummaryTest(userText: String) {
        loadFromPrefs()
        val promptSnapshot = currentPromptTemplate.trim()
        if (currentEngine == TestEngineMode.CLOUD) {
            ensureCloudPrivacyAccepted {
                sendCloudSummaryTest(userText, promptSnapshot)
            }
        } else {
            sendLocalSummaryTest(userText, promptSnapshot)
        }
    }

    private fun sendLocalSummaryTest(userText: String, promptSnapshot: String) {
        val adapterSnapshot = currentAdapter

        chatAdapter.appendMessage(
            ChatMessage(
                isUser = true,
                text = userText,
                label = "",
                meta = "本地摘要测试 · 输入 ${userText.length} 字 · $adapterSnapshot"
            )
        )
        val pendingMsgIndex = chatAdapter.appendMessage(
            ChatMessage(
                isUser = false,
                text = "正在调用本机 MiniCPM 1B 生成摘要，请稍候…",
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
            mode = MODE_PROMPT,
            promptTemplate = promptSnapshot,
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
                            label = "MiniCPM 1B · 端侧摘要",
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

    private fun sendCloudSummaryTest(userText: String, promptSnapshot: String) {
        val protocol = UnlockAiPrefs.getNetworkProtocol(this)
        val baseUrl = UnlockAiPrefs.getNetworkBaseUrl(this, protocol)
        val apiKey = UnlockAiPrefs.getNetworkApiKey(this, protocol)
        val modelName = UnlockAiPrefs.getNetworkModelName(this, protocol)

        val urlProblem = NetworkModelClient.validateHttpsUrl(baseUrl)
        val configProblem = when {
            urlProblem != null -> urlProblem
            apiKey.isEmpty() -> "API Key 尚未填写，请前往「设置 → 模型设置」填写"
            modelName.isEmpty() -> "模型名称不能为空，请前往「设置 → 模型设置」填写"
            else -> null
        }

        if (configProblem != null) {
            AlertDialog.Builder(this)
                .setTitle("云端模型配置不完整")
                .setMessage(configProblem)
                .setPositiveButton("前往配置") { _, _ ->
                    startActivity(Intent(this, ModelSettingsActivity::class.java))
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }

        val fullPrompt = UnlockAiPrefs.formatPromptForText(
            context = this,
            template = promptSnapshot,
            inputText = userText,
            isCloud = true
        )

        chatAdapter.appendMessage(
            ChatMessage(
                isUser = true,
                text = userText,
                label = "",
                meta = "云端摘要测试 · 输入 ${userText.length} 字 · $modelName"
            )
        )
        val pendingMsgIndex = chatAdapter.appendMessage(
            ChatMessage(
                isUser = false,
                text = "正在通过 ${protocol.label}（$modelName）生成摘要，请稍候…",
                label = "$modelName · 云端请求中",
                meta = "HTTPS 直连 · 等待响应…"
            )
        )

        inputEditText.text?.clear()
        isInferring = true
        updateInputCounter()
        updateSendButtonState()
        updateSubtitle()
        scrollToBottom()

        val idleTimeoutMs = UnlockAiPrefs.getNotiSumHybridTimeoutSec(this) * 1000
        val disableThinking = UnlockAiPrefs.isNetworkDisableThinking(this)
        Thread {
            val result = NetworkModelClient.requestChatCompletionStream(
                protocol = protocol,
                baseUrl = baseUrl,
                apiKey = apiKey,
                modelName = modelName,
                systemPrompt = null,
                userPrompt = fullPrompt,
                maxTokens = null,
                idleTimeoutMs = idleTimeoutMs,
                disableThinking = disableThinking
            )
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val elapsedSec = result.latencyMs / 1000.0
                if (result.success) {
                    val clean = result.text.trim()
                    val meta = String.format(
                        Locale.US,
                        "%d字 · %.2fs · %s",
                        clean.length,
                        elapsedSec,
                        modelName
                    )
                    chatAdapter.updateMessage(
                        pendingMsgIndex,
                        ChatMessage(
                            isUser = false,
                            text = clean,
                            label = "$modelName · 云端摘要",
                            meta = meta,
                            canCopy = true
                        )
                    )
                } else {
                    val meta = String.format(
                        Locale.US,
                        "耗时 %.2fs · %s · 失败",
                        elapsedSec,
                        modelName
                    )
                    chatAdapter.updateMessage(
                        pendingMsgIndex,
                        ChatMessage(
                            isUser = false,
                            text = "⚠️ 请求未成功：${result.errorMessage}",
                            label = "$modelName · 调用异常",
                            meta = meta
                        )
                    )
                }
                isInferring = false
                updateSendButtonState()
                updateSubtitle()
                scrollToBottom()
            }
        }.start()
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
        private const val MODE_PROMPT = "prompt"
        private const val WARN_INPUT_CHARS = 800
        private const val MAX_INPUT_CHARS = 1200
    }
}
