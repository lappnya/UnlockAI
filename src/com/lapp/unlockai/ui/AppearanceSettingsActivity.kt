package com.lapp.unlockai.ui

import android.content.Context
import android.os.Bundle
import android.util.TypedValue
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.layout.ToolbarLayout
import dev.oneuiproject.oneui.preference.InsetPreferenceCategory

class AppearanceSettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_appearance_settings)

        val toolbarLayout = findViewById<ToolbarLayout>(R.id.toolbar_layout)
        toolbarLayout.showNavigationButtonAsBack = true
        toolbarLayout.setNavigationButtonOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(
                    R.id.appearance_fragment_container,
                    AppearancePreferenceFragment()
                )
                .commit()
        }
    }
}

class AppearancePreferenceFragment : PreferenceFragmentCompat() {

    private lateinit var themeModePref: Preference
    private lateinit var homeLayoutPref: Preference
    private lateinit var showIncompletePref: SwitchPreferenceCompat

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val accentColor = resolveThemeColorPrimaryDark(ctx)
        val screen = preferenceManager.createPreferenceScreen(ctx)

        themeModePref = Preference(ctx).apply {
            key = "appearance_theme_mode"
            title = "深浅色模式"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showThemeDialog()
                true
            }
        }
        screen.addPreference(themeModePref)

        homeLayoutPref = Preference(ctx).apply {
            key = "appearance_home_layout"
            title = "主页布局"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showHomeLayoutDialog()
                true
            }
        }
        screen.addPreference(homeLayoutPref)

        screen.addPreference(InsetPreferenceCategory(ctx))

        showIncompletePref = SwitchPreferenceCompat(ctx).apply {
            key = "appearance_show_incomplete"
            title = "显示未完成模块"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                UnlockAiPrefs.setShowIncompleteModules(ctx, newValue as? Boolean ?: false)
                true
            }
        }
        screen.addPreference(showIncompletePref)

        preferenceScreen = screen
        syncFromPrefs()
    }

    override fun onResume() {
        super.onResume()
        if (::themeModePref.isInitialized) {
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

    private fun showThemeDialog() {
        val ctx = requireContext()
        val modes = listOf(AppThemeMode.SYSTEM, AppThemeMode.LIGHT, AppThemeMode.DARK)
        val labels = modes.map { it.label }.toTypedArray()
        val current = UnlockAiPrefs.getAppThemeMode(ctx)
        val checkedIndex = modes.indexOf(current).coerceAtLeast(0)

        AlertDialog.Builder(ctx)
            .setTitle("深浅色模式")
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                if (which in modes.indices) {
                    val chosen = modes[which]
                    UnlockAiPrefs.setAppThemeMode(ctx, chosen)
                    UnlockAiPrefs.applyThemeMode(ctx)
                    syncFromPrefs()
                }
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showHomeLayoutDialog() {
        val ctx = requireContext()
        val modes = listOf(HomeLayoutMode.STANDARD, HomeLayoutMode.COMPACT, HomeLayoutMode.GRID)
        val labels = modes.map { "${it.label}（${it.description}）" }.toTypedArray()
        val current = UnlockAiPrefs.getHomeLayoutMode(ctx)
        val checkedIndex = modes.indexOf(current).coerceAtLeast(0)

        AlertDialog.Builder(ctx)
            .setTitle("主页布局")
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                if (which in modes.indices) {
                    UnlockAiPrefs.setHomeLayoutMode(ctx, modes[which])
                    syncFromPrefs()
                }
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun syncFromPrefs() {
        val ctx = context ?: return
        themeModePref.summary = UnlockAiPrefs.getAppThemeMode(ctx).label
        homeLayoutPref.summary = UnlockAiPrefs.getHomeLayoutMode(ctx).label
        showIncompletePref.isChecked = UnlockAiPrefs.isShowIncompleteModules(ctx)
    }
}
