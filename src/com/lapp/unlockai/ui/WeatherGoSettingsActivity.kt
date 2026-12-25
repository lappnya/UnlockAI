package com.lapp.unlockai.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.preference.InsetPreferenceCategory

class WeatherGoSettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_weathergo_settings)
        setupBackToolbar()

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.weathergo_fragment_container, WeatherGoPreferenceFragment())
                .commit()
        }
    }
}

class WeatherGoPreferenceFragment : PreferenceFragmentCompat() {

    private lateinit var cpPref: Preference
    private lateinit var fullRegionPref: SwitchPreferenceCompat
    private lateinit var wallpaperProbePref: SwitchPreferenceCompat
    private lateinit var openWeatherPref: Preference

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val accentColor = ctx.resolveOneUiAccentColor()
        val screen = preferenceManager.createPreferenceScreen(ctx)

        cpPref = Preference(ctx).apply {
            key = "weathergo_cp_type"
            title = "天气数据源"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showCpPickerDialog(ctx)
                true
            }
        }
        screen.addPreference(cpPref)

        fullRegionPref = SwitchPreferenceCompat(ctx).apply {
            key = "weathergo_full_region"
            title = "启用完整卡片"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: true
                UnlockAiPrefs.setWeatherGoFullRegionEnabled(ctx, enabled)
                syncFromPrefs(pendingFullRegion = enabled)
                true
            }
        }
        screen.addPreference(fullRegionPref)

        wallpaperProbePref = SwitchPreferenceCompat(ctx).apply {
            key = "weathergo_wallpaper_probe"
            title = "实验性：天气壁纸粒子特效"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: false
                UnlockAiPrefs.setWeatherGoWallpaperProbeEnabled(ctx, enabled)
                syncFromPrefs(pendingWallpaperProbe = enabled)
                true
            }
        }
        screen.addPreference(wallpaperProbePref)

        screen.addPreference(InsetPreferenceCategory(ctx))

        openWeatherPref = Preference(ctx).apply {
            key = "weathergo_open_weather"
            title = "打开三星天气"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                launchSamsungWeather(ctx)
                true
            }
        }
        screen.addPreference(openWeatherPref)

        val appInfoPref = Preference(ctx).apply {
            key = "weathergo_app_info"
            title = "管理天气应用数据"
            summary = "切换数据源或开关后，建议先清除「天气」数据再重开"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                openWeatherAppDetails(ctx)
                true
            }
        }
        screen.addPreference(appInfoPref)

        screen.addPreference(InsetPreferenceCategory(ctx))

        val aboutPref = Preference(ctx).apply {
            key = "weathergo_about"
            title = getString(R.string.weathergo_about_title)
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, WeatherGoAboutActivity::class.java))
                true
            }
        }
        screen.addPreference(aboutPref)

        preferenceScreen = screen
        syncFromPrefs()
    }

    override fun onResume() {
        super.onResume()
        if (::cpPref.isInitialized) {
            syncFromPrefs()
        }
    }

    private fun showCpPickerDialog(ctx: Context) {
        val options = WeatherCpOption.entries
        val current = UnlockAiPrefs.getWeatherGoCpOption(ctx)
        val checkedIndex = options.indexOf(current).coerceAtLeast(0)
        val labels = options.map { "${it.label}\n${it.description}" }.toTypedArray()

        AlertDialog.Builder(ctx)
            .setTitle("选择天气数据源")
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                val selected = options[which]
                if (selected != current) {
                    UnlockAiPrefs.setWeatherGoCpOption(ctx, selected)
                    syncFromPrefs(pendingCp = selected)
                    Toast.makeText(
                        ctx,
                        "已设为 ${selected.code}，请清除「天气」数据后重开生效",
                        Toast.LENGTH_LONG
                    ).show()
                }
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun syncFromPrefs(
        pendingCp: WeatherCpOption? = null,
        pendingFullRegion: Boolean? = null,
        pendingWallpaperProbe: Boolean? = null
    ) {
        val ctx = context ?: return
        val cpOption = pendingCp ?: UnlockAiPrefs.getWeatherGoCpOption(ctx)
        val fullRegion = pendingFullRegion ?: UnlockAiPrefs.isWeatherGoFullRegionEnabled(ctx)
        val wallpaperProbe =
            pendingWallpaperProbe ?: UnlockAiPrefs.isWeatherGoWallpaperProbeEnabled(ctx)

        cpPref.summary = "${cpOption.label}（${cpOption.code}）"

        fullRegionPref.isChecked = fullRegion
        fullRegionPref.summary = if (cpOption.isChinaProvider) {
            if (fullRegion) {
                "保持国行主天气（${cpOption.code}），并混搭补齐 TWC 的活动预测、雷达地图、花粉指数与天气洞察"
            } else {
                "保持纯原生国行（${cpOption.code}），仅锁定所选数据源，防止远程覆盖"
            }
        } else if (fullRegion) {
            "同步模拟 ${cpOption.countryCode}/${cpOption.salesCode}，恢复活动预测、雷达地图、花粉指数与天气洞察"
        } else {
            "仅切换底层天气数据源，保留国行区域策略"
        }

        wallpaperProbePref.isChecked = wallpaperProbe
        wallpaperProbePref.summary = if (wallpaperProbe) {
            "仅支持模板与非 AI 实时天气粒子特效（不支持 AI 照片重绘）；请在模块作用域勾选壁纸与样式、动态壁纸，并重启手机或壁纸服务生效"
        } else {
            "开启后可解锁天气壁纸模板与非 AI 动态天气粒子特效（不支持 AI 照片重绘）"
        }

        val installedVersion = resolveSamsungWeatherVersion(ctx)
        openWeatherPref.summary = if (installedVersion != null) {
            "已检测到三星天气 v$installedVersion · 点击打开"
        } else {
            "未检测到三星天气（$PKG_SAMSUNG_WEATHER）"
        }
    }

    private fun resolveSamsungWeatherVersion(ctx: Context): String? {
        return try {
            val info = ctx.packageManager.getPackageInfo(PKG_SAMSUNG_WEATHER, 0)
            info.versionName?.takeIf { it.isNotBlank() } ?: "已安装"
        } catch (_: Throwable) {
            null
        }
    }

    private fun launchSamsungWeather(ctx: Context) {
        val launchIntent = ctx.packageManager.getLaunchIntentForPackage(PKG_SAMSUNG_WEATHER)
            ?: Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = ComponentName(PKG_SAMSUNG_WEATHER, WEATHER_LAUNCHER_ACTIVITY)
            }
        try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(launchIntent)
        } catch (_: Throwable) {
            openWeatherAppDetails(ctx)
        }
    }

    private fun openWeatherAppDetails(ctx: Context) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$PKG_SAMSUNG_WEATHER")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(ctx, "无法打开三星天气应用信息页", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val PKG_SAMSUNG_WEATHER = "com.sec.android.daemonapp"
        private const val WEATHER_LAUNCHER_ACTIVITY =
            "com.samsung.android.weather.app.AppLauncherActivity"
    }
}
