package com.lapp.unlockai.ui

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import com.lapp.unlockai.R
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class SummaryModelMode(
    val code: String,
    val label: String
) {
    LOCAL(
        code = "local",
        label = "本地模型"
    ),
    NETWORK(
        code = "network",
        label = "网络模型"
    ),
    HYBRID(
        code = "hybrid",
        label = "混合模式"
    );

    companion object {
        fun fromCode(code: String?): SummaryModelMode {
            return entries.firstOrNull { it.code == code } ?: LOCAL
        }
    }
}

enum class NetworkApiProtocol(
    val code: String,
    val label: String,
    val defaultBaseUrl: String,
    val defaultModel: String
) {
    OPENAI(
        code = "openai",
        label = "OpenAI API",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini"
    ),
    ANTHROPIC(
        code = "anthropic",
        label = "Anthropic API",
        defaultBaseUrl = "https://api.anthropic.com/v1",
        defaultModel = "claude-3-5-haiku-latest"
    );

    companion object {
        fun fromCode(code: String?): NetworkApiProtocol {
            return entries.firstOrNull { it.code == code } ?: OPENAI
        }
    }
}

enum class TestEngineMode(
    val code: String,
    val label: String,
    val description: String
) {
    LOCAL(
        code = "local",
        label = "本地模型（MiniCPM 1B）",
        description = "使用本机端侧 1B 模型推理，受本地 LoRA 适配器影响"
    ),
    CLOUD(
        code = "cloud",
        label = "云端模型（HTTPS API）",
        description = "使用「模型设置」中已配置的 OpenAI / Anthropic 接口"
    );

    companion object {
        fun fromCode(code: String?): TestEngineMode {
            return entries.firstOrNull { it.code == code } ?: LOCAL
        }
    }
}

data class AdapterOption(
    val label: String,
    val id: String
)

enum class AppThemeMode(
    val code: String,
    val label: String,
    val nightMode: Int
) {
    SYSTEM("system", "跟随系统", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM),
    LIGHT("light", "浅色模式", AppCompatDelegate.MODE_NIGHT_NO),
    DARK("dark", "深色模式", AppCompatDelegate.MODE_NIGHT_YES);

    companion object {
        fun fromCode(code: String?): AppThemeMode {
            return entries.firstOrNull { it.code == code } ?: SYSTEM
        }
    }
}

enum class HomeLayoutMode(
    val code: String,
    val label: String,
    val description: String
) {
    STANDARD("standard", "标准列表", "图标、标题与说明"),
    COMPACT("compact", "简洁列表", "图标与单行标题"),
    GRID("grid", "网格卡片", "双列圆角大卡片");

    companion object {
        fun fromCode(code: String?): HomeLayoutMode {
            return entries.firstOrNull { it.code == code } ?: STANDARD
        }
    }
}

enum class AppIconStyle(
    val code: String,
    val label: String,
    val description: String,
    val aliasClassName: String,
    val previewMipmapRes: Int
) {
    ONEUI5(
        code = "oneui5",
        label = "One UI 5 简约",
        description = "经典扁平渐变与纯白星光",
        aliasClassName = "com.lapp.unlockai.ui.LauncherOneUi5",
        previewMipmapRes = R.mipmap.ic_launcher
    ),
    ONEUI8_LIGHT(
        code = "oneui8_light",
        label = "One UI 8 轻拟物 · 星光蓝",
        description = "立体微拟物柔光与蓝紫渐层",
        aliasClassName = "com.lapp.unlockai.ui.LauncherOneUi8Light",
        previewMipmapRes = R.mipmap.ic_launcher_oneui8_light
    ),
    ONEUI8_DARK(
        code = "oneui8_dark",
        label = "One UI 8 轻拟物 · 暗夜曜石",
        description = "深邃曜石底与立体星光晶体",
        aliasClassName = "com.lapp.unlockai.ui.LauncherOneUi8Dark",
        previewMipmapRes = R.mipmap.ic_launcher_oneui8_dark
    );

    companion object {
        fun fromCode(code: String?): AppIconStyle {
            return entries.firstOrNull { it.code == code } ?: ONEUI5
        }
    }
}

data class PromptPreset(
    val name: String,
    val template: String
)

data class SampleInput(
    val name: String,
    val body: String
)

enum class WeatherCpOption(
    val code: String,
    val label: String,
    val countryCode: String,
    val salesCode: String,
    val description: String
) {
    TWC(
        code = "TWC",
        label = "The Weather Channel（国际）",
        countryCode = "HK",
        salesCode = "TGY",
        description = "国际版默认源，全球与中国城市覆盖最全，默认摄氏度"
    ),
    KOR(
        code = "KOR",
        label = "Weathernews Korea（韩国）",
        countryCode = "KR",
        salesCode = "KOO",
        description = "韩国本地源，适合长期在韩或专项对比"
    ),
    JPN_V4(
        code = "JPN_V4",
        label = "Weathernews Japan（日本）",
        countryCode = "JP",
        salesCode = "XJP",
        description = "日本本地源，适合长期在日或专项对比"
    ),
    HUA(
        code = "HUA",
        label = "华风爱科（国行）",
        countryCode = "CN",
        salesCode = "CHC",
        description = "中国大陆华风爱科 / AccuWeather 中国源"
    ),
    BW(
        code = "BW",
        label = "最美天气（国行）",
        countryCode = "CN",
        salesCode = "CHC",
        description = "中国大陆最美天气数据源"
    );

    val isChinaProvider: Boolean
        get() = this == HUA || this == BW

    companion object {
        fun fromCode(code: String?): WeatherCpOption {
            return entries.firstOrNull { it.code == code } ?: TWC
        }
    }
}

/** One option per server. The code is the country reported to that server. */
enum class NiceGalleryRegionOption(
    val code: String,
    val label: String
) {
    ASIA(code = "KR", label = "亚洲（默认）"),
    AMERICAS(code = "US", label = "美洲"),
    EUROPE(code = "GB", label = "欧洲");

    companion object {
        /**
         * Falls back to the default, which also covers JP, SG and HK. Earlier versions listed
         * them, and they all used the server in Asia.
         */
        fun fromCode(code: String?): NiceGalleryRegionOption {
            return entries.firstOrNull { it.code == code?.uppercase() } ?: ASIA
        }
    }
}

/** Which server answered last, and the reply details as JSON. */
class NiceGalleryConnectionRecord(val server: String, val time: Long, val detail: String)

/** The apps whose cloud text AI can move to another server, each under the module it belongs to. */
enum class TextAiApp(
    val packageName: String,
    val module: ModuleId,
    /** Name of the app in the connection record. */
    val label: String,
    val switchTitle: String,
    val summaryOn: String,
    val summaryOff: String,
    /** Modules that did something else before must not start to send text abroad on an update. */
    val defaultOn: Boolean
) {
    NOTES(
        "com.samsung.android.app.notes", ModuleId.WRITEUP,
        "笔记", "笔记",
        "智能排版、摘要和拼写更正使用外版服务", "智能排版、摘要和拼写更正保持国行服务商", defaultOn = true
    ),
    KEYBOARD(
        "com.samsung.android.honeyboard", ModuleId.WRITEUP,
        "键盘", "键盘",
        "在任何应用里使用写作助手，都会使用外版服务", "写作助手保持国行服务商", defaultOn = true
    ),
    BROWSER(
        "com.sec.android.app.sbrowser", ModuleId.ASKAI,
        "浏览器", "外版 AI 网页摘要",
        "提取摘要使用外版服务", "提取摘要保持国行服务商", defaultOn = false
    );

    companion object {
        fun of(module: ModuleId): List<TextAiApp> = entries.filter { it.module == module }
    }
}

