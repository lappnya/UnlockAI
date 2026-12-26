package com.lapp.unlockai.ui

import android.os.Bundle
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.lapp.unlockai.R

class WeatherGoAboutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_weathergo_about)
        setupBackToolbar()

        val container = findViewById<LinearLayout>(R.id.weathergo_about_container)
        val verName = resolveAppVersionName()

        val sections = listOf(
            AboutSection(
                sectionTitle = "当前版本能做什么？",
                items = listOf(
                    "切换天气数据源" to
                        "利用国行三星天气内置的 5 家接口，在运行内存中切换至国际版 The Weather Channel（TWC，默认）、韩国（KOR）、日本（JPN_V4）Weathernews，或切回国行华风爱科（HUA）/ 最美天气（BW）。",
                    "启用完整卡片（海外区域 / 国行混搭）" to
                        "选择海外源时，在天气进程内模拟对应地区（默认港版 HK / TGY，保留摄氏度）以恢复完整卡片；选择国行源（最美 / 华风）时，保持国行主天气不变，后台按经纬度混搭补齐 TWC 的活动预测、雷达地图、花粉指数与天气洞察。",
                    "实验性：天气壁纸粒子特效" to
                        "在「壁纸与样式」与「动态壁纸」进程内精简放行天气壁纸特性与引导页检查，保留模板与非 AI 实时天气粒子特效（雨/雪/光影叠加层）；因国行缺失 com.samsung.android.aicore，不支持 AI 照片重绘。"
                )
            ),
            AboutSection(
                sectionTitle = "怎么使用？",
                items = listOf(
                    "操作步骤" to
                        "1. 在模块管理器作用域中勾选「天气」（com.sec.android.daemonapp）；\n" +
                        "2. 在 UnlockAI 主页打开 WeatherGo 总开关，并在本模块设置中选择数据源与完整卡片开关；\n" +
                        "3. 切换数据源或总开关后，点击「管理天气应用数据」清除一次「天气」数据并重新打开，让城市库与卡片配置表重新初始化；\n" +
                        "4. 若需使用天气壁纸粒子特效，请额外在模块作用域勾选「壁纸与样式」（com.samsung.android.app.dressroom）与「动态壁纸」（com.samsung.android.wallpaper.live），打开实验开关后重启手机或壁纸服务生效。"
                )
            ),
            AboutSection(
                sectionTitle = "安全与原厂恢复说明",
                items = listOf(
                    "国行混搭模式说明" to
                        "国行混搭模式下，主温度、逐小时/每日预报与预警来自国行数据源，活动预测、雷达地图、花粉指数与部分天气洞察来自 TWC，两家气象模型可能存在细微口径差异。TWC 混搭缓存保留 15 分钟：后台刷新优先复用 15 分钟内有效缓存且不覆盖，手动下拉刷新会强制重新拉取并覆盖缓存；单次请求最长等待 60 秒，若手动刷新超时或异常且仍有 15 分钟内有效缓存将优先回退复用旧缓存以免卡片消失，无有效缓存时跳过，不影响国行主天气正常使用。",
                    "不改系统分区与原厂恢复" to
                        "WeatherGo 全部能力仅在三星天气进程运行内存中生效，不会修改系统分区、天气安装包或系统全局地区属性；关闭总开关或取消勾选作用域后，清除天气数据并重启即可完全恢复国行原厂状态。"
                )
            )
        )

        renderOneUiAboutSections(
            container = container,
            sections = sections,
            footerText = "UnlockAI · WeatherGo ($verName)"
        )
    }
}
