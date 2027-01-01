# UnlockAI

三星国行 Galaxy AI 增强模块（LSPosed）。

所有功能均在 **RAM 运行态**通过 LSPosed Hook 实现，**不会修改 `/system`、`/vendor`、`/product` 等任何只读系统分区**。

> 当前README对应版本：`1.10.0-beta.1` | 开源协议：[GPL-3.0](LICENSE)
> 声明：本模块主要内容由 AI 编写与核查，人工负责核对 Hook 逻辑、方案与文案。

---

## 功能模块

| 模块 | 说明 | 主要能力与边界 |
|---|---|---|
| **NotiSum** | 智能通知摘要与规则管理 | 解锁并增强国行通知摘要，支持 **本地 1B（MiniCPM） / 云端 HTTPS API（OpenAI & Anthropic 协议）/ 混合回退** 三种模式；支持息屏触发、冷却时间、单条字数门槛、敏感词拦截（含打包对话逐条过滤）、叠加历史记录应用（如微信覆盖通知）以及独立提示词编辑与测试。<br>*注：端侧 MiniCPM 1B 受参数量与上下文上限物理限制，长群聊与网络热词建议使用云端或混合模式。* |
| **HealthIn** | 三星健康国际版功能解锁与 AI 扩展 | 免建文件夹与免每日密码进入 `Set Features` 调试菜单；免密开启并保活 `DataPlatform` 开发者模式（方便第三方健康助手同步运动数据）；支持将健康洞察卡片桥接至你配置的云端大模型并附带模拟健康数据试跑。 |
| **AskAI** | 三星浏览器 Ask AI | 在浏览器主进程运行态放行远程版本禁用阈值，并可选跳过内置大陆地区排除名单，恢复 Ask AI 设置项与网页提问面板。 |
| **WeatherGo** | 三星天气换源、国行混搭与天气壁纸 | 支持在 `TWC`（国际）/ `KOR` / `JPN_V4` / `HUA` / `BW` 5 家内置数据源间自由切换：选海外源可模拟对应地区恢复完整卡片；选国行源（`HUA` / `BW`）并开启「启用完整卡片」可走 **国行混搭模式**，保持国行主天气不变，跟随三星天气原生刷新节奏直接按真实经纬度同步拉取并补齐 TWC 的 **活动预测、雷达地图、花粉指数与天气洞察**（不做额外天气数据缓存，若 TWC 超时或异常则自动跳过混搭并保证国行主天气正常更新；动态雷达图采用零阻塞异步 `HEAD` 探测服务器最高缩放档位并本地缓存 7 天，温度图层锁定市级 `lod=7`）；另提供天气壁纸模板与非 AI 动态粒子特效开关（雨/雾/雪/光影叠加层）。<br>*注：因国行缺少 `com.samsung.android.aicore`，天气壁纸**不支持 AI 照片重绘**。* |
| **NiceGallery** | 图片编辑器与创意工作室外版 AI 及去可见水印 | 在三星图片编辑器运行内存中改写国家码、SIM 运营商码（MCC）与驻网国家码，并强制锁定所选服务器（默认 **亚洲 `apne2`**，可选美洲 `use2`、欧洲 `euw1`，分别上报国家码 `KR`、`US`、`GB`），自动清理国行/海外旧缓存，关总开关即一键恢复国行原厂。总开关下有两个可分别开关、共用服务器的功能：**「外版 AI 修图」**（默认开启）让擦除、移动、创建走海外，并解锁国行隐藏的手绘创作与重新生成；**「外版 AI 风格」**（默认关闭）将人像菜单换成外版，并让人像、照片、宠物风格及 **三星创意工作室**（纯外版画风/贴纸/多模态生图，保留国行账号与协议检查）共用该开关走海外，需额外勾选 Samsung Visual Cloud Core（及创意工作室）作用域，未勾选时不启用。<br>*注：创意工作室的「从参考图提取自定义风格」不经过视觉云，不受换源控制。*<br>另提供可选 **「去除 AI 编辑可见水印」** 开关（默认关闭），在图片编辑器与创意工作室中仅跳过左下角可见水印绘制（创意工作室同时隐藏预览角标），完整保留隐形水印、C2PA 内容凭证与普通相机/相框水印。 |
| **GoodNudge** | Now Nudge 增强与解锁 | 解锁国行表单自动填充建议与「个人数据」入口；零注入接入 **QQ 聊天窗口推荐**（支持单独关闭「生成聊天回复」以跳过端侧回复小模型）；修复国行个人记忆回忆（`PDE`）语言判断误判；新增 **「解锁通知栏 Nudge」**，在系统框架运行态将 **微信与 QQ** 加入通知栏 Nudge 白名单（零注入第三方应用）。 |

