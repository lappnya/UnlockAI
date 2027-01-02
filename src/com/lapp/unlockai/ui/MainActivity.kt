package com.lapp.unlockai.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceViewHolder
import androidx.preference.SeslSwitchPreferenceScreen
import com.lapp.unlockai.BuildConfig
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.preference.DescriptionPreference
import dev.oneuiproject.oneui.preference.InsetPreferenceCategory

class MainActivity : AppCompatActivity() {

    private var renderedLayoutMode: HomeLayoutMode? = null
    private var renderedShowIncomplete: Boolean? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        ensureHomeFragment(force = savedInstanceState == null)
        // The service keeps its own copy, which would outlive cleared or reinstalled app data.
        if (savedInstanceState == null) {
            TextAiSync.push(this)
            handleShortcutIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShortcutIntent(intent)
    }

    private fun handleShortcutIntent(launchIntent: Intent?) {
        val target = launchIntent?.getStringExtra(EXTRA_SHORTCUT_TARGET) ?: return
        launchIntent.removeExtra(EXTRA_SHORTCUT_TARGET)
        if (target == TARGET_NOTISUM) {
            if (UnlockAiPrefs.isNotiSumEnabled(this)) {
                startActivity(Intent(this, NotiSumSettingsActivity::class.java))
            } else {
                Toast.makeText(this, "请先开启 NotiSum 总开关", Toast.LENGTH_SHORT).show()
            }
        }
    }

    companion object {
        const val EXTRA_SHORTCUT_TARGET = "unlockai_target"
        const val TARGET_NOTISUM = "notisum"
    }

    override fun onResume() {
        super.onResume()
        ensureHomeFragment(force = false)
    }

    private fun ensureHomeFragment(force: Boolean) {
        val currentLayout = UnlockAiPrefs.getHomeLayoutMode(this)
        val currentShowIncomplete = UnlockAiPrefs.isShowIncompleteModules(this)
        val existing = supportFragmentManager.findFragmentById(R.id.home_fragment_container)

        if (!force
            && existing != null
            && renderedLayoutMode == currentLayout
            && renderedShowIncomplete == currentShowIncomplete
        ) {
            return
        }

        val target: Fragment = if (currentLayout == HomeLayoutMode.GRID) {
            HomeGridFragment()
        } else {
            HomePreferenceFragment()
        }

        supportFragmentManager
            .beginTransaction()
            .replace(R.id.home_fragment_container, target)
            .commitAllowingStateLoss()

        renderedLayoutMode = currentLayout
        renderedShowIncomplete = currentShowIncomplete
    }
}

class HomePreferenceFragment : PreferenceFragmentCompat() {

    private val moduleSwitches = mutableListOf<Pair<UnlockModule, SeslSwitchPreferenceScreen>>()

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val isCompact = UnlockAiPrefs.getHomeLayoutMode(ctx) == HomeLayoutMode.COMPACT
        val showIncomplete = UnlockAiPrefs.isShowIncompleteModules(ctx)
        val screen = preferenceManager.createPreferenceScreen(ctx)
        moduleSwitches.clear()

        ModuleRegistry.visibleModules(showIncomplete = showIncomplete).forEach { module ->
            val pref = object : SeslSwitchPreferenceScreen(ctx) {
                override fun onBindViewHolder(holder: PreferenceViewHolder) {
                    super.onBindViewHolder(holder)
                    // sesl_preference_switch_screen aligns icon_frame to start, making icons sit
                    // closer to the left edge than Preference's centered icon_frame (settingsPref).
                    val iconFrame = holder.findViewById(android.R.id.icon)?.parent as? LinearLayout
                    iconFrame?.gravity = Gravity.CENTER
                }
            }.apply {
                key = "home_mod_${module.id.name.lowercase()}"
                title = module.title
                summary = if (isCompact) {
                    null
                } else if (module.isCompleted) {
                    module.subtitle
                } else {
                    "${module.subtitle}（${module.badgeText}）"
                }
                icon = ContextCompat.getDrawable(ctx, module.iconRes)
                isPersistent = false
                isChecked = module.isCompleted && UnlockAiPrefs.isModuleEnabled(ctx, module.id)
                setOnPreferenceClickListener {
                    handleModuleClick(ctx, module)
                    true
                }
                setOnPreferenceChangeListener { _, newValue ->
                    if (!module.isCompleted) {
                        Toast.makeText(
                            ctx,
                            "${module.title} 正在规划中，敬请期待",
                            Toast.LENGTH_SHORT
                        ).show()
                        false
                    } else {
                        val enabled = newValue as? Boolean ?: true
                        if (enabled && needsWriteUpNotice(ctx, module)) {
                            ctx.ensureTextAiNoticeAccepted(module.id) {
                                UnlockAiPrefs.setModuleEnabled(ctx, module.id, true)
                                isChecked = true
                                checkWriteUpScope(this@HomePreferenceFragment, module.id)
                            }
                            false
                        } else {
                            UnlockAiPrefs.setModuleEnabled(ctx, module.id, enabled)
                            if (enabled) {
                                checkWriteUpScope(this@HomePreferenceFragment, module.id)
                            }
                            true
                        }
                    }
                }
            }
            moduleSwitches.add(module to pref)
            screen.addPreference(pref)
        }

