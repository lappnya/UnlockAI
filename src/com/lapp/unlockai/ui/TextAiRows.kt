package com.lapp.unlockai.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import com.lapp.unlockai.R
import com.lapp.unlockai.TextAiLink
import dev.oneuiproject.oneui.preference.InsetPreferenceCategory

internal const val TEXT_AI_SERVICE_NAME = "SamsungIntelliVoiceServices"

private fun noticeOf(module: ModuleId): String {
    return if (module == ModuleId.ASKAI) {
        "网页内容由三星外版服务器处理。"
    } else {
        "选中或输入的文字由三星外版服务器处理。"
    }
}

/** Asks once per module before text leaves the country. */
internal fun Context.ensureTextAiNoticeAccepted(module: ModuleId, onAccepted: () -> Unit) {
    if (UnlockAiPrefs.isTextAiNoticeAccepted(this, module)) {
        onAccepted()
        return
    }
    val name = if (module == ModuleId.ASKAI) TextAiApp.BROWSER.switchTitle else "WriteUp"
    AlertDialog.Builder(this)
        .setTitle("开启$name？")
        .setMessage(noticeOf(module))
        .setPositiveButton("开启") { _, _ ->
            UnlockAiPrefs.setTextAiNoticeAccepted(this, module)
            onAccepted()
        }
        .setNegativeButton("取消", null)
        .show()
}

/**
 * The rows for the text AI of the apps that belong to one module: a switch per app, and the server
 * with its last connection.
 */
internal class TextAiRows(
    private val fragment: PreferenceFragmentCompat,
    private val module: ModuleId
) {
    private val apps = TextAiApp.of(module)
    private val appPrefs = mutableMapOf<TextAiApp, SwitchPreferenceCompat>()
    private lateinit var regionPref: Preference

    /** Null until the service has answered for the first time. */
    private var status: TextAiStatus? = null

    fun addTo(screen: PreferenceScreen) {
        val ctx = fragment.requireContext()
        apps.forEach { app ->
            val pref = SwitchPreferenceCompat(ctx).apply {
                key = "text_ai_app_${app.name.lowercase()}"
                title = app.switchTitle
                isIconSpaceReserved = false
                isPersistent = false
                setOnPreferenceChangeListener { _, newValue ->
                    if (newValue == true) {
                        ctx.ensureTextAiNoticeAccepted(module) { switchApp(ctx, app, true) }
                    } else {
                        switchApp(ctx, app, false)
                    }
                    // The switch follows the setting, which may still wait for the answer above.
                    false
                }
            }
            appPrefs[app] = pref
            screen.addPreference(pref)
        }

        regionPref = serverRow(ctx) { showConnectionLog(ctx) }
        screen.addPreference(regionPref)

        screen.addPreference(InsetPreferenceCategory(ctx))
        showSettings()
    }

    /** Sends the settings again to learn whether they arrived and who connected last. */
    fun refresh(turnedOn: TextAiApp? = null) {
        val ctx = fragment.context ?: return
        showSettings()
        TextAiSync.push(ctx) { answer ->
            val activity = fragment.activity
            if (!fragment.isAdded || activity == null || activity.isFinishing) return@push
            status = answer
            showSettings()
            if (turnedOn != null && !answer.active) showScopeDialog(activity, turnedOn)
        }
    }

    private fun switchApp(ctx: Context, app: TextAiApp, enabled: Boolean) {
        UnlockAiPrefs.setTextAiAppEnabled(ctx, app, enabled)
        refresh(turnedOn = app.takeIf { enabled })
    }

    private fun showSettings() {
        val ctx = fragment.context ?: return
        appPrefs.forEach { (app, pref) ->
            val enabled = UnlockAiPrefs.isTextAiAppEnabled(ctx, app)
            pref.isChecked = enabled
            pref.summary = (if (enabled) app.summaryOn else app.summaryOff).ifEmpty { null }
        }
        val anyApp = appPrefs.values.any { it.isChecked }
        regionPref.isEnabled = anyApp
        val server = if (anyApp) UnlockAiPrefs.getNiceGalleryRegionOption(ctx).label else "国行"
        val color = ContextCompat.getColor(ctx, R.color.notisum_sub_text)
        regionPref.summary = SpannableStringBuilder(server).apply {
            statusLine(ctx, anyApp)?.let {
                append("\n").append(it, ForegroundColorSpan(color), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    private fun connections(): List<Pair<TextAiApp, TextAiConnection>> {
        return apps.mapNotNull { app -> status?.connections?.get(app)?.let { app to it } }
            .sortedByDescending { it.second.time }
    }

    private fun statusLine(ctx: Context, anyApp: Boolean): String? {
        val current = status ?: return null
        if (anyApp && !current.active) {
            return "未生效，请在模块管理器中勾选 $TEXT_AI_SERVICE_NAME，并强制停止它"
        }
        if (anyApp && !current.ready) return "未生效，暂不支持当前版本的 $TEXT_AI_SERVICE_NAME"
        val (app, last) = connections().firstOrNull() ?: return "还没有连接记录"
        return "上次连接：${app.label}，${serverName(last.server)} " +
            formatConnectionTime(ctx, last.time) + if (last.error != null) "，失败" else ""
    }

    private fun showConnectionLog(ctx: Context) {
        val log = connections()
            .joinToString("\n\n") { (app, it) ->
                describeConnection(app.label, it.server, it.time, it.detail, it.error)
            }
            .ifEmpty { "还没有连接记录" }
        showConnectionLogDialog(ctx, "UnlockAI", log)
    }

    private fun showScopeDialog(ctx: Context, app: TextAiApp) {
        ctx.showTextAiScopeDialog(app.switchTitle)
    }
}

internal fun Context.showTextAiScopeDialog(featureName: String) {
    AlertDialog.Builder(this)
        .setTitle("${featureName}尚未生效")
        .setMessage(
            "目前仍使用国行服务，还需要两步：\n\n" +
                "1. 在模块管理器的 UnlockAI 作用域中勾选 $TEXT_AI_SERVICE_NAME\n" +
                "2. 强制停止 $TEXT_AI_SERVICE_NAME"
        )
        .setPositiveButton("打开应用信息") { _, _ -> openTextAiServiceDetails() }
        .setNegativeButton("知道了", null)
        .show()
}

internal fun Context.openTextAiServiceDetails() = openAppDetails(TextAiLink.SERVICE_PACKAGE)

internal fun Context.openAppDetails(packageName: String) {
    try {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
        )
    } catch (_: Throwable) {
        Toast.makeText(this, "无法打开应用信息页面", Toast.LENGTH_SHORT).show()
    }
}
