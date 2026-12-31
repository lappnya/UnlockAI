package com.lapp.unlockai.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.preference.InsetPreferenceCategory

class WriteUpSettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_writeup_settings)
        setupBackToolbar()

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.writeup_fragment_container, WriteUpPreferenceFragment())
                .commit()
        }
    }
}

class WriteUpPreferenceFragment : PreferenceFragmentCompat() {

    private val textAiRows = TextAiRows(this, ModuleId.WRITEUP)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val screen = preferenceManager.createPreferenceScreen(ctx)

        textAiRows.addTo(screen)

        screen.addPreference(Preference(ctx).apply {
            key = "writeup_app_info"
            title = "管理应用信息"
            summary = "更改没有生效时，在这里强制停止 $TEXT_AI_SERVICE_NAME"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                ctx.openTextAiServiceDetails()
                true
            }
        })

        screen.addPreference(InsetPreferenceCategory(ctx))

        screen.addPreference(Preference(ctx).apply {
            key = "writeup_about"
            title = getString(R.string.writeup_about_title)
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, WriteUpAboutActivity::class.java))
                true
            }
        })

        preferenceScreen = screen
    }

    override fun onResume() {
        super.onResume()
        textAiRows.refresh()
    }
}
