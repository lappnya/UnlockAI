package com.lapp.unlockai.ui

import com.lapp.unlockai.R

enum class ModuleId {
    NOTISUM,
    HEALTHIN,
    ASKAI,
    WEATHERGO,
    NICEGALLERY,
    GOODNUDGE
}

data class UnlockModule(
    val id: ModuleId,
    val title: String,
    val subtitle: String,
    val shortSummary: String,
    val badgeText: String,
    val isCompleted: Boolean,
    val iconRes: Int
)

object ModuleRegistry {

    private val registeredModules = listOf(
        UnlockModule(
            id = ModuleId.NOTISUM,
            title = "NotiSum",
            subtitle = "智能通知摘要与规则管理",
            shortSummary = "通知摘要增强",
            badgeText = "已就绪",
            isCompleted = true,
            iconRes = R.drawable.ic_circle_notisum
        ),
        UnlockModule(
            id = ModuleId.HEALTHIN,
            title = "HealthIn",
            subtitle = "三星健康国际版功能解锁与 AI 扩展",
            shortSummary = "健康功能解锁",
            badgeText = "已就绪",
            isCompleted = true,
            iconRes = R.drawable.ic_circle_healthin
        ),
        UnlockModule(
            id = ModuleId.ASKAI,
            title = "AskAI",
            subtitle = "三星浏览器 Ask AI",
            shortSummary = "浏览器 Ask AI",
            badgeText = "已就绪",
            isCompleted = true,
            iconRes = R.drawable.ic_circle_askai
        ),
        UnlockModule(
            id = ModuleId.WEATHERGO,
            title = "WeatherGo",
            subtitle = "三星天气换源与天气壁纸",
            shortSummary = "天气换源与壁纸",
            badgeText = "已就绪",
            isCompleted = true,
            iconRes = R.drawable.ic_circle_weathergo
        ),
        UnlockModule(
            id = ModuleId.NICEGALLERY,
            title = "NiceGallery",
            subtitle = "图片编辑器外版 AI 修图与风格",
            shortSummary = "外版 AI 修图",
            badgeText = "已就绪",
            isCompleted = true,
            iconRes = R.drawable.ic_circle_nicegallery
        ),
        UnlockModule(
            id = ModuleId.GOODNUDGE,
            title = "GoodNudge",
            subtitle = "Now Nudge 本地化增强",
            shortSummary = "Now Nudge 本地化增强",
            badgeText = "已就绪",
            isCompleted = true,
            iconRes = R.drawable.ic_circle_goodnudge
        )
    )

    fun allModules(): List<UnlockModule> = registeredModules

    fun visibleModules(showIncomplete: Boolean = false): List<UnlockModule> {
        return registeredModules.filter { it.isCompleted || showIncomplete }
    }
}