---

## 环境要求与适配基线

- **系统版本**：Android 14+（`minSdk = 34`，`targetSdk = 36`）
- **实测机型与系统**：Samsung Galaxy S26 Ultra 国行（`CHC`），已验证 **One UI 8.5（Android 16）** 与 **One UI 9.0（Android 17）**
- **依赖环境**：已安装并启用 **LSPosed**（支持 RAM 临时 Root / 标准 Root 环境）
- **外部模型依赖**：使用 NotiSum 云端/混合模式或 HealthIn 云端健康助手前，需在「设置 → 模型设置」填写你自己的 HTTPS 大模型接口与 API Key

---

## 安装与 LSPosed 作用域

安装 APK 后在 LSPosed 中启用 **UnlockAI**，按需勾选以下作用域并重启手机（或强行停止对应目标应用）：

| 作用域包名 | 对应应用 / 进程 | 所属模块 |
|---|---|---|
| `android` | 系统框架（`system_server`） | NotiSum / GoodNudge（通知栏 Nudge） |
| `com.samsung.android.smartsuggestions` | 三星智能建议 | GoodNudge |
| `com.android.systemui` | 系统界面（通知栏摘要与星光动画） | NotiSum |
| `com.samsung.android.intellivoiceservice` | SamsungIntelliVoiceServices | NotiSum（本地 1B 桥接） |
| `com.samsung.android.offline.languagemodel.chn` | 国行端侧大模型调度（AICoreCHN） | NotiSum（本地 1B 桥接） |
| `com.sec.android.app.shealth` | 三星健康（国际版） | HealthIn |
| `com.sec.android.app.sbrowser` | 三星浏览器 | AskAI |
| `com.sec.android.daemonapp` | 三星天气 | WeatherGo |
| `com.samsung.android.app.dressroom` | 壁纸与样式（可选） | WeatherGo（天气壁纸） |
| `com.samsung.android.wallpaper.live` | 动态壁纸引擎（可选） | WeatherGo（天气壁纸） |
| `com.sec.android.mimage.photoretouching` | 三星图片编辑器 | NiceGallery |
| `com.samsung.android.visual.cloudcore` | Samsung Visual Cloud Core | NiceGallery（仅「外版 AI 风格」与创意工作室需要） |
| `com.samsung.android.app.sketchbook` | 三星创意工作室（可选） | NiceGallery（共用「外版 AI 风格」与去可见水印） |

---

## 架构与 Hook 逻辑思维导图

五个模块统一由 `HookEntry` 按目标包名分发，并通过 `NotiSumConfigProvider` 按调用方 UID 严格隔离配置与代请求通道（`/notisum`、`/healthin`、`/askai`、`/weathergo`、`/nicegallery`），所有 API Key 仅留在 `com.lapp.unlockai` 进程内加密存储与使用。

### 1. NotiSum（智能通知摘要与规则管理）

