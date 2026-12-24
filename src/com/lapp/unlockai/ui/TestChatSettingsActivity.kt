package com.lapp.unlockai.ui

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.layout.ToolbarLayout

/**
 * 对话测试页右上角 ⋮ 二级设置页面。
 * 统一服务于「NotiSum 摘要测试」与「本地模型自由对话」两个页面，保持一致的 Samsung One UI 风格。
 */
class TestChatSettingsActivity : AppCompatActivity() {

    private lateinit var toolbarLayout: ToolbarLayout
    private lateinit var rowTestEngine: View
    private lateinit var tvTestEngineTitle: TextView
    private lateinit var tvTestEngineSummary: TextView
    private lateinit var dividerCloudConfig: View
    private lateinit var rowCloudConfig: View
    private lateinit var tvCloudConfigSummary: TextView
    private lateinit var dividerLocalAdapter: View
    private lateinit var rowLocalAdapter: View
    private lateinit var tvLocalAdapterSummary: TextView

    private lateinit var headerPromptSection: TextView
    private lateinit var cardPromptSection: View
    private lateinit var tvPromptLabel: TextView
    private lateinit var presetChipsContainer: LinearLayout
    private lateinit var editPrompt: EditText
    private lateinit var btnSavePrompt: TextView
    private lateinit var tvFooter: TextView

