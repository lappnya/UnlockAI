package com.lapp.unlockai.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.layout.ToolbarLayout
import dev.oneuiproject.oneui.preference.DescriptionPreference
import java.util.concurrent.atomic.AtomicBoolean

class ModelSettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_model_settings)

        val toolbarLayout = findViewById<ToolbarLayout>(R.id.toolbar_layout)
        toolbarLayout.showNavigationButtonAsBack = true
        toolbarLayout.setNavigationButtonOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(
                    R.id.model_settings_fragment_container,
                    ModelSettingsPreferenceFragment()
                )
                .commit()
        }
    }
}

class ModelSettingsPreferenceFragment : PreferenceFragmentCompat() {

    private lateinit var protocolPref: Preference
    private lateinit var baseUrlPref: Preference
    private lateinit var apiKeyPref: Preference
    private lateinit var modelNamePref: Preference
    private lateinit var disableThinkingPref: SwitchPreferenceCompat
    private lateinit var testConnPref: Preference
    private var isTestingConnection = false
    private var activeLoadingDialog: AlertDialog? = null

    override fun onDestroyView() {
        val dialog = activeLoadingDialog
        activeLoadingDialog = null
        if (dialog != null) {
            try {
                if (dialog.isShowing) {
                    dialog.dismiss()
                }
            } catch (_: Throwable) {
            }
        }
        super.onDestroyView()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val accentColor = resolveThemeColorPrimaryDark(ctx)
        val screen = preferenceManager.createPreferenceScreen(ctx)

        val localCategory = PreferenceCategory(ctx).apply {
            key = "cat_local_model"
            title = "本地模型"
            isIconSpaceReserved = false
            isPersistent = false
        }
        screen.addPreference(localCategory)

        val localEnginePref = Preference(ctx).apply {
            key = "model_local_engine"
            title = "端侧引擎"
            summary = "MiniCPM 1B · Samsung AICoreCHN"
            isIconSpaceReserved = false
            isPersistent = false
            isSelectable = false
        }
        localCategory.addPreference(localEnginePref)

        val localChatPref = Preference(ctx).apply {
            key = "model_local_chat_test"
            title = "本地模型自由对话测试"
            summary = "测试本地 1B 模型连通性与回复速度"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, LocalChatTestActivity::class.java))
                true
            }
        }
        localCategory.addPreference(localChatPref)

        val networkCategory = PreferenceCategory(ctx).apply {
            key = "cat_network_model"
            title = "网络模型"
            isIconSpaceReserved = false
            isPersistent = false
        }
        screen.addPreference(networkCategory)

        protocolPref = Preference(ctx).apply {
            key = "model_net_protocol"
            title = "API 协议"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showProtocolDialog()
                true
            }
        }
        networkCategory.addPreference(protocolPref)

        baseUrlPref = Preference(ctx).apply {
            key = "model_net_base_url"
            title = "接口地址（Base URL）"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showBaseUrlDialog()
                true
            }
        }
        networkCategory.addPreference(baseUrlPref)

        apiKeyPref = Preference(ctx).apply {
            key = "model_net_api_key"
            title = "API Key"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showApiKeyDialog()
                true
            }
        }
        networkCategory.addPreference(apiKeyPref)

        modelNamePref = Preference(ctx).apply {
            key = "model_net_model_name"
            title = "模型名称（Model）"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showModelNameDialog()
                true
            }
        }
        networkCategory.addPreference(modelNamePref)

        disableThinkingPref = SwitchPreferenceCompat(ctx).apply {
            key = "model_net_disable_thinking"
            title = "请求时关闭思考模式"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                UnlockAiPrefs.setNetworkDisableThinking(ctx, newValue == true)
                true
            }
        }
        networkCategory.addPreference(disableThinkingPref)

        testConnPref = Preference(ctx).apply {
            key = "model_net_test_conn"
            title = "测试网络模型连接"
            summary = "验证接口、密钥与模型可用性"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                handleTestConnectionClick()
                true
            }
        }
        networkCategory.addPreference(testConnPref)

        val footerDesc = DescriptionPreference(ctx).apply {
            key = "model_footer"
            title = "仅支持通过 HTTPS 加密以 OpenAI / Anthropic 协议访问模型。API Key 仅会保存在本机应用沙盒内。"
            isSelectable = false
            isPersistent = false
        }
        screen.addPreference(footerDesc)

        preferenceScreen = screen
        syncFromPrefs()
    }

    override fun onResume() {
        super.onResume()
        if (::protocolPref.isInitialized) {
            syncFromPrefs()
        }
    }

    private fun resolveThemeColorPrimaryDark(ctx: Context): Int {
        val tv = TypedValue()
        return if (ctx.theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimaryDark, tv, true)) {
            if (tv.resourceId != 0) ContextCompat.getColor(ctx, tv.resourceId) else tv.data
        } else {
            ContextCompat.getColor(ctx, R.color.notisum_accent_blue)
        }
    }

    private fun showProtocolDialog() {
        val ctx = requireContext()
        val protocols = listOf(NetworkApiProtocol.OPENAI, NetworkApiProtocol.ANTHROPIC)
        val labels = protocols.map { it.label }.toTypedArray()
        val current = UnlockAiPrefs.getNetworkProtocol(ctx)
        val checkedIndex = protocols.indexOf(current).coerceAtLeast(0)

        AlertDialog.Builder(ctx)
            .setTitle("选择 API 协议")
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                if (which in protocols.indices) {
                    UnlockAiPrefs.setNetworkProtocol(ctx, protocols[which])
                    syncFromPrefs()
                }
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showBaseUrlDialog() {
        val ctx = requireContext()
        val protocol = UnlockAiPrefs.getNetworkProtocol(ctx)
        val current = UnlockAiPrefs.getNetworkBaseUrl(ctx, protocol)
        val input = buildDialogInput(
            ctx = ctx,
            initialText = current,
            hint = protocol.defaultBaseUrl,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        )

        AlertDialog.Builder(ctx)
            .setTitle("${protocol.label} · 接口地址")
            .setView(wrapDialogInput(ctx, input))
            .setPositiveButton("保存") { _, _ ->
                val value = input.text?.toString()?.trim().orEmpty()
                if (value.isEmpty()) {
                    UnlockAiPrefs.setNetworkBaseUrl(ctx, protocol, protocol.defaultBaseUrl)
                    Toast.makeText(ctx, "已恢复默认地址", Toast.LENGTH_SHORT).show()
                    syncFromPrefs()
                    return@setPositiveButton
                }
                val urlError = NetworkModelClient.validateHttpsUrl(value)
                if (urlError != null) {
                    Toast.makeText(ctx, urlError, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                UnlockAiPrefs.setNetworkBaseUrl(ctx, protocol, value)
                syncFromPrefs()
            }
            .setNeutralButton("恢复默认") { _, _ ->
                UnlockAiPrefs.setNetworkBaseUrl(ctx, protocol, protocol.defaultBaseUrl)
                syncFromPrefs()
                Toast.makeText(ctx, "已恢复官方默认地址", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showApiKeyDialog() {
        val ctx = requireContext()
        val protocol = UnlockAiPrefs.getNetworkProtocol(ctx)
        val current = UnlockAiPrefs.getNetworkApiKey(ctx, protocol)
        val input = buildDialogInput(
            ctx = ctx,
            initialText = current,
            hint = "请输入 ${protocol.label} 的 API Key",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        )

        AlertDialog.Builder(ctx)
            .setTitle("${protocol.label} · API Key")
            .setView(wrapDialogInput(ctx, input))
            .setPositiveButton("保存") { _, _ ->
                val saved = UnlockAiPrefs.setNetworkApiKey(ctx, protocol, input.text?.toString().orEmpty())
                syncFromPrefs()
                if (!saved) {
                    AlertDialog.Builder(ctx)
                        .setTitle("API Key 保存失败")
                        .setMessage("系统密钥库加密失败，为防止明文泄露，本次未写入 API Key。请确认系统安全环境正常或重启手机后再试。")
                        .setPositiveButton("知道了", null)
                        .show()
                }
            }
            .setNeutralButton("清空") { _, _ ->
                UnlockAiPrefs.setNetworkApiKey(ctx, protocol, "")
                syncFromPrefs()
                Toast.makeText(ctx, "已清空 API Key", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showModelNameDialog() {
        val ctx = requireContext()
        val protocol = UnlockAiPrefs.getNetworkProtocol(ctx)
        val current = UnlockAiPrefs.getNetworkModelName(ctx, protocol)
        val input = buildDialogInput(
            ctx = ctx,
            initialText = current,
            hint = protocol.defaultModel,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        )

        AlertDialog.Builder(ctx)
            .setTitle("${protocol.label} · 模型名称")
            .setView(wrapDialogInput(ctx, input))
            .setPositiveButton("保存") { _, _ ->
                val value = input.text?.toString()?.trim().orEmpty()
                if (value.isEmpty()) {
                    UnlockAiPrefs.setNetworkModelName(ctx, protocol, protocol.defaultModel)
                    Toast.makeText(ctx, "已恢复默认模型名", Toast.LENGTH_SHORT).show()
                } else {
                    UnlockAiPrefs.setNetworkModelName(ctx, protocol, value)
                }
                syncFromPrefs()
            }
            .setNeutralButton("恢复默认") { _, _ ->
                UnlockAiPrefs.setNetworkModelName(ctx, protocol, protocol.defaultModel)
                syncFromPrefs()
                Toast.makeText(ctx, "已恢复默认模型名", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun handleTestConnectionClick() {
        if (isTestingConnection) return
        val ctx = requireContext()
        val protocol = UnlockAiPrefs.getNetworkProtocol(ctx)
        val baseUrl = UnlockAiPrefs.getNetworkBaseUrl(ctx, protocol)
        val apiKey = UnlockAiPrefs.getNetworkApiKey(ctx, protocol)
        val modelName = UnlockAiPrefs.getNetworkModelName(ctx, protocol)

        val problems = mutableListOf<String>()
        val urlProblem = NetworkModelClient.validateHttpsUrl(baseUrl)
        if (urlProblem != null) {
            problems.add(urlProblem)
        }
        if (apiKey.isEmpty()) {
            problems.add("API Key 尚未填写")
        }
        if (modelName.isEmpty()) {
            problems.add("模型名称不能为空")
        }

        if (problems.isNotEmpty()) {
            AlertDialog.Builder(ctx)
                .setTitle("配置尚未完善")
                .setMessage(problems.joinToString("\n• ", prefix = "请先检查以下内容：\n• "))
                .setPositiveButton("知道了", null)
                .show()
            return
        }

        isTestingConnection = true
        testConnPref.isEnabled = false
        testConnPref.summary = "正在发送 HTTPS 连接测试..."

        val cancelled = AtomicBoolean(false)
        lateinit var loadingDialog: AlertDialog
        loadingDialog = AlertDialog.Builder(ctx)
            .setTitle("正在测试连接")
            .setMessage("正在通过 ${protocol.label} 请求模型 $modelName …")
            .setCancelable(false)
            .setNegativeButton("取消") { _, _ ->
                cancelled.set(true)
                if (activeLoadingDialog === loadingDialog) {
                    activeLoadingDialog = null
                }
                finishTestUiState()
            }
            .show()
        activeLoadingDialog = loadingDialog

        val idleTimeoutMs = UnlockAiPrefs.getNotiSumHybridTimeoutSec(ctx) * 1000
        val disableThinking = UnlockAiPrefs.isNetworkDisableThinking(ctx)
        Thread {
            val result = NetworkModelClient.testConnection(
                protocol = protocol,
                baseUrl = baseUrl,
                apiKey = apiKey,
                modelName = modelName,
                timeoutMs = idleTimeoutMs,
                disableThinking = disableThinking
            )
            activity?.runOnUiThread {
                if (activeLoadingDialog === loadingDialog) {
                    activeLoadingDialog = null
                }
                try {
                    if (loadingDialog.isShowing) {
                        loadingDialog.dismiss()
                    }
                } catch (_: Throwable) {
                }
                val act = activity
                if (!isAdded || act == null || act.isFinishing || act.isDestroyed) {
                    return@runOnUiThread
                }
                if (cancelled.get()) {
                    return@runOnUiThread
                }
                finishTestUiState()

                if (result.success) {
                    val preview = if (result.text.length > 120) {
                        result.text.substring(0, 120) + "…"
                    } else {
                        result.text
                    }
                    AlertDialog.Builder(act)
                        .setTitle("连接成功（${result.latencyMs} ms）")
                        .setMessage(
                            "协议：${protocol.label}\n" +
                                "接口：${result.endpoint}\n" +
                                "模型：$modelName\n" +
                                "密钥：${UnlockAiPrefs.maskApiKey(apiKey)}\n\n" +
                                "模型回复：$preview"
                        )
                        .setPositiveButton("确定", null)
                        .show()
                } else {
                    val endpointLine = if (result.endpoint.isNotEmpty()) {
                        "接口：${result.endpoint}\n"
                    } else {
                        ""
                    }
                    AlertDialog.Builder(act)
                        .setTitle("连接失败（${result.latencyMs} ms）")
                        .setMessage(
                            "协议：${protocol.label}\n" +
                                endpointLine +
                                "模型：$modelName\n" +
                                "密钥：${UnlockAiPrefs.maskApiKey(apiKey)}\n\n" +
                                "失败原因：${result.errorMessage}"
                        )
                        .setPositiveButton("知道了", null)
                        .show()
                }
            }
        }.start()
    }

    private fun finishTestUiState() {
        isTestingConnection = false
        if (::testConnPref.isInitialized) {
            testConnPref.isEnabled = true
            testConnPref.summary = "验证接口、密钥与模型可用性"
        }
    }

    private fun buildDialogInput(
        ctx: Context,
        initialText: String,
        hint: String,
        inputType: Int
    ): EditText {
        return EditText(ctx).apply {
            setText(initialText)
            setSelection(initialText.length)
            this.hint = hint
            this.inputType = inputType
            maxLines = 3
        }
    }

    private fun wrapDialogInput(ctx: Context, editText: EditText): FrameLayout {
        val padH = (22 * ctx.resources.displayMetrics.density).toInt()
        val padV = (8 * ctx.resources.displayMetrics.density).toInt()
        return FrameLayout(ctx).apply {
            setPadding(padH, padV, padH, padV)
            addView(editText)
        }
    }

    private fun syncFromPrefs() {
        val ctx = context ?: return
        val protocol = UnlockAiPrefs.getNetworkProtocol(ctx)
        protocolPref.summary = protocol.label
        baseUrlPref.summary = UnlockAiPrefs.getNetworkBaseUrl(ctx, protocol)
        apiKeyPref.summary = UnlockAiPrefs.maskApiKey(UnlockAiPrefs.getNetworkApiKey(ctx, protocol))
        modelNamePref.summary = UnlockAiPrefs.getNetworkModelName(ctx, protocol)
        disableThinkingPref.isChecked = UnlockAiPrefs.isNetworkDisableThinking(ctx)
    }
}
