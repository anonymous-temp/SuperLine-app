# Super-Line 安卓改造地图

基线为分支 sl-ad 的起点 `fa7375bcbbffc001063944ea09f2f37a0831cc9d`，tag 为 `v0.1.45`。Gradle 里实际写的是 versionCode 45、versionName 0.1.44（`app/build.gradle.kts:22`）。下列行号均对应该快照；“建议”是拟实施的改动，行数、资源容量和冲突影响为推测。工程的两层边界在 `settings.gradle.kts:16`。

**路径记号**　`A/` = `app/src/main/java/com/wangzan101/mika/`，`C/` = `core/src/main/kotlin/com/wangzan101/mika/core/`，`R/` = `app/src/main/res/`，`S/` = 任务书指定只读服务端根 `/home/coder/evimed-wt/superline/server/`。文中 `04 §`、`08 §` 后的数字均为 `S/docs/contracts/04-tools.md`、`08-app-and-web.md` 的**行号**。产品验收来自任务书指定《实施方案》114–136、550–561 行。

## M1　应用身份、桌面图标和可见名字

- 应用 ID 与 Kotlin/R 命名空间目前相同（`app/build.gradle.kts:15`、`:19`）。只改 applicationId，保留 namespace、序列化类型、AIDL 和组件实现类。Manifest 的 `.ui.MainActivity`、`.MikaApp`、`.a11y.MikaAccessibilityService` 仍解析到上游类；新无障碍组件是 `com.superline.app/com.wangzan101.mika.a11y.MikaAccessibilityService`，.dev 时只换斜杠左侧。现有组件匹配和授权字符串已经分开处理两者（`app/src/main/AndroidManifest.xml:112`、`:216`，`A/settings/SystemStatusMonitor.kt:118`，`C/shell/RecoveryPermissions.kt:75`）。新 ID 是另一应用，旧私有目录、系统授权和渠道不会迁入。
- 桌面取 `R/values/strings.xml:20` 和 `R/mipmap-anydpi-v26/ic_launcher.xml:4` 指向的 drawable-nodpi/mika_launcher_art.png；通知小图 `R/drawable/ic_notification.xml:1`；Compose 复用 `A/ui/components/Logo.kt:16`。建议换产品图和通知剪影、单独做助手头像。debug/perf 的条件 resValue 以及 logs 的 resValue 都须处理（`app/build.gradle.kts:60`、`:72`、`:84`），验 merged resources 中 app_name，避免默认 values 与生成资源互相遮盖。
- 产品抬头、抽屉、关于、下载通知、胶囊、诊断、导出文件名、剪贴板标签各有硬编码（`A/ui/ChatDrawer.kt:430`，`A/ui/AboutScreen.kt:206`，`A/about/ApkUpdater.kt:89`，`A/capsule/CapsuleContent.kt:116`，`A/about/Diagnostics.kt:127`，`A/ui/TaskReportExportMenu.kt:58`，`A/ui/MessageMenu.kt:167`）；助手抬头及资料页三处 `A/ui/PersonalAgentScreen.kt:355`、`:361`、`:491`。产品统一 Super-Line，对话者统一小茵；逐语言资源和硬编码定位见末附索引。许可证原文保存在随包文件中（`LICENSE:95`、`NOTICE:1`、`A/ui/LicensesScreen.kt:52`）。
- 四个 authority 使用 applicationId 模板（`app/src/main/AndroidManifest.xml:324`、`:335`、`:346`、`:363`），分别供网页文件、附件、更新文件和受权限保护的 helper。校验调用端拼的是运行包名（如 `A/chat/AttachFilesProvider.kt:30`、`A/about/ApkUpdater.kt:142`）；合并清单逐一 resolve。Launcher/磁贴/分享入口在 `app/src/main/AndroidManifest.xml:129`、`:135`、`:139`；该清单没有患者网页 VIEW/BROWSABLE scheme。OAuth 回调有 loopback 机制（`A/settings/McpServerStore.kt:365`），通知用明确目标和会话 extra（`A/ui/MainActivity.kt:113`、`:416`）。
- Manifest 的导出 SCHEDULE 和接收端常量必须成对改并告知脚本调用方（`app/src/main/AndroidManifest.xml:386`，`A/task/ExternalSchedule.kt:23`）。内部显式 action 两端共用常量（`A/task/TaskService.kt:1014`、`A/mcp/McpModes.kt:14`、`A/wechat/WechatService.kt:59`）；可按运行包名派生，不能改系统 action 或只改发送端。渠道 ID 按应用隔离，保留稳定 ID，换可见渠道名（`A/task/TaskService.kt:972`、`:1057`）。还要修旧包名前缀自过滤（`C/proactive/NoticeFilter.kt:29`），禁用指向上游的自动升级入口或将来源交给分支更新配置（`A/about/MikaLinks.kt:17`、`A/about/ApkUpdater.kt:134`）。
- 其他直接可见的硬编码包括普通会话 APP_TITLE（`A/ui/ChatCopy.kt:43`）、空闲及无标题胶囊（`A/capsule/CapsuleCardModel.kt:214`、`A/capsule/CapsuleCardContent.kt:656`、`:791`）、使用量与诊断导出的文件建议名（`A/ui/RunTimelineScreen.kt:121`、`A/ui/RunTraceSection.kt:143`）。许可页的 Mika 署名是来源说明；产品关于页只写 Super-Line。已声明的 11 种语言见 `R/xml/locales_config.xml:3`。
- 依赖 M12；风险高在资源翻译、应用自识别和并装，低在两个 Gradle 字段。推测改数千条译文行及约 100–250 行手写逻辑/资源引用；逐项位置在附录，不应对整个仓库做包名前缀替换。

## M2　小茵、头像和五态

`C/personal/PersonalAgent.kt:164` 每轮取模型，`:324` 的 system 直接自称 Mika。主界面通过 `A/ui/PersonalAgentScreen.kt:115` 收集状态；头像/标题/预览在 `:483`，标题下胶囊由 `:505` 选活动任务；语音按住在 `:122`，模型 busy 在 `C/personal/PersonalAgent.kt:93`、`:158`、`:222`。任务状态取自 `A/personal/PersonalRuntime.kt:171`、`:181`，终态会投递一条有 taskId 的结果（`C/personal/PersonalAgent.kt:139`）。建议增加纯函数 XiaoyinStatus、头像组件，在 PersonalHeader 及资料页接一份状态，system 注入 bootstrap 人设和称呼。任务需要人处理→等你，实际思考→在想，办事→在办，成功完成→办好了，收听/空闲交流→在听；并发优先级见设计。保留点击、语音、小窗和可读文本。依赖 M1、M3，推测 110–180 行，冲突中高（个人页近期变更多）。

## M3　首启、模型转发和本机设置

`A/MikaApp.kt:422` 初始化进程，`A/ui/MainActivity.kt:382` 一次性读取 personalStart，`:498` 视路由启动上手流程。`A/ui/Onboarding.kt:22` 判 Welcome/Phone，`:41` 用 SharedPreferences 存 modelSetupDone；`A/settings/FeatureFlags.kt:37` 的 personalStart 默认 false。模型有可供用户选的预设（`A/settings/ProviderPresets.kt:35`），没有给新安装写入分支服务和选定主模型的步骤。ProviderStore 写文件、密码分存（`A/settings/ProviderStore.kt:326`、`:1380`、`:1453`），connect→use(Main) 在 `:410`、`:499`；会话与任务共用 modelFactory（`A/personal/PersonalRuntime.kt:99`、`A/task/TaskRun.kt:665`）。OpenAiCompat 拼 /chat/completions、注入 Bearer（`C/model/OpenAiCompatModel.kt:46`、`:113`）。外部 MCP 配置与 token 另存（`A/settings/McpServerStore.kt:48`、`:94`、`:108`、`:143`、`:324`），restricted 是默认值，HTTP 需要显式允许且通过主机验证（`:157`，`R/xml/network_security_config.xml:10`）。

建议新增 BootstrapCoordinator，在首次导航之前完成 `08 §7` 的可重入写入；只从 Gradle 属性生成 BuildConfig 地址和设备令牌（现有生成开关 `app/build.gradle.kts:90`），不上架明文配置资产；无障碍是系统权限，启动后按需提示并跳系统页（`A/ui/MainActivity.kt:272`）。依赖 M12、S1；推测 280–470 行。风险高在首次导航竞态、配置写到一半、误把第一个模型配成 Responses 或重复创建 MCP 项。

## M4　提交前一份原生确认

`A/task/TaskRun.kt:945` 把外部连接接入任务，`C/assembly/McpClientProvider.kt:12` 开能力，`C/action/ActionExecutor.kt:133`、`:280` 走风险判定和执行，`C/cap/mcp/McpClient.kt:362` 最终把 a.o 传 endpoint.call；HTTP 真正发包在 `C/cap/mcp/HttpMcpClient.kt:88`。`C/cap/mcp/McpProtocol.kt:11` 丢掉自定义注解与 title，`C/cap/mcp/McpClient.kt:102` 仅算风险等级。Ask 对 payment **或显式 risk.ask** 才询问，无人值守/非 UI 来源可拒绝（`C/action/Approval.kt:55`）；真正支付还有本人接管规则（`C/gate/ConfirmationGate.kt:82`）。所以 destructiveHint 本身不等于确认。已有 WaitingConfirmation 的一次按钮、请求键与任务匹配在 `A/ui/ChatScreen.kt:1212`、`A/confirm/ConfirmationNotifier.kt:84`、`A/task/TaskRun.kt:501`。

建议保留注解，在受管连接的**最后一跳**加带调用来源的包装，所有入口共同遵守。原生卡以服务器方案/同意摘要为准，用户点击后才取 token，组临时网络参数；原支付路径的同意、接管、通知快捷按钮都没有签发这张凭证的能力。细节见设计 A2 和 `04 §100`、`08 §12`。依赖 M3，供 M8、M10 复用；推测 400–650 行。风险最高是后台工具、批处理或在旁路构造新 endpoint 时漏拦，以及注入后的实参进入日志、回放或模型。

## M5　长记忆和每轮提交

`A/personal/PersonalRuntime.kt:87` 的 remember 检查开关及用户原话，写本地 preference；`:94`、`:211` 生成开场记忆文本；实际存储为 Keystore 加密的 memory/memory.bin（`A/memory/MemoryRuntime.kt:80`，`A/memory/EncryptedMemoryFile.kt:31`、`:82`）。recall_history 是对主线程持久聊天文本取最近 12 个匹配（`C/personal/PersonalAgent.kt:313`），摘要在 `:232`，都与记忆胶囊语义不同。system 拼接在 `:333`，答复写入与把用户标为 handled 目前分两次（`:200`、`:221`）。建议 PersonalActions 新增可挂起的远端记忆适配；开场 mem_open、明确要求 mem_remember、回想 mem_recall；本地流水仍供聊天回看。成功回合把原话、可见回答及待发 turns 在同一 FilePersonalStore.update 落盘，断网重试。依赖 M3、C1（`S/docs/contracts/07-integrations.md:23`、`:49`）；推测 240–400 行，冲突高在 respond 分批、取消及旧数据恢复。

## M6　三项固定侧栏

`A/ui/MainActivity.kt:527` 的 Chat 和 Personal 共用 ChatWithDrawer；`A/ui/ChatDrawer.kt:357`、`:731`、`:1013`、`:1311` 是布局、NavEntry、抽屉宿主及传参处。已有普通浏览页 `A/ui/BrowserScreen.kt:84`、`:226`；任务接管展示同一个执行 WebView（`app/src/main/AndroidManifest.xml:183`）。建议固定区加“我的轨迹 / 我的记忆 / 给你看看”，用一个回调打开新的非导出全屏 Activity，按页枚举请求 `08 §8`，独立 WebView 载入返回 URL。依赖 M3、S4，推测 140–230 行；冲突中高在公用抽屉和返回栈，切页不能干扰执行中的浏览器。

## M7　服务端消息进入同一条个人对话

`C/personal/PersonalAgent.kt:26`、`:46` 是消息与总状态，`A/personal/PersonalRuntime.kt:34`、`:49`、`:69` 是同步 AtomicFile，原应用逻辑路径为 /data/data/com.wangzan101.mika/files/personal/main-v1.json（设备也可呈现 /data/user/0 的等价路径）。UI send→agent.send→user/handled=false→wake→respond（`A/personal/PersonalRuntime.kt:156`、`C/personal/PersonalAgent.kt:104`、`:111`），updateTask 只交付既有任务；现有外部任务 API 处理 tasks（`C/remote/RemoteTaskApi.kt:93`），通知 extra 只导航（`A/ui/MainActivity.kt:416`），没有外部追加该文件的 API。进程内每 0.9/5 秒 refresh 是读任务状态（`A/personal/PersonalRuntime.kt:119`），与收件箱无关。