```mermaid
flowchart LR
    NS["NotiSum 通知摘要模块"]

    NS --> SS["android (system_server) · SystemServerHook"]
    SS --> SS1["特性开关与基础保活"]
    SS1 --> SS1a["NmRune.NM_SUPPORT_AI_NOTIFICATION_SUMMARY = true (保持 NM_CHINA_FEATURE 原样)"]
    SS1 --> SS1b["Settings.Secure.getIntForUser (noti_intelligence_summarize_content 返回 1)"]
    SS1 --> SS1c["SettingsObserver.update / Lambda 保活与 Result.init 补 Blocked=false"]
    SS --> SS2["门控、调度与安全保护"]
    SS2 --> SS2a["NMS.onStart 挂载 /notisum ContentObserver 与亮息屏/解锁广播"]
    SS2 --> SS2b["关模块调用 cancelPendingSummaryAlarm (兼容 Android 17 双 FLAG 与反射取消)"]
    SS2 --> SS2c["ScreenStateReceiver 按必须息屏开关决定亮屏是否取消"]
    SS2 --> SS2d["电量 <= 30% (未充电) / 省电模式 / 严重发热自动暂缓; mLimit 仅限本地与回退"]
    SS --> SS3["入队资格、屏蔽词与历史叠加"]
    SS3 --> SS3a["EnqueueNotificationRunnable.init 放行非 msg 类别通知入队"]
    SS3 --> SS3b["NMS.checkSummarizable 与 NotiSummaryInput.from (兼容 9.0 二参 / 8.5 三参)"]
    SS3 --> SS3c["动态字数门槛、EXTRA_MESSAGES 逐条拦截词过滤与 NotificationHistoryManager 历史叠加"]
    SS --> SS4["本地 / 云端 / 混合分流"]
    SS4 --> SS4a["requestAll 在 0s 与冷却分支前统一预过滤"]
    SS4 --> SS4b["Dispatch Lambda 兼容 R8 宽化字段, network/hybrid 异步代调 summarize_remote"]
    SS4 --> SS4c["云端超时/失败自动切本地 1B 回退; 回调兼容 9.0 NotiSummaryStatus 枚举与 8.5 布尔值"]

    NS --> IV["IntelliVoiceServices · IntelliVoiceHook"]
    IV --> IV1["AccessVerifier (按签名唯一匹配): ThreadLocal 隔离鉴权, 仅放行本模块调用 FT_SUMMARIZER"]
    IV --> IV2["SummarizationServiceBinder (按精确签名 + DEX 锚点兜底): ActionPoint 注入 __NOTI_SUMMARY__"]
    IV --> IV3["未授权调用若伪造 __NOTI_PLAYGROUND__ 标记则主动剥离透传"]

    NS --> AC["AICoreCHN · AiCoreChnHook + DexResolver"]
    AC --> AC1["AiCoreChnDexResolver: DEX 字符串锚点 + nativeApplyLora 调用点定位与缓存"]
    AC --> AC2["特征门控 (h1.d 同源 g): 放行 call_summary (绕过 9001)"]
    AC --> AC3["LoRA 切换 (包装方法或兜底 nativeApplyLora): 真实通知切 default_adapter, 调试按需切换"]
    AC --> AC4["推理入口与提示词仓库: 剥离标记解析 JSON, 注入自定义提示词模板"]

    NS --> UI["SystemUI · SystemUiHook"]
    UI --> UI1["SettingsHelper.isEnableSummarize = true"]
    UI --> UI2["inflateNotificationViews / finishIfDone 按运行时类型匹配 (免疫 9.0 参数移位)"]
    UI --> UI3["兼容 9.0 mEntryAdapter 与 8.5 mEntry, 保护 BigTextStyle/EXTRA_BIG_TEXT 原文底稿"]
    UI --> UI4["折叠/展开自动切换摘要与原文, 主线程放开 maxLines >= 3"]
    UI --> UI5["summarizeIconAnimationStart (hookAllMethods 兼容单参/无参)"]
    UI --> UI6["星光动画去重: 精准比对正文, 替换前先 stopSparkleAnimationOnTextView 清理旧动画"]
```

### 2. HealthIn（三星健康国际版功能解锁与 AI 扩展）

