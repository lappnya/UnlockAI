package com.lapp.unlockai.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.layout.ToolbarLayout
import dev.oneuiproject.oneui.preference.InsetPreferenceCategory

internal fun AppCompatActivity.setupBackToolbar(toolbarId: Int = R.id.toolbar_layout) {
    val toolbarLayout = findViewById<ToolbarLayout>(toolbarId)
    toolbarLayout.showNavigationButtonAsBack = true
    toolbarLayout.setNavigationButtonOnClickListener {
        onBackPressedDispatcher.onBackPressed()
    }
}

internal fun Context.resolveOneUiAccentColor(): Int {
    val tv = TypedValue()
    return if (theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimaryDark, tv, true)) {
        if (tv.resourceId != 0) ContextCompat.getColor(this, tv.resourceId) else tv.data
    } else {
        ContextCompat.getColor(this, R.color.notisum_accent_blue)
    }
}

internal fun Fragment.showSingleChoiceDialog(
    title: String,
    labels: Array<String>,
    checkedIndex: Int,
    onChoose: (Int) -> Unit
) {
    AlertDialog.Builder(requireContext())
        .setTitle(title)
        .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
            if (which in labels.indices) {
                onChoose(which)
            }
            dialog.dismiss()
        }
        .setNegativeButton("取消", null)
        .show()
}

internal fun Context.ensureCloudPrivacyAccepted(onAccepted: () -> Unit) {
    if (UnlockAiPrefs.isCloudPrivacyAccepted(this)) {
        onAccepted()
        return
    }
    AlertDialog.Builder(this)
        .setTitle("云端大模型隐私与免责声明")
        .setMessage(
            "启用云端大模型功能后，待处理的通知内容或健康指标上下文将通过 HTTPS 加密发送至你在「模型设置」中自行填写的外部大模型接口。\n\n" +
                "1. UnlockAI 仅在本地保存你的接口地址与密钥，绝不向开发者或未配置的服务端收集、上传个人数据或密钥。\n" +
                "2. 数据离开手机后的存储、审核、隐私合规以及接口调用费用，均由你选用的模型服务商或接口提供方决定与承担。\n" +
                "3. 若涉及个人敏感聊天、健康体征或涉密信息，请勿使用不受信任的第三方中转接口。"
        )
        .setPositiveButton("我已知晓并同意") { _, _ ->
            UnlockAiPrefs.setCloudPrivacyAccepted(this, true)
            onAccepted()
        }
        .setNegativeButton("暂不使用", null)
        .show()
}

internal fun Context.isIgnoringBatteryOptimizationsCompat(): Boolean {
    return try {
        val pm = getSystemService(PowerManager::class.java) ?: return true
        pm.isIgnoringBatteryOptimizations(packageName)
    } catch (_: Throwable) {
        true
    }
}

internal fun Fragment.openBatteryOptimizationSettings(ctx: Context) {
    val packageUri = Uri.parse("package:${ctx.packageName}")
    val candidates = if (!ctx.isIgnoringBatteryOptimizationsCompat()) {
        listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        )
    } else {
        listOf(
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        )
    }
    for (intent in candidates) {
        try {
            startActivity(intent)
            return
        } catch (_: Throwable) {
        }
    }
}

class NotiSumSettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_notisum_settings)
        setupBackToolbar()

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.notisum_fragment_container, NotiSumPreferenceFragment())
                .commit()
        }
    }
}

class NotiSumPreferenceFragment : PreferenceFragmentCompat() {

    private lateinit var backendPref: Preference
    private lateinit var conditionsPref: Preference

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val accentColor = ctx.resolveOneUiAccentColor()
        val screen = preferenceManager.createPreferenceScreen(ctx)

        backendPref = Preference(ctx).apply {
            key = "notisum_backend"
            title = getString(R.string.notisum_backend_title)
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, NotiSumBackendSettingsActivity::class.java))
                true
            }
        }
        screen.addPreference(backendPref)

        conditionsPref = Preference(ctx).apply {
            key = "notisum_conditions"
            title = getString(R.string.notisum_conditions_title)
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, NotiSumConditionSettingsActivity::class.java))
                true
            }
        }
        screen.addPreference(conditionsPref)

        screen.addPreference(InsetPreferenceCategory(ctx))

        val testPref = Preference(ctx).apply {
            key = "notisum_test"
            title = "摘要测试"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, NotiSumTestActivity::class.java))
                true
            }
        }
        screen.addPreference(testPref)

        screen.addPreference(InsetPreferenceCategory(ctx))

        val aboutPref = Preference(ctx).apply {
            key = "notisum_about"
            title = getString(R.string.notisum_about_title)
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, NotiSumAboutActivity::class.java))
                true
            }
        }
        screen.addPreference(aboutPref)

        preferenceScreen = screen
        syncFromPrefs()
    }

    override fun onResume() {
        super.onResume()
        if (::backendPref.isInitialized) {
            syncFromPrefs()
        }
    }

    private fun syncFromPrefs() {
        val ctx = context ?: return

        val mode = UnlockAiPrefs.getNotiSumModelMode(ctx)
        val timeoutLabel = UnlockAiPrefs.formatSecondsLabel(
            UnlockAiPrefs.getNotiSumHybridTimeoutSec(ctx)
        )
        backendPref.summary = when (mode) {
            SummaryModelMode.LOCAL -> "${mode.label} · 离线端侧 1B 推理"
            SummaryModelMode.NETWORK -> "${mode.label} · 超时 $timeoutLabel"
            SummaryModelMode.HYBRID -> "${mode.label} · 超时 $timeoutLabel 自动切换至本地模型"
        }

        val screenOffText = if (UnlockAiPrefs.isNotiSumRequireScreenOff(ctx)) {
            "仅息屏触发"
        } else {
            "亮屏/息屏均触发"
        }
        val cooldownText = UnlockAiPrefs.formatSecondsLabel(
            UnlockAiPrefs.getNotiSumCooldownSec(ctx)
        )
        val minChars = UnlockAiPrefs.getNotiSumSingleMinChars(ctx)
        conditionsPref.summary = "$screenOffText · $cooldownText · 单条 ≥${minChars}字"
    }
}