        screen.addPreference(InsetPreferenceCategory(ctx))

        val settingsPref = Preference(ctx).apply {
            key = "home_settings"
            title = getString(R.string.home_settings_title)
            summary = if (isCompact) null else getString(R.string.home_settings_subtitle)
            icon = ContextCompat.getDrawable(ctx, R.drawable.ic_circle_settings)
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, SettingsActivity::class.java))
                true
            }
        }
        screen.addPreference(settingsPref)

        val verName = ctx.resolveAppVersionName()
        val versionDesc = DescriptionPreference(ctx).apply {
            key = "home_version"
            title = "UnlockAI · $verName"
            isSelectable = false
            isPersistent = false
        }
        screen.addPreference(versionDesc)

        preferenceScreen = screen
    }

    override fun onResume() {
        super.onResume()
        val ctx = context ?: return
        moduleSwitches.forEach { (module, pref) ->
            pref.isChecked = module.isCompleted && UnlockAiPrefs.isModuleEnabled(ctx, module.id)
        }
    }
}

internal fun Context.resolveAppVersionName(): String = try {
    packageManager.getPackageInfo(packageName, 0).versionName ?: BuildConfig.VERSION_NAME
} catch (_: Throwable) {
    BuildConfig.VERSION_NAME
}

class HomeGridFragment : Fragment() {

    private val moduleSwitches = mutableListOf<Pair<UnlockModule, SwitchCompat>>()
    private var syncingSwitches = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * d).toInt()
        moduleSwitches.clear()

        val primaryColor = ContextCompat.getColor(ctx, R.color.notisum_primary_text)
        val subColor = ContextCompat.getColor(ctx, R.color.notisum_sub_text)
        val selectableBg = TypedValue().let { tv ->
            ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            tv.resourceId
        }

        val rootScroll = NestedScrollView(ctx).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_ALWAYS
        }

        val rootCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(28))
        }
        rootScroll.addView(rootCol)

        val showIncomplete = UnlockAiPrefs.isShowIncompleteModules(ctx)
        val modules = ModuleRegistry.visibleModules(showIncomplete)

        modules.chunked(2).forEachIndexed { rowIdx, pair ->
            val rowLayout = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (rowIdx > 0) topMargin = dp(10)
                }
            }

            for (colIdx in 0..1) {
                val module = pair.getOrNull(colIdx)
                if (module == null) {
                    val spacer = View(ctx).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply {
                            marginStart = dp(5)
                        }
                    }
                    rowLayout.addView(spacer)
                    continue
                }

                val card = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setBackgroundResource(R.drawable.bg_oneui_focus_block)
                    clipToOutline = true
                    if (selectableBg != 0) {
                        foreground = ContextCompat.getDrawable(ctx, selectableBg)
                    }
                    isClickable = true
                    isFocusable = true
                    setPadding(dp(14), dp(20), dp(14), dp(18))
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    ).apply {
                        if (colIdx == 0) marginEnd = dp(5) else marginStart = dp(5)
                    }
                    setOnClickListener { handleModuleClick(ctx, module) }
                }

                val topRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                val iconView = ImageView(ctx).apply {
                    setImageResource(module.iconRes)
                    layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                }
                topRow.addView(iconView)

                topRow.addView(View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                })

                val switchView = SwitchCompat(ctx).apply {
                    isChecked = module.isCompleted && UnlockAiPrefs.isModuleEnabled(ctx, module.id)
                    setOnCheckedChangeListener { buttonView, isChecked ->
                        if (syncingSwitches) return@setOnCheckedChangeListener
                        if (!module.isCompleted) {
                            if (isChecked) {
                                syncingSwitches = true
                                buttonView.isChecked = false
                                syncingSwitches = false
                                Toast.makeText(
                                    ctx,
                                    "${module.title} 正在规划中，敬请期待",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        } else if (isChecked && needsWriteUpNotice(ctx, module)) {
                            syncingSwitches = true
                            buttonView.isChecked = false
                            syncingSwitches = false
                            ctx.ensureTextAiNoticeAccepted(module.id) { buttonView.isChecked = true }
                        } else {
                            UnlockAiPrefs.setModuleEnabled(ctx, module.id, isChecked)
                            if (isChecked) {
                                checkWriteUpScope(this@HomeGridFragment, module.id)
                            }
                        }
                    }
                }
                topRow.addView(switchView)
                moduleSwitches.add(module to switchView)
                card.addView(topRow)

                val titleView = TextView(ctx).apply {
                    text = module.title
                    textSize = 16f
                    setTextColor(primaryColor)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(12), 0, 0)
                }
                card.addView(titleView)

                val statusView = TextView(ctx).apply {
                    text = if (module.isCompleted) module.shortSummary else module.badgeText
                    textSize = 12.5f
                    setTextColor(subColor)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(3), 0, 0)
                }
                card.addView(statusView)

                rowLayout.addView(card)
            }
            rootCol.addView(rowLayout)
        }

        val settingsCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_oneui_focus_block)
            clipToOutline = true
            if (selectableBg != 0) {
                foreground = ContextCompat.getDrawable(ctx, selectableBg)
            }
            isClickable = true
            isFocusable = true
            setPadding(dp(20), dp(16), dp(20), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
            }
            setOnClickListener { startActivity(Intent(ctx, SettingsActivity::class.java)) }
        }

        settingsCard.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_circle_settings)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
        })

        val settingsTextCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginStart = dp(14)
            }
        }
        settingsTextCol.addView(TextView(ctx).apply {
            text = getString(R.string.home_settings_title)
            textSize = 16.5f
            setTextColor(primaryColor)
        })
        settingsTextCol.addView(TextView(ctx).apply {
            text = getString(R.string.home_settings_subtitle)
            textSize = 13f
            setTextColor(subColor)
            setPadding(0, dp(2), 0, 0)
        })
        settingsCard.addView(settingsTextCol)
        rootCol.addView(settingsCard)

        val verName = ctx.resolveAppVersionName()
        rootCol.addView(TextView(ctx).apply {
            text = "UnlockAI · $verName"
            textSize = 12.5f
            setTextColor(subColor)
            gravity = Gravity.CENTER
            setPadding(0, dp(22), 0, 0)
        })

        return rootScroll
    }

    override fun onResume() {
        super.onResume()
        val ctx = context ?: return
        syncingSwitches = true
        try {
            moduleSwitches.forEach { (module, switchView) ->
                switchView.isChecked =
                    module.isCompleted && UnlockAiPrefs.isModuleEnabled(ctx, module.id)
            }
        } finally {
            syncingSwitches = false
        }
    }
}