```mermaid
flowchart LR
    HI["HealthIn 三星健康模块 (仅主进程 com.sec.android.app.shealth)"]

    HI --> H1["配置同步与 DEX 抗混淆"]
    H1 --> H1a["Application.onCreate 监听 /healthin, 冷启同步后 5 分钟 TTL 后台异步刷新"]
    H1 --> H1b["HealthInDexResolver: DEX 锚点定位混淆类/方法/字段, 精准命中不被签名兜底覆盖"]

    HI --> H2["Set Features 与 DataPlatform 开发者模式"]
    H2 --> H2a["FeatureManager.isEnabled 与 FeatureVerificationUtils.isVerified 放行调试菜单"]
    H2 --> H2b["FeatureListActivity.handleDeveloperModeEnable 跳过二级开发密钥弹窗"]
    H2 --> H2c["DataPlatform 开关: dev_mode_key_validation 返回 on, 强制 DataConfig.updateDeveloperMode(true)"]
    H2 --> H2d["DataFeature.isSupported 放行 DEVELOPER_MODE 并关闭生产环境 SDK_POLICY_CONTROL"]

    HI --> H3["AI 准入门槛放行与开关保活"]
    H3 --> H3a["FeatureLoader: 绕过国行 locale / 缺包检查、SLC 标识、stub 置空与模型版本保底 4.0"]
    H3 --> H3b["VarUtils (兼容新旧 FloatingFeature 锚点): 放行 AI 支持校验"]
    H3 --> H3c["SCS Feature.checkFeature 放行 FEATURE_AI_GEN_SUGGESTION / _ONDEVICE"]
    H3 --> H3d["Feature.setDev 保活 insight_* / ai_assistant_* / dev_mode 相关开关"]

    HI --> H4["云端健康助手 (Insight LLM) 桥接"]
    H4 --> H4a["拦截 FineTuningManager 与 PromptEngineeringManager 协程生成入口"]
    H4 --> H4b["优先 PromptInit / PromptGenerator 抽取指标, 漏配卡片兜底直调 VitalityDataHandler"]
    H4 --> H4c["跨进程代调 NotiSumConfigProvider.healthin_generate (仅本包进程用 API Key)"]
    H4 --> H4d["解析 title 与正文回传卡片 (日志仅记字数); 失败用 newLorj 双参构造回退原生规则"]
```

### 3. AskAI（三星浏览器 Ask AI）

```mermaid
flowchart LR
    AA["AskAI 浏览器模块 (仅主进程 com.sec.android.app.sbrowser)"]

    AA --> A1["生命周期与配置同步"]
    A1 --> A1a["HookEntry 跳过 Chromium 渲染等子进程, 仅注入主进程"]
    A1 --> A1b["Application.onCreate 监听 /askai, 首次同步后 5 分钟 TTL 后台异步刷新"]

    AA --> A2["核心解锁 Hook 点 (含 SBrowserDexResolver 升级兜底)"]
    A2 --> A2a["总开关开启: WebAgentFeatureUtils.getWebAgentAiVersion(Context) 返回 1 (绕过 99999999 禁用阈值)"]
    A2 --> A2b["地区限制开关开启: CountryUtil.shouldExcludeAIEngine() 返回 false (跳过内置大陆排除名单)"]
```

### 4. WeatherGo（三星天气换源与天气壁纸）

```mermaid
flowchart LR
    WG["WeatherGo 天气与壁纸模块"]

    WG --> WC["共享配置中心 · WeatherGoConfig"]
    WC --> WCa["Application.onCreate 前置读私有缓存, 缺失 250ms 限时拉取, 监听 /weathergo (5m TTL 异步刷新)"]
    WC --> WCb["不可变配置快照 + 单飞调度防主线程重试自我取消 + 按 PID 临时文件原子落盘"]

    WG --> W1["com.sec.android.daemonapp (仅主进程) · WeatherHook (精简 3 层)"]
    W1 --> W1a["层 1 设备源头 (海外完整卡片): 启动一次性直挂 SepDeviceService (HK/TGY, KR/KOO, JP/XJP)"]
    W1 --> W1b["层 2 数据源锁定: WeatherRegion.getActiveCp (不碰带参工具函数) / ForecastProviderManagerImpl / SettingsLocalDataSourceImpl / supportRemoteCpConfig=false / ForecastProvider 源头匹配与华风 srcBaseUrl 保护"]
    W1 --> W1c["层 3 持久化地区与四卡策略: WeatherRegionProviderImpl (仅 0 参方法) 与国行混搭四卡开关"]

    WG --> W2["国行混搭与非阻塞高清雷达 · WeatherHybridHelper + WeatherRadarTuner"]
    W2 --> W2a["原生联网转换挂钩: 拦截 ConvertRemoteWeather / ConvertRemoteForecastAndLocation / ConvertRemoteForecast 协程完成点 (早于写库前清空经纬度)"]
    W2 --> W2b["跨线程 TWC 隔离: 调用栈识别 .twc./twcRetrofitService + 严格 $ 方法名匹配, OWN_TWC_CONTAINERS 防递归"]
    W2 --> W2c["直连真实经纬度同步拉取: 复用原协程上下文并设 30s/15s 兜底超时, 无城市名搜索与自建天气缓存; 失败跳过混搭保国行 (抗 R8 混淆识别 Failure( 与 kotlin.Unit)"]
    W2 --> W2d["四卡安全合并: 活动预测复制列表替换; 花粉双写 pollenIndex 与 indexList (66/67/68); 洞察 copy$default 浅拷贝并重排 order"]
    W2 --> W2e["非阻塞高清雷达 (WeatherRadarTuner): 入库 0ms 补 apiKey 并读内存/7 天盘缓存; 未命中后台防重异步 HEAD 探活 (异常仅 10m 冷却)"]

    WG --> W3["dressroom (仅主进程) 与 wallpaper.live · WeatherWallpaperHook + DressRoomDexResolver"]
    W3 --> W3a["接入共享 WeatherGoConfig; 两进程 SemFloatingFeature.getString 为 WALLPAPER_STYLE 追加 ,GENWEATHER"]
    W3 --> W3b["DressRoom 仅在天气壁纸开关开启时懒加载 DEX 解析 (关开关零扫描), 找齐即早停、异常不写空缓存"]
    W3 --> W3c["仅放行 FEATURE_WALLPAPER / FEATURE_DOWNLOAD 与跳过 visionlvm 下载弹窗 (不支持 AI 照片重绘)"]
```