object UnlockAiPrefs {

    private const val PREFS_NAME = "unlockai_prefs"
    private const val GOODNUDGE_PUBLIC_PREFS = "goodnudge_prefs"
    private const val LEGACY_PLAYGROUND_PREFS = "notisum_playground_prefs"
    private const val LEGACY_KEY_PROMPT = "prompt_template"
    private const val LEGACY_KEY_ADAPTER = "adapter"

    private const val KEY_NOTISUM_ENABLED = "notisum_enabled"
    private const val KEY_HEALTHIN_UNLOCK_SET_FEATURES = "healthin_unlock_set_features"
    private const val KEY_HEALTHIN_DATA_DEV_MODE = "healthin_data_dev_mode"
    private const val KEY_HEALTHIN_CLOUD_AI_ENABLED = "healthin_cloud_ai_enabled"
    private const val KEY_HEALTHIN_CLOUD_TIMEOUT_SEC = "healthin_cloud_timeout_sec"
    private const val KEY_HEALTHIN_CLOUD_PROMPT_TEMPLATE = "healthin_cloud_prompt_template"
    private const val KEY_ASKAI_BYPASS_COUNTRY = "askai_bypass_country"
    private const val KEY_WEATHERGO_CP_TYPE = "weathergo_cp_type"
    private const val KEY_WEATHERGO_FULL_REGION = "weathergo_full_region"
    private const val KEY_WEATHERGO_WALLPAPER_PROBE = "weathergo_wallpaper_probe"
    private const val KEY_NICEGALLERY_COUNTRY_ISO = "nicegallery_country_iso"
    private const val KEY_NICEGALLERY_OVERSEAS_EDIT = "nicegallery_overseas_edit"
    private const val KEY_NICEGALLERY_REMOVE_VISIBLE_WATERMARK =
        "nicegallery_remove_visible_watermark"
    private const val KEY_NICEGALLERY_GLOBAL_STYLES = "nicegallery_global_styles"
    private const val KEY_GOODNUDGE_UNLOCK_AUTOFILL = "goodnudge_unlock_autofill"
    private const val KEY_GOODNUDGE_RESTORE_PERSONAL_DATA = "goodnudge_restore_personal_data"
    private const val KEY_GOODNUDGE_UNLOCK_CHAT_RECOMMEND = "goodnudge_unlock_chat_recommend"
    private const val KEY_GOODNUDGE_UNLOCK_NOTIFICATION_NUDGE = "goodnudge_unlock_notification_nudge"
    private const val KEY_GOODNUDGE_CHAT_APPS = "goodnudge_chat_apps"
    private const val KEY_GOODNUDGE_CHAT_SMART_REPLY = "goodnudge_chat_smart_reply"
    private const val DEFAULT_GOODNUDGE_CHAT_APPS = "com.tencent.mobileqq"
    private const val KEY_NICEGALLERY_GLOBAL_STUDIO = "nicegallery_global_studio"
    private const val KEY_NICEGALLERY_STUDIO_HIDE_MARK = "nicegallery_studio_hide_mark"
    private const val KEY_NICEGALLERY_LAST_SERVER = "nicegallery_last_server_"
    private const val KEY_NICEGALLERY_LAST_TIME = "nicegallery_last_time_"
    private const val KEY_NICEGALLERY_LAST_DETAIL = "nicegallery_last_detail_"
    private const val KEY_TEXT_AI_APP = "text_ai_app_"
    private const val KEY_TEXT_AI_NOTICE_ACCEPTED = "text_ai_notice_accepted_"
    private const val KEY_KEEP_CHINA_ONLY = "keep_china_only"
    private const val KEY_CLOUD_PRIVACY_ACCEPTED = "cloud_privacy_accepted"
    private const val KEY_NOTISUM_MODEL_MODE = "notisum_model_mode"
    private const val KEY_NOTISUM_HYBRID_TIMEOUT_SEC = "notisum_hybrid_timeout_sec"
    private const val KEY_NOTISUM_PROMPT_TEMPLATE = "notisum_prompt_template"
    private const val KEY_NOTISUM_CLOUD_PROMPT_TEMPLATE = "notisum_cloud_prompt_template"
    private const val KEY_NOTISUM_TEST_ENGINE = "notisum_test_engine"
    private const val KEY_NOTISUM_TEST_ADAPTER = "notisum_test_adapter"
    private const val KEY_NOTISUM_TEST_EXPANDED = "notisum_test_expanded"
    private const val KEY_NOTISUM_REQUIRE_SCREEN_OFF = "notisum_require_screen_off"
    private const val KEY_NOTISUM_COOLDOWN_SEC = "notisum_cooldown_sec"
    private const val KEY_NOTISUM_SINGLE_MIN_CHARS = "notisum_single_min_chars"
    private const val KEY_NOTISUM_BLOCK_KEYWORDS = "notisum_block_keywords"
    private const val KEY_NOTISUM_HISTORY_PACKAGES = "notisum_history_packages"
    private const val KEY_LOCAL_CHAT_ADAPTER = "local_chat_adapter"

    private const val KEY_NET_PROTOCOL = "network_api_protocol"
    private const val KEY_NET_OPENAI_BASE_URL = "network_openai_base_url"
    private const val KEY_NET_OPENAI_API_KEY = "network_openai_api_key"
    private const val KEY_NET_OPENAI_MODEL = "network_openai_model"
    private const val KEY_NET_ANTHROPIC_BASE_URL = "network_anthropic_base_url"
    private const val KEY_NET_ANTHROPIC_API_KEY = "network_anthropic_api_key"
    private const val KEY_NET_ANTHROPIC_MODEL = "network_anthropic_model"
    private const val KEY_NET_DISABLE_THINKING = "network_disable_thinking"

    private const val TAG_API_CIPHER = "UnlockAiKeyCipher"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEYSTORE_ALIAS_API_KEY = "unlockai_network_api_key_aes_v1"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val ENC_VALUE_PREFIX = "enc:v1:"
    private val keyStoreLock = Any()

    private const val KEY_UI_THEME_MODE = "ui_theme_mode"
    private const val KEY_UI_HOME_LAYOUT = "ui_home_layout"
    private const val KEY_UI_SHOW_INCOMPLETE = "ui_show_incomplete"
    private const val KEY_ICON_STYLE = "icon_style"
    private const val KEY_ICON_HIDE_LAUNCHER = "icon_hide_launcher"

    const val DEFAULT_ADAPTER_ID = "default_adapter"
    const val DEFAULT_HYBRID_TIMEOUT_SEC = 30
    const val DEFAULT_COOLDOWN_SEC = 0
    const val DEFAULT_SINGLE_MIN_CHARS = 50
    const val MIN_CUSTOM_SINGLE_CHARS = 10
    const val MAX_CUSTOM_SINGLE_CHARS = 500
    private const val CONFIG_NOTIFY_DEBOUNCE_MS = 350L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingConfigNotify: Runnable? = null

