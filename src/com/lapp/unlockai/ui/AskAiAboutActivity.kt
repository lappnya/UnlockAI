package com.lapp.unlockai.ui

import android.os.Bundle
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.lapp.unlockai.R

class AskAiAboutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_askai_about)
        setupBackToolbar()

        val container = findViewById<LinearLayout>(R.id.askai_about_container)
        val verName = resolveAppVersionName()

        val sections = listOf(
            AboutSection(
                sectionTitle = "当前版本能做什么？",
                items = listOf(
                    "恢复国行三星浏览器 Ask AI 功能" to
                        "在运行内存中放行三星远程配置下发的 AI 版本禁用阈值（如 99999999），让新版三星浏览器的 Ask AI 设置项与网页提问面板完整显示。",
                    "地区排除名单兜底保护" to
                        "可选跳过内置的大陆地区排除判断；即使浏览器更新或重置了隐藏调试设置，Ask AI 入口也不会被意外收起。"
                )
            ),
            AboutSection(
                sectionTitle = "怎么使用？",
                items = listOf(
                    "操作步骤" to
                        "1. 确保在模块管理器作用域中勾选「三星浏览器」（com.sec.android.app.sbrowser），并强行停止重启一次浏览器；\n" +
                        "2. 在 UnlockAI 主页打开 BrowseAhead 总开关，再点击本页中的「打开三星浏览器」；\n" +
                        "3. 在三星浏览器中登录三星账号，进入「设置 → 浏览助手」开启总开关与 Ask AI，即可在主页或网页中使用。"
                )
            ),
            AboutSection(
                sectionTitle = "安全与原厂恢复说明",
                items = listOf(
                    "不改系统分区与原厂恢复" to
                        "BrowseAhead 全部能力仅在三星浏览器主进程运行内存中生效，不会修改系统分区或浏览器安装包；关闭 UnlockAI 的 BrowseAhead 总开关或取消勾选作用域后重启浏览器，即可完全恢复原厂状态。"
                )
            )
        )

        renderOneUiAboutSections(
            container = container,
            sections = sections,
            footerText = "UnlockAI · BrowseAhead ($verName)"
        )
    }
}
