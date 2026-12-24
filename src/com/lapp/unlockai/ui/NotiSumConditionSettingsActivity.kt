package com.lapp.unlockai.ui

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.preference.DescriptionPreference
import dev.oneuiproject.oneui.preference.InsetPreferenceCategory

class NotiSumConditionSettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_notisum_condition_settings)
        setupBackToolbar()

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(
                    R.id.notisum_conditions_fragment_container,
                    NotiSumConditionPreferenceFragment()
                )
                .commit()
        }
    }
}

class NotiSumConditionPreferenceFragment : PreferenceFragmentCompat() {

    private lateinit var screenOffPref: SwitchPreferenceCompat
    private lateinit var cooldownPref: Preference
    private lateinit var minCharsPref: Preference
    private lateinit var blockWordsPref: Preference
    private lateinit var historyAppsPref: Preference

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val accentColor = ctx.resolveOneUiAccentColor()
        val screen = preferenceManager.createPreferenceScreen(ctx)

        screenOffPref = SwitchPreferenceCompat(ctx).apply {
            key = "notisum_screen_off"
            title = "必须息屏"
            summary = "仅在息屏时触发后台摘要，亮屏期间的通知会在息屏后摘要"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                UnlockAiPrefs.setNotiSumRequireScreenOff(ctx, newValue as? Boolean ?: false)
                true
            }
        }
        screen.addPreference(screenOffPref)

        cooldownPref = Preference(ctx).apply {
            key = "notisum_cooldown"
            title = "消息冷却时间"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showCooldownDialog()
                true
            }
        }
        screen.addPreference(cooldownPref)

        screen.addPreference(InsetPreferenceCategory(ctx))

        minCharsPref = Preference(ctx).apply {
            key = "notisum_min_chars"
            title = "单条消息进入摘要字数"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showMinCharsDialog()
                true
            }
        }
        screen.addPreference(minCharsPref)

        blockWordsPref = Preference(ctx).apply {
            key = "notisum_block_words"
            title = "不进摘要拦截词"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, NotiSumBlockWordsActivity::class.java))
                true
            }
        }
        screen.addPreference(blockWordsPref)

        screen.addPreference(InsetPreferenceCategory(ctx))

        historyAppsPref = Preference(ctx).apply {
            key = "notisum_history_apps"
            title = "叠加历史记录应用"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, NotiSumHistoryAppsActivity::class.java))
                true
            }
        }
        screen.addPreference(historyAppsPref)

        val footerDesc = DescriptionPreference(ctx).apply {
            key = "notisum_conditions_footer"
            title = "息屏触发、消息冷却、单条触发字数、拦截词与叠加历史应用均支持免重启实时同步；多条消息堆叠合并仍以合计 12 字为门槛。"
            isSelectable = false
            isPersistent = false
        }
        screen.addPreference(footerDesc)

        preferenceScreen = screen
        syncFromPrefs()
    }

    override fun onResume() {
        super.onResume()
        if (::screenOffPref.isInitialized) {
            syncFromPrefs()
        }
    }

    private fun showCooldownDialog() {
        val ctx = requireContext()
        val options = UnlockAiPrefs.COOLDOWN_OPTIONS
        val labels = options.map { UnlockAiPrefs.formatSecondsLabel(it) }.toTypedArray()
        val current = UnlockAiPrefs.getNotiSumCooldownSec(ctx)
        val checkedIndex = options.indexOf(current).coerceAtLeast(0)

        showSingleChoiceDialog("消息冷却时间", labels, checkedIndex) { which ->
            UnlockAiPrefs.setNotiSumCooldownSec(ctx, options[which])
            syncFromPrefs()
        }
    }

    private fun showMinCharsDialog() {
        val ctx = requireContext()
        val options = UnlockAiPrefs.SINGLE_MIN_CHAR_OPTIONS
        val current = UnlockAiPrefs.getNotiSumSingleMinChars(ctx)
        val labels = (options.map { chars ->
            if (chars == UnlockAiPrefs.DEFAULT_SINGLE_MIN_CHARS) {
                "$chars 字（默认）"
            } else {
                "$chars 字"
            }
        } + listOf("自定义字数…")).toTypedArray()
        val presetIndex = options.indexOf(current)
        val checkedIndex = if (presetIndex >= 0) presetIndex else options.size

        showSingleChoiceDialog("单条消息进入摘要字数", labels, checkedIndex) { which ->
            if (which in options.indices) {
                UnlockAiPrefs.setNotiSumSingleMinChars(ctx, options[which])
                syncFromPrefs()
            } else {
                showCustomMinCharsDialog(current)
            }
        }
    }

    private fun showCustomMinCharsDialog(currentChars: Int) {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            setText(currentChars.toString())
            setSelection(text.length)
            hint = "${UnlockAiPrefs.MIN_CUSTOM_SINGLE_CHARS} ~ ${UnlockAiPrefs.MAX_CUSTOM_SINGLE_CHARS} 字"
            inputType = InputType.TYPE_CLASS_NUMBER
            maxLines = 1
        }
        val padH = (22 * ctx.resources.displayMetrics.density).toInt()
        val padV = (8 * ctx.resources.displayMetrics.density).toInt()
        val container = FrameLayout(ctx).apply {
            setPadding(padH, padV, padH, padV)
            addView(input)
        }

        AlertDialog.Builder(ctx)
            .setTitle("自定义单条触发字数")
            .setMessage("输入 ${UnlockAiPrefs.MIN_CUSTOM_SINGLE_CHARS} 到 ${UnlockAiPrefs.MAX_CUSTOM_SINGLE_CHARS} 之间的整数，低于该字数的单条通知将跳过摘要。")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                val parsed = raw.toIntOrNull()
                if (parsed == null) {
                    Toast.makeText(ctx, "请输入有效的数字", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (parsed !in UnlockAiPrefs.MIN_CUSTOM_SINGLE_CHARS..UnlockAiPrefs.MAX_CUSTOM_SINGLE_CHARS) {
                    Toast.makeText(
                        ctx,
                        "请输入 ${UnlockAiPrefs.MIN_CUSTOM_SINGLE_CHARS} ~ ${UnlockAiPrefs.MAX_CUSTOM_SINGLE_CHARS} 之间的字数",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setPositiveButton
                }
                UnlockAiPrefs.setNotiSumSingleMinChars(ctx, parsed)
                syncFromPrefs()
                Toast.makeText(ctx, "已设为至少 $parsed 字并同步", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun syncFromPrefs() {
        val ctx = context ?: return
        screenOffPref.isChecked = UnlockAiPrefs.isNotiSumRequireScreenOff(ctx)

        val cooldownSec = UnlockAiPrefs.getNotiSumCooldownSec(ctx)
        cooldownPref.summary = if (cooldownSec <= 0) {
            "关闭冷却（收到消息约 3 秒后直接尝试摘要）"
        } else {
            "${UnlockAiPrefs.formatSecondsLabel(cooldownSec)}（连续新消息会重置倒计时）"
        }

        val minChars = UnlockAiPrefs.getNotiSumSingleMinChars(ctx)
        minCharsPref.summary = if (minChars == UnlockAiPrefs.DEFAULT_SINGLE_MIN_CHARS) {
            "至少 $minChars 字（默认；多条堆叠仍为 12 字）"
        } else {
            "至少 $minChars 字（多条堆叠仍为 12 字）"
        }

        val keywords = UnlockAiPrefs.getNotiSumBlockKeywords(ctx)
        blockWordsPref.summary = if (keywords.isEmpty()) {
            "未启用拦截词（0 个，点此管理）"
        } else {
            val preview = keywords.take(3).joinToString("、")
            val suffix = if (keywords.size > 3) " 等" else ""
            "已启用 ${keywords.size} 个（$preview$suffix）"
        }

        val historyPkgs = UnlockAiPrefs.getNotiSumHistoryPackages(ctx)
        historyAppsPref.summary = when {
            historyPkgs.isEmpty() -> "已关闭（不查询任何应用通知历史）"
            historyPkgs.size <= 3 -> {
                val labels = historyPkgs.map { UnlockAiPrefs.resolveHistoryAppLabel(ctx, it) }
                "已开启：${labels.joinToString("、")}"
            }
            else -> {
                val labels = historyPkgs.take(2).map { UnlockAiPrefs.resolveHistoryAppLabel(ctx, it) }
                "已开启：${labels.joinToString("、")} 等 ${historyPkgs.size} 个应用"
            }
        }
    }
}
