package com.lapp.unlockai.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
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

    private fun showServer() {
        serverPref.summary = UnlockAiPrefs.getNiceGalleryRegionOption(requireContext()).label
    }
}