    val LOCAL_ADAPTER_OPTIONS: List<AdapterOption> = listOf(
        AdapterOption("通用默认", "default_adapter"),
        AdapterOption("简报概括", "briefinsight"),
        AdapterOption("通知提取", "notiextract"),
        AdapterOption("文件摘要", "myfiles"),
        AdapterOption("通话摘要", "callsummary")
    )

    val HYBRID_TIMEOUT_OPTIONS: List<Int> = listOf(20, 30, 45, 60)
    val COOLDOWN_OPTIONS: List<Int> = listOf(0, 30, 60, 180, 300)
    val SINGLE_MIN_CHAR_OPTIONS: List<Int> = listOf(20, 30, 50, 80, 100)
    val DEFAULT_BLOCK_KEYWORDS: List<String> = listOf(
        "验证码",
        "校验码",
        "动态码",
        "动态密码",
        "取件码",
        "提货码",
        "verification code",
        "security code",
        "one-time password"
    )
    const val PKG_WECHAT = "com.tencent.mm"
    const val PKG_DOUYIN = "com.ss.android.ugc.aweme"
    val DEFAULT_HISTORY_PACKAGES: List<String> = listOf(PKG_WECHAT)

    private fun prefs(context: Context): SharedPreferences {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun legacyPrefs(context: Context): SharedPreferences {
        return context.applicationContext.getSharedPreferences(
            LEGACY_PLAYGROUND_PREFS,
            Context.MODE_PRIVATE
        )
    }

    fun adapterLabelFor(adapterId: String): String {
        return LOCAL_ADAPTER_OPTIONS.firstOrNull { it.id == adapterId }?.label ?: adapterId
    }

    fun formatSecondsLabel(seconds: Int): String {
        return when {
            seconds <= 0 -> "关闭冷却"
            seconds < 60 -> "${seconds} 秒"
            seconds % 60 == 0 -> "${seconds / 60} 分钟"
            else -> "${seconds} 秒"
        }
    }

    fun notiSumPresets(context: Context): List<PromptPreset> {
        return listOf(
            PromptPreset(
                context.getString(R.string.preset_active_name),
                context.getString(R.string.preset_active_body)
            ),
            PromptPreset(
                context.getString(R.string.preset_concise_name),
                context.getString(R.string.preset_concise_body)
            ),
            PromptPreset(
                context.getString(R.string.preset_stock_name),
                context.getString(R.string.preset_stock_body)
            )
        )
    }

    fun notiSumCloudPresets(context: Context): List<PromptPreset> {
        return listOf(
            PromptPreset(
                context.getString(R.string.preset_cloud_default_name),
                context.getString(R.string.preset_cloud_default_body)
            ),
            PromptPreset(
                context.getString(R.string.preset_concise_name),
                context.getString(R.string.preset_concise_body)
            )
        )
    }

    fun buildNotiSumPresetsWithActive(
        context: Context,
        isCloud: Boolean,
        activeTemplate: String
    ): List<PromptPreset> {
        val builtIn = if (isCloud) notiSumCloudPresets(context) else notiSumPresets(context)
        return listOf(PromptPreset("当前生效", activeTemplate)) + builtIn
    }

    fun healthInPresets(context: Context): List<PromptPreset> {
        return listOf(
            PromptPreset(
                context.getString(R.string.healthin_prompt_default_name),
                context.getString(R.string.healthin_prompt_default_body)
            ),
            PromptPreset(
                context.getString(R.string.healthin_prompt_concise_name),
                context.getString(R.string.healthin_prompt_concise_body)
            )
        )
    }

    fun buildHealthInPresetsWithActive(
        context: Context,
        activeTemplate: String
    ): List<PromptPreset> {
        return listOf(PromptPreset("当前生效", activeTemplate)) + healthInPresets(context)
    }

    fun isCloudPrivacyAccepted(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_CLOUD_PRIVACY_ACCEPTED, false)
    }

    fun setCloudPrivacyAccepted(context: Context, accepted: Boolean) {
        prefs(context).edit().putBoolean(KEY_CLOUD_PRIVACY_ACCEPTED, accepted).apply()
    }

    fun notiSumSamples(context: Context): List<SampleInput> {
        return listOf(
            SampleInput(
                context.getString(R.string.sample_bill_name),
                context.getString(R.string.sample_bill_body)
            ),
            SampleInput(
                context.getString(R.string.sample_group_name),
                context.getString(R.string.sample_group_body)
            )
        )
    }

