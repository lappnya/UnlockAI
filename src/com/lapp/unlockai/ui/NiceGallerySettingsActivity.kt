package com.lapp.unlockai.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.format.DateUtils
import android.text.style.ForegroundColorSpan
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceViewHolder
import androidx.preference.SwitchPreferenceCompat
import com.lapp.unlockai.NiceGalleryLink
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.preference.InsetPreferenceCategory
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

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

/** Takes a long press even while the preference is disabled. */
private class LongPressPreference(
    context: Context,
    private val onLongPress: () -> Unit
) : Preference(context) {

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.itemView.isEnabled = true
        holder.itemView.setOnLongClickListener {
            onLongPress()
            true
        }
    }
}

class NiceGalleryPreferenceFragment : PreferenceFragmentCompat() {

    private lateinit var regionPref: Preference
    private lateinit var overseasEditPref: SwitchPreferenceCompat
    private lateinit var globalStylesPref: SwitchPreferenceCompat
    private lateinit var removeWatermarkPref: SwitchPreferenceCompat
    private lateinit var openGalleryPref: Preference

    /** Whether these apps run this module, or null while unknown. */
    private var editorActive: Boolean? = null
    private var cloudCoreActive: Boolean? = null
    private var scopeCheckSeq: Int = 0

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val accentColor = ctx.resolveOneUiAccentColor()
        val screen = preferenceManager.createPreferenceScreen(ctx)

        regionPref = LongPressPreference(ctx) { showConnectionLog(ctx) }.apply {
            key = "nicegallery_region"
            title = "AI 服务商地点"
            isIconSpaceReserved = false
            isPersistent = false
            seslSetSummaryColor(accentColor)
            setOnPreferenceClickListener {
                showRegionPickerDialog(ctx)
                true
            }
        }
        screen.addPreference(regionPref)

