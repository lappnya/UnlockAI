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
                    "切换浏览器地区为美国" to
                        "让国行三星浏览器按美国版运行，启用 AI 搜索（Ask AI）、自定义搜索引擎和广告拦截。浏览器会把地区当作美国，主页、可选的搜索引擎和隐私条款也会随之变化。",
                    "放行 AI 搜索" to
                        "放行三星远程配置下发的 AI 版本禁用阈值（如 99999999），让 AI 搜索的设置项和网页提问面板完整显示。",
                    "外版 AI 网页摘要" to
                        "单独的开关，默认关闭。开启后，“提取摘要”改用三星的外版服务器，网页内容会发送到境外。需要额外勾选 SamsungIntelliVoiceServices 作用域。请求失败时会直接提示错误，不会改用国行服务器。"
                )
            ),
            AboutSection(
                sectionTitle = "怎么使用？",
                items = listOf(
                    "操作步骤" to
                        "1. 确保在模块管理器作用域中勾选「三星浏览器」（com.sec.android.app.sbrowser），并强行停止重启一次浏览器；\n" +
                        "2. 在 UnlockAI 主页打开 BrowseAhead 总开关，再点击本页中的「打开三星浏览器」；\n" +
                        "3. 在三星浏览器中登录三星账号，进入「设置 → 浏览助手」开启总开关与 AI 搜索，即可在主页或网页中使用；\n" +
                        "4. 切换“切换浏览器地区为美国”后，需要强制停止三星浏览器再打开。"
                )
            ),
            AboutSection(
                sectionTitle = "安全与原厂恢复说明",
                items = listOf(
                    "不改系统分区与原厂恢复" to
                        "BrowseAhead 全部能力仅在三星浏览器主进程运行内存中生效，不会修改系统分区或浏览器安装包；关闭 UnlockAI 的 BrowseAhead 总开关或取消勾选作用域后重启浏览器，即可恢复国行版。期间改过的主页、搜索引擎等设置由浏览器自己保存，不会自动还原。"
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
