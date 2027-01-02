package com.lapp.unlockai.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

class NotiSumConfigProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        enforceAllowedCaller(method)
        val ctx = context ?: return null
        return when (method) {
            METHOD_GET_NOTISUM_CONFIG -> Bundle().apply {
                putBoolean(KEY_ENABLED, UnlockAiPrefs.isNotiSumEnabled(ctx))
                putBoolean(KEY_REQUIRE_SCREEN_OFF, UnlockAiPrefs.isNotiSumRequireScreenOff(ctx))
                putInt(KEY_COOLDOWN_SEC, UnlockAiPrefs.getNotiSumCooldownSec(ctx))
                putInt(KEY_SINGLE_MIN_CHARS, UnlockAiPrefs.getNotiSumSingleMinChars(ctx))
                putString(
                    KEY_BLOCK_KEYWORDS,
                    UnlockAiPrefs.getNotiSumBlockKeywords(ctx).joinToString("\n")
                )
                putString(
                    KEY_HISTORY_PACKAGES,
                    UnlockAiPrefs.getNotiSumHistoryPackages(ctx).joinToString("\n")
                )
                putString(KEY_PROMPT_TEMPLATE, UnlockAiPrefs.getNotiSumPromptTemplate(ctx))
                putString(KEY_MODEL_MODE, UnlockAiPrefs.getNotiSumModelMode(ctx).code)
                putInt(KEY_HYBRID_TIMEOUT_SEC, UnlockAiPrefs.getNotiSumHybridTimeoutSec(ctx))
            }

            METHOD_GET_HEALTHIN_CONFIG -> Bundle().apply {
                putBoolean(KEY_ENABLED, UnlockAiPrefs.isHealthInEnabled(ctx))
                putBoolean(KEY_UNLOCK_SET_FEATURES, UnlockAiPrefs.isHealthInSetFeaturesEnabled(ctx))
                putBoolean(KEY_HEALTHIN_DATA_DEV_MODE, UnlockAiPrefs.isHealthInDataDevModeEnabled(ctx))
                putBoolean(KEY_HEALTHIN_CLOUD_AI_ENABLED, UnlockAiPrefs.isHealthInCloudAiEnabled(ctx))
                putInt(KEY_HEALTHIN_CLOUD_TIMEOUT_SEC, UnlockAiPrefs.getHealthInCloudTimeoutSec(ctx))
            }

            METHOD_GET_ASKAI_CONFIG -> Bundle().apply {
                putBoolean(KEY_ENABLED, UnlockAiPrefs.isAskAiEnabled(ctx))
                putBoolean(KEY_ASKAI_BYPASS_COUNTRY, UnlockAiPrefs.isAskAiBypassCountryEnabled(ctx))
            }

            METHOD_GET_WEATHERGO_CONFIG -> {
                val option = UnlockAiPrefs.getWeatherGoCpOption(ctx)
                Bundle().apply {
                    putBoolean(KEY_ENABLED, UnlockAiPrefs.isWeatherGoEnabled(ctx))
                    putString(KEY_WEATHERGO_CP_TYPE, option.code)
                    putString(KEY_WEATHERGO_COUNTRY_CODE, option.countryCode)
                    putString(KEY_WEATHERGO_SALES_CODE, option.salesCode)
                    putBoolean(
                        KEY_WEATHERGO_FULL_REGION,
                        UnlockAiPrefs.isWeatherGoFullRegionEnabled(ctx)
                    )
                    putBoolean(
                        KEY_WEATHERGO_WALLPAPER_PROBE,
                        UnlockAiPrefs.isWeatherGoWallpaperProbeEnabled(ctx)
                    )
                }
            }

            METHOD_GET_NICEGALLERY_CONFIG -> {
                val region = UnlockAiPrefs.getNiceGalleryRegionOption(ctx)
                // The hooks get what is in effect, so only this place combines the master switch.
                val module = UnlockAiPrefs.isNiceGalleryEnabled(ctx)
                Bundle().apply {
                    putBoolean(
                        KEY_ENABLED,
                        module && UnlockAiPrefs.isNiceGalleryOverseasEditEnabled(ctx)
                    )
                    putString(KEY_NICEGALLERY_COUNTRY_ISO, region.code)
                    putBoolean(
                        KEY_NICEGALLERY_REMOVE_VISIBLE_WATERMARK,
                        module && UnlockAiPrefs.isNiceGalleryRemoveVisibleWatermarkEnabled(ctx)
                    )
                    putBoolean(
                        KEY_NICEGALLERY_GLOBAL_STYLES,
                        module && UnlockAiPrefs.isNiceGalleryGlobalStylesEnabled(ctx)
                    )
                    putBoolean(
                        KEY_NICEGALLERY_GLOBAL_STUDIO,
                        module && UnlockAiPrefs.isGlobalStudioEnabled(ctx)
                    )
                    putBoolean(
                        KEY_NICEGALLERY_STUDIO_HIDE_MARK,
                        module && UnlockAiPrefs.isStudioMarkHidden(ctx)
                    )
                    putBoolean(KEY_KEEP_CHINA_ONLY, UnlockAiPrefs.isChinaOnlyKept(ctx))
                }
            }

            METHOD_GET_GOODNUDGE_CONFIG -> Bundle().apply {
                putBoolean(KEY_ENABLED, UnlockAiPrefs.isGoodNudgeEnabled(ctx))
                putBoolean(
                    KEY_GOODNUDGE_UNLOCK_AUTOFILL,
                    UnlockAiPrefs.isGoodNudgeUnlockAutofillEnabled(ctx)
                )
                putBoolean(
                    KEY_GOODNUDGE_RESTORE_PERSONAL_DATA,
                    UnlockAiPrefs.isGoodNudgeRestorePersonalDataEnabled(ctx)
                )
                putBoolean(
                    KEY_GOODNUDGE_UNLOCK_CHAT_RECOMMEND,
                    UnlockAiPrefs.isGoodNudgeUnlockChatRecommendEnabled(ctx)
                )
                putBoolean(
                    KEY_GOODNUDGE_UNLOCK_NOTIFICATION_NUDGE,
                    UnlockAiPrefs.isGoodNudgeUnlockNotificationNudgeEnabled(ctx)
                )
                putString(
                    KEY_GOODNUDGE_CHAT_APPS,
                    UnlockAiPrefs.getGoodNudgeChatApps(ctx).sorted().joinToString(",")
                )
                putBoolean(
                    KEY_GOODNUDGE_CHAT_SMART_REPLY,
                    UnlockAiPrefs.isGoodNudgeChatSmartReplyEnabled(ctx)
                )
            }

            METHOD_REPORT_NICEGALLERY_CONNECTION -> {
                val server = extras?.getString(KEY_NICEGALLERY_SERVER)
                if (!server.isNullOrBlank() && UnlockAiPrefs.isNiceGalleryEnabled(ctx)) {
                    val callers = ctx.packageManager.getPackagesForUid(Binder.getCallingUid())
                    val fromCloudCore = callers?.contains(PACKAGE_CLOUD_CORE) == true
                    val requestedKind = extras.getString(KEY_NICEGALLERY_KIND)?.trim()
                    val kind = when {
                        !fromCloudCore -> UnlockAiPrefs.NICEGALLERY_KIND_EDIT
                        requestedKind == UnlockAiPrefs.NICEGALLERY_KIND_STUDIO ->
                            UnlockAiPrefs.NICEGALLERY_KIND_STUDIO
                        else -> UnlockAiPrefs.NICEGALLERY_KIND_STYLES
                    }
                    UnlockAiPrefs.recordNiceGalleryConnection(
                        ctx,
                        kind = kind,
                        server = server.take(100),
                        detail = extras.getString(KEY_NICEGALLERY_DETAIL).orEmpty().take(4000)
                    )
                }
                Bundle()
            }

            METHOD_HEALTHIN_GENERATE -> handleHealthInGenerate(ctx, extras)
            METHOD_SUMMARIZE_REMOTE -> handleSummarizeRemote(ctx, extras)
            else -> super.call(method, arg, extras)
        }
    }

    private fun handleHealthInGenerate(ctx: Context, extras: Bundle?): Bundle {
        if (!UnlockAiPrefs.isHealthInEnabled(ctx) || !UnlockAiPrefs.isHealthInCloudAiEnabled(ctx)) {
            return Bundle().apply {
                putBoolean(KEY_SUCCESS, false)
                putString(KEY_ERROR, "healthin_cloud_ai_disabled")
                putLong(KEY_LATENCY_MS, 0L)
            }
        }
        val healthContext = extras?.getString(KEY_HEALTH_CONTEXT).orEmpty().trim()
        if (healthContext.isEmpty()) {
            return Bundle().apply {
                putBoolean(KEY_SUCCESS, false)
                putString(KEY_ERROR, "empty_health_context")
                putLong(KEY_LATENCY_MS, 0L)
            }
        }

        val defaultTimeoutMs = UnlockAiPrefs.getHealthInCloudTimeoutSec(ctx) * 1000
        val requestedTimeoutMs = extras?.getInt(KEY_TIMEOUT_MS, 0) ?: 0
        val timeoutMs = if (requestedTimeoutMs > 0) requestedTimeoutMs else defaultTimeoutMs

        val result = NetworkModelClient.generateHealthInInsight(
            ctx = ctx,
            healthContext = healthContext,
            timeoutMs = timeoutMs
        )
        return Bundle().apply {
            putBoolean(KEY_SUCCESS, result.success)
            putString(KEY_HEALTHIN_TITLE, result.title)
            putString(KEY_HEALTHIN_BODY, result.body)
            putString(KEY_HEALTHIN_RAW, result.rawFormattedText)
            putString(KEY_ERROR, result.errorMessage)
            putLong(KEY_LATENCY_MS, result.latencyMs)
        }
    }

    private fun handleSummarizeRemote(ctx: Context, extras: Bundle?): Bundle {
        val conversation = extras?.getString(KEY_CONVERSATION).orEmpty().trim()
        if (conversation.isEmpty()) {
            return Bundle().apply {
                putBoolean(KEY_SUCCESS, false)
                putString(KEY_ERROR, "empty_conversation")
                putLong(KEY_LATENCY_MS, 0L)
            }
        }

        val defaultTimeoutMs = UnlockAiPrefs.getNotiSumHybridTimeoutSec(ctx) * 1000
        val requestedTimeoutMs = extras?.getInt(KEY_TIMEOUT_MS, 0) ?: 0
        val timeoutMs = if (requestedTimeoutMs > 0) requestedTimeoutMs else defaultTimeoutMs

        val config = NetworkModelClient.resolveSavedNetworkConfig(ctx)
        if (!config.valid) {
            return Bundle().apply {
                putBoolean(KEY_SUCCESS, false)
                putString(KEY_ERROR, config.errorCode)
                putLong(KEY_LATENCY_MS, 0L)
            }
        }

        val cloudPrompt = UnlockAiPrefs.getNotiSumCloudPromptTemplate(ctx)
        val fullPrompt = UnlockAiPrefs.formatPromptForText(
            context = ctx,
            template = cloudPrompt,
            inputText = conversation,
            isCloud = true
        )

        val result = NetworkModelClient.requestChatCompletionStream(
            protocol = config.protocol,
            baseUrl = config.baseUrl,
            apiKey = config.apiKey,
            modelName = config.modelName,
            systemPrompt = null,
            userPrompt = fullPrompt,
            maxTokens = null,
            idleTimeoutMs = timeoutMs,
            disableThinking = config.disableThinking
        )

        val cleaned = if (result.success) {
            sanitizeNotificationSummary(result.text)
        } else {
            ""
        }

        return Bundle().apply {
            putBoolean(KEY_SUCCESS, result.success && cleaned.isNotEmpty())
            putString(KEY_SUMMARY, cleaned)
            putString(
                KEY_ERROR,
                if (result.success && cleaned.isEmpty()) "empty_cleaned_summary" else result.errorMessage
            )
            putLong(KEY_LATENCY_MS, result.latencyMs)
        }
    }

    private fun sanitizeNotificationSummary(raw: String): String {
        var text = raw.replace('\r', ' ').replace('\n', ' ').trim()
        while (text.contains("  ")) {
            text = text.replace("  ", " ")
        }
        val prefixes = listOf("【输出】", "输出：", "输出:", "摘要：", "摘要:", "总结：", "总结:")
        for (prefix in prefixes) {
            if (text.startsWith(prefix)) {
                text = text.removePrefix(prefix).trim()
            }
        }
        if (text.endsWith("。")) {
            text = text.dropLast(1).trim()
        }
        if (text.length > MAX_NOTI_SUMMARY_CHARS) {
            text = text.substring(0, MAX_NOTI_SUMMARY_CHARS).trim()
        }
        return text
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        enforceAllowedCaller()
        return null
    }

    override fun getType(uri: Uri): String? {
        enforceAllowedCaller()
        return null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        enforceAllowedCaller()
        throw UnsupportedOperationException("Read-only config provider")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        enforceAllowedCaller()
        throw UnsupportedOperationException("Read-only config provider")
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int {
        enforceAllowedCaller()
        throw UnsupportedOperationException("Read-only config provider")
    }

    private fun enforceAllowedCaller(method: String? = null) {
        val callingUid = Binder.getCallingUid()
        if (callingUid == Process.myUid() || callingUid == Process.SYSTEM_UID) {
            return
        }
        val pkgs = context?.packageManager?.getPackagesForUid(callingUid)
        if (pkgs != null) {
            if (pkgs.any { it in ALLOWED_PACKAGES }) {
                return
            }
            if ((method == METHOD_GET_HEALTHIN_CONFIG || method == METHOD_HEALTHIN_GENERATE) &&
                pkgs.any { it in HEALTHIN_ALLOWED_PACKAGES }
            ) {
                return
            }
            if (method == METHOD_GET_ASKAI_CONFIG &&
                pkgs.any { it in ASKAI_ALLOWED_PACKAGES }
            ) {
                return
            }
            if (method == METHOD_GET_WEATHERGO_CONFIG &&
                pkgs.any { it in WEATHERGO_ALLOWED_PACKAGES }
            ) {
                return
            }
            if ((method == METHOD_GET_NICEGALLERY_CONFIG ||
                    method == METHOD_REPORT_NICEGALLERY_CONNECTION) &&
                pkgs.any { it in NICEGALLERY_ALLOWED_PACKAGES }
            ) {
                return
            }
            if (method == METHOD_GET_GOODNUDGE_CONFIG &&
                pkgs.any { it in GOODNUDGE_ALLOWED_PACKAGES }
            ) {
                return
            }
        }
        throw SecurityException("Unauthorized caller uid=$callingUid method=$method")
    }

    companion object {
        const val AUTHORITY = "com.lapp.unlockai.config"
        val CONFIG_URI: Uri = Uri.parse("content://$AUTHORITY/notisum")
        val HEALTHIN_CONFIG_URI: Uri = Uri.parse("content://$AUTHORITY/healthin")
        val ASKAI_CONFIG_URI: Uri = Uri.parse("content://$AUTHORITY/askai")
        val WEATHERGO_CONFIG_URI: Uri = Uri.parse("content://$AUTHORITY/weathergo")
        val NICEGALLERY_CONFIG_URI: Uri = Uri.parse("content://$AUTHORITY/nicegallery")
        val GOODNUDGE_CONFIG_URI: Uri = Uri.parse("content://$AUTHORITY/goodnudge")
        const val METHOD_GET_NOTISUM_CONFIG = "get_notisum_config"
        const val METHOD_GET_HEALTHIN_CONFIG = "get_healthin_config"
        const val METHOD_GET_ASKAI_CONFIG = "get_askai_config"
        const val METHOD_GET_WEATHERGO_CONFIG = "get_weathergo_config"
        const val METHOD_GET_NICEGALLERY_CONFIG = "get_nicegallery_config"
        const val METHOD_GET_GOODNUDGE_CONFIG = "get_goodnudge_config"
        const val METHOD_REPORT_NICEGALLERY_CONNECTION = "report_nicegallery_connection"
        const val METHOD_HEALTHIN_GENERATE = "healthin_generate"
        const val METHOD_SUMMARIZE_REMOTE = "summarize_remote"

        const val KEY_ENABLED = "enabled"
        const val KEY_UNLOCK_SET_FEATURES = "unlock_set_features"
        const val KEY_HEALTHIN_DATA_DEV_MODE = "healthin_data_dev_mode"
        const val KEY_HEALTHIN_CLOUD_AI_ENABLED = "healthin_cloud_ai_enabled"
        const val KEY_HEALTHIN_CLOUD_TIMEOUT_SEC = "healthin_cloud_timeout_sec"
        const val KEY_ASKAI_BYPASS_COUNTRY = "askai_bypass_country"
        const val KEY_WEATHERGO_CP_TYPE = "weathergo_cp_type"
        const val KEY_WEATHERGO_COUNTRY_CODE = "weathergo_country_code"
        const val KEY_WEATHERGO_SALES_CODE = "weathergo_sales_code"
        const val KEY_WEATHERGO_FULL_REGION = "weathergo_full_region"
        const val KEY_WEATHERGO_WALLPAPER_PROBE = "weathergo_wallpaper_probe"
        const val KEY_NICEGALLERY_COUNTRY_ISO = "nicegallery_country_iso"
        const val KEY_NICEGALLERY_REMOVE_VISIBLE_WATERMARK =
            "nicegallery_remove_visible_watermark"
        const val KEY_NICEGALLERY_GLOBAL_STYLES = "nicegallery_global_styles"
        const val KEY_GOODNUDGE_UNLOCK_AUTOFILL = "goodnudge_unlock_autofill"
        const val KEY_GOODNUDGE_RESTORE_PERSONAL_DATA = "goodnudge_restore_personal_data"
        const val KEY_GOODNUDGE_UNLOCK_CHAT_RECOMMEND = "goodnudge_unlock_chat_recommend"
        const val KEY_GOODNUDGE_UNLOCK_NOTIFICATION_NUDGE = "goodnudge_unlock_notification_nudge"
        const val KEY_GOODNUDGE_CHAT_APPS = "goodnudge_chat_apps"
        const val KEY_GOODNUDGE_CHAT_SMART_REPLY = "goodnudge_chat_smart_reply"
        const val KEY_NICEGALLERY_GLOBAL_STUDIO = "nicegallery_global_studio"
        const val KEY_NICEGALLERY_STUDIO_HIDE_MARK = "nicegallery_studio_hide_mark"
        const val KEY_KEEP_CHINA_ONLY = "keep_china_only"
        const val KEY_NICEGALLERY_KIND = "nicegallery_kind"
        const val KEY_NICEGALLERY_SERVER = "nicegallery_server"
        const val KEY_NICEGALLERY_DETAIL = "nicegallery_detail"
        const val KEY_REQUIRE_SCREEN_OFF = "require_screen_off"
        const val KEY_COOLDOWN_SEC = "cooldown_sec"
        const val KEY_SINGLE_MIN_CHARS = "single_min_chars"
        const val KEY_BLOCK_KEYWORDS = "block_keywords"
        const val KEY_HISTORY_PACKAGES = "history_packages"
        const val KEY_PROMPT_TEMPLATE = "prompt_template"
        const val KEY_MODEL_MODE = "model_mode"
        const val KEY_HYBRID_TIMEOUT_SEC = "hybrid_timeout_sec"

        const val KEY_CONVERSATION = "conversation"
        const val KEY_HEALTH_CONTEXT = "health_context"
        const val KEY_TIMEOUT_MS = "timeout_ms"
        const val KEY_SUCCESS = "success"
        const val KEY_SUMMARY = "summary"
        const val KEY_HEALTHIN_TITLE = "title"
        const val KEY_HEALTHIN_BODY = "body"
        const val KEY_HEALTHIN_RAW = "raw_text"
        const val KEY_ERROR = "error"
        const val KEY_LATENCY_MS = "latency_ms"

        private const val MAX_NOTI_SUMMARY_CHARS = 120

        private val ALLOWED_PACKAGES = setOf(
            "android",
            "com.lapp.unlockai",
            "com.samsung.android.offline.languagemodel.chn"
        )

        private val HEALTHIN_ALLOWED_PACKAGES = setOf(
            "com.sec.android.app.shealth"
        )

        private val ASKAI_ALLOWED_PACKAGES = setOf(
            "com.sec.android.app.sbrowser"
        )

        private val WEATHERGO_ALLOWED_PACKAGES = setOf(
            "com.sec.android.daemonapp",
            "com.samsung.android.app.dressroom",
            "com.samsung.android.wallpaper.live"
        )

        private const val PACKAGE_CLOUD_CORE = "com.samsung.android.visual.cloudcore"
        private val NICEGALLERY_ALLOWED_PACKAGES = setOf(
            "com.sec.android.mimage.photoretouching",
            PACKAGE_CLOUD_CORE,
            "com.samsung.android.app.sketchbook"
        )

        private val GOODNUDGE_ALLOWED_PACKAGES = setOf(
            "com.samsung.android.smartsuggestions"
        )
    }
}
