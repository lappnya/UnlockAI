package com.lapp.unlockai.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.DateUtils
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/** Takes a long press even while the preference is disabled. */
internal class LongPressPreference(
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

internal fun showConnectionLogDialog(ctx: Context, moduleName: String, log: String) {
    AlertDialog.Builder(ctx)
        .setTitle("上次使用记录")
        .setMessage(log)
        .setPositiveButton("复制") { _, _ ->
            ctx.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText(moduleName, log))
        }
        .setNegativeButton("关闭", null)
        .show()
}

/** [detail] is the JSON that NiceGalleryConnection keeps of a reply. */
internal fun describeConnection(
    name: String,
    server: String,
    time: Long,
    detail: String,
    error: Int? = null
): String {
    val lines = mutableListOf(
        "【$name】" + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(time)),
        "服务器：${serverName(server)}",
        "服务器地址：$server"
    )
    if (error != null) lines += "请求失败，错误代码：$error"
    val reply = try {
        JSONObject(detail)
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

internal fun serverName(host: String): String {
    return when {
        host.contains(".com.cn") -> "国行"
        host.contains("-apne2.") -> "亚洲"
        host.contains("-use2.") -> "美洲"
        host.contains("-euw1.") -> "欧洲"
        else -> host.substringBefore('.')
    }
}

internal fun formatConnectionTime(ctx: Context, time: Long): String {
    val date = if (DateUtils.isToday(time)) {
        0
    } else {
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NUMERIC_DATE
    }
    return DateUtils.formatDateTime(ctx, time, DateUtils.FORMAT_SHOW_TIME or date)
}
