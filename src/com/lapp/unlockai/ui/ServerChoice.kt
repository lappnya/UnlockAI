package com.lapp.unlockai.ui

import android.content.Context
import android.content.Intent
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference

internal const val SERVER_TITLE = "AI 服务商地点"
internal const val CHINA_ONLY_TITLE = "保留国行独有功能"

/** The one place to choose the server, for all modules that can use one abroad. */
internal fun showServerPicker(ctx: Context, onChanged: () -> Unit) {
    val options = NiceGalleryRegionOption.entries
    val current = UnlockAiPrefs.getNiceGalleryRegionOption(ctx)
    val padding = (24 * ctx.resources.displayMetrics.density).toInt()
    val note = TextView(ctx).apply {
        text = "功能相同，建议选择较近的服务器。相册的修图和风格要重新打开图片编辑器才生效。"
        setPadding(padding, padding / 2, padding, 0)
    }
    AlertDialog.Builder(ctx)
        .setTitle("选择服务器")
        .setSingleChoiceItems(
            options.map { it.label }.toTypedArray(),
            options.indexOf(current)
        ) { dialog, which ->
            if (options[which] != current) {
                UnlockAiPrefs.setNiceGalleryRegionOption(ctx, options[which])
                onChanged()
            }
            dialog.dismiss()
        }
        .setView(note)
        .setNegativeButton("取消", null)
        .show()
}

/**
 * Shows the server in use and the last connection on a module page. A tap leads to the settings,
 * where the server is chosen. A long press shows the details of the connections.
 */
internal fun serverRow(ctx: Context, onLongPress: () -> Unit): Preference {
    return LongPressPreference(ctx, onLongPress).apply {
        key = "server_row"
        title = SERVER_TITLE
        isIconSpaceReserved = false
        isPersistent = false
        seslSetSummaryColor(ctx.resolveOneUiAccentColor())
        setOnPreferenceClickListener {
            ctx.startActivity(Intent(ctx, SettingsActivity::class.java))
            true
        }
    }
}
