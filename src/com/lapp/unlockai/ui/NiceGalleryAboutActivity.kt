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
                        "默认使用亚洲服务器，也可在 UnlockAI 的“设置 → AI 服务商地点”切换至美洲或欧洲，WriteUp 和 BrowseAhead 共用这个选择。模块会自动清理过时的服务器缓存并重新拉取节点，无需手动删除配置文件。",
                    "为什么要锁定服务器" to
                        "三星会按手机当前所在的移动网络分配服务器，结果可能与所选的不同。例如在国内选择美洲，仍会被分到亚洲。所以模块除了改写国家码，还会强制连接所选服务器（亚洲 apne2，美洲 use2，欧洲 euw1）。",
                    "手绘创作与重新生成" to
                        "跟随「外版 AI 修图」开关，在「创建」页显示手绘按钮，并允许对生成结果多次重新生成。",
                    "外版 AI 风格" to
                        "人像风格菜单换成外版，人像、照片和宠物风格改连所选服务器。可以和「外版 AI 修图」分别开关，共用同一个服务器。需要额外勾选 Samsung Visual Cloud Core 作用域。没有勾选时不会启用，设置页会提示。",
                    "保留国行独有风格" to
                        "“设置 → 保留国行独有功能”默认开启。打开外版风格后，外版没有的国行风格仍会列出，使用时连接国行服务器：人像有韩式插画、玩偶质感、清新重彩、商务照、海滨休闲、国风水墨和赛博朋克，创意工作室有羊毛毡、像素风、手办、刺绣和写实。两版都有的风格只列外版。关闭后只列外版风格。",
                    "去除 AI 编辑可见水印" to
                        "开启后，仅在保存 AI 编辑照片时跳过左下角星光图标与文字可见水印的绘制；隐形水印、C2PA 内容凭证与普通相机/相框水印均完整保留。",
                    "外版创意工作室" to
                        "创意工作室换成外版的图片风格、贴纸风格和主页示例，改连所选服务器，并可以生成贴纸包。国行风格的旧图片和旧贴纸可以继续修改。关闭“保留国行独有功能”时，羊毛毡、像素风、手办、刺绣和写实的旧图片需要点「编辑提示」换一个风格。关闭「外版创意工作室」后恢复国行风格，已有项目不受影响。",
                    "去除创意工作室可见水印" to
                        "预览和保存的图片不再显示左下角的「AI 生成」。图片里的 AI 生成标识和 C2PA 内容凭证均保留。可以单独开启，不需要打开「外版创意工作室」。贴纸包里的贴纸在外版中本来就没有可见水印。"
                )
            ),
            AboutSection(
                sectionTitle = "怎么使用？",
                items = listOf(
                    "操作步骤" to
                        "1. 在模块管理器作用域中勾选「图片编辑器」（com.sec.android.mimage.photoretouching），使用外版 AI 风格时再勾选「Samsung Visual Cloud Core」（com.samsung.android.visual.cloudcore）。创意工作室的两个开关需要勾选「创意工作室」（com.samsung.android.app.sketchbook）和「Samsung Visual Cloud Core」；\n" +
                        "2. 在 UnlockAI 主页打开 NiceGallery 总开关。需要换服务器时，到“设置 → AI 服务商地点”选择。外版 AI 修图默认开启，外版 AI 风格按需开启；\n" +
                        "3. 切换开关或服务器后，重新打开图片编辑器即可生效。如果没有生效，在设置页点击「管理应用信息」，强制停止图片编辑器和 Samsung Visual Cloud Core。创意工作室的开关在强制停止创意工作室后生效。"
                )
            ),
            AboutSection(
                sectionTitle = "安全与原厂恢复说明",
                items = listOf(
                    "网络与生效范围" to
                        "切换后云端 AI 修图流量将直连海外三星服务器，请确保当前网络可稳定访问。本模块不改变端侧本地修图能力。外版 AI 修图只影响图片编辑器。外版 AI 风格只对来自图片编辑器的请求生效，外版创意工作室只对来自创意工作室的请求生效，使用同一服务的其他功能保持国行。",
                    "不改系统分区与一键恢复原厂" to
                        "NiceGallery 只在图片编辑器、创意工作室和 Samsung Visual Cloud Core 的进程内生效，不会修改系统分区或系统全局地区属性。关闭总开关后重新打开图片编辑器，模块会自动清理海外缓存并恢复国行原厂服务器。外版 AI 风格同样在重新打开后恢复国行。"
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
