package com.lapp.unlockai.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.layout.ToolbarLayout

class SettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        val toolbarLayout = findViewById<ToolbarLayout>(R.id.toolbar_layout)
        toolbarLayout.showNavigationButtonAsBack = true
        toolbarLayout.setNavigationButtonOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.settings_fragment_container, SettingsPreferenceFragment())
                .commit()
        }
    }
}

class SettingsPreferenceFragment : PreferenceFragmentCompat() {

    private lateinit var serverPref: Preference

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val screen = preferenceManager.createPreferenceScreen(ctx)

        val modelPref = Preference(ctx).apply {
            key = "settings_model"
            title = getString(R.string.settings_model_title)
            summary = getString(R.string.settings_model_subtitle)
            icon = ContextCompat.getDrawable(ctx, R.drawable.ic_circle_model)
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, ModelSettingsActivity::class.java))
                true
            }
        }
        screen.addPreference(modelPref)

        serverPref = Preference(ctx).apply {
            key = "settings_server"
            title = SERVER_TITLE
            icon = ContextCompat.getDrawable(ctx, R.drawable.ic_circle_server)
            isPersistent = false
            setOnPreferenceClickListener {
                showServerPicker(ctx) { showServer() }
                true
            }
        }
        screen.addPreference(serverPref)
        showServer()

        val chinaOnlyPref = SwitchPreferenceCompat(ctx).apply {
            key = "settings_keep_china_only"
            title = CHINA_ONLY_TITLE
            icon = ContextCompat.getDrawable(ctx, R.drawable.ic_circle_china_only)
            isPersistent = false
            isChecked = UnlockAiPrefs.isChinaOnlyKept(ctx)
            summary = chinaOnlySummary(isChecked)
            setOnPreferenceChangeListener { pref, newValue ->
                val kept = newValue == true
                UnlockAiPrefs.setChinaOnlyKept(ctx, kept)
                pref.summary = chinaOnlySummary(kept)
                chinaOnlyHint(ctx)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
                true
            }
        }
        screen.addPreference(chinaOnlyPref)

        val appearancePref = Preference(ctx).apply {
            key = "settings_appearance"
            title = getString(R.string.settings_ui_title)
            summary = getString(R.string.settings_ui_subtitle)
            icon = ContextCompat.getDrawable(ctx, R.drawable.ic_circle_palette)
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, AppearanceSettingsActivity::class.java))
                true
            }
        }
        screen.addPreference(appearancePref)

        val iconPref = Preference(ctx).apply {
            key = "settings_icon"
            title = getString(R.string.settings_icon_title)
            summary = getString(R.string.settings_icon_subtitle)
            icon = ContextCompat.getDrawable(ctx, R.drawable.ic_circle_app_icon)
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, IconSettingsActivity::class.java))
                true
            }
        }
        screen.addPreference(iconPref)

        preferenceScreen = screen
    }

    private fun chinaOnlySummary(kept: Boolean): String {
        return if (kept) {
            "外版没有的图片风格和帮写文体，继续使用国行服务"
        } else {
            "图片风格和帮写文体全部使用外版服务"
        }
    }

    /** The keyboard follows with the next request, the picture apps when they start. */
    private fun chinaOnlyHint(ctx: Context): String? {
        if (!UnlockAiPrefs.isNiceGalleryEnabled(ctx)) return null
        val editor = UnlockAiPrefs.isNiceGalleryGlobalStylesEnabled(ctx)
        val studio = UnlockAiPrefs.isGlobalStudioEnabled(ctx)
        return when {
            editor && studio -> "重新打开图片编辑器，并强制停止创意工作室后生效"
            editor -> "重新打开图片编辑器后生效"
            studio -> "强制停止创意工作室后生效"
            else -> null
        }
    }

    private fun showServer() {
        serverPref.summary = UnlockAiPrefs.getNiceGalleryRegionOption(requireContext()).label
    }
}
