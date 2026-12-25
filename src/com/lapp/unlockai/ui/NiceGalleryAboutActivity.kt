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
                    "切换海外云端 AI 修图服务商" to
                        "在图片编辑器进程运行内存中改写上报的国家码，并防止国行配置插件覆盖为国内地址，使云端 AI 修图（如生成式编辑、AI 消除）改连海外全球节点。",
                    "支持多国家/地区与自动清缓存" to
                        "默认使用美国（US），也可切换至英国、韩国、日本、新加坡或中国香港。模块会自动清理过时的服务器缓存并重新拉取节点，无需手动删除配置文件。",
                    "实际节点说明" to
                        "为防止三星配置服务器根据 SIM 卡运营商（MCC）、驻网国家码或当前 IP 将请求拉回亚洲节点，模块会同步改写这些地区请求头，并强制将目标视觉服务器指向所选区域节点（美国 → 美洲 use2，英国 → 欧洲 euw1，韩/日/新/港 → 亚洲 apne2）。",
                    "去除 AI 编辑可见水印（可选）" to
                        "开启后，仅在保存 AI 编辑照片时跳过左下角星光图标与文字可见水印的绘制；隐形水印、C2PA 内容凭证与普通相机/相框水印均完整保留。"
                )
            ),
            AboutSection(
                sectionTitle = "怎么使用？",
                items = listOf(
                    "操作步骤" to
                        "1. 在模块管理器作用域中勾选「图片编辑器」（com.sec.android.mimage.photoretouching）；\n" +
                        "2. 在 UnlockAI 主页打开 NiceGallery 总开关，并按需在本模块设置中选择目标国家/地区；\n" +
                        "3. 切换开关或地区后，从相册重新进入图片编辑器（如未立即生效，可在设置页点击「管理图片编辑器应用信息」强行停止一次）即可。"
                )
            ),
            AboutSection(
                sectionTitle = "安全与原厂恢复说明",
                items = listOf(
                    "网络与生效范围" to
                        "切换后云端 AI 修图流量将直连海外三星服务器，请确保当前网络可稳定访问。本模块仅影响图片编辑器内的云端 AI 修图服务商，不改变端侧本地修图能力，也不影响系统或其他应用。",
                    "不改系统分区与一键恢复原厂" to
                        "NiceGallery 全部能力仅在图片编辑器运行内存中生效，不会修改系统分区或系统全局地区属性。关闭总开关后重新打开图片编辑器，模块会自动清理海外缓存并恢复国行原厂服务器。"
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
