package com.lapp.unlockai.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.preference.InsetPreferenceCategory

class HealthInSettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_healthin_settings)
        setupBackToolbar()

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.healthin_fragment_container, HealthInPreferenceFragment())
                .commit()
        }
    }
}

class HealthInPreferenceFragment : PreferenceFragmentCompat() {

    private lateinit var setFeaturesPref: SwitchPreferenceCompat
    private lateinit var dataDevModePref: SwitchPreferenceCompat
    private lateinit var cloudAiPref: SwitchPreferenceCompat
    private lateinit var cloudTimeoutPref: Preference
    private lateinit var cloudPromptPref: Preference
    private lateinit var networkApiPref: Preference
    private lateinit var batteryOptPref: Preference
    private lateinit var openHealthPref: Preference

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val accentColor = ctx.resolveOneUiAccentColor()
        val screen = preferenceManager.createPreferenceScreen(ctx)

        setFeaturesPref = SwitchPreferenceCompat(ctx).apply {
            key = "healthin_unlock_set_features"
            title = "解锁 Set Features 菜单"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: true
                UnlockAiPrefs.setHealthInSetFeaturesEnabled(ctx, enabled)
                syncFromPrefs(pendingSetFeatures = enabled)
                true
            }
        }
        screen.addPreference(setFeaturesPref)

        dataDevModePref = SwitchPreferenceCompat(ctx).apply {
            key = "healthin_data_dev_mode"
            title = "开启 DataPlatform 开发者模式"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: false
                UnlockAiPrefs.setHealthInDataDevModeEnabled(ctx, enabled)
                syncFromPrefs(pendingDataDevMode = enabled)
                true
            }
        }
        screen.addPreference(dataDevModePref)

        screen.addPreference(InsetPreferenceCategory(ctx))

        cloudAiPref = SwitchPreferenceCompat(ctx).apply {
            key = "healthin_cloud_ai_enabled"
            title = "接入云端健康助手"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: false
                if (!enabled) {
                    UnlockAiPrefs.setHealthInCloudAiEnabled(ctx, false)
                    syncFromPrefs(pendingCloudAi = false)
                    true
                } else {
                    ctx.ensureCloudPrivacyAccepted {
                        UnlockAiPrefs.setHealthInCloudAiEnabled(ctx, true)
                        syncFromPrefs(pendingCloudAi = true)
                    }
                    false
                }
            }
        }
        screen.addPreference(cloudAiPref)

        cloudTimeoutPref = Preference(ctx).apply {
            key = "healthin_cloud_timeout"
            title = "无输出超时时间"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showCloudTimeoutDialog()
                true
            }
        }
        screen.addPreference(cloudTimeoutPref)

        cloudPromptPref = Preference(ctx).apply {
            key = "healthin_cloud_prompt"
            title = "健康助手提示词设置"
            summary = "编辑提示词模板，并可模拟健康数据试跑云端生成"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(
                    Intent(ctx, NotiSumPromptActivity::class.java).putExtra(
                        NotiSumPromptActivity.EXTRA_PROMPT_SCOPE,
                        NotiSumPromptActivity.SCOPE_HEALTHIN
                    )
                )
                true
            }
        }
        screen.addPreference(cloudPromptPref)

        networkApiPref = Preference(ctx).apply {
            key = "healthin_network_api"
            title = "网络大模型接口配置"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, ModelSettingsActivity::class.java))
                true
            }
        }
        screen.addPreference(networkApiPref)

        batteryOptPref = Preference(ctx).apply {
            key = "healthin_battery_optimization"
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

        screen.addPreference(InsetPreferenceCategory(ctx))

        openHealthPref = Preference(ctx).apply {
            key = "healthin_open_shealth"
            title = "打开三星健康"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                launchSamsungHealth(ctx)
                true
            }
        }
        screen.addPreference(openHealthPref)

        screen.addPreference(InsetPreferenceCategory(ctx))

        val aboutPref = Preference(ctx).apply {
            key = "healthin_about"
            title = getString(R.string.healthin_about_title)
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, HealthInAboutActivity::class.java))
                true
            }
        }
        screen.addPreference(aboutPref)

        preferenceScreen = screen
        syncFromPrefs()
    }

    override fun onResume() {
        super.onResume()
        if (::setFeaturesPref.isInitialized) {
            syncFromPrefs()
        }
    }

    private fun showCloudTimeoutDialog() {
        val ctx = requireContext()
        val options = UnlockAiPrefs.HYBRID_TIMEOUT_OPTIONS
        val labels = options.map { UnlockAiPrefs.formatSecondsLabel(it) }.toTypedArray()
        val current = UnlockAiPrefs.getHealthInCloudTimeoutSec(ctx)
        val checkedIndex = options.indexOf(current).coerceAtLeast(0)

        showSingleChoiceDialog("云端无输出超时时间", labels, checkedIndex) { which ->
            UnlockAiPrefs.setHealthInCloudTimeoutSec(ctx, options[which])
            syncFromPrefs()
        }
    }

    private fun syncFromPrefs(
        pendingSetFeatures: Boolean? = null,
        pendingDataDevMode: Boolean? = null,
        pendingCloudAi: Boolean? = null
    ) {
        val ctx = context ?: return
        val setFeaturesEnabled = pendingSetFeatures ?: UnlockAiPrefs.isHealthInSetFeaturesEnabled(ctx)
        val dataDevModeEnabled = pendingDataDevMode ?: UnlockAiPrefs.isHealthInDataDevModeEnabled(ctx)
        val cloudAiEnabled = pendingCloudAi ?: UnlockAiPrefs.isHealthInCloudAiEnabled(ctx)

        setFeaturesPref.isChecked = setFeaturesEnabled
        setFeaturesPref.summary = "免建文件夹并跳过密码弹窗，在「关于三星健康」连续点击版本号即可进入"

        dataDevModePref.isChecked = dataDevModeEnabled
        dataDevModePref.summary = if (dataDevModeEnabled) {
            "允许健康助手等第三方应用读取三星健康数据"
        } else {
            "免密开启 DataPlatform 开发者模式，便于健康助手同步运动数据到微信运动等"
        }

        cloudAiPref.isChecked = cloudAiEnabled
        cloudAiPref.summary = if (cloudAiEnabled) {
            "复用全局「模型设置」中的 HTTPS 接口生成健康洞察"
        } else {
            "关闭时保持三星健康原逻辑；开启后用云端大模型替代不兼容的端侧组件"
        }

        cloudTimeoutPref.isVisible = cloudAiEnabled
        cloudPromptPref.isVisible = cloudAiEnabled
        networkApiPref.isVisible = cloudAiEnabled
        batteryOptPref.isVisible = cloudAiEnabled

        if (cloudAiEnabled) {
            val timeoutSec = UnlockAiPrefs.getHealthInCloudTimeoutSec(ctx)
            cloudTimeoutPref.summary = "${UnlockAiPrefs.formatSecondsLabel(timeoutSec)}（停止输出超此时长放弃本次请求）"

            val netConfig = NetworkModelClient.resolveSavedNetworkConfig(ctx)
            networkApiPref.summary = if (netConfig.valid) {
                "${netConfig.protocol.label} · ${netConfig.modelName}"
            } else {
                "当前未就绪：${netConfig.errorMessage}（点击配置）"
            }

            val ignoring = ctx.isIgnoringBatteryOptimizationsCompat()
            batteryOptPref.title = if (ignoring) "后台电池策略已放行" else "放开后台电池限制（建议）"
            batteryOptPref.summary = if (ignoring) {
                "已设为「不受限制」，后台拉取健康洞察更稳定"
            } else {
                "当前受系统省电限制，后台调用云端模型可能断网超时，点此设为「不受限制」"
            }
        }

        val installedVersion = resolveSamsungHealthVersion(ctx)
        openHealthPref.summary = if (installedVersion != null) {
            "已检测到国际版 v$installedVersion · 点击前往，进入「设置 → 关于三星健康」"
        } else {
            "未检测到三星健康（$PKG_SAMSUNG_HEALTH）"
        }
    }

    private fun resolveSamsungHealthVersion(ctx: Context): String? {
        return try {
            val info = ctx.packageManager.getPackageInfo(PKG_SAMSUNG_HEALTH, 0)
            info.versionName?.takeIf { it.isNotBlank() } ?: "已安装"
        } catch (_: Throwable) {
            null
        }
    }

    private fun launchSamsungHealth(ctx: Context) {
        val launchIntent = ctx.packageManager.getLaunchIntentForPackage(PKG_SAMSUNG_HEALTH)
        if (launchIntent == null) {
            Toast.makeText(ctx, "未找到可打开的三星健康应用", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(launchIntent)
        } catch (_: Throwable) {
            Toast.makeText(ctx, "打开三星健康失败", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val PKG_SAMSUNG_HEALTH = "com.sec.android.app.shealth"
    }
}