| 做法 | 延迟、资源与限制 |
|---|---|
| 客户端轮询 | 建议一个消费者使用服务端已有 since + wait=25 长轮询，空响应马上续订，失败退避；比短轮询少空请求。前台 Activity 负责启动，需后台持续接收时由合规的可见前台服务拥有同一消费者，系统停止后下次按游标补拉（`08 §9`，`app/src/main/AndroidManifest.xml:19`）。 |
| SSE / WebSocket | 可即时推送，但 inbox 契约没有流或重连游标协议；/mcp 使用 JSON，模型的 SSE 只传模型输出（`04 §5`，`08 §46`）。需要服务端新接口，此版不选。 |
| 复用定时器 | 现有 AlarmManager 到时交给 TriggerAlarmReceiver（`A/task/TriggerRuntime.kt:291`、`:316`），按时跑任务；受权限与系统调度影响，只适合粗粒度补拉，不能据此承诺化验即时送达。 |

建议新增 InboxConsumer + PersonalAgent.receiveInbox，事务内写 speak、card、游标和待续说，写后 ack；prompt_hint 以内部事件进入串行模型循环，后台给普通提示通知。依赖 M3、M5 的回合写入边界、M8/M10；推测 340–550 行；风险高在杀进程、重投和同时发言。

## M8　气泡内出图、预约、推送与回执

`A/ui/PersonalAgentScreen.kt:198`、`:220`、`:283` 区分用户纯文本和助手 MarkdownText；`A/ui/MarkdownModel.kt:47`、`:125` 把围栏转 Code(info,literal)，`A/ui/MarkdownText.kt:52`、`:87` 渲染 Compose 块；CommonMark/GFM 表格和删除线见 `app/build.gradle.kts:113`。原版已有代码、列表、表格等排版，未见按服务端 card_id 拉取或交互式图表的专用分支。任务页问答选项是另外一条 UI 路径（`A/ui/ChatScreen.kt:1198`），普通任务页 AgentPip 可在网页与手机帧间切换（`A/ui/ChatScreen.kt:245`、`:528`），个人页预览来自手机帧（`A/personal/PersonalRuntime.kt:106`，`A/ui/PersonalAgentScreen.kt:493`）。

建议只在助手气泡识别完整 superline-card 标记，按 ID 拉卡，Compose Canvas 曲线配文本摘要；卡片其余类型走布局与原生按钮。内嵌 WebView 需每气泡协调高度、滚动、来源和交互授权，服务端只约定 JSON（`08 §32`），全屏网页仍用于 M6。依赖 M3、M4；推测 400–650 行，风险在一行围栏不是普通 CommonMark 块、流式半截、重组重复拉取和把历史卡误作授权。

## M9　服务端拥有“今天”

主对话用 System.currentTimeMillis + 系统时区，system 同时含当前当地时间和最后消息时间（`C/personal/PersonalAgent.kt:89`、`:119`、`:331`）；任务每步 runtimeState 也塞 Local time（`C/agent/AgentLoop.kt:834`，`C/agent/ContextBuilder.kt:158`、`:171`）。建议共用 ServerClock，主轮次/任务提示取得 `08 §17` 的 today、server_time（+08:00），把消息发送时间标作历史；超时、调度、elapsed 和排序仍用本机时钟。依赖 M3，推测 70–140 行，风险在时间机拨动后旧提示或旧数字被当成现值。

## M10　只读 MCP 直达主对话

`C/personal/PersonalAgent.kt:347` 固定五个工具 delegate_task / revise_task / cancel_task / remember / recall_history，`:168` 计 token，`:193` 调模型，`:203` 去重后走同步 execute（`:284`）。外部 MCP 只在任务装配（`A/task/TaskRun.kt:945`，`C/cap/mcp/McpClient.kt:109`）。协议版本 2025-03-26（`C/cap/mcp/HttpMcpClient.kt:187`）；通用 ToolDef 向模型声明额外 reason，execute 把实际 args 对象原样传输，非 HTTP 层无条件补字段（`C/tool/ToolDef.kt:17`，`C/cap/mcp/McpClient.kt:370`）。长结果默认超过 4,000 字符才尝试保存，没配 resultStore 会报 too_large（同文件 `:93`、`:417`；实际落盘 `A/mcp/ConversationMcpResultStore.kt:20`）。服务端另限 3,500 字符（`04 §46`）。

建议按受管服务器、工具目录、readOnlyHint=true、无破坏/确认标记及 allowedTools 取交集，冻结每轮目录给预算/模型/分派三处共用，execute 改 suspend，通过共享 endpoint 按原名调用；查数每轮现查。依赖 M3、M4 的元数据，M5 的两个本地工具名仍有专门语义。推测 180–310 行，风险是只过滤了展示列表，模型自造的名字仍能被调用，或长握手用掉 10 秒指标。

## M11　内部工具名和进度来源

1. 真正缩名条件是 `mcp_<清洗后的serverId>__<清洗后的toolName>` **总长超过 64 或碰撞**才加摘要（`C/cap/mcp/McpClient.kt:239`、`:247`、`:276`）。默认 MCP id 为 UUID（`A/settings/McpServerStore.kt:49`），36 位 ID 恰好剩 22 位；服务端仍应遵守原名 ≤22（`04 §12`）。动态工具不一定在 knownTools 中；ToolLabels.label 找不到 label 会直接 return tool（`A/ui/ChatViewModel.kt:2351`），步骤与时间线会显示它（`:2174`、`:2233`，`A/ui/RunTimelineViewModel.kt:166`）。建议建受管描述符的模型名→中文 title 映射，老哈希/陌生工具退回“办理中”等本地短语。
2. Running 把 narration/reason/note 当 detail，缺 systemType 就走原文，标题胶囊和任务详情都读它（`A/personal/PersonalRuntime.kt:182`、`:195`，`A/personal/PersonalSystemText.kt:10`，`A/ui/PersonalAgentScreen.kt:519`、`:611`）；普通聊天和悬浮胶囊也有 narration/reason 路径（`A/ui/ChatViewModel.kt:2182`，`A/capsule/CapsuleModel.kt:403`）。建议按状态/事件类型生成患者文案，在显示旧记录时也执行；保留患者要回答的问题、结果与技术记录的原义。此处是源码可达路径，未将实机记录归因于唯一一行。依赖 M1、M2，推测 95–170 行，风险高在共用的 ChatViewModel 和旧事件回放。

## M12　构建事实与容量

| 项 | 本基线及定位 |
|---|---|
| 工具链 | Gradle wrapper 8.11.1（`gradle/wrapper/gradle-wrapper.properties:3`），AGP 8.7.3、Kotlin 2.1.20、Compose BOM 2024.12.01（`gradle/libs.versions.toml:3`）。两个模块均用 JDK 17（`app/build.gradle.kts:97`、`core/build.gradle.kts:11`）。compile/min/target = 36/29/35（`app/build.gradle.kts:16`、`:20`）。 |
| 变体和签名 | 无 productFlavors；debug、release 为 AGP 默认，perf 继承 release 用 debug 签名，logs 继承 perf 加 .logs 并可调试；debug 默认无后缀，只有 -PdevInstall 时 debug/perf 加 .dev（`app/build.gradle.kts:58`、`:66`、`:78`）。脚本未配 release keystore，按该脚本 assembleRelease 需另行正式签名，debug 走默认开发签名。perf/release 请求触发 arm64 与 universal 分包（同文件 `:39`）。 |
| 原生资产 | 已提交 arm64-v8a 的 libproot.so、libproot_loader.so、libmikarun.so，jniLibs 合计约 228 KiB；rootfs.tar.xz 实测 57,957,216 字节。旧式解包、xz 不二次压缩，见 `app/build.gradle.kts:31`、`:47`。正常打包不重编这些程序，没有 externalNativeBuild/CMake 或固定 NDK 任务；重新生产沙箱是另一流程。ML Kit 中英文识别模型随 APK（`app/build.gradle.kts:116`）。 |
| 无 KVM 命令行 | Ubuntu CI 配 Java 17、platform-tools、platforms;android-36、build-tools;35.0.0 后直接运行 `./gradlew :app:assembleDebug`（`.github/workflows/ci.yml:84`、`:93`、`:102`）。打包不用模拟器；connectedDebugAndroidTest 才需要设备。模块单测命令见设计。此次没跑本机或远程编译，依据为源码与 CI 配方。 |
| 下载与资源（推测） | 首次要取 wrapper（约 130 MiB）、SDK 平台/工具（约 150–450 MiB）、Google/Maven/Plugin Portal 的插件、Compose、ML Kit、测试依赖及 protoc / OTel schema（约 0.5–2 GiB，随缓存、平台和任务变动）；见 `settings.gradle.kts:2`、`core/build.gradle.kts:15`、`app/build.gradle.kts:101`。rootfs 与已有原生件随源码，无二次网络下载。Gradle 堆上限 2 GiB（`gradle.properties:1`），推测无模拟器的单构建给 4–6 GiB 可用内存、8–15 GiB 可用磁盘（SDK、缓存、中间产物）；这些不是实测峰值。 |

M12 仅核验基线，源改 0 行，是前置项；风险在缓存冷启动、工具链升级和误取 .dev 包。

## 扩展点、边界与交付顺序

| 原版无需改源码的入口 | 可做和边界 |
|---|---|
| 配置外部 MCP 客户端 | 设置页保存 URL、认证、允许工具、信任级别；任务可调用工具、读取资源与模板。原版不向主对话加新工具，也不解释签发凭证所需的自定义注解（`A/settings/McpServerStore.kt:48`、`:292`，`C/cap/mcp/McpClient.kt:131`）。 |
| 技能插件 | 安装技能包，提供任务知识；manifest 验证拒绝插件 permissions/tools/pages/settings，不能提供原生卡片或消息入口（`A/plugin/PluginManifest.kt:26`、`:39`）。 |
| 手机作为 HTTP/MCP 服务端 | 启用相应模式后本地默认 8765、token 认证；/api/v1/tasks 可提交、查状态和操作任务，也可取导出。是相反方向的接口，不会写 personal/main-v1.json（`A/settings/McpSettings.kt:94`，`A/mcp/McpRuntime.kt:164`，`C/remote/RemoteTaskApi.kt:93`、`:120`、`:273`）。 |
| Intent/定时器 | ACTION_SEND 给普通对话草稿，显式通知 extra 可打开个人页；外部 SCHEDULE 由用户启用，有频率与参数门槛，接着创建调度任务。均没有“伪造患者/助手消息”的参数（`app/src/main/AndroidManifest.xml:138`，`A/ui/MainActivity.kt:416`，`A/task/ExternalSchedule.kt:32`）。 |
| 设置与导出 | 可手填服务商/MCP、从连接页复制客户端配置（`A/settings/ProviderStore.kt:410`、`A/settings/McpServerStore.kt:105`、`A/mcp/McpRuntime.kt:243`），可另行导出任务报告（`A/ui/TaskReportExportMenu.kt:58`）。基线未定位到可给全新安装灌入主模型、密钥、MCP 与开机导航的通用设置导入/导出入口；配置文件与绑定设备的加密材料分开，不能把复制设置目录当首启方案。 |

提交顺序建议为 **A1** M12→M1→M3/模型→M2/M9→M11；**A2** M4 先统一派发与点击，再 M6、M5；**A3** M10 先取得可用读工具，M8 能出卡后接 M7，最后测后台重连和四段完整流程。逐提交边界、接口及验收见同目录 A-DESIGN.md。

## 上游冲突面：最近 30 个 UTC 日

取 2026-10-20 至 2026-11-18（含），固定上游提交 fa7375bc，按单文件路径历史计数，不混入分支报告。复核命令为 `git log --since=2026-10-20T00:00:00Z --until=2026-11-18T23:59:59Z --format=%H fa7375bc -- <文件> | wc -l`。计数是提交次数，不是改动行数；未追踪重命名前的路径。新建 com.superline.* 文件没有此基线历史。

| 需要接钩子的既有文件 | 提交数 |
|---|---:|
| `A/task/TaskRun.kt` | 84 |
| `A/ui/ChatViewModel.kt` | 77 |
| `A/MikaApp.kt` | 65 |
| `app/build.gradle.kts` | 61 |
| `A/ui/MainActivity.kt` | 54 |
| `app/src/main/AndroidManifest.xml` | 44 |
| `A/ui/ChatDrawer.kt` | 40 |
| `A/settings/ProviderStore.kt` | 36 |
| `C/agent/AgentLoop.kt` | 35 |
| `A/task/TaskService.kt` | 33 |
| `A/settings/McpServerStore.kt` | 8 |
| `C/cap/mcp/McpClient.kt` | 8 |
| `A/ui/PersonalAgentScreen.kt` | 6 |
| `C/personal/PersonalAgent.kt` | 6 |
| `A/personal/PersonalRuntime.kt` | 5 |
| `A/ui/MarkdownText.kt` | 4 |
| `A/ui/MarkdownModel.kt` | 3 |
| `C/cap/mcp/McpProtocol.kt` | 3 |

其中 `A/task/TaskRun.kt`（84 次）、`A/ui/ChatViewModel.kt`（77 次）、`A/MikaApp.kt`（65 次） 应指定同一人合并小钩子，先合 A1 的装配，再合 A2/A3。次数少的确认与持久化代码仍要做行为复审。