    fun isNotiSumEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_NOTISUM_ENABLED, true)
    }

    fun setNotiSumEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NOTISUM_ENABLED, enabled).apply()
        notifyNotiSumConfigChanged(context, debounce = false)
    }

    fun isModuleEnabled(context: Context, moduleId: ModuleId): Boolean {
        return when (moduleId) {
            ModuleId.NOTISUM -> isNotiSumEnabled(context)
            ModuleId.HEALTHIN, ModuleId.ASKAI, ModuleId.WEATHERGO, ModuleId.NICEGALLERY,
            ModuleId.WRITEUP, ModuleId.GOODNUDGE -> {
                prefs(context).getBoolean("module_enabled_${moduleId.name.lowercase()}", false)
            }
        }
    }

    fun setModuleEnabled(context: Context, moduleId: ModuleId, enabled: Boolean) {
        when (moduleId) {
            ModuleId.NOTISUM -> setNotiSumEnabled(context, enabled)
            ModuleId.HEALTHIN -> {
                prefs(context).edit()
                    .putBoolean("module_enabled_${moduleId.name.lowercase()}", enabled)
                    .apply()
                notifyHealthInConfigChanged(context)
            }
            ModuleId.ASKAI -> {
                prefs(context).edit()
                    .putBoolean("module_enabled_${moduleId.name.lowercase()}", enabled)
                    .apply()
                notifyAskAiConfigChanged(context)
                TextAiSync.push(context)
            }
            ModuleId.WEATHERGO -> {
                prefs(context).edit()
                    .putBoolean("module_enabled_${moduleId.name.lowercase()}", enabled)
                    .apply()
                notifyWeatherGoConfigChanged(context)
            }
            ModuleId.NICEGALLERY -> {
                prefs(context).edit()
                    .putBoolean("module_enabled_${moduleId.name.lowercase()}", enabled)
                    .apply()
                notifyNiceGalleryConfigChanged(context)
            }
            ModuleId.WRITEUP -> {
                prefs(context).edit()
                    .putBoolean("module_enabled_${moduleId.name.lowercase()}", enabled)
                    .apply()
                TextAiSync.push(context)
            }
            ModuleId.GOODNUDGE -> {
                prefs(context).edit()
                    .putBoolean("module_enabled_${moduleId.name.lowercase()}", enabled)
                    .apply()
                notifyGoodNudgeConfigChanged(context)
            }
        }
    }

    fun isAskAiEnabled(context: Context): Boolean {
        return isModuleEnabled(context, ModuleId.ASKAI)
    }

    fun isAskAiBypassCountryEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_ASKAI_BYPASS_COUNTRY, true)
    }

    fun setAskAiBypassCountryEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ASKAI_BYPASS_COUNTRY, enabled).apply()
        notifyAskAiConfigChanged(context)
    }

    fun isWeatherGoEnabled(context: Context): Boolean {
        return isModuleEnabled(context, ModuleId.WEATHERGO)
    }

    fun getWeatherGoCpOption(context: Context): WeatherCpOption {
        return WeatherCpOption.fromCode(
            prefs(context).getString(KEY_WEATHERGO_CP_TYPE, WeatherCpOption.TWC.code)
        )
    }

    fun setWeatherGoCpOption(context: Context, option: WeatherCpOption) {
        prefs(context).edit().putString(KEY_WEATHERGO_CP_TYPE, option.code).apply()
        notifyWeatherGoConfigChanged(context)
    }

    fun isWeatherGoFullRegionEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_WEATHERGO_FULL_REGION, true)
    }

    fun setWeatherGoFullRegionEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_WEATHERGO_FULL_REGION, enabled).apply()
        notifyWeatherGoConfigChanged(context)
    }

    fun isWeatherGoWallpaperProbeEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_WEATHERGO_WALLPAPER_PROBE, false)
    }

    fun setWeatherGoWallpaperProbeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_WEATHERGO_WALLPAPER_PROBE, enabled).apply()
        notifyWeatherGoConfigChanged(context)
    }

    fun isNiceGalleryEnabled(context: Context): Boolean {
        return isModuleEnabled(context, ModuleId.NICEGALLERY)
    }

    /** One choice for NiceGallery, WriteUp and BrowseAhead. The key is from the time of NiceGallery alone. */
    fun getNiceGalleryRegionOption(context: Context): NiceGalleryRegionOption {
        return NiceGalleryRegionOption.fromCode(
            prefs(context).getString(KEY_NICEGALLERY_COUNTRY_ISO, null)
        )
    }

    fun setNiceGalleryRegionOption(context: Context, option: NiceGalleryRegionOption) {
        prefs(context).edit().putString(KEY_NICEGALLERY_COUNTRY_ISO, option.code).apply()
        notifyNiceGalleryConfigChanged(context)
        TextAiSync.push(context)
    }

    /** Whether options that only exist in China keep using the server there, in all modules. */
    fun isChinaOnlyKept(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_KEEP_CHINA_ONLY, true)
    }

    fun setChinaOnlyKept(context: Context, kept: Boolean) {
        prefs(context).edit().putBoolean(KEY_KEEP_CHINA_ONLY, kept).apply()
        notifyNiceGalleryConfigChanged(context)
        TextAiSync.push(context)
    }

    /** On by default, because the master switch alone used to turn this on. */
    fun isNiceGalleryOverseasEditEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_NICEGALLERY_OVERSEAS_EDIT, true)
    }

    fun setNiceGalleryOverseasEditEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NICEGALLERY_OVERSEAS_EDIT, enabled).apply()
        notifyNiceGalleryConfigChanged(context)
    }

    fun isNiceGalleryRemoveVisibleWatermarkEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_NICEGALLERY_REMOVE_VISIBLE_WATERMARK, false)
    }

    fun setNiceGalleryRemoveVisibleWatermarkEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NICEGALLERY_REMOVE_VISIBLE_WATERMARK, enabled).apply()
        notifyNiceGalleryConfigChanged(context)
    }

    const val NICEGALLERY_KIND_EDIT = "edit"
    const val NICEGALLERY_KIND_STYLES = "styles"
    const val NICEGALLERY_KIND_STUDIO = "studio"

    private fun sanitizeNiceGalleryKind(kind: String): String {
        return when (kind) {
            NICEGALLERY_KIND_STYLES -> NICEGALLERY_KIND_STYLES
            NICEGALLERY_KIND_STUDIO -> NICEGALLERY_KIND_STUDIO
            else -> NICEGALLERY_KIND_EDIT
        }
    }

    /** Keeps which server answered last, apart for editing tools, styles, and Creative Studio. */
    fun recordNiceGalleryConnection(
        context: Context,
        kind: String,
        server: String,
        detail: String
    ) {
        val safeKind = sanitizeNiceGalleryKind(kind)
        prefs(context).edit()
            .putString(KEY_NICEGALLERY_LAST_SERVER + safeKind, server)
            .putLong(KEY_NICEGALLERY_LAST_TIME + safeKind, System.currentTimeMillis())
            .putString(KEY_NICEGALLERY_LAST_DETAIL + safeKind, detail)
            .apply()
    }

    /** The latest reply, or null before the first one. */
    fun getNiceGalleryConnection(context: Context, kind: String): NiceGalleryConnectionRecord? {
        val safeKind = sanitizeNiceGalleryKind(kind)
        val server =
            prefs(context).getString(KEY_NICEGALLERY_LAST_SERVER + safeKind, null) ?: return null
        return NiceGalleryConnectionRecord(
            server = server,
            time = prefs(context).getLong(KEY_NICEGALLERY_LAST_TIME + safeKind, 0L),
            detail = prefs(context).getString(KEY_NICEGALLERY_LAST_DETAIL + safeKind, null).orEmpty()
        )
    }

    /** Whether the user has read that this module sends text abroad. */
    fun isTextAiNoticeAccepted(context: Context, module: ModuleId): Boolean {
        return prefs(context).getBoolean(KEY_TEXT_AI_NOTICE_ACCEPTED + module.name.lowercase(), false)
    }

    fun setTextAiNoticeAccepted(context: Context, module: ModuleId) {
        prefs(context).edit()
            .putBoolean(KEY_TEXT_AI_NOTICE_ACCEPTED + module.name.lowercase(), true)
            .apply()
    }

    fun setTextAiAppEnabled(context: Context, app: TextAiApp, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TEXT_AI_APP + app.name.lowercase(), enabled).apply()
    }

    fun isTextAiAppEnabled(context: Context, app: TextAiApp): Boolean {
        return prefs(context).getBoolean(KEY_TEXT_AI_APP + app.name.lowercase(), app.defaultOn)
    }

    /** What is in effect, together with the master switch of the module. */
    fun isTextAiRedirected(context: Context, app: TextAiApp): Boolean {
        return isModuleEnabled(context, app.module) && isTextAiAppEnabled(context, app)
    }

    fun isNiceGalleryGlobalStylesEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_NICEGALLERY_GLOBAL_STYLES, false)
    }

    fun setNiceGalleryGlobalStylesEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NICEGALLERY_GLOBAL_STYLES, enabled).apply()
        notifyNiceGalleryConfigChanged(context)
    }

    fun isGoodNudgeEnabled(context: Context): Boolean {
        return isModuleEnabled(context, ModuleId.GOODNUDGE)
    }

    fun isGoodNudgeUnlockAutofillEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_GOODNUDGE_UNLOCK_AUTOFILL, true)
    }

    fun setGoodNudgeUnlockAutofillEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_GOODNUDGE_UNLOCK_AUTOFILL, enabled).apply()
        notifyGoodNudgeConfigChanged(context)
    }

    fun isGoodNudgeRestorePersonalDataEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_GOODNUDGE_RESTORE_PERSONAL_DATA, true)
    }

    fun setGoodNudgeRestorePersonalDataEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_GOODNUDGE_RESTORE_PERSONAL_DATA, enabled).apply()
        notifyGoodNudgeConfigChanged(context)
    }

    fun isGoodNudgeUnlockChatRecommendEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_GOODNUDGE_UNLOCK_CHAT_RECOMMEND, true)
    }

    fun setGoodNudgeUnlockChatRecommendEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_GOODNUDGE_UNLOCK_CHAT_RECOMMEND, enabled).apply()
        notifyGoodNudgeConfigChanged(context)
    }

    fun isGoodNudgeUnlockNotificationNudgeEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_GOODNUDGE_UNLOCK_NOTIFICATION_NUDGE, true)
    }

    fun setGoodNudgeUnlockNotificationNudgeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_GOODNUDGE_UNLOCK_NOTIFICATION_NUDGE, enabled).apply()
        notifyGoodNudgeConfigChanged(context)
    }

    fun getGoodNudgeChatApps(context: Context): Set<String> {
        val sp = prefs(context)
        if (!sp.contains(KEY_GOODNUDGE_CHAT_APPS)) {
            return setOf(DEFAULT_GOODNUDGE_CHAT_APPS)
        }
        val raw = sp.getString(KEY_GOODNUDGE_CHAT_APPS, "").orEmpty()
        return raw.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    fun setGoodNudgeChatApps(context: Context, pkgs: Set<String>) {
        val encoded = pkgs.map { it.trim() }
            .filter { it.isNotEmpty() }
            .sorted()
            .joinToString(",")
        prefs(context).edit().putString(KEY_GOODNUDGE_CHAT_APPS, encoded).apply()
        notifyGoodNudgeConfigChanged(context)
    }

    fun isGoodNudgeChatSmartReplyEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_GOODNUDGE_CHAT_SMART_REPLY, true)
    }

    fun setGoodNudgeChatSmartReplyEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_GOODNUDGE_CHAT_SMART_REPLY, enabled).apply()
        notifyGoodNudgeConfigChanged(context)
    }

    fun isGlobalStudioEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_NICEGALLERY_GLOBAL_STUDIO, false)
    }

    fun setGlobalStudioEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NICEGALLERY_GLOBAL_STUDIO, enabled).apply()
        notifyNiceGalleryConfigChanged(context)
    }

    fun isStudioMarkHidden(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_NICEGALLERY_STUDIO_HIDE_MARK, false)
    }

    fun setStudioMarkHidden(context: Context, hidden: Boolean) {
        prefs(context).edit().putBoolean(KEY_NICEGALLERY_STUDIO_HIDE_MARK, hidden).apply()
        notifyNiceGalleryConfigChanged(context)
    }

    fun isHealthInEnabled(context: Context): Boolean {
        return isModuleEnabled(context, ModuleId.HEALTHIN)
    }

    fun isHealthInSetFeaturesEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_HEALTHIN_UNLOCK_SET_FEATURES, true)
    }

    fun setHealthInSetFeaturesEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_HEALTHIN_UNLOCK_SET_FEATURES, enabled).apply()
        notifyHealthInConfigChanged(context)
    }

    fun isHealthInDataDevModeEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_HEALTHIN_DATA_DEV_MODE, false)
    }

    fun setHealthInDataDevModeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_HEALTHIN_DATA_DEV_MODE, enabled).apply()
        notifyHealthInConfigChanged(context)
    }

    fun isHealthInCloudAiEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_HEALTHIN_CLOUD_AI_ENABLED, false)
    }

    fun setHealthInCloudAiEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_HEALTHIN_CLOUD_AI_ENABLED, enabled).apply()
        notifyHealthInConfigChanged(context)
    }

    fun getHealthInCloudTimeoutSec(context: Context): Int {
        val saved = prefs(context).getInt(KEY_HEALTHIN_CLOUD_TIMEOUT_SEC, DEFAULT_HYBRID_TIMEOUT_SEC)
        return if (saved in HYBRID_TIMEOUT_OPTIONS) saved else DEFAULT_HYBRID_TIMEOUT_SEC
    }

    fun setHealthInCloudTimeoutSec(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_HEALTHIN_CLOUD_TIMEOUT_SEC, seconds).apply()
        notifyHealthInConfigChanged(context)
    }

    fun getHealthInCloudPromptTemplate(context: Context): String {
        val saved = prefs(context).getString(KEY_HEALTHIN_CLOUD_PROMPT_TEMPLATE, null)
        return if (saved.isNullOrBlank()) {
            context.getString(R.string.healthin_prompt_default_body)
        } else {
            saved
        }
    }

    fun setHealthInCloudPromptTemplate(context: Context, template: String) {
        prefs(context).edit().putString(KEY_HEALTHIN_CLOUD_PROMPT_TEMPLATE, template).apply()
        notifyHealthInConfigChanged(context)
    }

    fun formatHealthInPrompt(
        context: Context,
        template: String,
        healthContext: String
    ): String {
        val raw = template.trim().ifEmpty { context.getString(R.string.healthin_prompt_default_body) }
        val firstPlaceholder = raw.indexOf("%s")
        val merged = if (firstPlaceholder >= 0) {
            raw.substring(0, firstPlaceholder) + healthContext + raw.substring(firstPlaceholder + 2)
        } else {
            "$raw\n\n【健康数据上下文】\n$healthContext"
        }
        return if (merged.contains("<title>", ignoreCase = true)) {
            merged
        } else {
            "$merged\n\n请务必按如下格式输出：第一行用 <title>简短标题</title> 包裹，换行后输出正文分析与建议。"
        }
    }

    fun getNotiSumModelMode(context: Context): SummaryModelMode {
        return SummaryModelMode.fromCode(
            prefs(context).getString(KEY_NOTISUM_MODEL_MODE, SummaryModelMode.LOCAL.code)
        )
    }

    fun setNotiSumModelMode(context: Context, mode: SummaryModelMode) {
        prefs(context).edit().putString(KEY_NOTISUM_MODEL_MODE, mode.code).apply()
        notifyNotiSumConfigChanged(context, debounce = false)
    }

    fun getNotiSumHybridTimeoutSec(context: Context): Int {
        val saved = prefs(context).getInt(KEY_NOTISUM_HYBRID_TIMEOUT_SEC, DEFAULT_HYBRID_TIMEOUT_SEC)
        return if (saved in HYBRID_TIMEOUT_OPTIONS) saved else DEFAULT_HYBRID_TIMEOUT_SEC
    }

    fun setNotiSumHybridTimeoutSec(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_NOTISUM_HYBRID_TIMEOUT_SEC, seconds).apply()
        notifyNotiSumConfigChanged(context, debounce = false)
    }

    fun getNotiSumPromptTemplate(context: Context): String {
        val p = prefs(context)
        if (!p.contains(KEY_NOTISUM_PROMPT_TEMPLATE)) {
            val legacy = legacyPrefs(context).getString(LEGACY_KEY_PROMPT, null)
            if (!legacy.isNullOrBlank()) {
                p.edit().putString(KEY_NOTISUM_PROMPT_TEMPLATE, legacy).apply()
                return legacy
            }
        }
        val saved = p.getString(KEY_NOTISUM_PROMPT_TEMPLATE, null)
        return if (saved.isNullOrBlank()) {
            context.getString(R.string.preset_active_body)
        } else {
            saved
        }
    }

    fun setNotiSumPromptTemplate(context: Context, template: String, debounce: Boolean = true) {
        prefs(context).edit().putString(KEY_NOTISUM_PROMPT_TEMPLATE, template).apply()
        notifyNotiSumConfigChanged(context, debounce = debounce)
    }

    fun getNotiSumCloudPromptTemplate(context: Context): String {
        val saved = prefs(context).getString(KEY_NOTISUM_CLOUD_PROMPT_TEMPLATE, null)
        return if (saved.isNullOrBlank()) {
            context.getString(R.string.preset_cloud_default_body)
        } else {
            saved
        }
    }

    fun setNotiSumCloudPromptTemplate(context: Context, template: String, debounce: Boolean = true) {
        prefs(context).edit().putString(KEY_NOTISUM_CLOUD_PROMPT_TEMPLATE, template).apply()
        notifyNotiSumConfigChanged(context, debounce = debounce)
    }

    fun formatPromptForText(
        context: Context,
        template: String,
        inputText: String,
        isCloud: Boolean = false
    ): String {
        val fallbackRes = if (isCloud) R.string.preset_cloud_default_body else R.string.preset_active_body
        val raw = template.trim().ifEmpty { context.getString(fallbackRes) }
        val firstPlaceholder = raw.indexOf("%s")
        return when {
            firstPlaceholder >= 0 -> {
                raw.substring(0, firstPlaceholder) + inputText + raw.substring(firstPlaceholder + 2)
            }
            raw.contains("【输入】") || isCloud -> {
                "$raw\n\n【输入】\n$inputText\n【输出】"
            }
            else -> {
                "$raw\n$inputText"
            }
        }
    }

    fun getNotiSumTestEngine(context: Context): TestEngineMode {
        return TestEngineMode.fromCode(
            prefs(context).getString(KEY_NOTISUM_TEST_ENGINE, TestEngineMode.LOCAL.code)
        )
    }

    fun setNotiSumTestEngine(context: Context, engine: TestEngineMode) {
        prefs(context).edit().putString(KEY_NOTISUM_TEST_ENGINE, engine.code).apply()
    }

    fun getNotiSumTestAdapter(context: Context): String {
        val p = prefs(context)
        if (!p.contains(KEY_NOTISUM_TEST_ADAPTER)) {
            val legacy = legacyPrefs(context).getString(LEGACY_KEY_ADAPTER, null)
            if (!legacy.isNullOrBlank() && LOCAL_ADAPTER_OPTIONS.any { it.id == legacy }) {
                p.edit().putString(KEY_NOTISUM_TEST_ADAPTER, legacy).apply()
                return legacy
            }
        }
        val saved = p.getString(KEY_NOTISUM_TEST_ADAPTER, DEFAULT_ADAPTER_ID).orEmpty()
        return if (LOCAL_ADAPTER_OPTIONS.any { it.id == saved }) saved else DEFAULT_ADAPTER_ID
    }

    fun setNotiSumTestAdapter(context: Context, adapterId: String) {
        prefs(context).edit().putString(KEY_NOTISUM_TEST_ADAPTER, adapterId).apply()
    }

    fun isNotiSumTestExpanded(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_NOTISUM_TEST_EXPANDED, false)
    }

    fun setNotiSumTestExpanded(context: Context, expanded: Boolean) {
        prefs(context).edit().putBoolean(KEY_NOTISUM_TEST_EXPANDED, expanded).apply()
    }

    fun isNotiSumRequireScreenOff(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_NOTISUM_REQUIRE_SCREEN_OFF, false)
    }

    fun setNotiSumRequireScreenOff(context: Context, required: Boolean) {
        prefs(context).edit().putBoolean(KEY_NOTISUM_REQUIRE_SCREEN_OFF, required).apply()
        notifyNotiSumConfigChanged(context, debounce = false)
    }

    fun getNotiSumCooldownSec(context: Context): Int {
        val saved = prefs(context).getInt(KEY_NOTISUM_COOLDOWN_SEC, DEFAULT_COOLDOWN_SEC)
        return if (saved in COOLDOWN_OPTIONS) saved else DEFAULT_COOLDOWN_SEC
    }

    fun setNotiSumCooldownSec(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_NOTISUM_COOLDOWN_SEC, seconds).apply()
        notifyNotiSumConfigChanged(context, debounce = false)
    }

    fun getNotiSumSingleMinChars(context: Context): Int {
        val saved = prefs(context).getInt(KEY_NOTISUM_SINGLE_MIN_CHARS, DEFAULT_SINGLE_MIN_CHARS)
        return saved.coerceIn(MIN_CUSTOM_SINGLE_CHARS, MAX_CUSTOM_SINGLE_CHARS)
    }

    fun setNotiSumSingleMinChars(context: Context, chars: Int) {
        val clamped = chars.coerceIn(MIN_CUSTOM_SINGLE_CHARS, MAX_CUSTOM_SINGLE_CHARS)
        prefs(context).edit().putInt(KEY_NOTISUM_SINGLE_MIN_CHARS, clamped).apply()
        notifyNotiSumConfigChanged(context, debounce = false)
    }

    fun parseBlockKeywords(raw: String): List<String> {
        return raw.split('\n', '\r', ',', '，', ';', '；')
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun getNotiSumBlockKeywords(context: Context): List<String> {
        val p = prefs(context)
        if (!p.contains(KEY_NOTISUM_BLOCK_KEYWORDS)) {
            return DEFAULT_BLOCK_KEYWORDS
        }
        val raw = p.getString(KEY_NOTISUM_BLOCK_KEYWORDS, "").orEmpty()
        return raw.split('\n')
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun setNotiSumBlockKeywords(context: Context, keywords: List<String>) {
        val normalized = keywords
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()
        prefs(context).edit()
            .putString(KEY_NOTISUM_BLOCK_KEYWORDS, normalized.joinToString("\n"))
            .apply()
        notifyNotiSumConfigChanged(context, debounce = false)
    }

    fun resetNotiSumBlockKeywords(context: Context): List<String> {
        setNotiSumBlockKeywords(context, DEFAULT_BLOCK_KEYWORDS)
        return DEFAULT_BLOCK_KEYWORDS
    }

    fun getNotiSumHistoryPackages(context: Context): List<String> {
        val p = prefs(context)
        if (!p.contains(KEY_NOTISUM_HISTORY_PACKAGES)) {
            return DEFAULT_HISTORY_PACKAGES
        }
        val raw = p.getString(KEY_NOTISUM_HISTORY_PACKAGES, "").orEmpty()
        return raw.split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun setNotiSumHistoryPackages(context: Context, packages: List<String>) {
        val normalized = packages
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        prefs(context).edit()
            .putString(KEY_NOTISUM_HISTORY_PACKAGES, normalized.joinToString("\n"))
            .apply()
        notifyNotiSumConfigChanged(context, debounce = false)
    }

    fun resolveHistoryAppLabel(context: Context, packageName: String): String {
        val pm = context.packageManager
        try {
            val ai = pm.getApplicationInfo(packageName, 0)
            val label = pm.getApplicationLabel(ai).toString().trim()
            if (label.isNotEmpty()) {
                return label
            }
        } catch (_: Throwable) {
        }
        return when (packageName) {
            PKG_WECHAT -> "微信"
            PKG_DOUYIN -> "抖音"
            else -> packageName
        }
    }

    fun flushNotiSumConfigNotify(context: Context) {
        val hadPending: Boolean
        synchronized(this) {
            hadPending = pendingConfigNotify != null
            pendingConfigNotify?.let { mainHandler.removeCallbacks(it) }
            pendingConfigNotify = null
        }
        if (hadPending) {
            dispatchConfigNotify(context.applicationContext)
        }
    }

    private fun notifyNotiSumConfigChanged(context: Context, debounce: Boolean) {
        val appCtx = context.applicationContext
        if (!debounce) {
            synchronized(this) {
                pendingConfigNotify?.let { mainHandler.removeCallbacks(it) }
                pendingConfigNotify = null
            }
            dispatchConfigNotify(appCtx)
            return
        }
        synchronized(this) {
            pendingConfigNotify?.let { mainHandler.removeCallbacks(it) }
            val task = Runnable {
                synchronized(this) {
                    pendingConfigNotify = null
                }
                dispatchConfigNotify(appCtx)
            }
            pendingConfigNotify = task
            mainHandler.postDelayed(task, CONFIG_NOTIFY_DEBOUNCE_MS)
        }
    }

    private fun dispatchConfigNotify(appCtx: Context) {
        try {
            appCtx.contentResolver.notifyChange(NotiSumConfigProvider.CONFIG_URI, null)
        } catch (_: Throwable) {
        }
    }

    private fun notifyHealthInConfigChanged(context: Context) {
        try {
            context.applicationContext.contentResolver.notifyChange(
                NotiSumConfigProvider.HEALTHIN_CONFIG_URI,
                null
            )
        } catch (_: Throwable) {
        }
    }

    private fun notifyAskAiConfigChanged(context: Context) {
        try {
            context.applicationContext.contentResolver.notifyChange(
                NotiSumConfigProvider.ASKAI_CONFIG_URI,
                null
            )
        } catch (_: Throwable) {
        }
    }

    private fun notifyWeatherGoConfigChanged(context: Context) {
        try {
            context.applicationContext.contentResolver.notifyChange(
                NotiSumConfigProvider.WEATHERGO_CONFIG_URI,
                null
            )
        } catch (_: Throwable) {
        }
    }

    private fun notifyNiceGalleryConfigChanged(context: Context) {
        try {
            context.applicationContext.contentResolver.notifyChange(
                NotiSumConfigProvider.NICEGALLERY_CONFIG_URI,
                null
            )
        } catch (_: Throwable) {
        }
    }

    @Suppress("DEPRECATION")
    fun syncGoodNudgePublicPrefs(context: Context) {
        try {
            val appCtx = context.applicationContext
            val publicPrefs =
                appCtx.getSharedPreferences(GOODNUDGE_PUBLIC_PREFS, Context.MODE_WORLD_READABLE)
            publicPrefs.edit()
                .putBoolean(NotiSumConfigProvider.KEY_ENABLED, isGoodNudgeEnabled(appCtx))
                .putBoolean(
                    NotiSumConfigProvider.KEY_GOODNUDGE_UNLOCK_AUTOFILL,
                    isGoodNudgeUnlockAutofillEnabled(appCtx)
                )
                .putBoolean(
                    NotiSumConfigProvider.KEY_GOODNUDGE_RESTORE_PERSONAL_DATA,
                    isGoodNudgeRestorePersonalDataEnabled(appCtx)
                )
                .putBoolean(
                    NotiSumConfigProvider.KEY_GOODNUDGE_UNLOCK_CHAT_RECOMMEND,
                    isGoodNudgeUnlockChatRecommendEnabled(appCtx)
                )
                .putString(
                    NotiSumConfigProvider.KEY_GOODNUDGE_CHAT_APPS,
                    getGoodNudgeChatApps(appCtx).sorted().joinToString(",")
                )
                .putBoolean(
                    NotiSumConfigProvider.KEY_GOODNUDGE_CHAT_SMART_REPLY,
                    isGoodNudgeChatSmartReplyEnabled(appCtx)
                )
                .apply()
        } catch (t: Throwable) {
            Log.w(TAG_API_CIPHER, "syncGoodNudgePublicPrefs skipped: ${t.javaClass.simpleName}")
        }
    }

    private fun notifyGoodNudgeConfigChanged(context: Context) {
        syncGoodNudgePublicPrefs(context)
        try {
            context.applicationContext.contentResolver.notifyChange(
                NotiSumConfigProvider.GOODNUDGE_CONFIG_URI,
                null
            )
        } catch (_: Throwable) {
        }
    }

    fun getLocalChatAdapter(context: Context): String {
        val saved = prefs(context).getString(KEY_LOCAL_CHAT_ADAPTER, DEFAULT_ADAPTER_ID).orEmpty()
        return if (LOCAL_ADAPTER_OPTIONS.any { it.id == saved }) saved else DEFAULT_ADAPTER_ID
    }

    fun setLocalChatAdapter(context: Context, adapterId: String) {
        prefs(context).edit().putString(KEY_LOCAL_CHAT_ADAPTER, adapterId).apply()
    }

    fun getNetworkProtocol(context: Context): NetworkApiProtocol {
        return NetworkApiProtocol.fromCode(
            prefs(context).getString(KEY_NET_PROTOCOL, NetworkApiProtocol.OPENAI.code)
        )
    }

    fun setNetworkProtocol(context: Context, protocol: NetworkApiProtocol) {
        prefs(context).edit().putString(KEY_NET_PROTOCOL, protocol.code).apply()
    }

    fun getNetworkBaseUrl(context: Context, protocol: NetworkApiProtocol): String {
        val key = when (protocol) {
            NetworkApiProtocol.OPENAI -> KEY_NET_OPENAI_BASE_URL
            NetworkApiProtocol.ANTHROPIC -> KEY_NET_ANTHROPIC_BASE_URL
        }
        val saved = prefs(context).getString(key, null)?.trim()
        return if (saved.isNullOrEmpty()) protocol.defaultBaseUrl else saved
    }

    fun setNetworkBaseUrl(context: Context, protocol: NetworkApiProtocol, url: String) {
        val key = when (protocol) {
            NetworkApiProtocol.OPENAI -> KEY_NET_OPENAI_BASE_URL
            NetworkApiProtocol.ANTHROPIC -> KEY_NET_ANTHROPIC_BASE_URL
        }
        prefs(context).edit().putString(key, url.trim()).apply()
    }

    private fun networkApiKeyPrefKey(protocol: NetworkApiProtocol): String {
        return when (protocol) {
            NetworkApiProtocol.OPENAI -> KEY_NET_OPENAI_API_KEY
            NetworkApiProtocol.ANTHROPIC -> KEY_NET_ANTHROPIC_API_KEY
        }
    }

    private fun getOrCreateApiSecretKey(forceRecreate: Boolean = false): SecretKey {
        synchronized(keyStoreLock) {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (forceRecreate && keyStore.containsAlias(KEYSTORE_ALIAS_API_KEY)) {
                keyStore.deleteEntry(KEYSTORE_ALIAS_API_KEY)
            }
            val existing = (keyStore.getEntry(KEYSTORE_ALIAS_API_KEY, null) as? KeyStore.SecretKeyEntry)?.secretKey
            if (existing != null) return existing

            // 禁止开启解锁门控，确保锁屏状态下的后台 NotiSumConfigProvider 也能正常解密发起摘要请求
            val spec = KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS_API_KEY,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            generator.init(spec)
            return generator.generateKey()
        }
    }

    private fun encryptApiKey(plaintext: String): String? {
        for (forceRecreate in listOf(false, true)) {
            try {
                val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, getOrCreateApiSecretKey(forceRecreate))
                val ivB64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
                val cipherB64 = Base64.encodeToString(
                    cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8)),
                    Base64.NO_WRAP
                )
                return "$ENC_VALUE_PREFIX$ivB64:$cipherB64"
            } catch (t: Throwable) {
                Log.w(TAG_API_CIPHER, "Encrypt API key failed (recreate=$forceRecreate): ${t.javaClass.simpleName}")
            }
        }
        return null
    }

    private fun decryptApiKey(encoded: String): String? {
        return try {
            val payload = encoded.removePrefix(ENC_VALUE_PREFIX)
            val splitIdx = payload.indexOf(':')
            if (splitIdx <= 0 || splitIdx >= payload.length - 1) return null
            val iv = Base64.decode(payload.substring(0, splitIdx), Base64.NO_WRAP)
            val cipherBytes = Base64.decode(payload.substring(splitIdx + 1), Base64.NO_WRAP)
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateApiSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8).trim()
        } catch (t: Throwable) {
            Log.w(TAG_API_CIPHER, "Decrypt API key failed: ${t.javaClass.simpleName}")
            null
        }
    }

    fun getNetworkApiKey(context: Context, protocol: NetworkApiProtocol): String {
        val key = networkApiKeyPrefKey(protocol)
        val raw = prefs(context).getString(key, "").orEmpty().trim()
        if (raw.isEmpty()) return ""
        if (raw.startsWith(ENC_VALUE_PREFIX)) {
            return decryptApiKey(raw).orEmpty()
        }
        // 旧版明文密钥无感迁移为本地 KeyStore 密文
        val encrypted = encryptApiKey(raw)
        if (encrypted != null) {
            prefs(context).edit().putString(key, encrypted).apply()
        }
        return raw
    }

    fun setNetworkApiKey(context: Context, protocol: NetworkApiProtocol, apiKey: String): Boolean {
        val key = networkApiKeyPrefKey(protocol)
        val clean = apiKey.trim()
        if (clean.isEmpty()) {
            prefs(context).edit().putString(key, "").apply()
            return true
        }
        val encrypted = encryptApiKey(clean)
        if (encrypted == null) {
            Log.e(TAG_API_CIPHER, "Skip saving API key because KeyStore encryption failed")
            return false
        }
        prefs(context).edit().putString(key, encrypted).apply()
        return true
    }

    fun getNetworkModelName(context: Context, protocol: NetworkApiProtocol): String {
        val key = when (protocol) {
            NetworkApiProtocol.OPENAI -> KEY_NET_OPENAI_MODEL
            NetworkApiProtocol.ANTHROPIC -> KEY_NET_ANTHROPIC_MODEL
        }
        val saved = prefs(context).getString(key, null)?.trim()
        return if (saved.isNullOrEmpty()) protocol.defaultModel else saved
    }

    fun setNetworkModelName(context: Context, protocol: NetworkApiProtocol, model: String) {
        val key = when (protocol) {
            NetworkApiProtocol.OPENAI -> KEY_NET_OPENAI_MODEL
            NetworkApiProtocol.ANTHROPIC -> KEY_NET_ANTHROPIC_MODEL
        }
        prefs(context).edit().putString(key, model.trim()).apply()
    }

    fun isNetworkDisableThinking(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_NET_DISABLE_THINKING, true)
    }

    fun setNetworkDisableThinking(context: Context, disable: Boolean) {
        prefs(context).edit().putBoolean(KEY_NET_DISABLE_THINKING, disable).apply()
    }

    fun maskApiKey(rawKey: String): String {
        val k = rawKey.trim()
        if (k.isEmpty()) return "未配置"
        if (k.length <= 8) return "•".repeat(k.length) + "（已配置）"
        return "${k.take(4)}••••${k.takeLast(4)}"
    }

    fun getAppThemeMode(context: Context): AppThemeMode {
        return AppThemeMode.fromCode(
            prefs(context).getString(KEY_UI_THEME_MODE, AppThemeMode.SYSTEM.code)
        )
    }

    fun setAppThemeMode(context: Context, mode: AppThemeMode) {
        prefs(context).edit().putString(KEY_UI_THEME_MODE, mode.code).apply()
    }

    fun applyThemeMode(context: Context) {
        AppCompatDelegate.setDefaultNightMode(getAppThemeMode(context).nightMode)
    }

    fun getHomeLayoutMode(context: Context): HomeLayoutMode {
        return HomeLayoutMode.fromCode(
            prefs(context).getString(KEY_UI_HOME_LAYOUT, HomeLayoutMode.STANDARD.code)
        )
    }

    fun setHomeLayoutMode(context: Context, mode: HomeLayoutMode) {
        prefs(context).edit().putString(KEY_UI_HOME_LAYOUT, mode.code).apply()
    }

    fun isShowIncompleteModules(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_UI_SHOW_INCOMPLETE, false)
    }

    fun setShowIncompleteModules(context: Context, show: Boolean) {
        prefs(context).edit().putBoolean(KEY_UI_SHOW_INCOMPLETE, show).apply()
    }

    fun getAppIconStyle(context: Context): AppIconStyle {
        return AppIconStyle.fromCode(
            prefs(context).getString(KEY_ICON_STYLE, AppIconStyle.ONEUI5.code)
        )
    }

    fun setAppIconStyle(context: Context, style: AppIconStyle) {
        prefs(context).edit().putString(KEY_ICON_STYLE, style.code).apply()
    }

    fun isHideLauncherIcon(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_ICON_HIDE_LAUNCHER, false)
    }

    fun setHideLauncherIcon(context: Context, hide: Boolean) {
        prefs(context).edit().putBoolean(KEY_ICON_HIDE_LAUNCHER, hide).apply()
    }
}