private fun needsWriteUpNotice(ctx: Context, module: UnlockModule): Boolean {
    return module.id == ModuleId.WRITEUP && !UnlockAiPrefs.isTextAiNoticeAccepted(ctx, module.id)
}

private fun checkWriteUpScope(fragment: Fragment, moduleId: ModuleId) {
    if (moduleId != ModuleId.WRITEUP) return
    val ctx = fragment.context ?: return
    val anyAppOn = TextAiApp.of(ModuleId.WRITEUP).any { UnlockAiPrefs.isTextAiAppEnabled(ctx, it) }
    if (!anyAppOn) return
    TextAiSync.push(ctx) { status ->
        val activity = fragment.activity
        if (!fragment.isAdded || activity == null || activity.isFinishing || activity.isDestroyed) {
            return@push
        }
        if (!status.active) {
            activity.showTextAiScopeDialog("WriteUp")
        }
    }
}

private fun handleModuleClick(ctx: android.content.Context, module: UnlockModule) {
    if (module.isCompleted && !UnlockAiPrefs.isModuleEnabled(ctx, module.id)) {
        Toast.makeText(
            ctx,
            "请先开启 ${module.title} 总开关",
            Toast.LENGTH_SHORT
        ).show()
        return
    }
    when (module.id) {
        ModuleId.NOTISUM -> {
            ctx.startActivity(Intent(ctx, NotiSumSettingsActivity::class.java))
        }
        ModuleId.HEALTHIN -> {
            ctx.startActivity(Intent(ctx, HealthInSettingsActivity::class.java))
        }
        ModuleId.ASKAI -> {
            ctx.startActivity(Intent(ctx, AskAiSettingsActivity::class.java))
        }
        ModuleId.WEATHERGO -> {
            ctx.startActivity(Intent(ctx, WeatherGoSettingsActivity::class.java))
        }
        ModuleId.NICEGALLERY -> {
            ctx.startActivity(Intent(ctx, NiceGallerySettingsActivity::class.java))
        }
        ModuleId.WRITEUP -> {
            ctx.startActivity(Intent(ctx, WriteUpSettingsActivity::class.java))
        }
        ModuleId.GOODNUDGE -> {
            ctx.startActivity(Intent(ctx, GoodNudgeSettingsActivity::class.java))
        }
    }
}