### 5. NiceGallery（图片编辑器外版 AI 修图、外版 AI 风格与去可见水印）

```mermaid
flowchart LR
    NG["NiceGallery 图片编辑器模块 (仅主进程 com.sec.android.mimage.photoretouching)"]

    NG --> N1["配置同步与缓存管理"]
    N1 --> N1a["Application.onCreate 前置读私有缓存, 并在 250ms 内限时同步最新设置, 监听 /nicegallery (5m TTL 异步刷新)"]
    N1 --> N1b["三态自动清缓存: 开启清国行 / 换地区或集群不符重拉 / 关闭清海外自动恢复国行原厂"]
    N1 --> N1c["NiceGalleryLink: 应答设置页的作用域检测, 未加载模块时设置页提示未生效"]
    N1 --> N1d["NiceGalleryConnection: 精准挂钩回包日志与解析方法 (无全局 JSON 拦截), 仅存本机服务器/模型代号与耗时, 不含图片内容"]

    NG --> N2["地区身份改写与节点强制锁定"]
    N2 --> N2a["SemSystemProperties.getCountryIso 与 ro.csc.countryiso_code 改为所选服务器对应的国家 (默认 KR)"]
    N2 --> N2b["DeviceUtils.setMcc 与 setNetworkCountryCode 同步改写 SIM 与驻网国家头"]
    N2 --> N2c["SCSConfiguration / SCSLLMConfiguration setConfigServer 防国行 MapProvider 覆盖为国内地址"]
    N2 --> N2d["getServerTarget / saveSCSEndpoint 强制锁定集群 (US -> use2, GB -> euw1, KR -> apne2)"]

    NG --> N3["去除 AI 编辑可见水印 (可选, 默认关)"]
    N3 --> N3a["NiceGalleryDexResolver: 单遍早停扫描双日志锚点 + 静态方法签名, 异常不写空缓存并原子落盘 (无盲猜兜底)"]
    N3 --> N3b["开关开启时仅跳过左下角可见水印绘制, 完整保留隐形水印、C2PA 元数据与普通相机/相框水印"]

    NG --> N4["手绘创作与重新生成 (跟随外版 AI 修图开关, 默认开)"]
    N4 --> N4a["NiceGalleryDexResolver: 单遍扫描按字符串与调用结构定位国行判断方法, 任一锚点缺失则整体不启用"]
    N4 --> N4b["按调用方放行, 不改全局国行判断, 保留 AI 生成标识; 开关状态在编辑器进程启动时确定, 之后切换则在编辑器关闭时结束其进程"]

    NG --> N5["外版 AI 风格 (单独开关, 默认关, 与创意工作室共用)"]
    N5 --> N5a["人像菜单与风格 ID 换成外版, 照片与宠物风格 ID 逐项对应到外版"]
    N5 --> N5b["com.samsung.android.visual.cloudcore · NiceGalleryCloudCoreHook"]
    N5b --> N5c["NiceGalleryLink: 编辑器启动时告知所用风格版本, 收到应答才启用外版 (未勾选作用域则保持国行)"]
    N5b --> N5d["源头拦截请求入口与配置服务器拉取 (无全局 SharedPreferences 拦截, 清数据首枪锁定集群), 恢复国行后丢弃海外节点"]
    N5b --> N5e["com.samsung.android.app.sketchbook · SketchbookHook"]
    N5e --> N5f["经由视觉云核心中转查询开关并完成握手 (绕过包可见性限制), 切换纯外版画风/贴纸/多模态并保留账号协议"]
    N5e --> N5g["联动去可见水印 (跳过绘制与预览角标, 保留隐形水印与 C2PA), 兜底映射残留 bd_* 请求 ID"]
```