object LauncherIconManager {

    fun applyLauncherState(context: Context, style: AppIconStyle, hideIcon: Boolean): Boolean {
        return try {
            val pm = context.applicationContext.packageManager
            val pkg = context.packageName

            if (!hideIcon) {
                pm.setComponentEnabledSetting(
                    ComponentName(pkg, style.aliasClassName),
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP
                )
            }

            AppIconStyle.entries.forEach { entry ->
                if (hideIcon || entry != style) {
                    pm.setComponentEnabledSetting(
                        ComponentName(pkg, entry.aliasClassName),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun isAliasEnabled(pm: PackageManager, pkg: String, style: AppIconStyle): Boolean {
        val state = pm.getComponentEnabledSetting(ComponentName(pkg, style.aliasClassName))
        return when (state) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> false
            else -> style == AppIconStyle.ONEUI5
        }
    }

    /**
     * 以 PackageManager 实际生效的 activity-alias 状态为准反向校对偏好设置，
     * 防止外部重置或异常中断后界面勾选与桌面真实入口脱节。
     */
    fun reconcileWithSystem(context: Context) {
        try {
            val pm = context.applicationContext.packageManager
            val pkg = context.packageName
            val enabledStyle = AppIconStyle.entries.firstOrNull { isAliasEnabled(pm, pkg, it) }
            if (enabledStyle != null) {
                if (UnlockAiPrefs.isHideLauncherIcon(context)) {
                    UnlockAiPrefs.setHideLauncherIcon(context, false)
                }
                if (UnlockAiPrefs.getAppIconStyle(context) != enabledStyle) {
                    UnlockAiPrefs.setAppIconStyle(context, enabledStyle)
                }
            } else if (!UnlockAiPrefs.isHideLauncherIcon(context)) {
                UnlockAiPrefs.setHideLauncherIcon(context, true)
            }
        } catch (_: Throwable) {
        }
    }
}
