package com.lapp.unlockai.ui

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.lapp.unlockai.TextAiLink
import java.util.concurrent.Executors
import org.json.JSONException
import org.json.JSONObject

/** The last request of one app that went to the chosen server. */
internal class TextAiConnection(
    val server: String,
    val time: Long,
    val detail: String,
    /** Null if the server answered. */
    val error: Int?
)

/** What Samsung's text AI service answered. */
internal class TextAiStatus(
    /** False if the service does not run this module. */
    val active: Boolean,
    /** False if this version of the service is not supported. */
    val ready: Boolean,
    val connections: Map<TextAiApp, TextAiConnection>
)

/** Keeps the settings inside Samsung's text AI service equal to ours, see [TextAiLink]. */
internal object TextAiSync {
    /** A single thread, so that the newest settings always arrive last. */
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** [onStatus] runs on the main thread. */
    fun push(context: Context, onStatus: ((TextAiStatus) -> Unit)? = null) {
        val ctx = context.applicationContext
        executor.execute {
            val country = UnlockAiPrefs.getNiceGalleryRegionOption(ctx).code
            val countries = TextAiApp.entries
                .filter { UnlockAiPrefs.isTextAiRedirected(ctx, it) }
                .associate { it.packageName to country }
            val answer = TextAiLink.sync(ctx, countries, UnlockAiPrefs.isChinaOnlyKept(ctx))
            if (onStatus != null) {
                val status = statusOf(answer)
                mainHandler.post { onStatus(status) }
            }
        }
    }

    private fun statusOf(answer: Bundle?): TextAiStatus {
        val records = answer?.getBundle(TextAiLink.KEY_RECORDS)
        val connections = TextAiApp.entries.mapNotNull { app ->
            records?.getString(app.packageName)?.let(::parse)?.let { app to it }
        }.toMap()
        return TextAiStatus(
            active = answer != null,
            ready = answer?.getBoolean(TextAiLink.KEY_READY) == true,
            connections = connections
        )
    }

    private fun parse(record: String): TextAiConnection? {
        return try {
            val json = JSONObject(record)
            TextAiConnection(
                server = json.getString(TextAiLink.RECORD_SERVER),
                time = json.getLong(TextAiLink.RECORD_TIME),
                detail = json.optString(TextAiLink.RECORD_DETAIL),
                error = if (json.has(TextAiLink.RECORD_ERROR)) {
                    json.getInt(TextAiLink.RECORD_ERROR)
                } else {
                    null
                }
            )
        } catch (_: JSONException) {
            null
        }
    }
}
