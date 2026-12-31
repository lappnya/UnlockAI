package com.lapp.unlockai.ui

import android.os.Bundle
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.lapp.unlockai.R

class WriteUpAboutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_writeup_about)
        setupBackToolbar()

        val sections = listOf(
            AboutSection(
                sectionTitle = "当前版本能做什么？",
                items = listOf(
                    "换成外版文字 AI" to
                        "三星笔记和三星键盘的联网文字 AI 改用三星的外版服务器，两个应用可以分别开关。浏览器的网页摘要在 BrowseAhead 中设置。",
                    "选择服务器" to
                        "默认使用亚洲服务器。可以在 UnlockAI 的“设置 → AI 服务商地点”换成美洲或欧洲，NiceGallery 和 BrowseAhead 共用这个选择。",
                    "查看连接记录" to
                        "设置页显示最近一次连接的应用、服务器和时间。长按可以查看各应用的详细记录，不包含文字内容。"
                )
            ),
            AboutSection(
                sectionTitle = "怎么使用？",
                items = listOf(
                    "操作步骤" to
                        "1. 在模块管理器作用域中勾选 SamsungIntelliVoiceServices（com.samsung.android.intellivoiceservice），并强制停止它；\n" +
                        "2. 在 UnlockAI 主页打开 WriteUp 总开关；\n" +
                        "3. 照常使用笔记和键盘里的 AI 功能。更改设置后，从下一次请求开始生效。"
                )
            ),
            AboutSection(
                sectionTitle = "使用前请了解",
                items = listOf(
                    "文字会离开国内" to
                        "开启后，选中或输入的文字会发送到三星的境外服务器，请确保当前网络可以访问。键盘的写作助手在任何应用里都一样，包括聊天应用。",
                    "失败时不会换回国行" to
                        "外版服务器连不上或拒绝请求时，应用会直接提示错误，不会改用国行服务器。需要国行服务时，请关闭对应的开关。",
                    "国行独有的功能" to
                        "键盘帮写的“聊天”和“评价”只有国行提供，默认继续使用国行服务。在“设置 → 保留国行独有功能”关闭后，改由外版按“标准”生成。",
                    "不受影响的部分" to
                        "通话摘要、录音摘要和其他应用的文字 AI 不受影响，在手机上完成的翻译也不变。系统的“阻止在线处理数据”仍然有效。",
                    "恢复原厂" to
                        "关闭总开关后，下一次请求就会回到国行服务器。模块不会修改系统分区，也不会改动三星保存的服务器地址。"
                )
            )
        )

        renderOneUiAboutSections(
            container = findViewById<LinearLayout>(R.id.writeup_about_container),
            sections = sections,
            footerText = "UnlockAI · WriteUp (${resolveAppVersionName()})"
        )
    }
}
