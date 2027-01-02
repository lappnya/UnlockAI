package com.lapp.unlockai.ui

import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.lapp.unlockai.R

class GoodNudgeChatRecommendActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_goodnudge_chat_recommend)
        setupBackToolbar()

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(
                    R.id.goodnudge_chat_recommend_fragment_container,
                    GoodNudgeChatRecommendFragment()
                )
                .commit()
        }
    }

    data class ChatAppEntry(
        val label: String,
        val packageName: String
    )

    companion object {
        val SUPPORTED_CHAT_APPS: List<ChatAppEntry> = listOf(
            ChatAppEntry("QQ", "com.tencent.mobileqq")
        )

        fun formatEnabledAppLabels(enabledPkgs: Set<String>): String {
            return SUPPORTED_CHAT_APPS
                .filter { it.packageName in enabledPkgs }
                .joinToString("、") { it.label }
        }
    }
}

class GoodNudgeChatRecommendFragment : PreferenceFragmentCompat() {

    private lateinit var enabledAppsPref: Preference
    private lateinit var smartReplyPref: SwitchPreferenceCompat

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val accentColor = ctx.resolveOneUiAccentColor()
        val screen = preferenceManager.createPreferenceScreen(ctx)

        enabledAppsPref = Preference(ctx).apply {
            key = "goodnudge_chat_apps"
            title = "启用应用"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showEnabledAppsDialog()
                true
            }
        }
        screen.addPreference(enabledAppsPref)

        smartReplyPref = SwitchPreferenceCompat(ctx).apply {
            key = "goodnudge_chat_smart_reply"
            title = "生成聊天回复"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: true
                UnlockAiPrefs.setGoodNudgeChatSmartReplyEnabled(ctx, enabled)
                syncFromPrefs(pendingSmartReply = enabled)
                true
            }
        }
        screen.addPreference(smartReplyPref)

        preferenceScreen = screen
        syncFromPrefs()
    }

    override fun onResume() {
        super.onResume()
        if (::enabledAppsPref.isInitialized) {
            syncFromPrefs()
        }
    }

    private fun syncFromPrefs(
        pendingApps: Set<String>? = null,
        pendingSmartReply: Boolean? = null
    ) {
        val ctx = context ?: return
        val enabledApps = pendingApps ?: UnlockAiPrefs.getGoodNudgeChatApps(ctx)
        val smartReply = pendingSmartReply ?: UnlockAiPrefs.isGoodNudgeChatSmartReplyEnabled(ctx)

        val appLabels = GoodNudgeChatRecommendActivity.formatEnabledAppLabels(enabledApps)
        enabledAppsPref.summary = if (appLabels.isNotEmpty()) appLabels else "未选择"

        smartReplyPref.isChecked = smartReply
        smartReplyPref.summary = null
    }

    private fun showEnabledAppsDialog() {
        val ctx = context ?: return
        val entries = GoodNudgeChatRecommendActivity.SUPPORTED_CHAT_APPS
        val current = UnlockAiPrefs.getGoodNudgeChatApps(ctx)
        val labels = entries.map { it.label }.toTypedArray()
        val checked = entries.map { it.packageName in current }.toBooleanArray()

        AlertDialog.Builder(ctx)
            .setTitle("启用应用")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("确定") { _, _ ->
                val selected = buildSet {
                    entries.forEachIndexed { index, entry ->
                        if (checked[index]) {
                            add(entry.packageName)
                        }
                    }
                }
                UnlockAiPrefs.setGoodNudgeChatApps(ctx, selected)
                syncFromPrefs(pendingApps = selected)
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
