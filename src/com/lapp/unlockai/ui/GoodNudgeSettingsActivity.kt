package com.lapp.unlockai.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.preference.InsetPreferenceCategory

class GoodNudgeSettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_goodnudge_settings)
        setupBackToolbar()

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.goodnudge_fragment_container, GoodNudgePreferenceFragment())
                .commit()
        }
    }
}

class GoodNudgePreferenceFragment : PreferenceFragmentCompat() {

    private lateinit var unlockAutofillPref: SwitchPreferenceCompat
    private lateinit var restorePersonalDataPref: SwitchPreferenceCompat
    private lateinit var openNudgeSettingsPref: Preference
    private lateinit var openAppInfoPref: Preference

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val accentColor = ctx.resolveOneUiAccentColor()
        val screen = preferenceManager.createPreferenceScreen(ctx)

        unlockAutofillPref = SwitchPreferenceCompat(ctx).apply {
            key = "goodnudge_unlock_autofill"
            title = "解锁表单自动填充"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: true
                UnlockAiPrefs.setGoodNudgeUnlockAutofillEnabled(ctx, enabled)
                syncFromPrefs(pendingUnlockAutofill = enabled)
                true
            }
        }
        screen.addPreference(unlockAutofillPref)

        restorePersonalDataPref = SwitchPreferenceCompat(ctx).apply {
            key = "goodnudge_restore_personal_data"
            title = "恢复「个人数据」设置入口"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: true
                UnlockAiPrefs.setGoodNudgeRestorePersonalDataEnabled(ctx, enabled)
                syncFromPrefs(pendingRestorePersonalData = enabled)
                true
            }
        }
        screen.addPreference(restorePersonalDataPref)

        screen.addPreference(InsetPreferenceCategory(ctx))

        openNudgeSettingsPref = Preference(ctx).apply {
            key = "goodnudge_open_nudge_settings"
            title = "打开 Now Nudge 设置"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                openNowNudgeSettings(ctx)
                true
            }
        }
        screen.addPreference(openNudgeSettingsPref)

        openAppInfoPref = Preference(ctx).apply {
            key = "goodnudge_open_app_info"
            title = "管理三星智能建议应用信息"
            summary = "快速前往应用信息页执行强行停止，使新开关立即生效"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                openAppInfo(ctx, showFallbackToast = false)
                true
            }
        }
        screen.addPreference(openAppInfoPref)

        screen.addPreference(InsetPreferenceCategory(ctx))

        val aboutPref = Preference(ctx).apply {
            key = "goodnudge_about"
            title = getString(R.string.goodnudge_about_title)
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, GoodNudgeAboutActivity::class.java))
                true
            }
        }
        screen.addPreference(aboutPref)

        preferenceScreen = screen
        syncFromPrefs()
    }

    override fun onResume() {
        super.onResume()
        if (::unlockAutofillPref.isInitialized) {
            syncFromPrefs()
        }
    }

    private fun syncFromPrefs(
        pendingUnlockAutofill: Boolean? = null,
        pendingRestorePersonalData: Boolean? = null
    ) {
        val ctx = context ?: return
        val unlockAutofill =
            pendingUnlockAutofill ?: UnlockAiPrefs.isGoodNudgeUnlockAutofillEnabled(ctx)
        val restorePersonalData =
            pendingRestorePersonalData ?: UnlockAiPrefs.isGoodNudgeRestorePersonalDataEnabled(ctx)

        unlockAutofillPref.isChecked = unlockAutofill
        unlockAutofillPref.summary = if (unlockAutofill) {
            "放行国行地区封锁，在第三方应用表单中触发 Now Nudge 填充建议"
        } else {
            "已暂停，保持国行原厂关闭状态"
        }

        restorePersonalDataPref.isChecked = restorePersonalData
        restorePersonalDataPref.summary = if (restorePersonalData) {
            "在 Now Nudge 回忆设置中显示被国行隐藏的个人数据管理入口"
        } else {
            "已暂停，保持国行原厂隐藏状态"
        }

        val installedVersion = resolveSmartSuggestionsVersion(ctx)
        openNudgeSettingsPref.summary = if (installedVersion != null) {
            "已检测到三星智能建议 v$installedVersion · 点击前往系统 Now Nudge 设置"
        } else {
            "未检测到三星智能建议（$PKG_SMART_SUGGESTIONS）"
        }
    }

    private fun resolveSmartSuggestionsVersion(ctx: Context): String? {
        return try {
            val info = ctx.packageManager.getPackageInfo(PKG_SMART_SUGGESTIONS, 0)
            info.versionName?.takeIf { it.isNotBlank() } ?: "已安装"
        } catch (_: Throwable) {
            null
        }
    }

    private fun openNowNudgeSettings(ctx: Context) {
        val intent = Intent(ACTION_NUDGE_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            ctx.startActivity(intent)
        } catch (_: Throwable) {
            openAppInfo(ctx, showFallbackToast = true)
        }
    }

    private fun openAppInfo(ctx: Context, showFallbackToast: Boolean) {
        val infoIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", PKG_SMART_SUGGESTIONS, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            ctx.startActivity(infoIntent)
            if (showFallbackToast) {
                Toast.makeText(
                    ctx,
                    "无法直达 Now Nudge 设置，已打开三星智能建议应用信息",
                    Toast.LENGTH_SHORT
                ).show()
            }
        } catch (_: Throwable) {
            Toast.makeText(ctx, "未找到三星智能建议应用信息页", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val PKG_SMART_SUGGESTIONS = "com.samsung.android.smartsuggestions"
        private const val ACTION_NUDGE_SETTINGS =
            "com.samsung.android.smartsuggestions.NUDGE_SETTINGS"
    }
}
