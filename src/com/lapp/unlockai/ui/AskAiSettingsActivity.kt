package com.lapp.unlockai.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.preference.InsetPreferenceCategory

class AskAiSettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_askai_settings)
        setupBackToolbar()

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.askai_fragment_container, AskAiPreferenceFragment())
                .commit()
        }
    }
}

class AskAiPreferenceFragment : PreferenceFragmentCompat() {

    private lateinit var bypassCountryPref: SwitchPreferenceCompat
    private lateinit var openBrowserPref: Preference
    private val textAiRows = TextAiRows(this, ModuleId.ASKAI)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val accentColor = ctx.resolveOneUiAccentColor()
        val screen = preferenceManager.createPreferenceScreen(ctx)

        bypassCountryPref = SwitchPreferenceCompat(ctx).apply {
            key = "askai_bypass_country"
            title = "美版浏览器特性"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: true
                UnlockAiPrefs.setAskAiBypassCountryEnabled(ctx, enabled)
                syncFromPrefs(pendingBypassCountry = enabled)
                true
            }
        }
        screen.addPreference(bypassCountryPref)

        screen.addPreference(InsetPreferenceCategory(ctx))

        textAiRows.addTo(screen)

        openBrowserPref = Preference(ctx).apply {
            key = "askai_open_sbrowser"
            title = "打开三星浏览器"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                launchSamsungBrowser(ctx)
                true
            }
        }
        screen.addPreference(openBrowserPref)

        screen.addPreference(Preference(ctx).apply {
            key = "askai_app_info"
            title = "管理应用信息"
            summary = "切换“美版浏览器特性”后，在这里强制停止三星浏览器"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                ctx.openAppDetails(PKG_SAMSUNG_BROWSER)
                true
            }
        })

        screen.addPreference(InsetPreferenceCategory(ctx))

        val aboutPref = Preference(ctx).apply {
            key = "askai_about"
            title = getString(R.string.askai_about_title)
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, AskAiAboutActivity::class.java))
                true
            }
        }
        screen.addPreference(aboutPref)

        preferenceScreen = screen
        syncFromPrefs()
    }

    override fun onResume() {
        super.onResume()
        if (::bypassCountryPref.isInitialized) {
            syncFromPrefs()
            textAiRows.refresh()
        }
    }

    private fun syncFromPrefs(pendingBypassCountry: Boolean? = null) {
        val ctx = context ?: return
        val bypassCountry = pendingBypassCountry ?: UnlockAiPrefs.isAskAiBypassCountryEnabled(ctx)

        bypassCountryPref.isChecked = bypassCountry
        bypassCountryPref.summary = if (bypassCountry) {
            "启用 AI 搜索、自定义搜索引擎和广告拦截"
        } else {
            "保留国行浏览器的功能"
        }

        val installedVersion = resolveSamsungBrowserVersion(ctx)
        openBrowserPref.summary = if (installedVersion != null) {
            "已检测到三星浏览器 v$installedVersion · 点击前往，进入「设置 → 浏览助手」开启 AI 搜索"
        } else {
            "未检测到三星浏览器（$PKG_SAMSUNG_BROWSER）"
        }
    }

    private fun resolveSamsungBrowserVersion(ctx: Context): String? {
        return try {
            val info = ctx.packageManager.getPackageInfo(PKG_SAMSUNG_BROWSER, 0)
            info.versionName?.takeIf { it.isNotBlank() } ?: "已安装"
        } catch (_: Throwable) {
            null
        }
    }

    private fun launchSamsungBrowser(ctx: Context) {
        val launchIntent = ctx.packageManager.getLaunchIntentForPackage(PKG_SAMSUNG_BROWSER)
        if (launchIntent == null) {
            Toast.makeText(ctx, "未找到可打开的三星浏览器应用", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(launchIntent)
        } catch (_: Throwable) {
            Toast.makeText(ctx, "打开三星浏览器失败", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val PKG_SAMSUNG_BROWSER = "com.sec.android.app.sbrowser"
    }
}