---

## 隐私与安全承诺

1. **绝不修改系统分区**：全部能力仅在目标进程内存中生效；关闭模块开关或取消作用域后重启即可恢复原厂状态。
2. **本地加密存储密钥**：API Key 通过 `AndroidKeyStore` AES-GCM 硬件密钥库加密保存在本机私有沙盒中，禁止系统备份与云迁移（`allowBackup="false"`），绝不跨进程暴露或上传至任何开发者服务器。
3. **强制 HTTPS 加密**：拒绝明文 `http://` 接口连接，云端请求仅直连你自己填写的模型服务地址。
4. **零明文隐私日志**：通知原文、摘要正文、健康洞察标题原文与 API Key 均不写入调试日志。
5. **后台稳定性建议**：若使用 NotiSum 网络/混合模式或 HealthIn 云端健康助手，建议在系统设置中将 UnlockAI 的电池策略设为「不受限制」，以免息屏后后台请求被系统省电中断。

---

## 从源码编译

### 前置条件
- **JDK**：JDK 17 或 JDK 21（注意：Gradle 9 暂不支持过高的 JDK 版本如 JDK 26）
- **Android SDK**：`compileSdk = 37`（`platforms/android-37.0`）
- **GitHub Packages 凭据**：项目使用 [tribalfs/oneui-design](https://github.com/tribalfs/oneui-design) 与 `sesl8` 组件库，需要一个仅含 `read:packages` 权限的 GitHub Personal Access Token (classic)

### 配置凭据
方式一（推荐本地开发）：将根目录的 `github.properties.example` 复制为 `github.properties`（已被 `.gitignore` 忽略），填入你的用户名和 Token：

```properties
gpr.user=YOUR_GITHUB_USERNAME
gpr.key=YOUR_GITHUB_READ_PACKAGES_TOKEN
```

方式二（CI / 环境变量）：直接设置环境变量 `GPR_USER` 与 `GPR_KEY`（或 `GITHUB_ACTOR` 与 `GITHUB_TOKEN`）。

### 编译命令

```powershell
# Windows PowerShell（如系统默认 JDK 不是 17/21，请先设置 JAVA_HOME）
.\gradlew.bat assembleDebug    # 调试包
.\gradlew.bat assembleRelease  # 正式瘦身包（开启 R8 代码与资源裁剪）
```

```bash
# macOS / Linux
./gradlew assembleDebug
./gradlew assembleRelease
```

调试包产物位于：`build/outputs/apk/debug/UnlockAI-debug.apk`；正式瘦身包产物位于：`build/outputs/apk/release/UnlockAI-release.apk`。  
若根目录存在本地 `debug.keystore`，构建脚本会自动沿用它以保持覆盖安装签名一致；不存在时则自动使用 Android 默认调试签名。

---

## 免责声明

- 本项目仅供个人学习、研究与自用设备体验交流，不与三星电子（Samsung）存在任何隶属或官方合作关系。
- 使用云端大模型功能时，数据离开手机后的隐私合规、存储与接口费用均由你选用的模型服务提供方决定与承担。
- 涉及 Root 与 LSPosed 模块操作均存在一定风险，请在使用前自行评估并做好数据备份。

---

## 开源协议

本项目基于 [GNU General Public License v3.0 (GPL-3.0)](LICENSE) 开源。

Copyright (C) 2026 [lappnya](https://github.com/lappnya)
