package com.lapp.unlockai.ui

import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.lapp.unlockai.R

internal data class AboutSection(
    val sectionTitle: String,
    val items: List<Pair<String, String>>
)

internal fun AppCompatActivity.renderOneUiAboutSections(
    container: LinearLayout,
    sections: List<AboutSection>,
    footerText: String
) {
    val d = resources.displayMetrics.density
    fun dp(v: Int): Int = (v * d).toInt()

    val primaryColor = ContextCompat.getColor(this, R.color.notisum_primary_text)
    val subColor = ContextCompat.getColor(this, R.color.notisum_sub_text)
    val dividerColor = ContextCompat.getColor(this, R.color.notisum_divider)

    sections.forEachIndexed { secIndex, section ->
        container.addView(TextView(this).apply {
            text = section.sectionTitle
            textSize = 13f
            typeface = Typeface.create("sec", Typeface.BOLD)
            setTextColor(subColor)
            setPadding(dp(16), if (secIndex == 0) dp(8) else dp(18), dp(16), dp(8))
        })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_oneui_focus_block)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        section.items.forEachIndexed { itemIdx, (itemTitle, itemBody) ->
            if (itemIdx > 0) {
                card.addView(View(this).apply {
                    setBackgroundColor(dividerColor)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(1)
                    ).apply {
                        marginStart = dp(20)
                        marginEnd = dp(20)
                    }
                })
            }

            val itemLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(15), dp(20), dp(15))
            }
            itemLayout.addView(TextView(this).apply {
                text = itemTitle
                textSize = 15.5f
                typeface = Typeface.create("sec", Typeface.BOLD)
                setTextColor(primaryColor)
            })
            itemLayout.addView(TextView(this).apply {
                text = itemBody
                textSize = 13.5f
                setLineSpacing(0f, 1.32f)
                setTextColor(subColor)
                setPadding(0, dp(5), 0, 0)
            })
            card.addView(itemLayout)
        }

        container.addView(card)
    }

    container.addView(TextView(this).apply {
        text = footerText
        textSize = 12.5f
        setTextColor(subColor)
        setPadding(dp(16), dp(18), dp(16), 0)
    })
}

class NotiSumAboutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_notisum_about)
        setupBackToolbar()

        val container = findViewById<LinearLayout>(R.id.notisum_about_container)
        val verName = resolveAppVersionName()

        val sections = listOf(
            AboutSection(
                sectionTitle = "它能帮我做什么？",
                items = listOf(
                    "把长消息浓缩成一眼看懂的一句话" to
                        "当你收到很长的微信/QQ通知，或者同一个群里连发好几条消息时，NotiSum 会在你还没点开软件前，自动帮你总结出“谁在说什么事、有什么时间地点要求”。",
                    "不破坏原消息内容" to
                        "摘要只显示在通知收起时的那一行，旁边会带一个动态小星星图标；只要你展开通知卡片或点进去，看到的依然是 100% 完整的原消息，绝不漏掉原文。",
                    "联动系统设置与分应用开关" to
                        "在模块管理器中勾选「系统设置」（com.android.settings）后，可恢复 Galaxy AI 与通知页中的「通知协助 / 通知摘要」入口及快捷跳转，并解锁各应用的「摘要通知」开关；NotiSum 会自动遵循系统总开关与分应用开关状态。"
                )
            ),
            AboutSection(
                sectionTitle = "为什么有的通知没有自动摘要？",
                items = listOf(
                    "消息本身太短或不需要总结" to
                        "单条不到一定字数的短消息（例如“好的”“在吗”）本身一眼就能看清，不会浪费电去跑模型。",
                    "主动避开验证码和持续状态通知" to
                        "遇到银行卡消费验证码、快递取件码，或者正在听歌、导航、下载进度这类会一直变动的通知时，NotiSum 会故意放过它们，防止摘要改变或漏看重要数字。",
                    "触发条件还没到时间" to
                        "如果开启了「必须息屏」，你亮屏玩手机时不会跑摘要，息屏后才会开始整理；如果设置了「消息冷却时间」，只要群里还在不停发新消息，它就会耐心等大家聊完安静下来再一起总结一次。",
                    "省电模式、低电量或严重发热时自动暂缓" to
                        "为保护续航与系统安全，开启系统「省电模式」、未插电且电量低于 30%，或手机出现严重发热时，NotiSum 会自动暂缓后台摘要；关闭省电模式或插上充电器后会自动恢复。"
                )
            ),
            AboutSection(
                sectionTitle = "本地模型、网络模型和混合模式怎么选？",
                items = listOf(
                    "本地模型（离线省心）" to
                        "直接调用你手机自带的端侧小模型。完全不联网、不花流量、消息内容不会离开手机。适合平时简单概括，但遇到很长的玩梗聊天或复杂网络黑话时可能总结得不够聪明。",
                    "网络模型（聪明精准）" to
                        "把待总结的通知内容加密发送给你自己在「设置 → 模型设置」里填写的大模型接口。理解能力强、还能看懂长群聊和网络热词，但需要手机保持联网且会产生接口费用。",
                    "混合模式（推荐兼顾）" to
                        "平时优先请云端大模型帮忙总结；万一遇到地铁没网、信号差或接口半天没回应超过设定秒数，会自动无缝换回本机离线模型兜底，保证通知摘要不掉链子。"
                )
            ),
            AboutSection(
                sectionTitle = "隐私与省电提醒",
                items = listOf(
                    "你的消息和密钥只归你管" to
                        "NotiSum 不会把你的聊天原文或摘要内容写入调试日志，也不会收集或上传到作者服务器。你填的接口密钥只保存在本机应用内，网络请求仅通过 HTTPS 加密直连你填写的地址。",
                    "锁屏后云端偶尔失败怎么办？" to
                        "三星手机在息屏一段时间后会省电限制后台联网。如果你主要用「网络模型」或「混合模式」，建议去手机系统设置 → 应用 → UnlockAI → 电池里选「不受限制」。",
                    "什么时候需要重启手机？" to
                        "平时调整主页总开关、模型模式、提示词、息屏和冷却设置都会实时同步，不需要重启；只有在覆盖安装新版安装包之后，需要在模块管理器确认启用并重启一次手机。"
                )
            )
        )

        renderOneUiAboutSections(
            container = container,
            sections = sections,
            footerText = "UnlockAI · NotiSum ($verName)"
        )
    }
}
