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
                    "解锁聊天推荐（当前支持 QQ）" to
                        "仅在三星智能建议进程内接管系统抓屏，将 QQ 聊天窗口纳入 Now Nudge 与快捷回复链路，全程零注入 QQ；可在二级菜单中按应用开关，或单独关闭「生成聊天回复」以直接跳过端侧回复小模型（不额外占用 NPU 与电量），仅保留创建日程等 Now Nudge 行动建议。",
                    "解锁通知栏 Nudge（微信与 QQ）" to
                        "在系统框架运行态将微信与 QQ 补充进通知栏 Nudge 白名单，并在系统总开关开启且未手动关闭时绕过云控拦阻；收到新消息时，下拉通知栏即可看到创建日程、查看位置、发邮件/短信等快捷行动按钮，全程零注入微信与 QQ。",
                    "修复国行个人记忆回忆语言判断" to
                        "修复国行三星智能建议在检索个人数据引擎（如日程、预约、课程）时写死国际版语言模型包名导致的误判，对中英文正常放行，恢复“回忆回复”查询能力。",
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
                        "3. 使用表单填充前，需先在「Now Nudge → 回忆设置 → 个人数据」中录入至少一条手机号等信息；\n" +
                        "4. 聊天窗口推荐暂不支持微信：微信普通文字气泡使用自绘控件，未向安卓系统抓屏上报正文，在零注入第三方社交应用的前提下无法稳定读取；通知栏 Nudge 则同时支持微信与 QQ。",
                    "操作步骤" to
                        "1. 确保在模块管理器作用域中勾选「三星智能建议」（com.samsung.android.smartsuggestions），如需使用通知栏 Nudge 另需勾选「系统框架」（android）并重启一次手机；\n" +
                        "2. 在 UnlockAI 主页开启 GoodNudge 总开关，按需调整本模块中的各项开关（修改聊天推荐应用名单后请划掉重开对应应用与三星智能建议）；\n" +
                        "3. 打开拼多多等非屏蔽应用测试手机号输入框，或在 QQ 聊天窗/微信与 QQ 通知栏内测试日程、提醒、地点、邮件、短信与回忆建议。"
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
