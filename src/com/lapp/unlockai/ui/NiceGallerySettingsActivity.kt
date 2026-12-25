package com.lapp.unlockai.ui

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
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.preference.InsetPreferenceCategory

class NiceGallerySettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_nicegallery_settings)
        setupBackToolbar()

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.nicegallery_fragment_container, NiceGalleryPreferenceFragment())
                .commit()
        }
    }
}

class NiceGalleryPreferenceFragment : PreferenceFragmentCompat() {

    private lateinit var regionPref: Preference
    private lateinit var openGalleryPref: Preference

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val accentColor = ctx.resolveOneUiAccentColor()
        val screen = preferenceManager.createPreferenceScreen(ctx)

        regionPref = Preference(ctx).apply {
            key = "nicegallery_region"
            title = "目标国家/地区"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showRegionPickerDialog(ctx)
                true
            }
        }
        screen.addPreference(regionPref)

        screen.addPreference(InsetPreferenceCategory(ctx))

        openGalleryPref = Preference(ctx).apply {
            key = "nicegallery_open_gallery"
            title = "打开三星相册"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                launchSamsungGallery(ctx)
                true
            }
        }
        screen.addPreference(openGalleryPref)

        val appInfoPref = Preference(ctx).apply {
            key = "nicegallery_app_info"
            title = "管理图片编辑器应用信息"
            summary = "切换开关或地区后，如未立即生效可点击此处强行停止一次"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                openEditorAppDetails(ctx)
                true
            }
        }
        screen.addPreference(appInfoPref)

        screen.addPreference(InsetPreferenceCategory(ctx))

        val aboutPref = Preference(ctx).apply {
            key = "nicegallery_about"
            title = getString(R.string.nicegallery_about_title)
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                startActivity(Intent(ctx, NiceGalleryAboutActivity::class.java))
                true
            }
        }
        screen.addPreference(aboutPref)

        preferenceScreen = screen
        syncFromPrefs()
    }

    override fun onResume() {
        super.onResume()
        if (::regionPref.isInitialized) {
            syncFromPrefs()
        }
    }

    private fun showRegionPickerDialog(ctx: Context) {
        val options = NiceGalleryRegionOption.entries
        val current = UnlockAiPrefs.getNiceGalleryRegionOption(ctx)
        val checkedIndex = options.indexOf(current).coerceAtLeast(0)
        val labels = options.map { "${it.label}\n${it.description}" }.toTypedArray()

        AlertDialog.Builder(ctx)
            .setTitle("选择目标国家/地区")
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                val selected = options[which]
                if (selected != current) {
                    UnlockAiPrefs.setNiceGalleryRegionOption(ctx, selected)
                    syncFromPrefs(pendingRegion = selected)
                    Toast.makeText(
                        ctx,
                        "已切换至 ${selected.label}，重开图片编辑器后生效",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun syncFromPrefs(pendingRegion: NiceGalleryRegionOption? = null) {
        val ctx = context ?: return
        val region = pendingRegion ?: UnlockAiPrefs.getNiceGalleryRegionOption(ctx)
        regionPref.summary = "${region.label}（${region.code}）"

        val editorVersion = resolvePhotoEditorVersion(ctx)
        openGalleryPref.summary = if (editorVersion != null) {
            "已检测到图片编辑器 v$editorVersion"
        } else {
            "未检测到图片编辑器（$PKG_PHOTO_EDITOR）"
        }
    }

    private fun resolvePhotoEditorVersion(ctx: Context): String? {
        return try {
            val info = ctx.packageManager.getPackageInfo(PKG_PHOTO_EDITOR, 0)
            info.versionName?.takeIf { it.isNotBlank() } ?: "已安装"
        } catch (_: Throwable) {
            null
        }
    }

    private fun launchSamsungGallery(ctx: Context) {
        val launchIntent = ctx.packageManager.getLaunchIntentForPackage(PKG_GALLERY)
        if (launchIntent == null) {
            Toast.makeText(ctx, "未找到可打开的三星相册应用", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(launchIntent)
        } catch (_: Throwable) {
            Toast.makeText(ctx, "打开三星相册失败", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openEditorAppDetails(ctx: Context) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$PKG_PHOTO_EDITOR")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(ctx, "无法打开图片编辑器应用信息页面", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val PKG_PHOTO_EDITOR = "com.sec.android.mimage.photoretouching"
        const val PKG_GALLERY = "com.sec.android.gallery3d"
    }
}