    private var isPromptMode: Boolean = true
    private var accentColor: Int = 0
    private var activeEngine: TestEngineMode = TestEngineMode.LOCAL
    private var presetChips: List<Pair<PromptPreset, TextView>> = emptyList()
    private var savedPrompt: String = ""
    private var suppressWatcher = false
    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            handleBackRequest()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_test_chat_settings)

        isPromptMode = intent.getStringExtra(EXTRA_CHAT_MODE) != MODE_LOCAL_CHAT
        accentColor = resolveThemeColorPrimaryDark()
        activeEngine = UnlockAiPrefs.getNotiSumTestEngine(this)

        toolbarLayout = findViewById(R.id.toolbar_layout)
        toolbarLayout.showNavigationButtonAsBack = true
        toolbarLayout.setTitle(
            getString(
                if (isPromptMode) R.string.test_chat_settings_title else R.string.local_chat_settings_title
            )
        )
        toolbarLayout.setNavigationButtonOnClickListener {
            handleBackRequest()
        }

        onBackPressedDispatcher.addCallback(this, backCallback)

        bindViews()
        setupModelRows()
        if (isPromptMode) {
            setupPromptEditor()
        }
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        refreshModelRows()
        if (isPromptMode) {
            val latestEngine = UnlockAiPrefs.getNotiSumTestEngine(this)
            if (latestEngine != activeEngine && !hasUnsavedPromptChanges()) {
                activeEngine = latestEngine
                reloadEnginePrompt(forceReplace = true)
            } else {
                val latestSaved = loadSavedPromptForEngine(activeEngine)
                if (latestSaved != savedPrompt && !hasUnsavedPromptChanges()) {
                    savedPrompt = latestSaved
                    rebuildPresetChips()
                    setPromptTextSafely(savedPrompt)
                }
                refreshPromptUi()
            }
        }
    }

    private fun bindViews() {
        rowTestEngine = findViewById(R.id.row_test_engine)
        tvTestEngineTitle = findViewById(R.id.tv_test_engine_title)
        tvTestEngineSummary = findViewById(R.id.tv_test_engine_summary)
        dividerCloudConfig = findViewById(R.id.divider_cloud_config)
        rowCloudConfig = findViewById(R.id.row_cloud_config)
        tvCloudConfigSummary = findViewById(R.id.tv_cloud_config_summary)
        dividerLocalAdapter = findViewById(R.id.divider_local_adapter)
        rowLocalAdapter = findViewById(R.id.row_local_adapter)
        tvLocalAdapterSummary = findViewById(R.id.tv_local_adapter_summary)

        headerPromptSection = findViewById(R.id.header_prompt_section)
        cardPromptSection = findViewById(R.id.card_prompt_section)
        tvPromptLabel = findViewById(R.id.tv_test_settings_prompt_label)
        presetChipsContainer = findViewById(R.id.test_settings_preset_chips)
        editPrompt = findViewById(R.id.edit_test_settings_prompt)
        btnSavePrompt = findViewById(R.id.btn_test_settings_save_prompt)
        tvFooter = findViewById(R.id.tv_test_settings_footer)

        tvTestEngineSummary.setTextColor(accentColor)
        tvCloudConfigSummary.setTextColor(accentColor)
        tvLocalAdapterSummary.setTextColor(accentColor)

        val promptVisibility = if (isPromptMode) View.VISIBLE else View.GONE
        headerPromptSection.visibility = promptVisibility
        cardPromptSection.visibility = promptVisibility

        tvFooter.text = if (isPromptMode) {
            "本地 1B 与云端模型分别使用独立提示词，互不干扰；提示词需点击「保存」才会正式写入并同步给系统与设置页。"
        } else {
            "本地自由对话固定使用三星端侧 MiniCPM 1B，切换 LoRA 适配器后返回对话页立即生效。"
        }
    }

    private fun setupModelRows() {
        if (isPromptMode) {
            rowTestEngine.setOnClickListener { showTestEngineDialog() }
            rowCloudConfig.setOnClickListener {
                startActivity(Intent(this, ModelSettingsActivity::class.java))
            }
        } else {
            tvTestEngineTitle.text = "端侧推理引擎"
            rowTestEngine.setOnClickListener {
                Toast.makeText(this, "当前页面固定使用端侧 MiniCPM 1B", Toast.LENGTH_SHORT).show()
            }
        }
        rowLocalAdapter.setOnClickListener { showLocalAdapterDialog() }
    }

    private fun setupPromptEditor() {
        editPrompt.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

            override fun afterTextChanged(s: Editable?) {
                if (suppressWatcher) return
                refreshPromptUi()
            }
        })

        btnSavePrompt.setOnClickListener {
            saveCurrentPrompt(showToast = true)
        }

        reloadEnginePrompt(forceReplace = true)
    }

    private fun reloadEnginePrompt(forceReplace: Boolean) {
        headerPromptSection.text = if (activeEngine == TestEngineMode.CLOUD) {
            "云端大模型提示词设置"
        } else {
            "本地 1B 提示词设置"
        }
        tvPromptLabel.text = if (activeEngine == TestEngineMode.CLOUD) {
            "云端大模型提示词（与本地 1B 独立；无 %s 时自动附带【输入】正文）"
        } else {
            "本地 1B 提示词（精简短模板防溢出；%s 表示待摘要的通知正文）"
        }

        savedPrompt = loadSavedPromptForEngine(activeEngine)
        rebuildPresetChips()
        if (forceReplace) {
            setPromptTextSafely(savedPrompt)
        }
        refreshPromptUi()
    }

    private fun rebuildPresetChips() {
        val presets = UnlockAiPrefs.buildNotiSumPresetsWithActive(
            context = this,
            isCloud = activeEngine == TestEngineMode.CLOUD,
            activeTemplate = savedPrompt
        )
        presetChips = UiChipHelper.populatePresetChips(presetChipsContainer, presets) { preset ->
            setPromptTextSafely(preset.template)
            refreshPromptUi()
            val msg = if (preset.name == "当前生效") {
                "已还原为当前生效提示词"
            } else {
                "已填入预设「${preset.name}」，请点击「保存」生效"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadSavedPromptForEngine(engine: TestEngineMode): String {
        return if (engine == TestEngineMode.CLOUD) {
            UnlockAiPrefs.getNotiSumCloudPromptTemplate(this)
        } else {
            UnlockAiPrefs.getNotiSumPromptTemplate(this)
        }
    }

    private fun refreshUi() {
        refreshModelRows()
        if (isPromptMode) {
            refreshPromptUi()
        }
    }

    private fun refreshModelRows() {
        if (isPromptMode) {
            val engine = UnlockAiPrefs.getNotiSumTestEngine(this)
            tvTestEngineSummary.text = engine.label
            val showCloudRow = engine == TestEngineMode.CLOUD
            dividerCloudConfig.visibility = if (showCloudRow) View.VISIBLE else View.GONE
            rowCloudConfig.visibility = if (showCloudRow) View.VISIBLE else View.GONE
            if (showCloudRow) {
                val protocol = UnlockAiPrefs.getNetworkProtocol(this)
                val model = UnlockAiPrefs.getNetworkModelName(this, protocol)
                val keyStatus = if (UnlockAiPrefs.getNetworkApiKey(this, protocol).isEmpty()) {
                    "未填 Key"
                } else {
                    "已配置"
                }
                tvCloudConfigSummary.text = "${protocol.label} · $model（$keyStatus）"
            }

            val showLocalAdapter = engine == TestEngineMode.LOCAL
            dividerLocalAdapter.visibility = if (showLocalAdapter) View.VISIBLE else View.GONE
            rowLocalAdapter.visibility = if (showLocalAdapter) View.VISIBLE else View.GONE
            if (showLocalAdapter) {
                val adapterId = UnlockAiPrefs.getNotiSumTestAdapter(this)
                tvLocalAdapterSummary.text = UnlockAiPrefs.adapterLabelFor(adapterId)
            }
        } else {
            tvTestEngineSummary.text = "MiniCPM 1B · Samsung AICoreCHN"
            dividerCloudConfig.visibility = View.GONE
            rowCloudConfig.visibility = View.GONE
            dividerLocalAdapter.visibility = View.VISIBLE
            rowLocalAdapter.visibility = View.VISIBLE
            val adapterId = UnlockAiPrefs.getLocalChatAdapter(this)
            tvLocalAdapterSummary.text = UnlockAiPrefs.adapterLabelFor(adapterId)
        }
    }

    private fun refreshPromptUi() {
        val draft = currentDraftPrompt()
        presetChips.forEach { (preset, chip) ->
            UiChipHelper.applyChipSelected(chip, preset.template == draft)
        }
        val dirty = hasUnsavedPromptChanges()
        backCallback.isEnabled = dirty
        btnSavePrompt.text = if (dirty) getString(R.string.btn_save_prompt) else getString(R.string.btn_prompt_saved)
        btnSavePrompt.isEnabled = dirty
        btnSavePrompt.alpha = if (dirty) 1.0f else 0.55f
    }

    private fun showTestEngineDialog() {
        val options = TestEngineMode.entries
        val current = UnlockAiPrefs.getNotiSumTestEngine(this)
        val checkedIndex = options.indexOf(current).coerceAtLeast(0)
        val labels = options.map { "${it.label}\n${it.description}" }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("选择测试模型")
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                val chosen = options[which]
                dialog.dismiss()
                if (chosen == activeEngine) {
                    return@setSingleChoiceItems
                }
                if (chosen == TestEngineMode.CLOUD) {
                    ensureCloudPrivacyAccepted { handleTestEngineChosen(chosen) }
                } else {
                    handleTestEngineChosen(chosen)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun handleTestEngineChosen(chosen: TestEngineMode) {
        if (hasUnsavedPromptChanges()) {
            AlertDialog.Builder(this)
                .setTitle("当前提示词尚未保存")
                .setMessage("切换模型将切换到对应的独立提示词，是否先保存当前修改？")
                .setPositiveButton("保存并切换") { _, _ ->
                    if (saveCurrentPrompt(showToast = true)) {
                        applyTestEngineSwitch(chosen)
                    }
                }
                .setNegativeButton("放弃修改并切换") { _, _ ->
                    applyTestEngineSwitch(chosen)
                }
                .setNeutralButton("取消", null)
                .show()
        } else {
            applyTestEngineSwitch(chosen)
        }
    }

    private fun applyTestEngineSwitch(chosen: TestEngineMode) {
        activeEngine = chosen
        UnlockAiPrefs.setNotiSumTestEngine(this, chosen)
        refreshModelRows()
        reloadEnginePrompt(forceReplace = true)
    }

    private fun showLocalAdapterDialog() {
        val options = UnlockAiPrefs.LOCAL_ADAPTER_OPTIONS
        val currentId = if (isPromptMode) {
            UnlockAiPrefs.getNotiSumTestAdapter(this)
        } else {
            UnlockAiPrefs.getLocalChatAdapter(this)
        }
        val checkedIndex = options.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
        val labels = options.map { it.label }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("本地模型适配器（LoRA）")
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                val chosen = options[which]
                if (isPromptMode) {
                    UnlockAiPrefs.setNotiSumTestAdapter(this, chosen.id)
                } else {
                    UnlockAiPrefs.setLocalChatAdapter(this, chosen.id)
                }
                refreshModelRows()
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun currentDraftPrompt(): String {
        return editPrompt.text?.toString().orEmpty()
    }

    private fun hasUnsavedPromptChanges(): Boolean {
        return isPromptMode && currentDraftPrompt() != savedPrompt
    }

    private fun saveCurrentPrompt(showToast: Boolean): Boolean {
        val draft = currentDraftPrompt()
        if (draft.isBlank()) {
            Toast.makeText(this, "提示词不能为空", Toast.LENGTH_SHORT).show()
            return false
        }
        if (activeEngine == TestEngineMode.CLOUD) {
            UnlockAiPrefs.setNotiSumCloudPromptTemplate(this, draft, debounce = false)
        } else {
            UnlockAiPrefs.setNotiSumPromptTemplate(this, draft, debounce = false)
        }
        savedPrompt = draft
        rebuildPresetChips()
        refreshPromptUi()
        if (showToast) {
            val label = if (activeEngine == TestEngineMode.CLOUD) "云端提示词" else "本地 1B 提示词"
            Toast.makeText(this, "已保存${label}并同步至系统", Toast.LENGTH_SHORT).show()
        }
        return true
    }

    private fun setPromptTextSafely(text: String) {
        if (editPrompt.text?.toString() == text) return
        suppressWatcher = true
        editPrompt.setText(text)
        editPrompt.setSelection(text.length)
        suppressWatcher = false
    }

    private fun handleBackRequest() {
        if (!hasUnsavedPromptChanges()) {
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("提示词尚未保存")
            .setMessage("当前修改的摘要提示词还未保存，是否保存后再返回？")
            .setPositiveButton("保存并返回") { _, _ ->
                if (saveCurrentPrompt(showToast = true)) {
                    finish()
                }
            }
            .setNegativeButton("放弃修改") { _, _ ->
                finish()
            }
            .setNeutralButton("继续编辑", null)
            .show()
    }

    private fun resolveThemeColorPrimaryDark(): Int {
        val tv = TypedValue()
        return if (theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimaryDark, tv, true)) {
            if (tv.resourceId != 0) ContextCompat.getColor(this, tv.resourceId) else tv.data
        } else {
            ContextCompat.getColor(this, R.color.notisum_accent_blue)
        }
    }

    companion object {
        const val EXTRA_CHAT_MODE = "extra_chat_mode"
        const val MODE_NOTISUM_TEST = "notisum_test"
        const val MODE_LOCAL_CHAT = "local_chat"
    }
}
