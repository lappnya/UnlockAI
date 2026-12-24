package com.lapp.unlockai.ui

import android.os.Bundle
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.lapp.unlockai.R

class HealthInAboutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_healthin_about)
        setupBackToolbar()

        val container = findViewById<LinearLayout>(R.id.healthin_about_container)
        val verName = resolveAppVersionName()

        val sections = listOf(
            AboutSection(
                sectionTitle = "当前版本能做什么？",
                items = listOf(
                    "解锁国际版三星健康 Set Features 调试菜单" to
                        "无需手动在下载目录建文件夹，也不用输入每日开发者密码，在「关于三星健康」连续点击版本号区域即可直接进入隐藏调试列表。",
                    "开启 DataPlatform 开发者模式" to
                        "免密开启并保活三星健康 DataPlatform 开发者模式，方便第三方健康助手等应用读取与同步运动数据（如同步到微信运动）。",
                    "云端健康助手（Insight AI）配置与试跑" to
                        "提供「接入云端健康助手」独立开关、无输出超时、健康助手提示词模板与模拟健康数据试跑；接口地址与 API Key 直接复用全局「设置 → 模型设置」，无需重复配置。"
                )
            ),
            AboutSection(
                sectionTitle = "怎么使用？",
                items = listOf(
                    "操作步骤" to
                        "1. 确保在模块管理器作用域中勾选「三星健康」并强行停止三星健康一次；\n" +
                        "2. 在 UnlockAI 主页开启 HealthIn 总开关，在「设置 → 模型设置」填写并测试你的 HTTPS 大模型接口；\n" +
                        "3. 在 HealthIn 设置页按需开启「解锁 Set Features 菜单」、「开启 DataPlatform 开发者模式」或「接入云端健康助手」，并可在提示词设置中先用模拟健康数据试跑验证生成效果。"
                )
            ),
            AboutSection(
                sectionTitle = "安全、隐私与原厂恢复说明",
                items = listOf(
                    "密钥隔离与不改系统分区" to
                        "HealthIn 全部能力仅在应用运行内存中生效，不会改动系统只读分区或三星健康安装包；API Key 仅保存在 UnlockAI 本地加密存储中，跨进程只返回生成结果。",
                    "后台稳定性与原厂恢复" to
                        "若开启了云端健康助手，建议将 UnlockAI 电池策略设为「不受限制」以防后台超时断网；关闭 HealthIn 总开关或子开关后，三星健康将恢复原厂逻辑。"
                )
            )
        )

        renderOneUiAboutSections(
            container = container,
            sections = sections,
            footerText = "UnlockAI · HealthIn ($verName)"
        )
    }
}
