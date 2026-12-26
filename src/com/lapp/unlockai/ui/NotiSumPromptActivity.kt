package com.lapp.unlockai.ui

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.layout.ToolbarLayout
import java.util.concurrent.atomic.AtomicBoolean

class NotiSumPromptActivity : AppCompatActivity() {

    private lateinit var toolbarLayout: ToolbarLayout
    private lateinit var targetTabsContainer: View
    private lateinit var tabLocal: TextView
    private lateinit var tabCloud: TextView
    private lateinit var tvPromptLabel: TextView
    private lateinit var presetChipsContainer: LinearLayout
    private lateinit var editPrompt: EditText
    private lateinit var btnSavePrompt: TextView
    private lateinit var btnActionTest: TextView
    private lateinit var tvPromptFooter: TextView
    private var presetChips: List<Pair<PromptPreset, TextView>> = emptyList()
    private var isHealthInScope: Boolean = false
    private var activeTarget: TestEngineMode = TestEngineMode.LOCAL
    private var savedPrompt: String = ""
    private var suppressPromptWatcher = false
    private var isRunningHealthInTest = false
    private var activeHealthInDialog: AlertDialog? = null
    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            handleBackRequest()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_notisum_prompt)

        toolbarLayout = findViewById(R.id.toolbar_layout)
        toolbarLayout.showNavigationButtonAsBack = true
        toolbarLayout.setNavigationButtonOnClickListener {
            handleBackRequest()
        }

        onBackPressedDispatcher.addCallback(this, backCallback)

        isHealthInScope = intent.getStringExtra(EXTRA_PROMPT_SCOPE) == SCOPE_HEALTHIN

        targetTabsContainer = findViewById(R.id.notisum_prompt_target_tabs)
        tabLocal = findViewById(R.id.tab_prompt_local)
        tabCloud = findViewById(R.id.tab_prompt_cloud)
        tvPromptLabel = findViewById(R.id.tv_notisum_prompt_label)
        presetChipsContainer = findViewById(R.id.notisum_preset_chips_container)
        editPrompt = findViewById(R.id.edit_notisum_prompt)
        btnSavePrompt = findViewById(R.id.btn_save_notisum_prompt)
        btnActionTest = findViewById(R.id.btn_enter_notisum_test)
        tvPromptFooter = findViewById(R.id.tv_notisum_prompt_footer)

        if (isHealthInScope) {
            toolbarLayout.setTitle(getString(R.string.healthin_prompt_title))
            targetTabsContainer.visibility = View.GONE
            btnActionTest.text = "模拟健康数据试跑生成"
            tvPromptFooter.text = "修改后需点击「保存」才会生效并同步至 HealthIn 健康助手。"
            activeTarget = TestEngineMode.CLOUD
        } else {
            val restoredTarget = savedInstanceState?.getString(STATE_ACTIVE_TARGET)
                ?.let { TestEngineMode.fromCode(it) }
            activeTarget = restoredTarget
                ?: if (UnlockAiPrefs.getNotiSumModelMode(this) == SummaryModelMode.NETWORK) {
                    TestEngineMode.CLOUD
                } else {
                    TestEngineMode.LOCAL
                }
            setupTargetTabs()
        }

        setupEditorAndActions()
        loadTargetPrompt(forceReplace = savedInstanceState == null)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ACTIVE_TARGET, activeTarget.code)
    }

    override fun onDestroy() {
        val dialog = activeHealthInDialog
        activeHealthInDialog = null
        if (dialog != null) {
            try {
                if (dialog.isShowing) {
                    dialog.dismiss()
                }
            } catch (_: Throwable) {
            }
        }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        loadTargetPrompt(forceReplace = false)
    }

    override fun onPause() {
        super.onPause()
        if (!isHealthInScope) {
            UnlockAiPrefs.flushNotiSumConfigNotify(this)
        }
    }

    private fun setupTargetTabs() {
        tabLocal.setOnClickListener { switchTarget(TestEngineMode.LOCAL) }
        tabCloud.setOnClickListener { switchTarget(TestEngineMode.CLOUD) }
    }

    private fun switchTarget(target: TestEngineMode) {
        if (activeTarget == target) return
        if (!hasUnsavedPromptChanges()) {
            activeTarget = target
            loadTargetPrompt(forceReplace = true)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("当前提示词尚未保存")
            .setMessage("切换标签前，是否保存当前修改的提示词？")
            .setPositiveButton("保存并切换") { _, _ ->
                if (saveCurrentPrompt(showToast = true)) {
                    activeTarget = target
                    loadTargetPrompt(forceReplace = true)
                }
            }
            .setNegativeButton("放弃修改并切换") { _, _ ->
                activeTarget = target
                loadTargetPrompt(forceReplace = true)
            }
            .setNeutralButton("取消", null)
            .show()
    }

    private fun setupPresetChips() {
        val presets = if (isHealthInScope) {
            UnlockAiPrefs.buildHealthInPresetsWithActive(
                context = this,
                activeTemplate = savedPrompt
            )
        } else {
            UnlockAiPrefs.buildNotiSumPresetsWithActive(
                context = this,
                isCloud = activeTarget == TestEngineMode.CLOUD,
                activeTemplate = savedPrompt
            )
        }
        presetChips = UiChipHelper.populatePresetChips(presetChipsContainer, presets) { preset ->
            setPromptTextSafely(preset.template)
            refreshPromptUiState()
            val msg = if (preset.name == "当前生效") {
                "已还原为当前生效提示词"
            } else {
                "已填入预设「${preset.name}」，请点击「保存」生效"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupEditorAndActions() {
        editPrompt.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

            override fun afterTextChanged(s: Editable?) {
                if (suppressPromptWatcher) return
                refreshPromptUiState()
            }
        })

        btnSavePrompt.setOnClickListener {
            saveCurrentPrompt(showToast = true)
        }

        btnActionTest.setOnClickListener {
            if (isHealthInScope) {
                runHealthInSampleTest()
                return@setOnClickListener
            }
            if (hasUnsavedPromptChanges()) {
                AlertDialog.Builder(this)
                    .setTitle("提示词尚未保存")
                    .setMessage("当前修改还未保存，是否先保存再进入摘要测试？")
                    .setPositiveButton("保存并进入") { _, _ ->
                        if (saveCurrentPrompt(showToast = true)) {
                            startActivity(Intent(this, NotiSumTestActivity::class.java))
                        }
                    }
                    .setNegativeButton("暂不保存直接进入") { _, _ ->
                        startActivity(Intent(this, NotiSumTestActivity::class.java))
                    }
                    .setNeutralButton("取消", null)
                    .show()
            } else {
                startActivity(Intent(this, NotiSumTestActivity::class.java))
            }
        }
    }

    private fun loadTargetPrompt(forceReplace: Boolean) {
        if (isHealthInScope) {
            tvPromptLabel.text = "健康助手提示词（无 %s 时自动附带健康上下文；建议保留 <title>...</title> 标签要求）"
        } else {
            UiChipHelper.applyChipSelected(tabLocal, activeTarget == TestEngineMode.LOCAL)
            UiChipHelper.applyChipSelected(tabCloud, activeTarget == TestEngineMode.CLOUD)
            tvPromptLabel.text = if (activeTarget == TestEngineMode.CLOUD) {
                "云端大模型提示词（与本地 1B 独立；无 %s 时自动在末尾附带【输入】正文）"
            } else {
                "本地 1B 提示词（精简模板防溢出；%s 表示待摘要的通知正文）"
            }
        }

        val latest = when {
            isHealthInScope -> UnlockAiPrefs.getHealthInCloudPromptTemplate(this)
            activeTarget == TestEngineMode.CLOUD -> UnlockAiPrefs.getNotiSumCloudPromptTemplate(this)
            else -> UnlockAiPrefs.getNotiSumPromptTemplate(this)
        }
        val wasClean = !hasUnsavedPromptChanges()
        savedPrompt = latest
        setupPresetChips()
        if (forceReplace || wasClean) {
            setPromptTextSafely(latest)
        }
        refreshPromptUiState()
    }

    private fun currentDraftPrompt(): String = editPrompt.text?.toString().orEmpty()

    private fun hasUnsavedPromptChanges(): Boolean = currentDraftPrompt() != savedPrompt

    private fun saveCurrentPrompt(showToast: Boolean): Boolean {
        val draft = currentDraftPrompt()
        if (draft.isBlank()) {
            Toast.makeText(this, "提示词不能为空", Toast.LENGTH_SHORT).show()
            return false
        }
        when {
            isHealthInScope -> UnlockAiPrefs.setHealthInCloudPromptTemplate(this, draft)
            activeTarget == TestEngineMode.CLOUD -> UnlockAiPrefs.setNotiSumCloudPromptTemplate(this, draft, debounce = false)
            else -> UnlockAiPrefs.setNotiSumPromptTemplate(this, draft, debounce = false)
        }
        savedPrompt = draft
        setupPresetChips()
        refreshPromptUiState()
        if (showToast) {
            val msg = if (isHealthInScope) {
                "已保存健康助手提示词"
            } else {
                val label = if (activeTarget == TestEngineMode.CLOUD) "云端提示词" else "本地 1B 提示词"
                "已保存${label}并同步至系统"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
        return true
    }

    private fun setPromptTextSafely(text: String) {
        if (editPrompt.text?.toString() == text) return
        suppressPromptWatcher = true
        editPrompt.setText(text)
        editPrompt.setSelection(text.length)
        suppressPromptWatcher = false
    }

    private fun refreshPromptUiState() {
        val draft = currentDraftPrompt()
        presetChips.forEach { (preset, chip) ->
            UiChipHelper.applyChipSelected(chip, preset.template == draft)
        }
        val dirty = hasUnsavedPromptChanges()
        backCallback.isEnabled = dirty
        btnSavePrompt.text = if (dirty) {
            getString(R.string.btn_save_prompt)
        } else {
            getString(R.string.btn_prompt_saved)
        }
        btnSavePrompt.isEnabled = dirty
        btnSavePrompt.alpha = if (dirty) 1.0f else 0.55f
    }

    private fun handleBackRequest() {
        if (!hasUnsavedPromptChanges()) {
            finish()
            return
        }
        val promptLabel = if (isHealthInScope) "健康助手提示词" else "摘要提示词"
        AlertDialog.Builder(this)
            .setTitle("提示词尚未保存")
            .setMessage("当前修改的${promptLabel}还未保存，是否保存后再返回？")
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

    private fun runHealthInSampleTest() {
        if (isRunningHealthInTest) return
        val draft = currentDraftPrompt()
        if (draft.isBlank()) {
            Toast.makeText(this, "提示词不能为空", Toast.LENGTH_SHORT).show()
            return
        }
        ensureCloudPrivacyAccepted {
            val config = NetworkModelClient.resolveSavedNetworkConfig(this)
            if (!config.valid) {
                AlertDialog.Builder(this)
                    .setTitle("网络大模型尚未配置完成")
                    .setMessage("${config.errorMessage}\n\n请先前往「模型设置」填写并测试接口配置。")
                    .setPositiveButton("前往模型设置") { _, _ ->
                        startActivity(Intent(this, ModelSettingsActivity::class.java))
                    }
                    .setNegativeButton("取消", null)
                    .show()
                return@ensureCloudPrivacyAccepted
            }

            isRunningHealthInTest = true
            val cancelled = AtomicBoolean(false)
            lateinit var loadingDialog: AlertDialog
            loadingDialog = AlertDialog.Builder(this)
                .setTitle("正在模拟生成健康洞察")
                .setMessage("正在使用当前编辑中的提示词请求 ${config.modelName} …")
                .setCancelable(false)
                .setNegativeButton("取消") { _, _ ->
                    cancelled.set(true)
                    isRunningHealthInTest = false
                    if (activeHealthInDialog === loadingDialog) {
                        activeHealthInDialog = null
                    }
                }
                .show()
            activeHealthInDialog = loadingDialog

            val sampleContext = getString(R.string.healthin_sample_context)
            Thread {
                val res = NetworkModelClient.generateHealthInInsight(
                    ctx = applicationContext,
                    healthContext = sampleContext,
                    promptTemplateOverride = draft
                )
                runOnUiThread {
                    if (activeHealthInDialog === loadingDialog) {
                        activeHealthInDialog = null
                    }
                    try {
                        if (loadingDialog.isShowing) {
                            loadingDialog.dismiss()
                        }
                    } catch (_: Throwable) {
                    }
                    if (cancelled.get()) return@runOnUiThread
                    isRunningHealthInTest = false
                    if (isFinishing || isDestroyed) return@runOnUiThread

                    if (res.success) {
                        AlertDialog.Builder(this)
                            .setTitle("生成成功（${res.latencyMs} ms）")
                            .setMessage(
                                "模拟数据：能量得分 78 · 睡眠 6h15m（规律性偏低）\n\n" +
                                    "【卡片标题】\n${res.title}\n\n" +
                                    "【卡片正文】\n${res.body}"
                            )
                            .setPositiveButton("确定", null)
                            .show()
                    } else {
                        AlertDialog.Builder(this)
                            .setTitle("生成失败（${res.latencyMs} ms）")
                            .setMessage("失败原因：${res.errorMessage}")
                            .setPositiveButton("知道了", null)
                            .show()
                    }
                }
            }.start()
        }
    }

    companion object {
        const val EXTRA_PROMPT_SCOPE = "prompt_scope"
        const val SCOPE_NOTISUM = "notisum"
        const val SCOPE_HEALTHIN = "healthin"
        private const val STATE_ACTIVE_TARGET = "state_active_target"
    }
}
