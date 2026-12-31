package com.lapp.unlockai.ui

import android.os.Bundle
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.lapp.unlockai.R

class GoodNudgeAboutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_goodnudge_about)
        setupBackToolbar()

        val container = findViewById<LinearLayout>(R.id.goodnudge_about_container)
        val verName = resolveAppVersionName()

        val sections = listOf(
            AboutSection(
                sectionTitle = "当前版本能做什么？",
                items = listOf(
                    "解锁表单自动填充建议" to
                        "放行国行三星智能建议中针对表单自动填充的地区限制，在未屏蔽的第三方应用输入框中调用三星键盘弹出 Now Nudge 填充建议；同时保留官方默认屏蔽名单，不改动国行独有卡片与端侧模型逻辑。",
                    "恢复「个人数据」设置入口" to
                        "在系统 Now Nudge 回忆设置中重新显示被国行隐藏的个人数据入口，方便你通过指纹或人脸验证后自行维护手机号、姓名与邮箱等数据。"
                )
            ),
            AboutSection(
                sectionTitle = "怎么使用？（必看前提）",
                items = listOf(
                    "使用前提" to
                        "1. 系统「密码、通行密钥和自动填充」中的自动填充服务不能选「无」（可选三星通行证或 Google），否则系统不会生成界面快照，Now Nudge 将无法识别输入框；\n" +
                        "2. 当前输入法需为三星键盘，且系统设置中的 Now Nudge 开关处于开启状态；\n" +
                        "3. 需先在「Now Nudge → 回忆设置 → 个人数据」中录入至少一条手机号等信息。",
                    "操作步骤" to
                        "1. 确保在模块管理器作用域中勾选「三星智能建议」（com.samsung.android.smartsuggestions），并重启或强行停止一次该应用；\n" +
                        "2. 在 UnlockAI 主页开启 GoodNudge 总开关，按需调整本模块中的两个子开关；\n" +
                        "3. 打开非屏蔽的第三方应用（如拼多多等，官方默认屏蔽三星浏览器、Chrome 与系统设置）测试手机号输入框即可。"
                )
            ),
            AboutSection(
                sectionTitle = "安全与原厂恢复说明",
                items = listOf(
                    "不改系统分区与原厂恢复" to
                        "GoodNudge 全部能力仅在三星智能建议主进程运行内存中生效，不会修改系统分区或安装包，也不会向微信、QQ 等第三方聊天应用注入任何代码；关闭总开关或取消勾选作用域后重启三星智能建议，即可恢复原厂状态。"
                )
            )
        )

        renderOneUiAboutSections(
            container = container,
            sections = sections,
            footerText = "UnlockAI · GoodNudge ($verName)"
        )
    }
}