        overseasEditPref = SwitchPreferenceCompat(ctx).apply {
            key = "nicegallery_overseas_edit"
            title = "外版 AI 修图"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: false
                UnlockAiPrefs.setNiceGalleryOverseasEditEnabled(ctx, enabled)
                syncFromPrefs()
                checkScopes(changed = this)
                true
            }
        }
        screen.addPreference(overseasEditPref)

        globalStylesPref = SwitchPreferenceCompat(ctx).apply {
            key = "nicegallery_global_styles"
            title = "外版 AI 风格"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: false
                UnlockAiPrefs.setNiceGalleryGlobalStylesEnabled(ctx, enabled)
                syncFromPrefs()
                checkScopes(changed = this)
                true
            }
        }
        screen.addPreference(globalStylesPref)

        removeWatermarkPref = SwitchPreferenceCompat(ctx).apply {
            key = "nicegallery_remove_visible_watermark"
            title = "去除 AI 编辑可见水印"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: false
                UnlockAiPrefs.setNiceGalleryRemoveVisibleWatermarkEnabled(ctx, enabled)
                syncFromPrefs(pendingRemoveWatermark = enabled)
                true
            }
        }
        screen.addPreference(removeWatermarkPref)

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
            title = "管理应用信息"
            summary = "更改没有生效时，在这里强制停止相关应用"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener {
                showAppDetailsPicker(ctx)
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
            checkScopes()
        }
    }

    /** Asks in the background, because the hooked apps may have to start first. */
    private fun checkScopes(changed: Preference? = null) {
        val ctx = context ?: return
        val globalStyles = UnlockAiPrefs.isNiceGalleryGlobalStylesEnabled(ctx)
        val overseasEdit = UnlockAiPrefs.isNiceGalleryOverseasEditEnabled(ctx)
        // After a change the editor has to hear of it, even if both switches are off now.
        if (!globalStyles && !overseasEdit && changed == null) return
        val turnedOn = when {
            changed === globalStylesPref -> globalStyles
            changed === overseasEditPref -> overseasEdit
            else -> false
        }
        val seq = ++scopeCheckSeq
        val appCtx = ctx.applicationContext
        Thread {
            val editor = NiceGalleryLink.isEditorActive(appCtx)
            val cloudCore = if (globalStyles) NiceGalleryLink.isCloudCoreActive(appCtx) else null
            activity?.runOnUiThread {
                val act = activity
                if (!isAdded || act == null || act.isFinishing || act.isDestroyed) {
                    return@runOnUiThread
                }
                if (seq != scopeCheckSeq) return@runOnUiThread
                editorActive = editor
                cloudCoreActive = cloudCore
                syncFromPrefs()
                if (changed == null) return@runOnUiThread
                val cloudCoreMissing = changed === globalStylesPref && cloudCore == false
                if (turnedOn && (!editor || cloudCoreMissing)) {
                    showScopeDialog(act, changed, !editor, cloudCoreMissing)
                } else {
                    showReopenToast(act)
                }
            }
        }.start()
    }

    private fun showReopenToast(ctx: Context) {
        Toast.makeText(ctx, "重新打开图片编辑器后生效", Toast.LENGTH_SHORT).show()
    }

    private fun showScopeDialog(
        ctx: Context,
        changed: Preference,
        editorMissing: Boolean,
        cloudCoreMissing: Boolean
    ) {
        val current = if (changed === globalStylesPref) "国行风格" else "国行服务"
        val scopes = listOfNotNull(
            "图片编辑器".takeIf { editorMissing },
            "Samsung Visual Cloud Core".takeIf { cloudCoreMissing }
        ).joinToString("和")
        val apps = if (cloudCoreMissing) "图片编辑器和 Samsung Visual Cloud Core" else "图片编辑器"
        val openPackage = if (editorMissing) PKG_PHOTO_EDITOR else PKG_CLOUD_CORE
        AlertDialog.Builder(ctx)
            .setTitle("${changed.title}尚未生效")
            .setMessage(
                "目前仍使用$current，还需要两步：\n\n" +
                    "1. 在模块管理器的 UnlockAI 作用域中勾选$scopes\n" +
                    "2. 强制停止$apps"
            )
            .setPositiveButton("打开应用信息") { _, _ -> openAppDetails(ctx, openPackage) }
            .setNegativeButton("知道了", null)
            .show()
    }

    private fun showRegionPickerDialog(ctx: Context) {
        val options = NiceGalleryRegionOption.entries
        val current = UnlockAiPrefs.getNiceGalleryRegionOption(ctx)
        val checkedIndex = options.indexOf(current).coerceAtLeast(0)
        val labels = options.map { it.label }.toTypedArray()
        val padding = (24 * ctx.resources.displayMetrics.density).toInt()
        val note = TextView(ctx).apply {
            text = "功能相同，建议选择较近的服务器"
            setPadding(padding, padding / 2, padding, 0)
        }

        AlertDialog.Builder(ctx)
            .setTitle("选择服务器")
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                val selected = options[which]
                if (selected != current) {
                    UnlockAiPrefs.setNiceGalleryRegionOption(ctx, selected)
                    syncFromPrefs(pendingRegion = selected)
                    showReopenToast(ctx)
                }
                dialog.dismiss()
            }
            .setView(note)
            .setNegativeButton("取消", null)
            .show()
    }

    private fun syncFromPrefs(
        pendingRegion: NiceGalleryRegionOption? = null,
        pendingRemoveWatermark: Boolean? = null
    ) {
        val ctx = context ?: return
        val region = pendingRegion ?: UnlockAiPrefs.getNiceGalleryRegionOption(ctx)
        val overseasEdit = UnlockAiPrefs.isNiceGalleryOverseasEditEnabled(ctx)
        val globalStyles = UnlockAiPrefs.isNiceGalleryGlobalStylesEnabled(ctx)
        regionPref.isEnabled = overseasEdit || globalStyles
        regionPref.summary = withLastConnection(
            ctx, if (regionPref.isEnabled) region.label else "国行"
        )

        overseasEditPref.isChecked = overseasEdit
        overseasEditPref.summary = when {
            !overseasEdit -> "擦除、移动、创建保持国行服务商"
            editorActive == false -> EDITOR_MISSING
            else -> "擦除、移动、创建使用外版服务，同时启用手绘和重新生成支持"
        }

        globalStylesPref.isChecked = globalStyles
        globalStylesPref.summary = when {
            !globalStyles -> "人像、照片、宠物风格及创意工作室保持国行服务商"
            editorActive == false -> EDITOR_MISSING
            cloudCoreActive == false ->
                "未生效，请在模块管理器中勾选 Samsung Visual Cloud Core，并强制停止它"
            else -> "人像、照片、宠物风格及创意工作室替换为外版服务（共用此开关）"
        }

        val removeWm = pendingRemoveWatermark
            ?: UnlockAiPrefs.isNiceGalleryRemoveVisibleWatermarkEnabled(ctx)
        removeWatermarkPref.isChecked = removeWm
        removeWatermarkPref.summary = if (removeWm) {
            "图片编辑器与创意工作室保存时不添加左下角水印，仍保留隐形水印和内容凭证"
        } else {
            "保存时在左下角添加 AI 水印"
        }

        val editorVersion = resolveVersion(ctx, PKG_PHOTO_EDITOR)
        val cloudCoreVersion = resolveVersion(ctx, PKG_CLOUD_CORE)
        val sketchbookVersion = resolveVersion(ctx, PKG_SKETCHBOOK)
        openGalleryPref.summary = buildString {
            append(
                if (editorVersion != null) {
                    "图片编辑器 v$editorVersion"
                } else {
                    "未检测到图片编辑器（$PKG_PHOTO_EDITOR）"
                }
            )
            append("\n")
            append(
                if (cloudCoreVersion != null) {
                    "Samsung Visual Cloud Core v$cloudCoreVersion"
                } else {
                    "未检测到 Samsung Visual Cloud Core，无法使用外版 AI 风格"
                }
            )
            if (sketchbookVersion != null) {
                append("\n创意工作室 v$sketchbookVersion")
            }
        }
    }

    private fun withLastConnection(ctx: Context, server: String): CharSequence {
        val connections = listOf("修图" to false, "风格" to true).mapNotNull { (name, styles) ->
            UnlockAiPrefs.getNiceGalleryConnection(ctx, styles)?.let {
                "$name ${serverName(it.server)} ${formatTime(ctx, it.time)}"
            }
        }
        val line = if (connections.isEmpty()) {
            "还没有连接记录"
        } else {
            "上次连接：" + connections.joinToString("，")
        }
        val color = ContextCompat.getColor(ctx, R.color.notisum_sub_text)
        return SpannableStringBuilder(server).append("\n")
            .append(line, ForegroundColorSpan(color), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun showConnectionLog(ctx: Context) {
        val log = listOf("修图" to false, "风格" to true).mapNotNull { (name, styles) ->
            UnlockAiPrefs.getNiceGalleryConnection(ctx, styles)?.let { describe(name, it) }
        }.joinToString("\n\n").ifEmpty { "还没有连接记录" }
        AlertDialog.Builder(ctx)
            .setTitle("上次使用记录")
            .setMessage(log)
            .setPositiveButton("复制") { _, _ ->
                ctx.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("NiceGallery", log))
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun describe(name: String, record: NiceGalleryConnectionRecord): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(record.time))
        val lines = mutableListOf(
            "【$name】$time",
            "服务器：${serverName(record.server)}",
            "服务器地址：${record.server}"
        )
        val reply = try {
            JSONObject(record.detail)
        } catch (_: JSONException) {
            return lines.joinToString("\n")
        }
        val steps = reply.optJSONArray("result")
            ?.let { array -> (0 until array.length()).mapNotNull(array::optJSONObject) }
            ?: listOf(reply)
        steps.forEachIndexed { index, step ->
            if (steps.size > 1) lines += "第 ${index + 1} 步，共 ${steps.size} 步"
            lines.addText("任务类型", step, "task")
            lines.addText("供应商代号", step, "provider")
            lines.addText("模型代号", step, "model")
            lines.addText("模型版本", step, "modelVersion")
            lines.addText("提示词版本", step, "promptVersion")
            lines.addSeconds("生成耗时", step, "modelLatency")
        }
        lines.addSeconds("上传耗时", reply, "dataReceivedElapsedTime")
        lines.addSeconds("服务器总耗时", reply, "scsServerLatency")
        return lines.joinToString("\n")
    }

    private fun MutableList<String>.addText(label: String, from: JSONObject, field: String) {
        if (from.isNull(field)) return
        val value = from.optString(field, "").trim()
        if (value.isNotEmpty()) add("$label：$value")
    }

    private fun MutableList<String>.addSeconds(label: String, from: JSONObject, field: String) {
        if (!from.isNull(field)) {
            val ms = from.optLong(field, -1L)
            if (ms >= 0L) {
                add("$label：" + String.format(Locale.US, "%.2f 秒", ms / 1000.0))
            }
        }
    }

    private fun serverName(host: String): String {
        return when {
            host.contains(".com.cn") -> "国行"
            host.contains("-apne2.") -> "亚洲"
            host.contains("-use2.") -> "美洲"
            host.contains("-euw1.") -> "欧洲"
            else -> host.substringBefore('.')
        }
    }

    private fun formatTime(ctx: Context, time: Long): String {
        val date = if (DateUtils.isToday(time)) {
            0
        } else {
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NUMERIC_DATE
        }
        return DateUtils.formatDateTime(ctx, time, DateUtils.FORMAT_SHOW_TIME or date)
    }

    private fun resolveVersion(ctx: Context, packageName: String): String? {
        return try {
            val info = ctx.packageManager.getPackageInfo(packageName, 0)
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

    private fun showAppDetailsPicker(ctx: Context) {
        val apps = buildList {
            add("图片编辑器" to PKG_PHOTO_EDITOR)
            add("Samsung Visual Cloud Core" to PKG_CLOUD_CORE)
            if (resolveVersion(ctx, PKG_SKETCHBOOK) != null) {
                add("创意工作室" to PKG_SKETCHBOOK)
            }
        }
        AlertDialog.Builder(ctx)
            .setTitle("管理应用信息")
            .setItems(apps.map { it.first }.toTypedArray()) { _, which ->
                openAppDetails(ctx, apps[which].second)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openAppDetails(ctx: Context, packageName: String) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(ctx, "无法打开应用信息页面", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val EDITOR_MISSING =
            "未生效，请在模块管理器中勾选图片编辑器，并强制停止它"
        const val PKG_PHOTO_EDITOR = "com.sec.android.mimage.photoretouching"
        const val PKG_CLOUD_CORE = "com.samsung.android.visual.cloudcore"
        const val PKG_SKETCHBOOK = "com.samsung.android.app.sketchbook"
        const val PKG_GALLERY = "com.sec.android.gallery3d"
    }
}
