package com.lapp.unlockai.ui

import android.os.Bundle
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.lapp.unlockai.R

class NiceGalleryAboutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_nicegallery_about)
        setupBackToolbar()

        val container = findViewById<LinearLayout>(R.id.nicegallery_about_container)
        val verName = resolveAppVersionName()

        val sections = listOf(
            AboutSection(
                sectionTitle = "当前版本能做什么？",
                items = listOf(
                    "切换到外版 AI 修图服务商" to
                        "在图片编辑器进程运行内存中改写上报的国家码，并防止国行配置插件覆盖为国内地址，使云端 AI 修图（如生成式编辑、AI 消除）改连海外全球节点。",
                    "选择服务器与自动清缓存" to
                        "默认使用亚洲服务器，也可切换至美洲或欧洲。模块会自动清理过时的服务器缓存并重新拉取节点，无需手动删除配置文件。",
                    "为什么要锁定服务器" to
                        "三星会按手机当前所在的移动网络分配服务器，结果可能与所选的不同。例如在国内选择美洲，仍会被分到亚洲。所以模块除了改写国家码，还会强制连接所选服务器（亚洲 apne2，美洲 use2，欧洲 euw1）。",
                    "手绘创作与重新生成" to
                        "跟随「外版 AI 修图」开关，在「创建」页显示手绘按钮，并允许对生成结果多次重新生成。",
                    "外版 AI 风格" to
                        "人像风格菜单换成外版，人像、照片和宠物风格改连所选服务器。三星创意工作室也共用此开关和服务器：开启后切换为纯外版画风、贴纸和多模态生图能力（保留国行三星账号政策与隐私协议弹窗），需要在模块管理器额外勾选 Samsung Visual Cloud Core 与创意工作室作用域。没有勾选时不会启用。「从参考图提取自定义风格」不经过视觉云，不受换源控制。",
                    "去除 AI 编辑可见水印" to
                        "开启后，在图片编辑器和创意工作室保存 AI 生成或编辑的照片时跳过左下角星光图标与文字可见水印的绘制（创意工作室同时隐藏预览角标）；隐形水印、C2PA 内容凭证与普通相机/相框水印均完整保留。"
                )
            ),
            AboutSection(
                sectionTitle = "怎么使用？",
                items = listOf(
                    "操作步骤" to
                        "1. 在模块管理器作用域中勾选「图片编辑器」（com.sec.android.mimage.photoretouching）；使用外版 AI 风格或创意工作室时，再勾选「Samsung Visual Cloud Core」（com.samsung.android.visual.cloudcore）和「创意工作室」（com.samsung.android.app.sketchbook）；\n" +
                        "2. 在 UnlockAI 主页打开 NiceGallery 总开关，并在本模块设置中选择服务器。外版 AI 修图默认开启，外版 AI 风格按需开启；\n" +
                        "3. 切换开关或服务器后，重新打开图片编辑器或创意工作室即可生效。如果没有生效，在设置页点击「管理应用信息」，强制停止对应应用和 Samsung Visual Cloud Core。"
                )
            ),
            AboutSection(
                sectionTitle = "安全与原厂恢复说明",
                items = listOf(
                    "网络与生效范围" to
                        "切换后云端 AI 修图与生图流量将直连海外三星服务器，请确保当前网络可稳定访问。本模块不改变端侧本地修图能力。外版 AI 修图只影响图片编辑器。外版 AI 风格会改变 Samsung Visual Cloud Core 连接的服务器，图片编辑器风格与创意工作室共用此开关，使用同一服务的其他三星功能也可能一起切换。",
                    "不改系统分区与一键恢复原厂" to
                        "NiceGallery 只在图片编辑器、创意工作室和 Samsung Visual Cloud Core 的进程内生效，不会修改系统分区或系统全局地区属性。关闭开关后重新打开对应应用，模块会自动清理海外缓存并恢复国行原厂服务器和画风。"
                )
            )
        )

        renderOneUiAboutSections(
            container = container,
            sections = sections,
            footerText = "UnlockAI · NiceGallery ($verName)"
        )
    }
}