<details><summary>全部定位文件按提交次数排序（含资源与品牌字面量候选）</summary>

同一计数同列；R 下同一资源文件以“文件名（目录）”合并，相当于每个 R/目录/文件名单独一项。技术记录、第三方署名等候选在判定无需改动后可划去。

| 提交数 | 路径 |
|---:|---|
| 84 | `A/task/TaskRun.kt` |
| 77 | `A/ui/ChatViewModel.kt` |
| 72 | `A/ui/ChatScreen.kt` |
| 65 | `A/MikaApp.kt` |
| 61 | `app/build.gradle.kts` |
| 54 | `A/ui/MainActivity.kt` |
| 46 | `strings_chat.xml`（values-zh, values） |
| 44 | `app/src/main/AndroidManifest.xml` |
| 42 | `strings_chat.xml`（values-b+zh+Hant）、`strings_settings.xml`（values） |
| 40 | `A/ui/ChatDrawer.kt`、`strings_settings.xml`（values-zh） |
| 36 | `A/settings/ProviderStore.kt`、`strings_chat.xml`（values-in） |
| 35 | `A/cap/phone/a11y/AndroidScreen.kt`、`A/settings/FeatureFlags.kt`、`C/agent/AgentLoop.kt`、`strings_chat.xml`（values-es, values-ja, values-ko, values-pt, values-ru）、`strings_settings.xml`（values-b+zh+Hant） |
| 34 | `A/cap/phone/shell/ShellService.kt` |
| 33 | `A/task/TaskService.kt` |
| 31 | `strings_chat.xml`（values-ar） |
| 29 | `core/src/main/resources/prompts/feedback/tools.md` |
| 26 | `A/capsule/CapsuleController.kt` |
| 23 | `A/ui/ChatCopy.kt`、`strings_settings.xml`（values-es, values-in, values-ja, values-ko, values-pt, values-ru） |
| 22 | `A/browser/UserBrowser.kt` |
| 21 | `strings_chat.xml`（values-fa） |
| 19 | `A/ui/BrowserScreen.kt`、`C/agent/StopRules.kt`、`strings_models.xml`（values-zh, values） |
| 18 | `A/capsule/CapsuleCardContent.kt`、`C/model/OpenAiCompatModel.kt`、`strings_about.xml`（values-zh, values） |
| 17 | `strings.xml`（values） |
| 16 | `A/about/Diagnostics.kt`、`strings_phone.xml`（values-zh, values）、`strings_setup.xml`（values-zh, values）、`strings_task.xml`（values-zh, values） |
| 15 | `strings_models.xml`（values-b+zh+Hant） |
| 14 | `A/ui/AboutScreen.kt`、`strings_task.xml`（values-b+zh+Hant） |
| 13 | `A/ui/RunTimelineViewModel.kt`、`strings_about.xml`（values-b+zh+Hant）、`strings_tools.xml`（values-zh, values） |
| 12 | `A/calls/CallRuntime.kt`、`A/capsule/CapsuleModel.kt`、`A/task/TriggerRuntime.kt`、`C/general/MemoryTools.kt`、`strings_browser.xml`（values-b+zh+Hant, values-zh, values）、`strings_settings.xml`（values-ar） |
| 11 | `A/cap/phone/a11y/OverlayHost.kt`、`A/cap/phone/setup/BuiltinShellManager.kt`、`A/ui/RunTimelineScreen.kt`、`strings_browser.xml`（values-ar, values-es, values-in, values-ja, values-ko, values-pt, values-ru）、`strings_plans.xml`（values-zh, values）、`strings_tools.xml`（values-b+zh+Hant） |
| 10 | `A/cap/phone/a11y/ScreenAccessibility.kt`、`A/cap/web/WebTab.kt`、`A/mcp/McpRuntime.kt`、`A/settings/ProviderPresets.kt`、`C/cap/mcp/HttpMcpClient.kt`、`core/src/main/resources/prompts/capabilities/phone.md`、`strings.xml`（values-zh）、`strings_phone.xml`（values-b+zh+Hant）、`strings_plans.xml`（values-ar, values-b+zh+Hant, values-es, values-in, values-ja, values-ko, values-pt, values-ru）、`strings_settings.xml`（values-fa）、`strings_voice.xml`（values-b+zh+Hant, values-zh, values） |
| 9 | `A/about/MikaLinks.kt`、`A/cap/sandbox/AndroidSandbox.kt`、`A/selfcheck/AndroidSelfCheck.kt`、`A/ui/LicensesScreen.kt`、`A/ui/McpScreen.kt`、`core/build.gradle.kts`、`C/agent/Conversation.kt`、`strings_about.xml`（values-es, values-in, values-ja, values-ko, values-pt, values-ru）、`strings_memory.xml`（values-zh, values） |
| 8 | `A/device/AndroidDeviceAccess.kt`、`A/settings/McpServerStore.kt`、`A/settings/SystemStatusMonitor.kt`、`A/voice/SpeechChoice.kt`、`C/action/ActionExecutor.kt`、`C/agent/ContextBuilder.kt`、`C/cap/mcp/McpClient.kt`、`C/mcp/McpTaskTools.kt`、`C/shell/HelperHandoff.kt`、`core/src/main/resources/prompts/system/principles.md`、`licenses/THIRD_PARTY_NOTICES.md`、`strings.xml`（values-b+zh+Hant）、`strings_about.xml`（values-ar）、`strings_mcp.xml`（values-zh, values）、`strings_setup.xml`（values-b+zh+Hant） |
| 7 | `A/about/UpdateChecker.kt`、`A/cap/phone/shell/HelperHub.kt`、`A/cap/sandbox/ProcRunner.kt`、`A/capsule/CapsuleContent.kt`、`C/cap/mcp/LegacySseMcpClient.kt`、`C/remote/RemoteTasks.kt`、`core/src/main/resources/prompts/feedback/loop.md`、`strings.xml`（values-es, values-in, values-ja, values-ko, values-pt, values-ru）、`strings_memory.xml`（values-b+zh+Hant）、`strings_status.xml`（values-zh, values）、`strings_tools.xml`（values-ar, values-es, values-in, values-ja, values-ko, values-pt, values-ru） |
| 6 | `A/calls/CallService.kt`、`A/capsule/CapsuleCardModel.kt`、`A/task/RemoteTaskHub.kt`、`A/ui/PersonalAgentScreen.kt`、`C/personal/PersonalAgent.kt`、`strings_mcp.xml`（values-b+zh+Hant）、`strings_phone.xml`（values-es, values-in, values-ja, values-ko, values-pt, values-ru）、`strings_plans.xml`（values-fa）、`strings_status.xml`（values-b+zh+Hant）、`strings_voice.xml`（values-ar, values-es, values-in, values-ja, values-ko, values-pt, values-ru） |
| 5 | `A/about/ApkUpdater.kt`、`A/about/QrImage.kt`、`A/about/Releases.kt`、`A/calls/CallHistory.kt`、`A/cap/phone/setup/PairingCoordinator.kt`、`A/cap/phone/shell/HelperProcess.kt`、`A/cap/web/WebScreen.kt`、`A/cap/web/WebStack.kt`、`A/personal/PersonalRuntime.kt`、`A/ui/BrowserPageAsk.kt`、`A/ui/MessageMenu.kt`、`A/wechat/WechatChannel.kt`、`R/xml/locales_config.xml`、`C/action/ActionOutcome.kt`、`C/cap/web/ReadScript.kt`、`C/gate/ConfirmationGate.kt`、`C/run/Channel.kt`、`C/search/SearchHttp.kt`、`C/shell/RecoveryPermissions.kt`、`gradle/libs.versions.toml`、`strings.xml`（values-ar）、`strings_memory.xml`（values-ar, values-es, values-in, values-ja, values-ko, values-pt, values-ru）、`strings_models.xml`（values-es, values-in, values-ja, values-ko, values-pt, values-ru）、`strings_phone.xml`（values-ar）、`strings_task.xml`（values-ar, values-es, values-in, values-ja, values-ko, values-pt, values-ru）、`strings_tools.xml`（values-fa） |
| 4 | `C/action/ConfirmDecision.kt`、 `.github/workflows/ci.yml`、`A/calls/CallSettings.kt`、`A/calls/CallSummaryGenerator.kt`、`A/cap/phone/setup/PairingNotifier.kt`、`A/cap/phone/shell/DeviceUnlockInput.kt`、`A/cap/phone/shell/DisplayOrientationWatch.kt`、`A/cap/sandbox/Attachments.kt`、`A/cap/sandbox/RootfsInstaller.kt`、`A/confirm/ConfirmationNotifier.kt`、`A/mcp/McpService.kt`、`A/record/RunStore.kt`、`A/task/FileOutboxStore.kt`、`A/task/FileRunStateStore.kt`、`A/terminal/TerminalSession.kt`、`A/ui/MarkdownText.kt`、`A/ui/RunTraceSection.kt`、`A/wechat/WechatRuntime.kt`、`C/cap/mcp/StdioMcpClient.kt`、`C/cap/sandbox/SandboxTools.kt`、`C/chatgpt/ChatGptAuth.kt`、`C/general/ScheduleTask.kt`、`C/remote/RemoteEndpoints.kt`、`C/remote/RemoteTaskApi.kt`、`C/replay/Replayer.kt`、`core/src/main/resources/prompts/capabilities/web.md`、`strings_about.xml`（values-fa）、`strings_calls.xml`（values-b+zh+Hant, values-zh, values）、`strings_memory.xml`（values-fa）、`strings_models.xml`（values-ar）、`strings_voice.xml`（values-fa） |
| 3 | `A/about/AutomaticUpdates.kt`、`A/browser/SearchEngine.kt`、`A/calls/CallPolicy.kt`、`A/calls/CallStandbyService.kt`、`A/calls/VolcRealtimeClient.kt`、`A/cap/phone/setup/RestoreWishSync.kt`、`A/cap/phone/shell/AppsAfterTask.kt`、`A/cap/phone/shell/SystemIntents.kt`、`A/cap/web/WebTabPool.kt`、`A/cap/web/cdp/WebDevtools.kt`、`A/memory/MemoryRuntime.kt`、`A/settings/ChatGptSignInService.kt`、`A/settings/McpSettings.kt`、`A/settings/WebSearchSettings.kt`、`A/task/KeepAwake.kt`、`A/task/TaskRecovery.kt`、`A/ui/MarkdownModel.kt`、`A/ui/RelaySection.kt`、`C/action/Approval.kt`、`C/cap/mcp/McpProtocol.kt`、`C/mcp/McpRpc.kt`、`C/proactive/NoticeFilter.kt`、`C/selfcheck/SelfCheckReport.kt`、`C/teach/Teach.kt`、`C/workspace/WorkspaceFileGate.kt`、`core/src/main/resources/prompts/capabilities/general.md`、`core/src/main/resources/skills/configure-mika/SKILL.md`、`strings.xml`（values-fa）、`strings_calls.xml`（values-ar, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru）、`strings_developer.xml`（values-ar, values-b+zh+Hant, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_mcp.xml`（values-ar, values-es, values-in, values-ja, values-ko, values-pt, values-ru）、`strings_sandbox.xml`（values-ar, values-b+zh+Hant, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_self.xml`（values-ar, values-b+zh+Hant, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_setup.xml`（values-es, values-in, values-ja, values-ko, values-pt, values-ru）、`strings_status.xml`（values-ar, values-es, values-in, values-ja, values-ko, values-pt, values-ru）、`strings_task.xml`（values-fa）、`strings_teach.xml`（values-ar, values-b+zh+Hant, values-es, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_wechat.xml`（values-ar, values-b+zh+Hant, values-es, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values） |
| 2 | `app/src/main/cpp/mikarun/mikarun.c`、`A/calls/CallVoiceProfiles.kt`、`A/calls/MikaInCallService.kt`、`A/cap/phone/a11y/MainScreenCapture.kt`、`A/cap/phone/setup/PairingCodeReader.kt`、`A/cap/phone/setup/UsbStartScript.kt`、`A/cap/phone/shell/MainScreenWatch.kt`、`A/cap/phone/shell/ShellCallAudio.kt`、`A/cap/phone/shell/adb/AndroidAdb.kt`、`A/cap/root/RootCommands.kt`、`A/cap/sandbox/ShareExporter.kt`、`A/cap/web/WebDownloads.kt`、`A/cap/web/WebHost.kt`、`A/cap/web/WebProxy.kt`、`A/mcp/McpModes.kt`、`A/personal/PersonalSystemText.kt`、`A/proactive/ProactiveRuntime.kt`、`A/proactive/TopicPoolFile.kt`、`A/self/AndroidSelfPort.kt`、`A/self/SelfUi.kt`、`A/teach/TeachNotifier.kt`、`A/wechat/WechatService.kt`、`R/xml/network_security_config.xml`、`C/adb/AdbIdentity.kt`、`C/assembly/McpClientProvider.kt`、`C/cap/mcp/McpOAuth.kt`、`C/cap/sandbox/SandboxCapability.kt`、`C/cap/sandbox/SandboxGroup.kt`、`C/cap/web/BrowserScript.kt`、`C/knowledge/ChannelAdvisor.kt`、`C/knowledge/ScriptManifest.kt`、`C/knowledge/SiteCommands.kt`、`C/mcp/McpDeviceTools.kt`、`C/mcp/McpUsb.kt`、`C/model/ClientHeaders.kt`、`C/oauth/OpenRouterAuth.kt`、`C/remote/RelayClient.kt`、`C/tool/ToolDef.kt`、`C/trace/RunTrace.kt`、`C/uistate/DwellStop.kt`、`C/workspace/SandboxPaths.kt`、`core/src/main/resources/prompts/capabilities/channels.md`、`core/src/main/resources/prompts/capabilities/handover.md`、`core/src/main/resources/prompts/capabilities/sandbox.md`、`core/src/main/resources/prompts/roles/teach_skill.md`、`core/src/main/resources/prompts/tools/memory_search.md`、`core/src/main/resources/prompts/tools/share_file.md`、`strings_calls_workspace.xml`（values-ar, values-b+zh+Hant, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_capsule.xml`（values-ar, values-b+zh+Hant, values-es, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_capsule_controls.xml`（values-ar, values-b+zh+Hant, values-es, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_metrics.xml`（values-ar, values-b+zh+Hant, values-es, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_models.xml`（values-fa）、`strings_proactive.xml`（values-ar, values-b+zh+Hant, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_proactive_learn.xml`（values-ar, values-b+zh+Hant, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_recovery.xml`（values-b+zh+Hant, values-zh, values）、`strings_relay.xml`（values-b+zh+Hant, values-zh, values）、`strings_selfcheck.xml`（values-b+zh+Hant, values-es, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_setup.xml`（values-ar, values-fa）、`strings_usage.xml`（values-ar, values-b+zh+Hant, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_web.xml`（values-b+zh+Hant, values-zh, values）、`strings_wechat.xml`（values-fa） |
| 1 | `LICENSE`、`NOTICE`、`app/src/main/assets/sandbox/mika`、`app/src/main/assets/selfcheck/page-ar.html`、`app/src/main/assets/selfcheck/page.html`、`app/src/main/assets/terminal/main.js`、`app/src/main/baseline-prof.txt`、`A/about/ApkIntegrity.kt`、`A/browser/AuthenticatedBrowserDownloads.kt`、`A/calls/CallTelecomAccess.kt`、`A/calls/instructions/CallInstructionStore.kt`、`A/cap/phone/setup/RootShell.kt`、`A/cap/sandbox/SandboxBridge.kt`、`A/cap/web/LoginProbe.kt`、`A/cap/web/PageKeeper.kt`、`A/cap/web/WebHandover.kt`、`A/cap/web/cdp/NetworkTracker.kt`、`A/cap/web/cdp/PageScriptRunner.kt`、`A/cap/web/cdp/TargetMatch.kt`、`A/chat/AttachFilesProvider.kt`、`A/mcp/ConversationMcpResultStore.kt`、`A/memory/EncryptedMemoryFile.kt`、`A/plugin/PluginManifest.kt`、`A/proactive/ContactPoolFile.kt`、`A/proactive/DigestFile.kt`、`A/proactive/NoticeHintList.kt`、`A/proactive/NoticeJournalFile.kt`、`A/settings/DecisionSettings.kt`、`A/settings/DeviceDirectoryStore.kt`、`A/settings/KeyCipher.kt`、`A/settings/NetProxyStore.kt`、`A/settings/SmsLoginSettings.kt`、`A/task/ExternalSchedule.kt`、`A/ui/DeviceDirectoriesScreen.kt`、`A/ui/Onboarding.kt`、`A/ui/TaskReportExportMenu.kt`、`A/ui/UsageAllowance.kt`、`A/ui/components/Logo.kt`、`A/ui/terminal/TerminalWebView.kt`、`R/drawable-nodpi/mika_launcher_art.png`、`R/drawable/ic_notification.xml`、`R/mipmap-anydpi-v26/ic_launcher.xml`、`R/xml/update_files.xml`、`C/agent/AttachedPage.kt`、`C/cap/phone/PhoneAdvancedTools.kt`、`C/cap/web/ElementProbe.kt`、`C/cap/web/PageScripts.kt`、`C/cap/web/WebScriptTool.kt`、`C/eval/EvalReport.kt`、`C/export/ExportDocumentBuilder.kt`、`C/export/ExportLabels.kt`、`C/export/ExportManifest.kt`、`C/export/json/JsonExportBackend.kt`、`C/export/markdown/MarkdownExportBackend.kt`、`C/general/NoticesRead.kt`、`C/mcp/McpCallTools.kt`、`C/proactive/ObservedContext.kt`、`C/self/SelfTools.kt`、`C/shell/RootCommandSession.kt`、`C/trace/TraceFiles.kt`、`core/src/main/resources/prompts/capabilities/root.md`、`core/src/main/resources/prompts/entries/web_navigate.md`、`core/src/main/resources/prompts/roles/intent_decision.md`、`core/src/main/resources/prompts/system/identity.md`、`core/src/main/resources/prompts/tools/history_read.md`、`core/src/main/resources/prompts/tools/knowledge_search.md`、`core/src/main/resources/prompts/tools/mika_favorites.md`、`core/src/main/resources/prompts/tools/mika_login_site.md`、`core/src/main/resources/prompts/tools/mika_notify.md`、`core/src/main/resources/prompts/tools/mika_open_file.md`、`core/src/main/resources/prompts/tools/mika_open_screen.md`、`core/src/main/resources/prompts/tools/mika_sites.md`、`core/src/main/resources/prompts/tools/mika_status.md`、`core/src/main/resources/prompts/tools/mika_user_page.md`、`core/src/main/resources/prompts/tools/notices_read.md`、`core/src/main/resources/prompts/tools/phone_scroll.md`、`core/src/main/resources/prompts/tools/phone_set_alarm.md`、`core/src/main/resources/prompts/tools/phone_system_command.md`、`core/src/main/resources/prompts/tools/read_file.md`、`core/src/main/resources/prompts/tools/run_command.md`、`core/src/main/resources/prompts/tools/search_files.md`、`core/src/main/resources/prompts/tools/settings_list.md`、`core/src/main/resources/prompts/tools/settings_set.md`、`core/src/main/resources/prompts/tools/web_navigate.md`、`core/src/main/resources/prompts/tools/web_script.md`、`core/src/main/resources/skills/documents/scripts/extract_pdf.py`、`gradle.properties`、`gradle/wrapper/gradle-wrapper.properties`、`settings.gradle.kts`、`strings_appaccess.xml`（values-ar, values-b+zh+Hant, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_browser.xml`（values-fa）、`strings_call_helper.xml`（values-ar, values-b+zh+Hant, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_calls_locked_dial.xml`（values-b+zh+Hant, values-fa, values-zh, values）、`strings_capsule.xml`（values-fa）、`strings_capsule_controls.xml`（values-fa）、`strings_device_directories.xml`（values-ar, values-b+zh+Hant, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_export.xml`（values-ar, values-b+zh+Hant, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_jev.xml`（values-ar, values-es, values-fa, values-in, values-pt, values-ru, values）、`strings_mcp.xml`（values-fa）、`strings_metrics.xml`（values-fa）、`strings_phone.xml`（values-fa）、`strings_plugins.xml`（values-ar, values-b+zh+Hant, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_recovery.xml`（values-ar, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru）、`strings_relay.xml`（values-ar, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru）、`strings_selfcheck.xml`（values-ar, values-fa）、`strings_sms_login.xml`（values-b+zh+Hant, values-es, values-in, values-pt, values-ru, values-zh, values）、`strings_status.xml`（values-fa）、`strings_teach.xml`（values-fa）、`strings_viewer.xml`（values-ar, values-b+zh+Hant, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru, values-zh, values）、`strings_web.xml`（values-ar, values-es, values-fa, values-in, values-ja, values-ko, values-pt, values-ru） |

</details>

## M1 附录一　可见字符串资源逐键定位

按 XML 元素实际文本扫描（含复数、数组、外语音译），跳过注释与资源键本身。下表每个单元格是该键在相应目录的元素起始行；短横线表示该译文中没有直接命中，也可能由默认资源回退。Android 资源目录前缀均为 `R/`。保留格式参数、数量和转义；例如旧“没有自己的服务器”的隐私说明须按新模型和记忆链路重写（`R/values-zh/strings_about.xml:35`）。

涉及 294 个“文件名 + 资源键”及 3041 个带旧称的资源定义。目录顺序为 `values`、`values-zh`、`values-b+zh+Hant`、`values-ar`、`values-es`、`values-fa`、`values-in`、`values-ja`、`values-ko`、`values-pt`、`values-ru`。

### strings.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `app_name` | 20 | – | – | – | – | – | – | – | – | – | – |
| `a11y_service_description` | 21 | 3 | 3 | 3 | 3 | 4 | 3 | 3 | 3 | 3 | 3 |
| `takeover_move_back_failed` | 33 | 15 | 15 | 15 | 15 | 16 | 15 | 15 | 15 | 15 | 15 |
| `no_answer_note` | 40 | – | 22 | 22 | 22 | 23 | 22 | 22 | 22 | 22 | 22 |
| `input_too_late` | 41 | 23 | 23 | 23 | 23 | 24 | 23 | 23 | 23 | 23 | 23 |
| `terminal_task_running` | 148 | 130 | 130 | 130 | 130 | 131 | 130 | 130 | 130 | 130 | 130 |

### strings_about.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `about_group_sheet_sub` | 24 | 24 | 24 | 24 | 24 | 24 | 24 | 24 | 24 | 24 | 24 |
| `about_data_note` | 35 | 35 | 35 | 35 | 35 | 35 | 35 | 35 | 35 | 35 | 35 |
| `about_update_install_hint` | 48 | 48 | 68 | 48 | 48 | 48 | 48 | 48 | 48 | 48 | 48 |
| `about_update_not_newer` | 51 | 51 | 71 | 51 | 51 | 51 | 51 | 51 | 51 | 51 | 51 |
| `about_update_bad_signer` | 52 | 52 | 72 | 52 | 52 | 52 | 52 | 52 | 52 | 52 | 52 |
| `issue_body` | 62 | 62 | 49 | 62 | 62 | 62 | 62 | 62 | 62 | 62 | 62 |
| `about_auto_update_detail` | 74 | – | – | – | – | 76 | – | – | – | – | – |
| `about_auto_update_ready` | 76 | 76 | 76 | 76 | 76 | 79 | 76 | 76 | 76 | 76 | 76 |
| `about_auto_update_confirm_title` | 77 | 77 | 77 | 77 | 77 | 74 | 77 | 77 | 77 | 77 | 77 |

### strings_appaccess.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `appaccess_intro` | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 |
| `appaccess_recommend_body` | 26 | 26 | 26 | 24 | 26 | 26 | 26 | 26 | 26 | 26 | 26 |
| `appaccess_send_body` | – | – | – | – | – | – | – | – | – | – | 21 |

### strings_browser.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `browser_logged_in` | 49 | 48 | 48 | 53 | 50 | 49 | 48 | 48 | 48 | 50 | 51 |
| `browser_login_for_mika` | 59 | 58 | 58 | 63 | 60 | 59 | 58 | 58 | 58 | 60 | 61 |
| `browser_login_for_mika_sub` | 60 | 59 | 59 | 64 | 61 | 60 | 59 | 59 | 59 | 61 | 62 |
| `browser_login_legend` | 85 | 84 | 84 | 89 | 86 | 85 | 84 | 84 | 84 | 86 | 87 |
| `browser_clear_site_data_sub` | 115 | 114 | 114 | 119 | 116 | 115 | 114 | 114 | 114 | 116 | 117 |
| `browser_ask_hint` | 123 | 122 | 122 | 127 | 124 | 123 | 122 | 122 | 122 | 124 | 125 |
| `browser_ask_menu` | 127 | 126 | 126 | 131 | 128 | 127 | 126 | 126 | 126 | 128 | 129 |
| `browser_ask_paused` | 130 | 129 | 129 | 134 | 131 | 130 | 129 | 129 | 129 | 131 | 132 |
| `browser_ask_paused_hint` | 132 | 131 | 131 | 136 | 133 | 132 | 131 | 131 | 131 | 133 | 134 |

### strings_call_helper.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `calls_helper_setup_title` | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 |
| `calls_helper_setup_intro` | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 |
| `calls_helper_wireless_debugging_body` | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 |
| `calls_helper_connect_body` | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 |
| `calls_helper_pairing_done` | 27 | 27 | 27 | 27 | 27 | 27 | 27 | 27 | 27 | 27 | 27 |
| `calls_helper_pairing_problem` | 28 | 28 | 28 | 28 | 28 | 28 | 28 | 28 | 28 | 28 | 28 |

### strings_calls.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `calls_setup_shell` | 93 | 93 | 93 | 93 | 93 | 93 | 93 | 93 | 93 | 93 | 93 |

### strings_calls_locked_dial.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `calls_task_dial_locked_note` | 5 | 5 | 5 | – | – | 5 | – | – | – | – | – |

### strings_calls_workspace.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `calls_task_confirm_note` | 15 | 15 | 15 | 15 | 15 | 15 | 15 | 15 | 15 | 15 | 15 |

### strings_capsule.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `card_see_process` | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 |
| `card_back_to_mika` | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 |
| `card_zoom_hint` | 10 | 10 | 10 | 10 | 10 | 10 | 10 | 10 | 10 | 10 | 10 |
| `card_hint_answer` | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 |
| `capsule_talk` | 27 | 26 | 26 | 31 | 28 | 27 | 26 | 26 | 26 | 28 | 29 |
| `capsule_desc_running` | 30 | 29 | 29 | 34 | 31 | 30 | 29 | 29 | 29 | 31 | 32 |
| `capsule_desc_other` | 31 | 30 | 30 | 35 | 32 | 31 | 30 | 30 | 30 | 32 | 33 |
| `capsule_asks` | 40 | 39 | 39 | 44 | 41 | 40 | 39 | 39 | 39 | 41 | 42 |

### strings_capsule_controls.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `capsule_tile_label` | 6 | 6 | 6 | 6 | 6 | 6 | 6 | 6 | 6 | 6 | 6 |
| `capsule_tile_setup` | 8 | 8 | 8 | 8 | 8 | 8 | 8 | 8 | 8 | 8 | 8 |

### strings_chat.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `chat_empty_prompt` | 8 | 8 | 8 | 8 | 8 | 8 | 8 | 8 | 8 | 8 | 8 |
| `chat_example_github_star` | 9 | 9 | 9 | 9 | 9 | 236 | 9 | 9 | 9 | 9 | 9 |
| `chat_placeholder_answer` | 55 | 54 | 54 | 59 | 56 | 29 | 54 | 54 | 54 | 56 | 57 |
| `chat_unlock_body` | 66 | – | – | 70 | 67 | 40 | 65 | 65 | 65 | 67 | 68 |
| `step_declined_not_requested` | 178 | – | – | – | – | – | – | – | – | – | – |
| `attach_recent_partial` | 192 | 181 | 181 | 236 | 203 | 159 | 181 | 181 | 181 | 203 | 214 |
| `attach_need_access` | 196 | 185 | 185 | 240 | 207 | 163 | 185 | 185 | 185 | 207 | 218 |
| `screen_camera` | 217 | 205 | 205 | 265 | 229 | 184 | 205 | 205 | 205 | 229 | 241 |
| `screen_send` | 219 | 207 | 207 | 267 | 231 | 186 | 207 | 207 | 207 | 231 | 243 |
| `pip_screen` | 220 | 208 | 208 | 268 | 232 | 187 | 208 | 208 | 208 | 232 | 244 |
| `chat_quoting_mika` | 249 | 237 | 237 | 299 | 261 | 208 | 237 | 237 | 237 | 261 | 273 |
| `chat_example_group_summary` | – | 11 | 11 | – | – | – | – | – | – | – | – |

### strings_developer.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `dev_group` | 19 | – | – | 19 | 19 | 19 | 19 | 19 | 19 | 19 | 19 |
| `dev_autonomy_sub` | 21 | 21 | 21 | 21 | 21 | 21 | 21 | – | – | 21 | 21 |
| `dev_note` | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 |
| `dev_grounding_sub` | 24 | – | – | 24 | 24 | 24 | 24 | 24 | 24 | 24 | 24 |
| `dev_device_files_sub` | 31 | 31 | 31 | 31 | 31 | 31 | 31 | 31 | 31 | 31 | 31 |

### strings_device_directories.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `device_dirs_explanation` | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 |
| `device_dirs_entry_sub` | 27 | 27 | 27 | 27 | 27 | 27 | 27 | 27 | 27 | 27 | 27 |
| `device_dirs_source_mika` | 30 | 30 | 30 | 30 | 30 | 30 | 30 | 30 | 30 | 30 | 30 |

### strings_export.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `export_filename_fallback` | 29 | 29 | 29 | 29 | 29 | 30 | 29 | 29 | 29 | 29 | 29 |
| `export_label_mika` | 32 | 32 | 31 | 31 | 31 | 32 | 31 | 31 | 31 | 31 | 31 |

### strings_jev.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `jev_privacy` | 6 | – | – | 6 | 6 | 6 | 6 | – | – | 6 | 6 |

### strings_mcp.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `mcp_cli_install_prompt` | 46 | 46 | 46 | 46 | 46 | 40 | 46 | 46 | 46 | 46 | 46 |
| `mcp_usb_client_instructions` | 59 | 59 | 59 | 59 | 59 | 53 | 59 | 59 | 59 | 59 | 59 |

### strings_memory.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `memory_unreadable` | 13 | – | – | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 |
| `memory_use_sub` | 25 | – | – | 25 | 25 | 25 | 25 | 25 | 25 | 25 | 25 |
| `memory_infer` | 28 | 28 | 28 | 28 | 28 | 28 | 28 | 28 | 28 | 28 | 28 |
| `memory_learn_sub` | 31 | – | – | 31 | 31 | 31 | 31 | 31 | 31 | 31 | 31 |
| `skill_unknown_tool` | 59 | 59 | 59 | 59 | 59 | 59 | 59 | 59 | 59 | 59 | 59 |
| `memory_inferred` | 64 | 64 | 64 | 64 | 64 | 64 | 64 | 64 | 64 | 64 | 64 |
| `memory_infer_sub` | – | – | – | – | – | – | – | 29 | 29 | – | 29 |

### strings_metrics.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `metrics_empty` | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 |
| `metrics_note` | 10 | 10 | 10 | 10 | 10 | 10 | 10 | 10 | 10 | 10 | 10 |

### strings_models.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `role_vision_hint` | 71 | – | – | 64 | 64 | 64 | 64 | 64 | 64 | 64 | 64 |
| `chatgpt_use_plan_body` | 101 | 97 | 97 | 110 | 98 | 94 | 89 | 90 | 89 | 97 | 102 |
| `chatgpt_waiting` | 103 | 99 | 99 | 112 | 100 | 96 | 91 | 92 | 91 | 99 | 104 |
| `chatgpt_revoke_unconfirmed` | 114 | 110 | 110 | 123 | 111 | 107 | 102 | 103 | 102 | 110 | 115 |
| `chatgpt_fail_no_client` | 117 | 113 | 113 | 126 | 114 | 110 | 105 | 106 | 105 | 113 | 118 |
| `chatgpt_fail_no_plan` | 124 | 120 | 120 | 133 | 121 | 117 | 112 | 113 | 112 | 120 | 125 |
| `chatgpt_page_title` | 126 | 122 | 122 | 135 | 123 | 119 | 114 | 115 | 114 | 122 | 127 |
| `chatgpt_page_done` | 127 | 123 | 123 | 136 | 124 | 120 | 115 | 116 | 115 | 123 | 128 |
| `chatgpt_page_back` | 130 | 126 | 126 | 139 | 127 | 123 | 118 | 119 | 118 | 126 | 131 |
| `signin_xai_body` | 159 | 156 | 155 | 168 | 156 | 152 | 147 | 148 | 147 | 155 | 160 |
| `signin_xai_risk` | 160 | 157 | 156 | 169 | 157 | 153 | 148 | 149 | 148 | 156 | 161 |
| `signin_openrouter_body` | 169 | 166 | 165 | 178 | 166 | 162 | 157 | 158 | 157 | 165 | 170 |
| `signin_openrouter_waiting` | 172 | 169 | 168 | 181 | 169 | 165 | 160 | 161 | 160 | 168 | 173 |
| `signin_openrouter_signed_in_note` | 174 | 171 | 170 | 183 | 171 | 167 | 162 | 163 | 162 | 170 | 175 |
| `signin_set_main_note` | 177 | 174 | 173 | 186 | 174 | 170 | 165 | 166 | 165 | 173 | 178 |
| `chatgpt_welcome_body` | – | 101 | 101 | – | – | – | – | – | – | – | – |

### strings_phone.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `phone_intro` | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 |
| `phone_skip_note` | 7 | – | – | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 |
| `phone_step_usb_body` | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 |
| `phone_step_a11y` | 19 | 19 | 19 | 19 | 19 | 19 | 19 | 19 | 19 | 19 | 19 |
| `phone_step_a11y_body` | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 |
| `phone_step_a11y_brief` | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 |
| `phone_step_connect_body` | 32 | 32 | 32 | 32 | 32 | 32 | 32 | 32 | 32 | 32 | 32 |
| `phone_a11y_skip` | 35 | 35 | 35 | 35 | 35 | 35 | 35 | 35 | 35 | 35 | 35 |
| `phone_auto_read` | 38 | 38 | 38 | 38 | 38 | 38 | 38 | 38 | 38 | 38 | 38 |
| `phone_suspect_dev` | 43 | 43 | 43 | 43 | 43 | 43 | 43 | 43 | 43 | 43 | 43 |
| `phone_suspect_wireless_off` | 44 | 44 | 44 | 44 | 44 | – | 44 | 44 | 44 | 44 | 44 |
| `phone_suspect_wireless_unreadable` | 45 | – | – | 45 | 45 | 45 | 45 | 45 | 45 | 45 | 45 |
| `phone_need_notif` | 48 | 48 | 48 | 48 | 48 | 48 | 48 | 48 | 48 | 48 | 48 |
| `phone_port_hint` | 54 | 54 | 54 | 54 | 54 | 54 | 54 | 54 | 54 | 54 | 54 |
| `phone_success_note` | 60 | – | – | 60 | 60 | 60 | 60 | 60 | 60 | 60 | 60 |
| `phone_start_using` | 61 | – | – | 61 | 61 | 61 | 61 | 61 | 61 | 61 | 61 |
| `fail_no_wifi_body` | 68 | 68 | 68 | 68 | 68 | 68 | 68 | 68 | – | 68 | 68 |
| `fail_wifi_not_allowed_body` | 70 | 70 | 70 | 70 | 70 | 70 | 70 | 70 | 70 | 70 | 70 |
| `fail_not_local_body` | 74 | 74 | 74 | 74 | 74 | 74 | 74 | 74 | 74 | 74 | 74 |
| `fail_key_unreadable_body` | 78 | 78 | 78 | 78 | 78 | 78 | 78 | 78 | 78 | 78 | 78 |
| `phone_usage_note` | 89 | 89 | 89 | 89 | 89 | 89 | 89 | 89 | 89 | 89 | 89 |
| `phone_unpair_body` | 104 | 104 | 104 | 104 | 104 | 104 | 104 | 104 | 104 | 104 | 104 |
| `phone_degraded` | 106 | – | – | 106 | 106 | 106 | 106 | 106 | 106 | 106 | 106 |
| `phone_notify_done_text` | 114 | 114 | 114 | 114 | 114 | 114 | 114 | 114 | 114 | 114 | 114 |
| `phone_notify_problem` | 115 | 115 | 115 | 115 | 115 | 115 | 115 | 115 | 115 | 115 | 115 |
| `phone_guide_2` | 121 | 121 | 121 | 121 | 121 | 121 | 121 | 121 | 121 | 121 | 121 |
| `phone_pairing_channel_off` | 123 | 123 | 123 | 123 | 123 | 123 | 123 | 123 | 123 | 123 | 123 |
| `phone_pairing_lowered` | 125 | 125 | 125 | 125 | 125 | 125 | 125 | 125 | 125 | 125 | 125 |
| `phone_success_note_usb` | 139 | 139 | 139 | 139 | 139 | 139 | 139 | 139 | 139 | 139 | 139 |
| `phone_usage_note_usb` | 140 | 140 | 140 | 140 | 140 | 140 | 140 | 140 | 140 | 140 | 140 |
| `fail_root_denied_body` | 142 | 142 | 142 | 142 | 142 | 142 | 142 | 142 | 142 | 142 | 142 |
| `fail_root_no_answer_body` | 144 | 144 | 144 | 144 | 144 | 144 | 144 | 144 | 144 | 144 | 144 |
| `fail_root_gone_body` | 146 | – | – | 146 | 146 | 146 | 146 | – | – | 146 | 146 |
| `fail_root_no_shell_body` | 148 | 148 | 148 | 148 | 148 | 148 | 148 | 148 | 148 | 148 | 148 |
| `phone_root_authorized` | 154 | 154 | 154 | 154 | 154 | 154 | 154 | 154 | 154 | 154 | 154 |
| `phone_root_start_sub` | 157 | 157 | 157 | 157 | 157 | 157 | 157 | 157 | 157 | 157 | 157 |
| `phone_root_authorize` | 158 | 158 | 158 | 158 | 158 | 158 | 158 | 158 | 158 | 158 | 158 |
| `phone_root_pending` | 159 | 159 | 159 | 159 | 159 | 159 | 159 | 159 | 159 | 159 | 159 |
| `phone_root_commands` | 164 | 164 | 164 | 164 | 164 | 164 | 164 | 164 | 164 | 164 | 164 |
| `phone_root_commands_warning` | 169 | – | – | 169 | 169 | 169 | 169 | – | – | 169 | 169 |
| `phone_root_commands_note` | 171 | – | – | – | – | 171 | – | – | – | – | – |
| `phone_root_note` | 172 | – | – | 172 | 172 | 172 | 172 | – | – | 172 | 172 |
| `phone_heads_up_lowered` | – | – | – | – | – | – | – | – | – | 49 | – |

### strings_plans.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `trigger_reminder` | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 |
| `trigger_interrupted_body` | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 |
| `plans_empty` | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 |
| `plans_content_task` | 31 | 31 | 31 | 31 | 31 | 31 | 31 | 31 | 31 | 31 | 31 |
| `plans_when_idle` | 45 | 45 | 45 | 45 | 45 | 45 | 45 | 45 | 45 | 45 | 45 |

### strings_plugins.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `plugins_empty_sub` | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 |
| `plugins_error_too_new` | 19 | 19 | 19 | 19 | 19 | 19 | 19 | 19 | 19 | 19 | 19 |

### strings_proactive.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `proactive_helper_grant` | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 |
| `proactive_helper_grant_body` | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 |
| `proactive_off_note` | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 |
| `notice_hint_capsule_desc` | 44 | 44 | 44 | 44 | 44 | 44 | 44 | 44 | 44 | 44 | 44 |
| `proactive_footer_store` | 63 | 63 | 63 | 63 | 63 | 63 | 63 | 63 | 63 | 63 | 63 |

### strings_proactive_learn.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `proactive_learn_title` | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 |
| `proactive_learn_topics` | 12 | – | – | 12 | 12 | 12 | 12 | – | – | 12 | 12 |
| `proactive_learn_clear_all` | 26 | 26 | 26 | 26 | 26 | 26 | 26 | 26 | 26 | 26 | 26 |
| `proactive_learn_clear_all_body` | 27 | 27 | 27 | 27 | 27 | 27 | 27 | 27 | 27 | 27 | 27 |
| `proactive_learn_contacts_sub` | 40 | 40 | 40 | 40 | 40 | 40 | 40 | – | – | 40 | 40 |
| `proactive_learn_relation_reset` | 56 | 56 | 56 | 56 | 56 | 56 | 56 | 56 | 56 | 56 | 56 |
| `proactive_learn_digest_sub` | 61 | 61 | 61 | 61 | 61 | 61 | 61 | 61 | 61 | 61 | 61 |
| `proactive_learn_digest_body` | 63 | 63 | 63 | 63 | 63 | 63 | 63 | 63 | 63 | 63 | 63 |
| `proactive_learn_level` | 74 | – | – | 74 | 74 | 74 | 74 | – | – | 74 | 74 |
| `proactive_learn_level_note` | 81 | 81 | 81 | 81 | 81 | 81 | 81 | 81 | 81 | 81 | 81 |
| `proactive_learn_tier_low_sub` | 86 | 86 | 86 | 86 | 86 | 86 | 86 | 86 | 86 | 86 | 86 |

### strings_recovery.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `rec_a11y_body` | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 |
| `rec_battery_body` | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 |
| `rec_boot_body` | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 |
| `rec_auto_wireless_body` | 11 | 11 | 11 | 11 | 11 | 11 | 11 | 11 | 11 | 11 | 11 |
| `rec_not_allowed_here` | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 |
| `rec_refused` | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 |
| `rec_gave_up` | 18 | 18 | 18 | 18 | 18 | 18 | 18 | 18 | 18 | 18 | 18 |
| `rec_setting_unavailable` | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 |
| `rec_not_recovered` | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 |

### strings_relay.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `relay_notif_body` | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 |
| `relay_incompatible` | 23 | 23 | 23 | 23 | 23 | 23 | 23 | 23 | 23 | 23 | 23 |

### strings_sandbox.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `install_unpack_failed` | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 |
| `install_no_client` | 14 | 14 | 14 | 14 | 14 | 14 | 14 | 14 | 14 | 14 | 14 |
| `sandbox_network_explain` | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 |
| `sandbox_isolation_unavailable` | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 | 22 |
| `sandbox_reset_body` | 24 | 24 | 24 | 24 | 24 | 24 | 24 | 24 | 24 | 24 | 24 |

### strings_self.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `settings_self_operate` | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 |
| `settings_self_operate_sub` | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 |
| `self_notify_channel` | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 |
| `self_notify_channel_desc` | 10 | 10 | 10 | 10 | 10 | 10 | 10 | 10 | 10 | 10 | 10 |
| `self_screen_notice` | 12 | 12 | 12 | 12 | 12 | 12 | 12 | 12 | 12 | 12 | 12 |
| `self_file_notice` | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 |
| `self_consent_open` | 15 | 15 | 15 | 15 | 15 | 15 | 15 | 15 | 15 | 15 | 15 |
| `self_consent_search` | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 |
| `self_consent_login` | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 | 17 |

### strings_selfcheck.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `selfcheck_advice_a11y_off` | 47 | 47 | 47 | 47 | 47 | 47 | 47 | 47 | 47 | 47 | 47 |
| `selfcheck_advice_a11y_restart` | 48 | 48 | 48 | 48 | 48 | 48 | 48 | 48 | 48 | 48 | 48 |
| `selfcheck_advice_battery` | 50 | 50 | 50 | 50 | 50 | 50 | 50 | 50 | 50 | 50 | 50 |
| `selfcheck_advice_display` | 52 | 52 | 52 | 52 | 52 | 52 | 52 | 52 | 52 | 52 | 52 |
| `selfcheck_advice_focus` | 53 | 53 | 53 | 53 | 53 | 53 | 53 | 53 | 53 | 53 | 53 |
| `selfcheck_advice_launch` | 54 | 54 | 54 | 54 | 54 | 54 | 54 | 54 | 54 | 54 | 54 |
| `selfcheck_advice_on_main` | 55 | 55 | 55 | 55 | 55 | 55 | 55 | 55 | 55 | 55 | 55 |
| `selfcheck_advice_read` | 57 | 57 | 57 | 57 | 57 | 57 | 57 | 57 | 57 | 57 | 57 |
| `selfcheck_target_title` | 72 | 72 | 72 | 72 | 72 | 72 | 72 | 72 | 72 | 72 | 72 |
| `selfcheck_target_note` | 73 | 73 | 73 | 73 | 73 | 73 | 73 | 73 | 73 | 73 | 73 |

### strings_settings.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `language_system_detail` | 5 | 5 | 7 | 7 | 7 | 5 | 7 | 7 | 7 | 7 | 7 |
| `settings_about` | 47 | 34 | 34 | 44 | 38 | 47 | 34 | 34 | 34 | 38 | 40 |
| `settings_a11y_sub` | 57 | 44 | 44 | 54 | 48 | 57 | 44 | 44 | 44 | 48 | 50 |
| `settings_mute_sub` | 69 | 56 | 56 | 66 | 60 | 69 | 56 | 56 | 56 | 60 | 62 |
| `capsule_settings_foot` | 86 | 72 | 72 | 87 | 78 | 86 | 72 | 72 | 72 | 78 | 81 |
| `capsule_settings_background` | 87 | 73 | 73 | 88 | 79 | 87 | 73 | 73 | 73 | 79 | 82 |
| `capsule_mode_always_detail` | 93 | 79 | 79 | 94 | 85 | 93 | 79 | 79 | 79 | 85 | 88 |
| `routes_clear_body` | 110 | – | – | 115 | 103 | 110 | 95 | 95 | 95 | 103 | 107 |
| `net_proxy_hint` | 115 | 100 | 100 | 120 | 108 | 115 | 100 | 100 | 100 | 108 | 112 |
| `net_proxy_container_only` | 117 | 102 | 102 | 122 | 110 | 117 | 102 | 102 | 102 | 110 | 114 |
| `settings_self_config` | 165 | 150 | 150 | 170 | 158 | 165 | 150 | 150 | 150 | 158 | 162 |
| `mcp_servers_empty_sub` | 175 | 160 | 160 | 180 | 168 | 175 | 160 | 160 | 160 | 168 | 172 |
| `quit_title` | 208 | 193 | 193 | 213 | 201 | 206 | 193 | 193 | 193 | 201 | 205 |
| `quit_confirm_body` | 210 | 195 | 195 | 215 | 203 | 208 | 195 | 195 | 195 | 203 | 207 |
| `settings_personal_start_sub` | – | 8 | 4 | 4 | 4 | 19 | 4 | 4 | 4 | 4 | 4 |

### strings_setup.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `welcome_title` | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 |
| `model_setup_lead` | 19 | 19 | 19 | 19 | 19 | 19 | 19 | 19 | 19 | 19 | 19 |
| `model_test_note` | 32 | – | – | 32 | 32 | 32 | 32 | 32 | 32 | 32 | 32 |
| `model_probe_no_tools` | 46 | 46 | 46 | 46 | 46 | 46 | 46 | 46 | 46 | 46 | 46 |
| `model_save_untested_body` | 57 | 57 | 57 | 57 | 57 | 57 | 57 | 57 | 57 | 57 | 57 |
| `model_probe_no_tools_pick` | 68 | 68 | 68 | 68 | 68 | 68 | 68 | 68 | 68 | 68 | 68 |
| `model_reason_no_tools` | 75 | 75 | 75 | 75 | 75 | 75 | 75 | 75 | 75 | 75 | 75 |

### strings_sms_login.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `sms_login_disclosure` | 9 | 9 | 9 | – | 9 | – | 9 | – | – | 9 | 9 |

### strings_status.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `notif_app_on` | 26 | 24 | 24 | 34 | 28 | 26 | 24 | 24 | 24 | 28 | 30 |
| `notif_app_off` | 27 | 25 | 25 | 35 | 29 | 27 | 25 | 25 | 25 | 29 | 31 |
| `notif_footer` | 31 | 29 | 29 | 39 | 33 | 31 | 29 | 29 | 29 | 33 | 35 |
| `heads_up_path` | 39 | 37 | 37 | 47 | 41 | 39 | 37 | 37 | 37 | 41 | 43 |
| `banner_not_paired_detail` | 44 | 42 | 42 | 52 | 46 | 44 | 42 | 42 | 42 | 46 | 48 |
| `banner_wireless_off_detail` | 46 | 44 | 44 | 54 | 48 | 46 | 44 | 44 | 44 | 48 | 50 |
| `banner_a11y_off_detail` | 54 | 52 | 52 | 62 | 56 | 54 | 52 | 52 | 52 | 56 | 58 |
| `banner_a11y_restricted_detail` | 58 | – | – | 66 | 60 | 58 | 56 | 56 | 56 | 60 | 62 |
| `explain_too_old_body` | 70 | 68 | 68 | 78 | 72 | 70 | 68 | 68 | 68 | 72 | 74 |
| `explain_a11y_off_body` | 72 | 70 | 70 | 80 | 74 | 72 | 70 | 70 | 70 | 74 | 76 |
| `explain_a11y_not_running_body` | 73 | 71 | 71 | 81 | 75 | 73 | 71 | 71 | 71 | 75 | 77 |
| `explain_a11y_restricted_off_body` | 74 | 72 | 72 | 82 | 76 | 74 | 72 | 72 | 72 | 76 | 78 |
| `explain_a11y_restricted_body` | 75 | 73 | 73 | 83 | 77 | 75 | 73 | 73 | 73 | 77 | 79 |
| `explain_no_model_body` | 77 | 75 | 75 | 85 | 79 | 77 | 75 | 75 | 75 | 79 | 81 |
| `explain_focus_body` | 79 | 77 | 77 | 87 | 81 | 79 | 77 | 77 | 77 | 81 | 83 |
| `explain_notif_body` | 81 | – | – | 89 | 83 | 81 | 79 | 79 | 79 | 83 | 85 |

### strings_task.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `notif_preparing` | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 |
| `notif_result_title` | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 |
| `skill_learned` | 11 | 11 | 11 | 11 | 11 | 11 | 11 | 11 | 11 | 11 | 11 |
| `skill_app_draft` | 12 | 12 | 12 | 12 | 12 | 12 | 12 | 12 | 12 | 12 | 12 |
| `skill_app_revised` | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 |
| `gate_move_back_failed` | 24 | 24 | 24 | 24 | 24 | 24 | 24 | 24 | 24 | 24 | 24 |
| `task_no_phone_helper` | 34 | 33 | 33 | 38 | 35 | 34 | 33 | 33 | 33 | 35 | 36 |
| `task_no_a11y` | 35 | 34 | 34 | 39 | 36 | 35 | 34 | 34 | 34 | 36 | 37 |
| `task_a11y_not_running` | 36 | 35 | 35 | 40 | 37 | 36 | 35 | 35 | 35 | 37 | 38 |
| `task_app_blocked` | 38 | 37 | 37 | 42 | 39 | 38 | 37 | 37 | 37 | 39 | 40 |
| `task_app_protected` | 41 | 40 | 40 | 45 | 42 | 41 | 40 | 40 | 40 | 42 | 43 |
| `task_notif_title` | 46 | 45 | 45 | 50 | 47 | 46 | 45 | 45 | 45 | 47 | 48 |
| `gate_user_on_page` | 69 | 66 | 66 | 81 | 72 | 69 | 66 | 66 | 66 | 72 | 75 |
| `task_no_phone_helper_usb` | 70 | 67 | 67 | 82 | 73 | 70 | 67 | 67 | 67 | 73 | 76 |

### strings_teach.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `teach_title` | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 | 3 |
| `teach_menu` | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 |
| `teach_goal_hint` | 6 | 6 | 6 | 6 | 6 | 6 | 6 | 6 | 6 | 6 | 6 |
| `teach_ready_body` | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 | 9 |
| `teach_need_a11y` | 24 | 24 | 24 | 24 | 24 | 24 | 24 | – | – | 24 | 24 |
| `teach_blocked_task` | 32 | – | – | 32 | 32 | 32 | 32 | – | – | 32 | 32 |
| `teach_notification` | 36 | 36 | 36 | 36 | 36 | 36 | 36 | 36 | 36 | 36 | 36 |
| `teach_shelf_expand` | 39 | 39 | 39 | 39 | 39 | 39 | 39 | 39 | 39 | 39 | 39 |
| `teach_shelf_collapse` | 40 | 40 | 40 | 40 | 40 | 40 | 40 | 40 | 40 | 40 | 40 |
| `teach_channel` | – | 33 | 33 | – | – | – | – | 33 | – | – | – |

### strings_tools.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `tool_mika_status` | 71 | – | – | 71 | 71 | 71 | 71 | 71 | 71 | 71 | 71 |
| `tool_mika_open_screen` | 72 | 72 | 72 | 72 | 72 | 72 | 72 | 72 | 72 | 72 | 72 |

### strings_usage.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `usage_empty_body` | 11 | 11 | 11 | 11 | 11 | 11 | 11 | 11 | 11 | 11 | 11 |
| `usage_trend` | – | – | – | – | – | – | – | – | – | – | 14 |

### strings_viewer.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `viewer_unsupported` | 6 | 6 | 6 | 6 | 6 | 6 | 6 | 6 | 6 | 6 | 6 |

### strings_voice.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `voice_mic_blocked_body` | 28 | 27 | 27 | 28 | 28 | 28 | 27 | 28 | 27 | 27 | 28 |
| `voice_service_permission_body` | 36 | 35 | 35 | 36 | 36 | 36 | 35 | 36 | 35 | 35 | 36 |
| `voice_permission_title` | 41 | – | – | 41 | 41 | 41 | 40 | 41 | 40 | 40 | 41 |
| `voice_permission_body` | 42 | 41 | 41 | 42 | 42 | 42 | 41 | 42 | 41 | 41 | 42 |
| `capsule_voice_answer_title` | 47 | 46 | 46 | 47 | 47 | 47 | 45 | 47 | 45 | 45 | 47 |
| `capsule_voice_need_mic` | 61 | 60 | 60 | 61 | 61 | 61 | 59 | 61 | 59 | 59 | 61 |
| `capsule_voice_open` | 64 | 63 | 63 | 64 | 64 | 64 | 62 | 64 | 62 | 62 | 64 |

### strings_web.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `web_challenged_note` | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 |
| `web_data_note` | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 | 5 |
| `web_none_sub` | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 |
| `web_signed_in_by_you` | 8 | 8 | 8 | 8 | 8 | 8 | 8 | 8 | 8 | 8 | 8 |
| `web_you_signed_in` | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 | 13 |
| `web_mika_visited` | 14 | 14 | 14 | 14 | 14 | 14 | 14 | 14 | 14 | 14 | 14 |
| `web_logout_all_body` | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 | 21 |
| `web_takeover_login` | 25 | 25 | 25 | 25 | 25 | 25 | 25 | 25 | 25 | 25 | 25 |
| `web_takeover_waiting` | 26 | 26 | 26 | 26 | 26 | 26 | 26 | 26 | 26 | 26 | 26 |
| `kept_reason_app_exit` | 42 | 42 | 42 | 42 | 42 | 42 | 41 | 42 | 41 | 41 | 42 |

### strings_wechat.xml

| 资源键 | 默认 | 简中 | 繁中 | ar | es | fa | in | ja | ko | pt | ru |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `wechat_notif_body` | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 |
| `wechat_settings_sub` | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 | 7 |
| `wechat_state_disconnected_detail` | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 | 16 |
| `wechat_state_connected_detail` | 18 | 18 | 18 | 18 | 18 | 18 | 18 | 18 | 18 | 18 | 18 |
| `wechat_state_failed_detail` | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 | 20 |
| `wechat_how_body` | 25 | 25 | 25 | 25 | 25 | 25 | 25 | 25 | 25 | 25 | 25 |
| `wechat_receive_sub` | 35 | – | – | 35 | 35 | 35 | 35 | – | – | 35 | 35 |
| `wechat_unlock_failed` | 39 | 39 | 39 | 39 | 39 | 57 | 39 | 39 | 39 | 39 | 39 |
| `wechat_unbind_body` | 47 | 47 | 47 | 47 | 47 | 43 | 47 | 47 | 47 | 47 | 47 |
| `wechat_capability_replies` | 50 | 50 | 50 | 50 | 50 | 46 | 50 | 50 | 50 | 50 | 50 |
| `wechat_footer` | 57 | 57 | 57 | 57 | 57 | 53 | 57 | 57 | 57 | 57 | 57 |
| `wechat_image_receive_failed` | 58 | 58 | 58 | 58 | 58 | 58 | 58 | – | – | 58 | 58 |

## M1 附录二　硬编码、提示词与随包文本行索引

每个文件后列出命中字面量的全部行号，含字符串插值与多行文本。先处理 M1 正文列明的显示入口；下表也收录剪贴板、通知、文件名、系统对话框、Web/终端、导出物、异常文本与模型可能复述的提示。表中协议名称、命令、路径、标签、日志与第三方声明只用于排查传到界面的位置，不能整表替换。对必须保留的 CLI 命令可在患者界面隐藏开发者帮助，在兼容工具里保留准确拼写。Gradle 的变体名另见 `app/build.gradle.kts:62`、`:74`、`:84`。

| 文件 | 行号 |
|---|---|
| `app/src/main/AndroidManifest.xml:10` | 10, 52, 113, 127, 133, 173, 181, 193, 217, 258, 343, 386 |
| `app/src/main/assets/sandbox/mika:2` | 2, 4, 7, 8, 9, 10, 11, 17, 44, 49, 50, 52, 67 |
| `app/src/main/assets/selfcheck/page-ar.html:6` | 6, 14, 15, 16 |
| `app/src/main/assets/selfcheck/page.html:6` | 6, 15, 16 |
| `app/src/main/assets/terminal/main.js:75` | 75, 76, 77 |
| `app/src/main/baseline-prof.txt:2` | 2, 3, 4, 5, 6, 7, 8, 9, 10 |
| `app/src/main/cpp/mikarun/mikarun.c:2` | 2, 4, 7, 11, 19, 91, 93, 107, 304, 329, 330, 429, 558, 625, 891, 900, 950, 961, 965, 970, 978 |
| `A/MikaApp.kt:103` | 103, 115, 124, 133, 148, 159, 174, 189, 428, 458, 467, 499, 515 |
| `A/about/ApkIntegrity.kt:24` | 24 |
| `A/about/ApkUpdater.kt:89` | 89 |
| `A/about/AutomaticUpdates.kt:65` | 65 |
| `A/about/Diagnostics.kt:127` | 127 |
| `A/about/MikaLinks.kt:9` | 9, 10, 17 |
| `A/about/QrImage.kt:12` | 12, 23 |
| `A/about/Releases.kt:57` | 57 |
| `A/about/UpdateChecker.kt:117` | 117 |
| `A/browser/AuthenticatedBrowserDownloads.kt:150` | 150 |
| `A/browser/SearchEngine.kt:124` | 124 |
| `A/browser/UserBrowser.kt:836` | 836 |
| `A/calls/CallHistory.kt:84` | 84, 205, 206 |
| `A/calls/CallPolicy.kt:130` | 130, 131 |
| `A/calls/CallRuntime.kt:579` | 579, 581, 708, 1017, 1156, 1232, 1541, 1614, 1706, 1899 |
| `A/calls/CallService.kt:44` | 44, 135, 136, 137, 138, 139, 149 |
| `A/calls/CallSettings.kt:15` | 15, 184 |
| `A/calls/CallStandbyService.kt:152` | 152, 153 |
| `A/calls/CallSummaryGenerator.kt:75` | 75 |
| `A/calls/CallTelecomAccess.kt:15` | 15, 39, 52 |
| `A/calls/CallVoiceProfiles.kt:224` | 224, 225 |
| `A/calls/MikaInCallService.kt:62` | 62 |
| `A/calls/VolcRealtimeClient.kt:468` | 468 |
| `A/calls/instructions/CallInstructionStore.kt:128` | 128, 129 |
| `A/cap/phone/a11y/AndroidScreen.kt:2050` | 2050, 2053, 2500, 2577 |
| `A/cap/phone/a11y/MainScreenCapture.kt:25` | 25 |
| `A/cap/phone/a11y/OverlayHost.kt:243` | 243 |
| `A/cap/phone/a11y/ScreenAccessibility.kt:255` | 255 |
| `A/cap/phone/setup/BuiltinShellManager.kt:313` | 313 |
| `A/cap/phone/setup/PairingCodeReader.kt:30` | 30 |
| `A/cap/phone/setup/PairingCoordinator.kt:157` | 157 |
| `A/cap/phone/setup/PairingNotifier.kt:135` | 135, 211 |
| `A/cap/phone/setup/RestoreWishSync.kt:62` | 62 |
| `A/cap/phone/setup/RootShell.kt:50` | 50 |
| `A/cap/phone/setup/UsbStartScript.kt:69` | 69 |
| `A/cap/phone/shell/AppsAfterTask.kt:22` | 22 |
| `A/cap/phone/shell/DeviceUnlockInput.kt:33` | 33 |
| `A/cap/phone/shell/DisplayOrientationWatch.kt:24` | 24, 30, 44, 52 |
| `A/cap/phone/shell/HelperHub.kt:190` | 190 |
| `A/cap/phone/shell/HelperProcess.kt:38` | 38, 270 |
| `A/cap/phone/shell/MainScreenWatch.kt:30` | 30, 125 |
| `A/cap/phone/shell/ShellCallAudio.kt:459` | 459 |
| `A/cap/phone/shell/ShellService.kt:71` | 71, 124, 136, 237, 582, 1555, 1584, 1707, 1744 |
| `A/cap/phone/shell/SystemIntents.kt:19` | 19 |
| `A/cap/phone/shell/adb/AndroidAdb.kt:24` | 24, 25, 36 |
| `A/cap/root/RootCommands.kt:101` | 101, 122 |
| `A/cap/sandbox/AndroidSandbox.kt:97` | 97, 134, 193, 308, 411, 413, 415, 440, 536, 559, 587, 619 |
| `A/cap/sandbox/Attachments.kt:39` | 39 |
| `A/cap/sandbox/ProcRunner.kt:34` | 34, 70, 71, 72 |
| `A/cap/sandbox/RootfsInstaller.kt:176` | 176, 187, 230, 239, 254 |
| `A/cap/sandbox/SandboxBridge.kt:47` | 47, 67, 78 |
| `A/cap/sandbox/ShareExporter.kt:45` | 45, 74, 85 |
| `A/cap/web/LoginProbe.kt:107` | 107, 109 |
| `A/cap/web/PageKeeper.kt:147` | 147 |
| `A/cap/web/WebDownloads.kt:393` | 393 |
| `A/cap/web/WebHandover.kt:73` | 73, 121 |
| `A/cap/web/WebHost.kt:230` | 230, 284, 333, 335 |
| `A/cap/web/WebProxy.kt:33` | 33 |
| `A/cap/web/WebScreen.kt:1405` | 1405 |
| `A/cap/web/WebStack.kt:195` | 195 |
| `A/cap/web/WebTab.kt:471` | 471, 472 |
| `A/cap/web/WebTabPool.kt:506` | 506 |
| `A/cap/web/cdp/NetworkTracker.kt:129` | 129 |
| `A/cap/web/cdp/PageScriptRunner.kt:81` | 81 |
| `A/cap/web/cdp/TargetMatch.kt:8` | 8 |
| `A/cap/web/cdp/WebDevtools.kt:577` | 577 |
| `A/capsule/CapsuleCardContent.kt:656` | 656, 791 |
| `A/capsule/CapsuleCardModel.kt:214` | 214 |
| `A/capsule/CapsuleContent.kt:107` | 107, 116 |
| `A/capsule/CapsuleController.kt:1530` | 1530, 1547 |
| `A/confirm/ConfirmationNotifier.kt:87` | 87 |
| `A/device/AndroidDeviceAccess.kt:29` | 29, 217 |
| `A/mcp/McpModes.kt:14` | 14, 16, 18 |
| `A/mcp/McpRuntime.kt:224` | 224, 246 |
| `A/mcp/McpService.kt:36` | 36, 44, 46 |
| `A/memory/MemoryRuntime.kt:133` | 133 |
| `A/personal/PersonalRuntime.kt:223` | 223 |
| `A/proactive/ContactPoolFile.kt:74` | 74 |
| `A/proactive/DigestFile.kt:49` | 49 |
| `A/proactive/NoticeHintList.kt:49` | 49 |
| `A/proactive/NoticeJournalFile.kt:59` | 59 |
| `A/proactive/ProactiveRuntime.kt:669` | 669 |
| `A/proactive/TopicPoolFile.kt:80` | 80 |
| `A/record/RunStore.kt:204` | 204 |
| `A/self/AndroidSelfPort.kt:147` | 147, 357 |
| `A/self/SelfUi.kt:56` | 56, 57, 58, 59, 60, 61, 62, 63 |
| `A/selfcheck/AndroidSelfCheck.kt:199` | 199, 215, 223, 226, 254, 260, 269, 341, 375, 564, 619, 620 |
| `A/settings/ChatGptSignInService.kt:82` | 82, 83 |
| `A/settings/DecisionSettings.kt:87` | 87 |
| `A/settings/DeviceDirectoryStore.kt:86` | 86 |
| `A/settings/KeyCipher.kt:40` | 40 |
| `A/settings/McpServerStore.kt:304` | 304, 310, 315, 406, 408 |
| `A/settings/NetProxyStore.kt:72` | 72, 73 |
| `A/settings/ProviderStore.kt:302` | 302 |
| `A/settings/SmsLoginSettings.kt:18` | 18 |
| `A/settings/WebSearchSettings.kt:41` | 41 |
| `A/task/ExternalSchedule.kt:23` | 23, 38, 43, 47, 55, 59, 67, 73, 98 |
| `A/task/FileOutboxStore.kt:49` | 49 |
| `A/task/FileRunStateStore.kt:45` | 45 |
| `A/task/KeepAwake.kt:124` | 124 |
| `A/task/RemoteTaskHub.kt:86` | 86, 112, 122, 224 |
| `A/task/TaskRecovery.kt:231` | 231, 236 |
| `A/task/TaskRun.kt:1587` | 1587 |
| `A/task/TaskService.kt:80` | 80, 780, 1002, 1014, 1015, 1016, 1017, 1018, 1019, 1020, 1021, 1022, 1023, 1024, 1025, 1026, 1028, 1030, 1031, 1032, 1034, 1035, 1053, 1080, 1236 |
| `A/task/TriggerRuntime.kt:80` | 80, 130, 216, 247, 286, 302, 318, 322 |
| `A/teach/TeachNotifier.kt:16` | 16, 17, 18, 19 |
| `A/terminal/TerminalSession.kt:95` | 95, 175 |
| `A/ui/AboutScreen.kt:206` | 206 |
| `A/ui/BrowserPageAsk.kt:389` | 389 |
| `A/ui/ChatCopy.kt:43` | 43 |
| `A/ui/ChatDrawer.kt:430` | 430 |
| `A/ui/ChatScreen.kt:1672` | 1672 |
| `A/ui/ChatViewModel.kt:2421` | 2421 |
| `A/ui/DeviceDirectoriesScreen.kt:76` | 76 |
| `A/ui/LicensesScreen.kt:35` | 35, 36, 40, 41, 52, 93 |
| `A/ui/MainActivity.kt:343` | 343 |
| `A/ui/McpScreen.kt:156` | 156, 297, 350 |
| `A/ui/MessageMenu.kt:167` | 167 |
| `A/ui/PersonalAgentScreen.kt:355` | 355, 361, 491 |
| `A/ui/RelaySection.kt:62` | 62, 82, 120 |
| `A/ui/RunTimelineScreen.kt:121` | 121 |
| `A/ui/RunTraceSection.kt:143` | 143 |
| `A/ui/TaskReportExportMenu.kt:58` | 58 |
| `A/ui/UsageAllowance.kt:85` | 85, 88 |
| `A/ui/terminal/TerminalWebView.kt:38` | 38, 42, 84, 105, 163 |
| `A/voice/SpeechChoice.kt:67` | 67 |
| `A/wechat/WechatChannel.kt:170` | 170 |
| `A/wechat/WechatRuntime.kt:214` | 214 |
| `A/wechat/WechatService.kt:30` | 30, 59 |
| `app/src/main/res/drawable/ic_notification.xml:2` | 2 |
| `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml:4` | 4 |
| `app/src/main/res/xml/update_files.xml:2` | 2 |
| `C/action/ActionOutcome.kt:72` | 72, 73, 77 |
| `C/adb/AdbIdentity.kt:82` | 82, 288 |
| `C/agent/AttachedPage.kt:21` | 21 |
| `C/agent/ContextBuilder.kt:32` | 32, 34, 35, 36 |
| `C/agent/Conversation.kt:79` | 79, 95, 96 |
| `C/agent/StopRules.kt:90` | 90 |
| `C/cap/mcp/HttpMcpClient.kt:201` | 201 |
| `C/cap/mcp/LegacySseMcpClient.kt:141` | 141 |
| `C/cap/mcp/McpOAuth.kt:110` | 110 |
| `C/cap/mcp/StdioMcpClient.kt:154` | 154 |
| `C/cap/phone/PhoneAdvancedTools.kt:319` | 319 |
| `C/cap/sandbox/SandboxCapability.kt:97` | 97 |
| `C/cap/sandbox/SandboxGroup.kt:86` | 86 |
| `C/cap/sandbox/SandboxTools.kt:66` | 66, 179 |
| `C/cap/web/BrowserScript.kt:72` | 72, 80, 91, 92, 95, 103, 106, 132, 169, 239, 240 |
| `C/cap/web/ElementProbe.kt:267` | 267 |
| `C/cap/web/PageScripts.kt:48` | 48, 49, 52, 53, 79, 98, 102, 111, 114, 123, 132, 141, 153, 166, 169, 171, 172, 179, 196, 232, 250, 274, 286, 288 |
| `C/cap/web/ReadScript.kt:45` | 45, 46, 47, 117, 380, 390, 399, 400, 438, 442, 445 |
| `C/cap/web/WebScriptTool.kt:35` | 35 |
| `C/chatgpt/ChatGptAuth.kt:234` | 234 |
| `C/eval/EvalReport.kt:163` | 163 |
| `C/export/ExportDocumentBuilder.kt:116` | 116 |
| `C/export/ExportLabels.kt:35` | 35 |
| `C/export/ExportManifest.kt:10` | 10 |
| `C/export/json/JsonExportBackend.kt:49` | 49 |
| `C/export/markdown/MarkdownExportBackend.kt:111` | 111 |
| `C/general/MemoryTools.kt:91` | 91 |
| `C/general/NoticesRead.kt:67` | 67 |
| `C/general/ScheduleTask.kt:177` | 177, 178, 180 |
| `C/knowledge/ChannelAdvisor.kt:46` | 46 |
| `C/knowledge/ScriptManifest.kt:17` | 17 |
| `C/knowledge/SiteCommands.kt:35` | 35 |
| `C/mcp/McpCallTools.kt:19` | 19, 24, 38, 39, 40, 60, 76, 79, 80, 81, 82, 83 |
| `C/mcp/McpDeviceTools.kt:20` | 20, 36, 37, 38 |
| `C/mcp/McpRpc.kt:162` | 162, 174, 221, 222 |
| `C/mcp/McpTaskTools.kt:38` | 38, 40, 49, 63, 70, 148, 159, 180, 181, 182, 183, 184, 185, 186, 194, 207 |
| `C/mcp/McpUsb.kt:56` | 56, 68, 79, 83 |
| `C/model/ClientHeaders.kt:15` | 15 |
| `C/oauth/OpenRouterAuth.kt:104` | 104 |
| `C/personal/PersonalAgent.kt:325` | 325 |
| `C/proactive/NoticeFilter.kt:29` | 29 |
| `C/proactive/ObservedContext.kt:137` | 137 |
| `C/remote/RelayClient.kt:168` | 168, 172 |
| `C/remote/RemoteEndpoints.kt:33` | 33 |
| `C/remote/RemoteTasks.kt:77` | 77, 119 |
| `C/replay/Replayer.kt:97` | 97 |
| `C/run/Channel.kt:22` | 22 |
| `C/search/SearchHttp.kt:25` | 25 |
| `C/self/SelfTools.kt:51` | 51, 62, 65, 66, 68, 90, 91, 117, 118, 122, 150, 151, 173, 174, 213, 214, 252, 279, 304, 305, 336, 351, 352 |
| `C/selfcheck/SelfCheckReport.kt:12` | 12 |
| `C/shell/HelperHandoff.kt:21` | 21, 91, 97, 104, 107, 134, 136, 138 |
| `C/shell/RecoveryPermissions.kt:73` | 73, 77 |
| `C/shell/RootCommandSession.kt:49` | 49, 55, 59, 66 |
| `C/teach/Teach.kt:272` | 272, 277 |
| `C/trace/RunTrace.kt:125` | 125, 126, 127, 182, 185, 200, 207, 242, 248, 278, 281, 297, 298, 320, 321, 322, 323, 324 |
| `C/trace/TraceFiles.kt:112` | 112, 117, 118, 122, 123, 130, 131, 133, 135, 139, 140, 141, 161, 166, 168, 173, 176, 177, 200, 202 |
| `C/uistate/DwellStop.kt:23` | 23 |
| `C/workspace/SandboxPaths.kt:9` | 9 |
| `C/workspace/WorkspaceFileGate.kt:100` | 100, 123, 232, 241 |
| `core/src/main/resources/prompts/capabilities/channels.md:6` | 6, 8 |
| `core/src/main/resources/prompts/capabilities/general.md:15` | 15, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31 |
| `core/src/main/resources/prompts/capabilities/handover.md:6` | 6, 28 |
| `core/src/main/resources/prompts/capabilities/phone.md:33` | 33 |
| `core/src/main/resources/prompts/capabilities/root.md:3` | 3, 7 |
| `core/src/main/resources/prompts/capabilities/sandbox.md:3` | 3, 6, 11, 13 |
| `core/src/main/resources/prompts/capabilities/web.md:3` | 3, 11, 20, 21, 22, 23, 24, 26 |
| `core/src/main/resources/prompts/entries/web_navigate.md:1` | 1 |
| `core/src/main/resources/prompts/feedback/loop.md:223` | 223, 227, 232 |
| `core/src/main/resources/prompts/feedback/tools.md:67` | 67, 130, 133, 151, 211, 280, 286, 295, 298, 304, 307, 310, 322, 328, 334, 421, 433, 617, 659 |
| `core/src/main/resources/prompts/roles/intent_decision.md:1` | 1 |
| `core/src/main/resources/prompts/roles/teach_skill.md:25` | 25 |
| `core/src/main/resources/prompts/system/identity.md:1` | 1 |
| `core/src/main/resources/prompts/system/principles.md:10` | 10 |
| `core/src/main/resources/prompts/tools/history_read.md:1` | 1 |
| `core/src/main/resources/prompts/tools/knowledge_search.md:1` | 1 |
| `core/src/main/resources/prompts/tools/memory_search.md:1` | 1 |
| `core/src/main/resources/prompts/tools/mika_favorites.md:1` | 1 |
| `core/src/main/resources/prompts/tools/mika_login_site.md:1` | 1 |
| `core/src/main/resources/prompts/tools/mika_notify.md:1` | 1 |
| `core/src/main/resources/prompts/tools/mika_open_file.md:1` | 1 |
| `core/src/main/resources/prompts/tools/mika_open_screen.md:1` | 1 |
| `core/src/main/resources/prompts/tools/mika_sites.md:1` | 1 |
| `core/src/main/resources/prompts/tools/mika_status.md:1` | 1 |
| `core/src/main/resources/prompts/tools/mika_user_page.md:1` | 1 |
| `core/src/main/resources/prompts/tools/notices_read.md:1` | 1 |
| `core/src/main/resources/prompts/tools/phone_scroll.md:1` | 1 |
| `core/src/main/resources/prompts/tools/phone_set_alarm.md:1` | 1 |
| `core/src/main/resources/prompts/tools/phone_system_command.md:1` | 1 |
| `core/src/main/resources/prompts/tools/read_file.md:1` | 1 |
| `core/src/main/resources/prompts/tools/run_command.md:1` | 1 |
| `core/src/main/resources/prompts/tools/search_files.md:1` | 1 |
| `core/src/main/resources/prompts/tools/settings_list.md:1` | 1, 3 |
| `core/src/main/resources/prompts/tools/settings_set.md:1` | 1 |
| `core/src/main/resources/prompts/tools/share_file.md:1` | 1 |
| `core/src/main/resources/prompts/tools/web_navigate.md:1` | 1 |
| `core/src/main/resources/prompts/tools/web_script.md:1` | 1 |
| `core/src/main/resources/skills/configure-mika/SKILL.md:2` | 2, 3, 4 |
| `core/src/main/resources/skills/documents/scripts/extract_pdf.py:2` | 2 |
