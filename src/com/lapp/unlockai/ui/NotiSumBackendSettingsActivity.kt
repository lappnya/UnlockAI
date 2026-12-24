package com.lapp.unlockai.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.preference.InsetPreferenceCategory

class NotiSumBackendSettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_notisum_backend_settings)
        setupBackToolbar()

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(
                    R.id.notisum_backend_fragment_container,
                    NotiSumBackendPreferenceFragment()
                )
                .commit()
        }
    }
}

class NotiSumBackendPreferenceFragment : PreferenceFragmentCompat() {

    private lateinit var modelModePref: Preference
    private lateinit var hybridTimeoutPref: Preference
    private lateinit var promptPref: Preference
    private lateinit var networkApiSpacer: InsetPreferenceCategory
    private lateinit var networkApiPref: Preference
    private lateinit var batteryOptPref: Preference

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val accentColor = ctx.resolveOneUiAccentColor()
        val screen = preferenceManager.createPreferenceScreen(ctx)

        modelModePref = Preference(ctx).apply {
            key = "notisum_model_mode"
            title = "模型选择"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showModelModeDialog()
                true
            }
        }
        screen.addPreference(modelModePref)

        hybridTimeoutPref = Preference(ctx).apply {
            key = "notisum_hybrid_timeout"
            title = "无输出超时时间"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showHybridTimeoutDialog()
                true
            }
        }
        screen.addPreference(hybridTimeoutPref)

        promptPref = Preference(ctx).apply {
            key = "notisum_prompt"
            title = "模型提示词设置"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, NotiSumPromptActivity::class.java))
                true
            }
        }
        screen.addPreference(promptPref)

        networkApiSpacer = InsetPreferenceCategory(ctx).apply {
            key = "notisum_backend_api_spacer"
        }
        screen.addPreference(networkApiSpacer)

        networkApiPref = Preference(ctx).apply {
            key = "notisum_network_api"
            title = "网络大模型接口配置"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, ModelSettingsActivity::class.java))
                true
            }
        }
        screen.addPreference(networkApiPref)

        batteryOptPref = Preference(ctx).apply {
            key = "notisum_battery_optimization"
            title = "后台电池优化状态"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                openBatteryOptimizationSettings(ctx)
                true
            }
        }
        screen.addPreference(batteryOptPref)

        preferenceScreen = screen
        syncFromPrefs()
    }

    override fun onResume() {
        super.onResume()
        if (::modelModePref.isInitialized) {
            syncFromPrefs()
        }
    }

    private fun showModelModeDialog() {
        val ctx = requireContext()
        val modes = listOf(
            SummaryModelMode.LOCAL,
            SummaryModelMode.NETWORK,
            SummaryModelMode.HYBRID
        )
        val labels = arrayOf(
            "本地模型",
            "网络模型",
            "混合（网络超时自动切换至本地模型）"
        )
        val current = UnlockAiPrefs.getNotiSumModelMode(ctx)
        val checkedIndex = modes.indexOf(current).coerceAtLeast(0)

        showSingleChoiceDialog("模型选择", labels, checkedIndex) { which ->
            val chosen = modes[which]
            if (chosen == SummaryModelMode.NETWORK || chosen == SummaryModelMode.HYBRID) {
                ctx.ensureCloudPrivacyAccepted {
                    UnlockAiPrefs.setNotiSumModelMode(ctx, chosen)
                    syncFromPrefs()
                }
            } else {
                UnlockAiPrefs.setNotiSumModelMode(ctx, chosen)
                syncFromPrefs()
            }
        }
    }

    private fun showHybridTimeoutDialog() {
        val ctx = requireContext()
        val options = UnlockAiPrefs.HYBRID_TIMEOUT_OPTIONS
        val labels = options.map { UnlockAiPrefs.formatSecondsLabel(it) }.toTypedArray()
        val current = UnlockAiPrefs.getNotiSumHybridTimeoutSec(ctx)
        val checkedIndex = options.indexOf(current).coerceAtLeast(0)

        showSingleChoiceDialog("云端无输出超时时间", labels, checkedIndex) { which ->
            UnlockAiPrefs.setNotiSumHybridTimeoutSec(ctx, options[which])
            syncFromPrefs()
        }
    }

    private fun syncFromPrefs() {
        val ctx = context ?: return

        val mode = UnlockAiPrefs.getNotiSumModelMode(ctx)
        modelModePref.summary = mode.label

        val needsNetwork = (mode == SummaryModelMode.HYBRID || mode == SummaryModelMode.NETWORK)
        val timeoutSec = UnlockAiPrefs.getNotiSumHybridTimeoutSec(ctx)
        val timeoutLabel = UnlockAiPrefs.formatSecondsLabel(timeoutSec)
        hybridTimeoutPref.isVisible = needsNetwork
        hybridTimeoutPref.summary = if (mode == SummaryModelMode.HYBRID) {
            "$timeoutLabel（停止输出超此时长自动切本地）"
        } else {
            "$timeoutLabel（停止输出超此时长放弃本次摘要）"
        }

        networkApiSpacer.isVisible = needsNetwork
        networkApiPref.isVisible = needsNetwork
        batteryOptPref.isVisible = needsNetwork
        if (needsNetwork) {
            val ignoring = ctx.isIgnoringBatteryOptimizationsCompat()
            batteryOptPref.title = if (ignoring) "后台电池策略已放行" else "放开后台电池限制（建议）"
            batteryOptPref.summary = if (ignoring) {
                "已设为「不受限制」，息屏后台调用云端模型更稳定"
            } else {
                "当前受系统省电限制，息屏后台请求可能超时断网，点此设为「不受限制」"
            }
        }
    }
}
