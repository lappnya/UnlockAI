package com.lapp.unlockai.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SeslSwitchPreferenceScreen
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
    private lateinit var unlockChatRecommendPref: SeslSwitchPreferenceScreen
    private lateinit var unlockNotificationNudgePref: SwitchPreferenceCompat
    private lateinit var restorePersonalDataPref: SwitchPreferenceCompat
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

        unlockChatRecommendPref = SeslSwitchPreferenceScreen(ctx).apply {
            key = "goodnudge_unlock_chat_recommend"
            title = getString(R.string.goodnudge_chat_recommend_title)
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, GoodNudgeChatRecommendActivity::class.java))
                true
            }
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: true
                UnlockAiPrefs.setGoodNudgeUnlockChatRecommendEnabled(ctx, enabled)
                syncFromPrefs(pendingUnlockChatRecommend = enabled)
                true
            }
        }
        screen.addPreference(unlockChatRecommendPref)

        unlockNotificationNudgePref = SwitchPreferenceCompat(ctx).apply {
            key = "goodnudge_unlock_notification_nudge"
            title = "解锁通知栏 Nudge"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: true
                UnlockAiPrefs.setGoodNudgeUnlockNotificationNudgeEnabled(ctx, enabled)
                syncFromPrefs(pendingUnlockNotificationNudge = enabled)
                true
            }
        }
        screen.addPreference(unlockNotificationNudgePref)

        screen.addPreference(InsetPreferenceCategory(ctx))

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

        openAppInfoPref = Preference(ctx).apply {
            key = "goodnudge_open_app_info"
            title = "管理应用信息"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                ctx.openAppDetails(PKG_SMART_SUGGESTIONS)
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
        pendingUnlockChatRecommend: Boolean? = null,
        pendingUnlockNotificationNudge: Boolean? = null,
        pendingRestorePersonalData: Boolean? = null
    ) {
        val ctx = context ?: return
        val unlockAutofill =
            pendingUnlockAutofill ?: UnlockAiPrefs.isGoodNudgeUnlockAutofillEnabled(ctx)
        val unlockChatRecommend =
            pendingUnlockChatRecommend ?: UnlockAiPrefs.isGoodNudgeUnlockChatRecommendEnabled(ctx)
        val unlockNotificationNudge =
            pendingUnlockNotificationNudge
                ?: UnlockAiPrefs.isGoodNudgeUnlockNotificationNudgeEnabled(ctx)
        val chatApps = UnlockAiPrefs.getGoodNudgeChatApps(ctx)
        val chatSmartReply = UnlockAiPrefs.isGoodNudgeChatSmartReplyEnabled(ctx)
        val restorePersonalData =
            pendingRestorePersonalData ?: UnlockAiPrefs.isGoodNudgeRestorePersonalDataEnabled(ctx)

        unlockAutofillPref.isChecked = unlockAutofill
        unlockAutofillPref.summary = null

        unlockChatRecommendPref.isChecked = unlockChatRecommend
        unlockChatRecommendPref.summary = if (!unlockChatRecommend) {
            "已关闭"
        } else {
            val appLabels = GoodNudgeChatRecommendActivity.formatEnabledAppLabels(chatApps)
            if (appLabels.isEmpty()) {
                "未选择应用"
            } else if (chatSmartReply) {
                appLabels
            } else {
                "$appLabels · 仅行动建议"
            }
        }

        unlockNotificationNudgePref.isChecked = unlockNotificationNudge
        unlockNotificationNudgePref.summary = null

        restorePersonalDataPref.isChecked = restorePersonalData
        restorePersonalDataPref.summary = null

        val installedVersion = resolveSmartSuggestionsVersion(ctx)
        openAppInfoPref.summary = if (installedVersion != null) {
            "三星智能建议 v$installedVersion"
        } else {
            "未检测到三星智能建议"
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

    companion object {
        const val PKG_SMART_SUGGESTIONS = "com.samsung.android.smartsuggestions"
    }
}
