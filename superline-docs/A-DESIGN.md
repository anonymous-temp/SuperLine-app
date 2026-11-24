# Super-Line 安卓实施方案

交付对象为 A1、A2、A3 实现者及实验机验收人。基线为 `fa7375bc`。引用的 `A/`、`C/`、`R/` 分别是 `app/src/main/java/com/wangzan101/mika/`、`core/src/main/kotlin/com/wangzan101/mika/core/`、`app/src/main/res/`；`S/` 指 `/home/coder/evimed-wt/superline/server/`。每个提交的测试先于实现。以下测试名是待实现用例，估算是代码和资源**变更行**的量级，不含生成物；本包交付设计，没有运行 Android 实现验收。

**依赖顺序。** A1 给两包提供统一的设备身份、HTTP 客户端、模型配置、模拟时钟与个人运行时扩展；A2 交付每一次提交都要经过的确认边界和记忆回合接口；A3 在同一边界内开放查询，先完成图卡和查询再打通化验主动到达。S1 提供 /mcp、App API 与代理，C1 提供记忆，S4 提供三页（`S/docs/contracts/01-architecture.md:38`）。不要以任何 mock 的“已成功”代替 Android→服务器实际收到请求的验收记录。

## A1　新装后直接见到小茵

估算为 655–1,210 行逻辑/资源引用，另有约 3,000 行译文和两套图像资产；测试另计。

### 1　换应用身份与全部可见品牌

1. 改 `app/build.gradle.kts:19` 为 com.superline.app。保留 `:15` 的 namespace，既有类、R/BuildConfig import 和组件代码位置都可沿用。改 `R/values/strings.xml:20` 及 Gradle 中 debug/dev、perf/dev、logs 的独立 app_name（`app/build.gradle.kts:60`、`:72`、`:84`）。默认及患者验收包显示名严格为 Super-Line。替换 launcher foreground、通知单色图，并让产品 Compose Logo 使用同套产品图（`R/mipmap-anydpi-v26/ic_launcher.xml:4`、`R/drawable/ic_notification.xml:1`、`A/ui/components/Logo.kt:16`）；新增 drawable/xiaoyin_avatar 用于助手。检查浅/深色、系统设置、桌面与最近任务图。
2. 按 MAP.md 的两个 M1 索引逐键改。品牌分产品与对话角色两套资源，例如产品关于页/抽屉 `A/ui/AboutScreen.kt:206`、`A/ui/ChatDrawer.kt:430` 显示 Super-Line，个人标题/资料页 `A/ui/PersonalAgentScreen.kt:355`、`:361`、`:491` 显示小茵。替换通知、Toast、下载标题、诊断首行、系统复制标签、导出文件建议名、训练/任务提示中可回显的旧称。给旧“没有自己的服务器”的说明换成准确的模型转发、设备授权和记忆去向（`R/values-zh/strings_about.xml:35`）；移除患者页上的上游升级和反馈引导，保留可查阅的开源许可。翻译用各语言原句语法、保留 % 占位符和资源键。新患者文案用《命名》规定的中文（`S/docs/contracts/00-names.md:7`）。
3. 验证系统入口，按 MAP M1 清单。新包的权限主体与完整服务类要能被 SystemStatusMonitor 识别；共享四个 provider 的 authority 走当前 applicationId（`app/src/main/AndroidManifest.xml:324`）。外部调度的 manifest action 与常量改为分支名（`A/task/ExternalSchedule.kt:23`）；应用内显式 Intent 的 action 双端统一。旧的自描述组件类无需改名，例如新的应用 ID 与旧无障碍服务全类名可组合；验证后缀变体同理。复核 `C/proactive/NoticeFilter.kt:38` 自身包判断，将宿主运行包身份传入并区分明确的变体，防止自通知再次触发；`A/task/TaskService.kt:972` 保留各渠道功能与已注册 ID。旧上游版本检查点 `A/about/MikaLinks.kt:17` 由分支产品开关拦住，避免弹出包名/签名不匹配的安装提示（`A/about/ApkUpdater.kt:134`）。

### 2　受管首启和模型转发

新增 `app/src/main/java/com/superline/app/net/SuperlineClient.kt`、`bootstrap/BootstrapCoordinator.kt`、`bootstrap/BootstrapConfig.kt`（后两个路径同在 com/superline/app 下）。用现有 OkHttp + kotlinx.serialization（`app/build.gradle.kts:109`）。客户端接收 BaseUrl、提供 token 的函数和 HTTP 实例，可以在 JVM 测试中换成 MockWebServer。只对预期 origin 添加 Authorization，拒绝带 userinfo、跨 origin 重定向和越界路径；HTTP 仅给明确配置的本地/局域网实验端点，服从 McpServerStore.validate 的地址规则（`A/settings/McpServerStore.kt:157`）。

| 过程 | 实现与验收可见结果 |
|---|---|
| 构建 | 在 `app/build.gradle.kts:25` 的 defaultConfig 接入 Gradle 属性 superlineBaseUrl / superlineDeviceToken，生成 String 类型的 SUPERLINE_BASE_URL / SUPERLINE_DEVICE_TOKEN；做安全的 Java 字符串字面量转义并拒绝控制字符，用 providers.gradleProperty("superlineBaseUrl") 和 providers.gradleProperty("superlineDeviceToken") 读取值，通过 buildConfigField("String", 字段名, 转义后的带引号字面量) 写入；正式受管变体缺值中断构建且日志仅写属性名。构建执行者通过 Gradle 属性供应器或受控环境的 ORG_GRADLE_PROJECT_ 前缀提供值。测试变体仅用假值，不在仓库 gradle.properties、源码、assets 或构建命令回显里放真实令牌。BuildConfig 会打入 APK，可提取；它只承载可单设备撤销、仅绑定本患者的令牌，DeepSeek/平台凭据始终由服务端持有（`S/docs/contracts/01-architecture.md:23`，`S/docs/contracts/08-app-and-web.md:46`）。 |
| 请求 | `A/MikaApp.kt:422` 创建进程单例，在首个前台界面启动异步 ensureReady；导航根 `A/ui/MainActivity.kt:382` 在首选项首次读取 **之前** 等 Ready。加载期间显示“正在连接小茵”；已有通知/分享请求暂存到 Ready 后继续。GET /app/v1/bootstrap，Bearer 设备令牌；按 `S/docs/contracts/08-app-and-web.md:7` 解析 patient.{id,alias}、assistant.{name,persona_prompt}、model.{base_url,api_key,main,options}、mcp.{url,bearer,allow_lan_http,trust_readonly}、pages.{trajectory,memory,foryou}、server_time、today。校验模型路径 /v1、MCP 路径 /mcp、地址来源、令牌绑定、身份与必填字段，不能接受返回的第三方模型域名。 |
| 配模型 | 调 `A/settings/ProviderStore.kt:410` 的 connect(name=Super-Line, kind=OpenAiCompat, baseUrl=model.base_url, apiKey=设备令牌, models=options 映射的 ListedModel)，再用 `:499` 的 use(ModelRole.Main, id, main, caps)，明确支持 toolCalls，只标记真实验证过的能力。options 项形状未固定时至少用 main 构建一条兼容选项；只给该受管选项设 ChatCompletions，避免 catalog 自动选成 Responses。非密配置写 providers.json，加密键走原 KeyCipher 写存储（`:1380`、`:1453`）。不改上游 HTTP adapter。 |
| 配 MCP | 稳定受管 id 例如 superline，按 id 找到则 update(config)+setToken，否则 add(config,token)（`A/settings/McpServerStore.kt:108`、`:117`、`:143`）。enabled=true，transport=streamable-http、auth=token、url=mcp.url、allowLocalHttp=allow_lan_http、trust=trust-annotations 仅在 trust_readonly 且为配置来源时启用。加密 bearer 不放 headers 明文；后台 TaskRun.connectionsFor 直接复用（`A/task/TaskRun.kt:945`）。服务端用设备身份认患者，不让模型传 patient。 |
| 完成和恢复 | 将受管非密 patient/assistant/pages 与配置版本写本机私有设置；写入/读回主模型、MCP 配置及 key 存在性，`A/settings/FeatureFlags.kt:39` 打开 personalStart，`A/ui/Onboarding.kt:46` 标记模型步骤完成，再提交按设备配置作用域区分的完成标记。多个首启请求由 Mutex 合并。中途崩溃时重启可按受管 id 和 connect 的匹配键续写；已完成则不在每次启动覆盖用户偏好。token/构建目标变更时定向更新受管记录，患者改变须隔离个人会话、cookie、卡缓存、游标和待发队列后再开放界面。401、超时、半包留在可重试首启页，不误进空模型向导。 |
| 系统权限 | 仅记录“需要引导/已提示”及系统实况；由 `A/settings/SystemStatusMonitor.kt:118` 检查实际授权，首次个人页给一项可稍后处理的“允许小茵操作手机”，点开沿用 `A/ui/MainActivity.kt:272` 系统无障碍设置，回来重查。聊天/查询可以先用，实际需手机操作时提示缺少哪项能力。不会要求周叔进入模型或 MCP 设置页。 |
| 真正发包 | 个人会话 modelFactory（`A/personal/PersonalRuntime.kt:99`）及任务的主/轻量/备用模型选择（`A/task/TaskRun.kt:665`、`:1058`）在受管会话内只允许本代理的模型，轻量可跟随主模型，禁用其它远端回退。经 `C/model/OpenAiCompatModel.kt:46`、`:113` POST /v1/chat/completions，Bearer 设备令牌；model=bootstrap.main，messages 及 tools/tool_choice 按上游适配器输出，支持 stream 与非流、choices 的文本或 tool_calls；可 GET /v1/models 列模型。代理限制 2 MB，4xx、限流或 5xx 显示可理解的失败并保留草稿，不改投别的端点（`S/docs/contracts/08-app-and-web.md:44`）。 |

### 3　小茵的人设、日期和患者能看到的状态

- 新增 `com.superline.app.personal.XiaoyinHeader`（头像、文本、无障碍描述）和纯函数 XiaoyinStatus；`A/ui/PersonalAgentScreen.kt:179`、`:456` 只传语音、busy、活跃任务、终态事件和原回调。在有待本人确认/回答/接管时优先“等你”；正在按住语音显示“在听”；有实际运行/排队任务显示“在办”；只有模型请求尚未完成显示“在想”；有新的**成功**终态短时显示“办好了”，失败给具体可处理的提示。其余时间“在听”表示可以输入，麦克风只在已有授权和实际语音会话时工作。不要每次重组重放终态。资料页同一头像名称，保留任务/回放/实时预览。小茵头像使用 Lisa Wischofsky 创作的 DiceBear Lorelei 样式，遵循 CC0 1.0，出处见 [头像授权](assets/xiaoyin-LICENSE.txt)。
- 新增 `com.superline.core.personal.PersonalPromptContext`（core 的新代码在 core/src/main/kotlin/com/superline/ 下）与 Android 适配。把 `C/personal/PersonalAgent.kt:324` 的默认人设/当前时间分拆为有默认实现的参数，Super-Line 使用受管 assistant.persona_prompt、明确自称小茵、称呼以 patient.alias 为准。分清患者原话、记忆、工具结果和内部状态；要求有日期的数字重新查询、推演数字注明“估计”。空会话 Ready 后只一次出现“周叔，我是小茵。”之类开场，使用持久的 greeting 标记与 A3 服务端 greeting 去重；真实第一条模型回答也应正确自称。后台任务的身份提示同样要覆盖上游产品自称（`core/src/main/resources/prompts/system/identity.md:1`，其他提示见 MAP M1 索引），不能把资料页的显示名当作 prompt 已修改。
- 新增 ServerClockRepository，在每次即将生成的主回合 GET /app/v1/today（包括 A3 续说），要求 {today,server_time} 互相一致并带 +08:00（`S/docs/contracts/00-names.md:45`）。任务首次模型步骤、恢复及后续生成边界刷新，可合并同一时刻并发请求；给 `C/agent/AgentLoop.kt:834` → `C/agent/ContextBuilder.kt:158` 单独的提示时间字段/格式器，以 Asia/Shanghai 渲染。不能把模拟时钟注入任务超时或 AtomicFile 的排序时钟。主提示 `C/personal/PersonalAgent.kt:331` 明确本轮“今天”，历史时间与摘要只作带日期的过去信息。超时可说“现在取不到服务端日期”；缓存若显示须注明上次同步时间，不把设备日期或旧读数填成今天。
- 新增 PatientProgressText 与受管工具标题索引。在 `C/cap/mcp/McpProtocol.kt:11` 和 McpToolDescriptor（`C/cap/mcp/McpClient.kt:52`）保存服务端 title / annotations.title；装配时以实际分配的模型名建立原名和中文 title 映射（`:115`、`:124`，契约 `S/contracts/tools.json:311`）。让 `A/ui/ChatViewModel.kt:2351` 优先解析动态显示名；未知、哈希、离线旧事件显示“正在办理”，不反解/截短哈希。步骤、时间线和悬浮胶囊共用显示适配。把 `A/personal/PersonalRuntime.kt:181`、`A/ui/ChatViewModel.kt:2182`、`A/capsule/CapsuleModel.kt:403` 的运行进度按状态映射为短中文；对无 systemType 的历史 running.detail 同样在显示边界处理（`A/ui/PersonalAgentScreen.kt:519`、`:611`）。保留完整患者问句、合法选项、最终结果和原有任务技术记录；不把自由文本字段整体正则抹去。凭证连技术记录也不可写入，详见 A2。

> **R14（2026-11-24）已撤销上一条的“患者进度显示”。** 任务运行与结束后的显示，医疗层开或关都走 Mika 原本的那一套：模型的叙述、实时草稿、每步备注、工具对象与调用细节、失败原因原样显示；`PatientProgressText`、`PatientStepText` 以及失败原因的改写表已删除。保留两件：受管 MCP 工具用服务端自己的标题（`PatientToolTitles`，没有标题的工具显示工具名）；失败原因是“手机操作还没设好”时，气泡下多一行指向「设置手机操作」（`app/src/main/java/com/superline/app/personal/ManagedTaskFailure.kt`）。测试见 `NativeTaskDisplayTest`、`ManagedTaskPresentationTest`。同一轮：小茵对话里跟着的任务除了步骤也显示模型正在写的回答，任务晚开始也照样跟上（`PersonalTaskLive.kt`）；医疗层开着时侧栏照常有「新对话」和最近对话（交办出去的任务也列在里面），打开的对话是完整的 Mika 对话，顶栏下多一行「回到小茵」（`MedicalChatAccessTest`）。

### A1 提交与验收

| 建议提交（均先写对应用例） | 估算与上游风险 | JVM / 静态断言 | 实验机安卓容器操作及通过条件 |
|---|---|---|---|
| 1. Apply product identity and resources | 约 3,000 处译文定义，另 100–250 行；资源/关于页及包名引用多 | BrandResourcesTest 扫描所有 locale 的值、格式占位符与硬编码入口；PackageIdentityTest 验组件全名/.dev；运行现有翻译检查 | 安装受管 debug（另测 .dev 与原版并装），逐一看桌面、系统应用详情、通知设置、抽屉、关于、个人资料页；切简中、繁中及其余支持语言，逐页看品牌与图标。分享文本/图、打开任务通知、授权后接管、授权内容 URI 均落到对应应用。许可附件可读。 |
| 2. Bootstrap managed settings and proxy | 280–470 行；MainActivity 首次路由、ProviderStore 分步提交最易冲突 | BootstrapCoordinatorTest 用本地假端点记录 GET、断在 provider/MCP 两步后重建，重复启动仍各一条；401、配置冲突、并发、跨域、主模型为空均不能 Ready。ProxyRoutingTest 捕获实际普通/流式/工具请求，只到 /v1/chat/completions，核对伪令牌与 model，检查失败无外部回退。 | 清空此测试包数据后从桌面启动，慢网下也不闪模型向导；主动打开系统无障碍设置再返回。直接说话并交办后台任务，从 S1 请求记录核对模型转发与 MCP 握手。离线首启再恢复、杀进程重开，检查无重复配置。 |
| 3. Add Xiaoyin identity and server date | 180–320 行；个人页和 core 任务循环 | XiaoyinStatusTest 枚举五态并发及失败；PromptClockTest 令手机日期不同并模拟服务端跳两天，断言主/任务/续说提示一致、时间获取失败无本机“今天”。PersonalAgentTest 保持旧实现可用。 | 新装看欢迎语，问“你是谁”；语音、思考、交办、需要回答、完成各截一帧，TalkBack 可读名称/状态。指挥拨动时间机后问“今天几号”，再交办带相对日期的任务，两处都使用后台日期。 |
| 4. Render patient-facing task progress | 95–170 行；ChatViewModel 涉及多个入口 | PatientProgressTextTest 输入超长名称、同名碰撞、未知工具、旧哈希、内部 note/reason/narration 与需回答的问题；在列表、标题和历史详情均仅显示患者所需信息。 | 复走原录两处场景：发起多步预约，观察标题、任务、时间线与悬浮胶囊；后台问一个带选项的问题，仍可点击，浏览器实时画面正常。重开历史也无工具内部名/原始进度。 |

A1 出包后用同一台新装机依次走打卡＋问卷、预约、化验结果＋推演、改变练习量看预测，核对服务端的真实写入和工具时间（`S/contracts/fixtures/tools-walk.json:2`）。A1 先验路由、身份、工具和不用填设置；预约最终提交、主动到达和原生双曲线分别在 A2/A3 解锁后再整体验收，不以预先获取的确认凭证冒充 A1 走通最后一步。

## A2　本人确认、侧栏网页和长期记忆

估算为 780–1,280 行，测试另计。包内最高风险是有一次真实提交绕过本人点击。

### 1　受保护的工具调用

**代码落点。** 在 `C/cap/mcp/McpProtocol.kt:11` 将 annotations["x-superline-confirm"] 按 JSON boolean 解码，在 `C/cap/mcp/McpClient.kt:46` 新增可缺省字段；继续保留 readOnlyHint / destructiveHint。受管连接通过 `A/settings/McpServerStore.kt:261` 装配唯一的 GuardedMcpEndpoint（新 `com.superline.core.mcp`），将包内原始 endpoint 留在工厂私有作用域。任务入口 `A/task/TaskRun.kt:945` 传入不可由模型指定的 run/来源、conversationId 和调用上下文，主会话/内部记忆也使用同一受管工厂。装饰器实现 Closeable 并转发 close，维持 connectionsFor 的释放语义。对同一受管 origin+/mcp 的其他配置别名一样上锁，以改名、重新加服务器、设置页测试均不能得到无拦截的提交调用。外部服务器继续走旧协议，不能借 Super-Line 设备 token。

**分派规则。** A1 保存的 title 用于显示。目录的 x-superline-confirm=true 永远优先于 readOnlyHint、自动批准、调用者声明和批处理；对 booking_submit、trial_match_start 另做本地保底，若受管目录缺注解或冲突则关闭该提交并提示重新同步。以后若出现有标记但不认识摘要契约的工具，停在“暂时无法确认这项操作”。风险分类 `C/cap/mcp/McpClient.kt:102` 和 `C/action/Approval.kt:55` 保留原有支付/接管政策。UI 可沿用 WaitingConfirmation、一次点击回调与卡布局（`A/ui/ChatScreen.kt:1212`、`A/task/TaskRun.kt:501`），但需单独新增 `com.superline.app.confirm.ConfirmCoordinator`、ConfirmCard、ConfirmApi；支付的通用允许、通知快捷允许、自动回答/无人值守、模型输出的卡均不能替代本次卡片的点击。没有可由本人操作的有效运行时，直接返回“请打开 Super-Line 确认后再办”，不挂住后台调度器。

| 步骤 | 发包、校验、持久化和界面 |
|---|---|
| 1. 准备 | 只从模型接收工具业务参数；给模型的 schema 去掉 confirm_token 的 property/required；模型伪造该键或 literal token 时在模型适配器的回写、trace 和回放之前丢弃/屏蔽。按受管连接、工具原名及 ref 判别；booking_submit 要 proposal_id，trial_match_start 要 trial_id，另有 request_id（`S/contracts/tools.json:556`、`:866`）。每个逻辑写入给 8–80 字符稳定 request_id，同一意图重试复用，对不同项目、新的意图分配新 id。为这次请求绑定患者、运行、tool、ref、正常化业务参数、request_id 和随机 UI challenge。 |
| 2. 查摘要 | 以设备 Bearer GET /app/v1/proposals/{proposal_id} 或 /app/v1/consents/{trial_id}（路径段按标识编码）；`S/docs/contracts/08-app-and-web.md:12` 只明确摘要的业务含义，卡片字段可对照同文件 37–38 行。预约显示每个项目的日期、时间、地点、准备和预计耗时；试验显示标题、将核对什么、可能耗时，说明还须医生判断。缺关键字段、对不上 ref、方案过期、无法读取都不呈现可提交按钮。以返回摘要为准，模型不可增添预约项目。 |
| 3. 本人决定 | 在主个人页显示原生待办卡，可从对应任务进入同一待办。Pending 只存非密关联和读取摘要所需的 ref。卡有“同意并提交/同意核对”和“不同意”两个清楚的大按钮，进入 submitting 态后禁双击。被动展示、读屏、返回、超时、后台通知、恢复旧卡或用户只说“好”都不发同意。通知只导航到卡。不同意则 POST /app/v1/confirm {kind:"proposal"或"trial",ref,decision:"decline"}，关闭当前请求，工具安全结果告诉模型“他没同意”；拒绝上报失败也不得执行，当前轮阻止重复拉起同一事项。 |
| 4. 同意后 | 仅在上述原生点击回调校验 challenge、未取消、仍为同一份方案后，POST /app/v1/confirm {kind,ref,decision:"confirm"} → {confirm_token}（同契约 14 行）。在最终 endpoint.call 的局部内存创建新的 JsonObject，覆盖任何输入凭证，注入 confirm_token，立即 POST /mcp tools/call 原名，参数含同一 ref、request_id。其他原始参数对象不可修改。token 一次、有效十分钟、绑定患者及 ref（`S/docs/contracts/04-tools.md:102`）；只有服务器受理返回 ok=true 才显示回执。 |
| 5. 返回和故障 | 取 MCP content[].text 内 JSON 或等价 structuredContent，校验 ok/error，再放行 data 的非密业务字段、say、card、as_of；保留 isError。删除目标操作返回中潜在的敏感键/值，未知错误映射为中文，不把 HTTP 原文接到模型。凭证不可进 ChatModel.complete 历史、schema 示例、原调用 args、PersonalStore、长结果文件、日志、HTTP body interceptor、通知、剪贴板或任务回放。断网/过期/已用/不匹配停手；不自动重签、重新提交或把同意移给另一个 ref。响应丢失先按已有回执/预约状态核实，界面写“正在核对提交结果”，不显示已办好；经再次本人确认恢复时保留原 request_id，由 S1 幂等返回同一结果（`S/contracts/fixtures/tools-walk.json:5`）。旋转屏幕复用同一挂起请求；进程死亡使旧按钮失效，重开先核实并重新取摘要。 |

在悬挂点前检查任务生命周期，取消相关协程及过期卡，排队时按 run + 调用实例分开，等人时间与 HTTP 超时分开计算。支付一类交给系统接管的原有交互不共享 Super-Line 凭证。原生确认只接受前台该请求的用户操作；任务的手机/网页自动化不可代点本应用这两个按钮，也不提供远程 approval action。实现时特别检查 `C/action/ConfirmDecision.kt:65` 的自主模式早退在 `:78` 的 ownApp 检查之前；显示受保护确认界面时，在早退之前拦截面向本应用该界面的自动输入，并在任务/胶囊的输入执行入口复核，防止自主模式绕行。用户读屏操作仍可完成原生确认。医院网页提交同样由 S1 的第二道门把关（`S/docs/contracts/04-tools.md:106`）。

### 2　三页和胶囊记忆

- **固定入口。** 在 `A/ui/ChatDrawer.kt:357`、`:1013`、`:1311` 增加 onPatientPage(page)，用既有 NavEntry 布局在正常抽屉顶端固定列出三项，避开可归档/删除/排序的会话数据。MainActivity.ChatWithDrawer（`A/ui/MainActivity.kt:533`）复用 close/导航回调。新增 `com.superline.app.pages.PatientPageActivity` 和枚举，写非导出 manifest 节点（模式见 `app/src/main/AndroidManifest.xml:169`）。点击任一项即打开一个占满内容区的 WebView，标题/返回和加载错误为原生；GET /app/v1/page-link?page=trajectory|memory|foryou → {url}，只接受受管 origin 和对应 /m/trajectory、/m/memory、/m/foryou。设备 Bearer 仅随 API；WebView 首次加载签发的含 t URL，服务端换取 12 小时范围的 sl_page cookie（`S/docs/contracts/01-architecture.md:25`），网页 JS 可用但无原生 token 桥，禁 file/content、本地文件跨域、任意导航和混合加载。外部出处只按明确点击以普通来源 URL 打开，不附带患者链接、Cookie 或 Bearer。过期时重新领链接一次；返回到原个人对话和滚动位置；不复用任务 WebTakeoverActivity。
- **记忆源替换。** 新增 `com.superline.app.memory.ServerPersonalMemory`。在 `C/personal/PersonalAgent.kt:78` 给 PersonalActions 提供可挂起的开场/写入/检索接口和默认实现；`A/personal/PersonalRuntime.kt:87` 注入实现，`C/personal/PersonalAgent.kt:167`、`:312` 走远端。首次开场通过受管 endpoint 调 mem_open({})；会话重建/记忆变更后刷新，结果 data 可用 address_as、about、habits、doing、text 的有界摘要进入“参考数据”段。模型用 remember(text) 时保留用户明确要求守卫，从**实际明确那条用户消息**取 source_text，调 mem_remember({text,source_text,category?,request_id})，text/source_text 各最多 200 字；成功回报 line_id/已记住，病程打卡引导走账本。recall_history(query) 转 mem_recall({query,limit})，query≤120、limit 1–20；同步重写 tool 描述和 system，告诉模型查胶囊，不能承诺查到完整旧聊天原文（`S/contracts/tools.json:627`、`:643`、`:686`，`S/docs/contracts/07-integrations.md:23`）。明确按主体隔离并尊重 useMemory 设置；停用后不上送记忆数据，主对话仍可使用。记忆服务不可用时如实说“现在取不到”，不要悄悄写入本机记忆或声称成功。个人资料中原本地记忆页（`A/ui/PersonalAgentScreen.kt:383`）引向同一“我的记忆”页，避免看到两套互相矛盾的数据。
- **结束一轮。** 在 `C/personal/PersonalAgent.kt:176` 的实际 batch、`:196` 的最终自然语言回复、`:221` 的 handled 三处收拢为 finishTurn。复用 `A/personal/PersonalRuntime.kt:49` 的 AtomicFile，将本轮 attemptedIds 的成功消息、最终回答、handled 标记和待发 OutboxTurn 同次提交。保留旧 JSON 的可选字段默认值；保留 `:214` 的超时说明和取消语义，未完成/失败的工具执行不写成患者的确认为事实。每个完成回合 POST /app/v1/turns {turn:[{role:"user"|"assistant",text,ts},…],request_id}，ts 使用该发言对应的带时区时间；request_id 在第一次入队生成并持久化，关联 batch，按先后发送，成功 2xx 再移除，失败退避/重启重送同 id。不要从整段历史重新截取，也不含 system、工具回执、token、进度、prompt_hint 或模型推理。C1 会按来源筛选患者自己的话（`S/docs/contracts/07-integrations.md:51`）；主动消息若只有助手内容，作为助手来源写入已完成回合，不补造 user 消息。A3 续说成功复用同一 finishTurn 路径。

### A2 提交与验收

| 建议提交 | 估算与上游风险 | JVM | 实验机安卓容器 |
|---|---|---|---|
| 1. Gate managed MCP submissions at dispatch | 元数据、来源和 endpoint 约 170–280 行；风险最高在 TaskRun、超时和绕行路径 | ConfirmDispatchTest 从 tools/list 解码标记，用真实 HTTP 适配器捕获请求。覆盖两工具、缺注解、未知标记、矛盾只读、同地址别名、伪造 token、后台任务/直连/批处理/无人值守；点前 tools/call 次数为零；普通只读及原支付行为回归。 | 对两个不同运行同时发起确认，确认其中一个，核对 S1 收到的 ref/项目准确；前后台、通知、远程任务和返回键均不能自动同意。 |
| 2. Bind native consent cards to one request | UI 与恢复约 230–370 行；个人页、任务页和生命周期交界 | ConfirmCoordinatorTest 拒绝、换方案、双击、超时、失效/已用凭证、确认后断线和重启；用独特假 token 检查捕获的模型输入、事件、存储、长结果与错误输出都不含它；只在最后 POST /mcp 的传输副本出现。 | **20 个独立预约方案**，记录每次 ref、点前/点后时间、合法点击次数、提交请求与真实预约条数。建议 10 次同意、5 次拒绝、5 次不点/离开/锁屏/旋转/断网，逐个在 S1 对账；预期点击前提交为零，同意只办已列项目一次，其余为零。另测试验同意/拒绝和连续双击；未签发、错 ref、过期的调用在服务器也被拒绝。 |
| 3. Open the three patient pages | 140–230 行；热点是公用抽屉 | PatientPageLinkTest 断言每个 query、允许的 origin/path 与过期重取一次，检测凭证没有附加到 WebView 请求或外部链接。 | 在个人对话打开侧栏，三项各点一次便到全屏目标；我的轨迹能读曲线、我的记忆能看来源、给你看看能看带出处的条目，返回保留会话；测试 cookie 失效及服务返回错误。 |
| 4. Use server memory and submit completed turns | 240–400 行；高风险是批量用户消息、取消和重复上送 | ServerPersonalMemoryTest 验 mem_open/remember/recall、开关、字段和真实来源；TurnOutboxTest 模拟响应丢失、两轮并发入队、旧 JSON、崩在落盘前/后和 ack 前，验证服务器同 id 只接受一次。 | 周叔说“以后复诊都约周四上午，记住”，看“我的记忆”来源和 C1 接收记录；清此 App 数据后用同一患者重装再问，应仍能回忆。断开 C1 要如实提示，恢复后旧 request_id 不新增记忆；检查每个完整回合只一份，聊天草稿/工具内部字段不上送。 |

## A3　主动消息、原生卡片、只读直连

估算为 920–1,510 行，测试另计。包内最高风险是进程重启后游标、应答和本地气泡各自前移。

### 1　让个人助手直接读服务端工具

新增 `com.superline.core.personal.PersonalToolRegistry` 和 Android 侧 ManagedReadTools，扩展 `C/personal/PersonalAgent.kt:168` 的预算、`:193` 的 complete(toolSpecs)、`:203` 的结果处理、`:284` 的 execute 为同一份不可变的**本轮快照**。保留原五个本地入口，先分派它们；受管动态工具可用目录中无冲突的原名做模型别名，内部索引始终保存 serverId + 原名 + descriptor。与本地或动态工具重名、失效、未知的映射都拒绝执行，勿按共同前缀猜原名。显式 remember 是 A2 的用户授权原生操作；A3 动态列表不增加任何写工具。把写入、设备操作等继续交给原有 delegate_task 路径，仅用户明确交办时才创建后台任务。

- 握手复用 HttpMcpEndpoint 和已有 token/地址校验（`A/settings/McpServerStore.kt:292`、`:324`，`C/cap/mcp/HttpMcpClient.kt:187`、`:195`）。新增只连接**受管一项**的获取函数，不用 `A/settings/McpServerStore.kt:224` 的“所有启用服务器并行、最多 15 秒”等待。Ready 后预热，单实例持有可关闭会话，设备/地址/令牌/目录/信任选项改变就失效；空闲或销毁时释放。断线可对无副作用的读操作重新初始化一次，失败则短时间内返回“现在取不到”并允许重试。
- 每次注册与实际调用都检查已启用、来源匹配、信任注解开启、allowedTools、目录准入、readOnlyHint **布尔 true**、无确认/破坏/对外风险；注解冲突或来源变更即拒绝，读调用也经 A2 的 guarded transport。由 `S/contracts/tools.json:1` 统计本版 34 个工具、22 个只读：ledger_query、ledger_timeline、scale_due、status_read、forecast、baseline、peers_compare、symptom_triage、sched_constraints、sched_rollout、mem_open、mem_recall、mem_list、news_search、news_for_me、trial_prescreen、trial_match_result、kb_literature、kb_guideline、kb_label、kb_insurance、today。逐名核对服务端目录而非只信模型或某个服务器自报的名字；记忆开关同样约束直接 mem_*。工具 schema 保留嵌套类型、枚举/范围/必填；对 reason 采用同一非密附加说明约定，不让模型提供患者身份、凭证或 URL。
- 当前轮工具回执去重继续使用已有机制（`C/personal/PersonalAgent.kt:204`），只限当前快照；数值问题包括“我下一针哪天”需在这轮查 status_read/today，提示词说明不能从历史复述。结果按 `S/docs/contracts/04-tools.md:20` 解封，校验 ok、server_time、today、as_of、data、say、card、warnings 或 error；服务端明确带 as_of 的数字才可按其时间陈述，估计值标注“估计”。MCP 解析器优先 content[].text，缺失才取 structuredContent（`C/cap/mcp/McpProtocol.kt:90`）。传给模型的有界结果不重复两份内容，裁剪时保留时间、truncated 和 card_id；必要时引导缩小查询。返回 isError/ToolResult 对应错误，不把异常拼入患者回答。超时和取消单独处理，抛 CancellationException，不让 `C/personal/PersonalAgent.kt:206` 的 runCatching 吞取消。一次会话实测耗时包括完整回答与网络往返。

### 2　气泡中的卡片

新增 `com.superline.app.cards.CardRepository`、CardDto、CardRefParser、SuperlineCardContent。接口只有 GET /app/v1/cards/{card_id}（设备 Bearer），顶层要求 card_id、type、title、created_at、data。支持任务书的六类以及契约多列的一类 confirm.trial（`S/docs/contracts/08-app-and-web.md:32`，`S/contracts/schemas/card.schema.json:4`）。

**解析边界。** 从 `A/ui/PersonalAgentScreen.kt:283` 的 PersonalReply 注入专用 renderer，保留原 MarkdownText/复制和表格。按行识别契约例子 ```` ```superline-card card_a1b2c3d4e5f6``` ```` 独占一行（CommonMark 会把单行写法当行内 code）；同时支持真正闭合的多行围栏，info 为 superline-card 而正文单个 ID，或 info 含 ID 且正文空。只在顶层助手段落、已完整闭合、ID 精确匹配 `^card_[0-9a-f]{12}$` 时解析，其他交还原 Markdown。不要对普通 code fence 中的示例、用户气泡、引用段落或半截流式标记发请求。可在现有 `A/ui/MarkdownModel.kt:125` 的 Code 分支外先做保边界分段，再把其余连续段落原样交 `A/ui/MarkdownText.kt:52`。同一个 cardId 在多个气泡/重组中以患者作用域合并请求；缓存仅含显示数据，切身份清空，确认状态必须实时查询。空态“正在取卡片”、读取失败“卡片暂时取不到／重试”，404/未知类型给可读摘要，不把 JSON 或 HTML 当页面执行。

| 类型 | 取哪些业务字段、周叔会看到什么 |
|---|---|
| chart.recovery | weeks、current.{p50,p10,p90}，可选 scenario.{label,p50,p10,p90}，goal_line、start.{week,pads}、note。Canvas 按周绘制中位线＋区间，双情景各有文字图例，目标线与起点给单位；旁列文字/读屏摘要，**估计**常显。校验数组等长、数值有限且区间有序，缺 scenario 就只画现有线，异常不补造点。 |
| confirm.booking | proposal_id、items[].{service,label,date,time,place,prep}、total_on_site_min_est，按件列出预计在院分钟。卡可以重看方案，仅在 A2 当前 Pending 的 ref、运行、challenge 都匹配时连接同一原生确认控制器；独立历史卡只读。 |
| confirm.trial | trial_id、title、what_happens、duration_min_est。向患者说明核对目的和预计耗时；同 A2 绑定当前请求才出现同意动作。 |
| push.news | item_id、三条 sentences、source.{name,url,date} 和 disclaimer，显示三句话、出处、日期及“这不是治疗建议”。 |
| push.trial | trial_id、title、why、unknown、next_step，分别列出可能适合之处、待核实处、下一步；申请核对经过 A2 的同意流程。 |
| receipt | what、when、where、reminders、可选 booking_id。显示已由服务端确认的事项、时间、地点和提醒。 |
| lab.diff | panel、items[].{name,value,unit,last,baseline,flag}。逐行列本次、上次、个人基线，缺数据明说，标志同时用文字表达；续说依 prompt_hint 现查。 |

Core 和上游通用 Markdown 不依赖网络；预览用具名数据，文件导出/复制以普通文本标题和关键内容为准，无障碍可按图例读数。实际 fixture `S/contracts/fixtures/card.json:1` 有 push.news 与 chart.recovery；其余类型按契约构造解析测试，再从真实 S1 取卡验证。

### 3　主动开口的生命周期

新增 `com.superline.app.inbox.InboxConsumer`、InboxNotifier、InboxService（一个进程内 owner）；扩展 `C/personal/PersonalAgent.kt:46` 的向后兼容状态和 `:104` 的唤醒条件，`A/personal/PersonalRuntime.kt:69` 暴露 receiveInbox 与恢复入口。不要让后台组件直接改 JSON 文件。单次 Runtime 调用与普通输入走同一串行队列，网络读取在锁外。

1. Ready 后按患者维度从持久游标（首次 0）发 GET /app/v1/inbox?since=<id>&wait=25；HTTP 读取超时须大于等待窗口（例如 35 秒）。按 `S/contracts/schemas/message.schema.json:4` 解析 messages[].{id,created_at,kind,speak,prompt_hint,card?,priority} 和响应 server_time。支持 lab_result/news/trial/reminder/task_receipt/scale_due/greeting；按序检查、去重和限长。成功空包继续长轮询；网络失败带抖动地退避，恢复前台/网络时尽快续拉，401 等待凭据修复。
2. 以服务端有序、不遗漏较小 id 的增量语义消费；同批按 id 排序，跨患者 id 不要求整数连续。每条消息在 `A/personal/PersonalRuntime.kt:49` 的**一次** update 中保存 assistant(speak,稳定的 inbox:<id> 来源)、可选卡、已处理 id/游标、待 ack 和非空 hint 的续说任务。使用服务端 created_at 作该气泡时间；id 与原有 UUID 可区分。落盘完成才 POST /app/v1/inbox/{id}/ack；2xx 移除待 ack，重启先重试 ack，再续拉。持久 ack 队列独立于 since，故“本机已落盘、ACK 丢失、服务端下一页为空”仍能收敛。遇到无法验证的消息停在该条之前并记录无内容错误，不能无声跳过；若服务端不保证有序增量，需指挥与 S1 对齐后再推进游标。
3. speak 先成为小茵一句话。有 prompt_hint 时走新的**内部触发类型**，在当前会话模型调用的事件上下文中放 hint、对应 msg id、既有 speak，显式标为服务端背景，不能作为患者同意或普通 user 发言。修订 `C/personal/PersonalAgent.kt:329` “不主动发送”对受管 inbox 的例外；保持既有用户/助手历史语义（`:226`），不调用 send(prompt_hint)。为主动续说仅开放 A3 读工具；不能 delegate/记忆写入/提交。模型查到最新值后追加一条助手回复，共享 A2 回合提交，不重复 speak。用户正在输入/确认时先保存 speak，续说排在进行中的模型回合之后；用户输入优先，按消息 id 绑回正确回复。以 pending/in-flight/completed 与落盘的回复来源恢复；只允许读工具的 in-flight 续说可重新生成，原子提交最多一个气泡。超时显示已收到的 speak，可以重试或稍后补答。
4. 前台可见个人页直接显示；App 在后台收到时同时发不含病情细节的普通通知（例如“小茵有一条新消息”）。按消息 id 创建稳定通知标识；点击显式 PendingIntent 到 `A/ui/MainActivity.kt:336` 的 EXTRA_OPEN_CONVERSATION=personal-main，`:416` 处理热/冷启动。只发一次展示，通知与本地持久化间若崩溃按稳定 ID 补发覆盖。不可把确认按钮设在通知里；POST_NOTIFICATIONS 被拒后保留会话消息。
5. 前台使用唯一 long-poll Job；需要离开界面仍接收时，在可见 Activity 内启动具有相应权限、用途声明和常驻提示的 dataSync 前台服务，前后台共享同一消费者，避免双连接（现有权限与样例 `app/src/main/AndroidManifest.xml:19`、`:317`）。通知渠道单独建立，服务停止/系统时限/进程被杀即取消请求、保存待处理状态，在系统允许或下次前台时恢复；强制停止期间只能补收，不能承诺此期间即时响铃。无需为每一条消息唤起一个 TaskService，更不能用已有定时任务的模拟输入冒充 inbox。实验机分别记录“正在后台接收”和“进程已停止后补收”的送达时刻。

### A3 提交与验收

| 建议提交 | 估算与上游风险 | JVM | 实验机安卓容器 |
|---|---|---|---|
| 1. Expose managed read-only tools to personal chat | 180–310 行；PersonalAgent 的 token 预算、循环和同步接口冲突高 | PersonalReadToolsTest 验 22 个读定义、原 5 工具、伪造写名/未知 id/禁用连接/标记冲突/重连目录变化均拒绝；实际 http 请求只发允许的工具并传正确嵌套参数，未启动任务。用两轮不同的 as_of 和数值验证不会复述前一轮。 | 新装完成后问“我下一针哪天”，记录发送至答案呈现的单调耗时，目标 ≤10 秒，S1 记录这轮真实查询，任务列表无新增；冷首次与预热状态分别测。再问需要操作手机的任务，委派仍正常。 |
| 2. Render referenced cards in personal replies | 400–650 行；Bubble/Markdown 共用路径，历史卡最易误触 | CardRefParserTest 覆盖契约单行、多行、普通代码内示例、半截流、重复 id；CardRepositoryTest 验同患者合并请求、无跨患者缓存、404；CardMappingTest 覆盖全部七类、坏数组和未知类型，用真实 fixtures 校准。 | 问“每天练满三组会怎样”，记录 forecast result.card 和 GET 返回 ID 一致；两条线、区间、图例及“估计”在同一气泡。分别打开化验差异、两种确认、推送及回执卡，放大字号/横屏、读屏、返回历史，旧卡点击不产生同意。 |
| 3. Persist inbox delivery and resume model replies | 220–350 行；与 finishTurn/AtomicFile 更新相交 | InboxConsumerTest 从 since=0 注入空包、重投、乱序批、取消、断网和 ACK 丢失；在落盘前、落盘后 ACK 前、续说前后重建 Runtime，核对仅一条 speak 和至多一次已提交续说。用真实 send 同时插入用户话，确认两类来源、回复及 request_id 分开。 | 不发任何消息，由 S1 产生化验事件，看到小茵先说、用 ledger_query/baseline 现查再解释；抓本轮不会把 hint 显示成周叔发言。等待时正常输入和查看任务，打开/关闭页面不重复收件。 |
| 4. Deliver background notifications and verify all flows | 120–200 行；服务生命周期和通知受系统限制 | InboxNotificationPolicyTest 核对状态与稳定通知 id；与可控失败的通知适配器测试落盘顺序和补发。 | 已授权前台启动，按 Home 后触发消息，见通知、点回同一主对话；关闭通知权限后回到会话仍有消息。断网再恢复、杀进程重开均无丢失/重复；复走四段流程，含时间机拨两天、三页一次点击、原生确认与卡片。 |

## 上游同步、接口缺口和交接证据

- **改动边界。** 业务 DTO、规则、解析器、纯状态机放 `core/src/main/kotlin/com/superline/`，Android 客户端/Keystore 适配、Compose、WebView、进程协调放 `app/src/main/java/com/superline/app/`；上游文件只承担装配/调用、显式默认参数、资源和向后兼容字段。对已有 PersonalActions 测试替身维持原默认行为，旧 PersonalState 用缺省字段反序列化，丢失/损坏文件沿用备份策略（`A/personal/PersonalRuntime.kt:34`）。用模块原有依赖（`core/build.gradle.kts:31`、`app/build.gradle.kts:101`）；不新增服务器路由或第三方 Android 图表库。合并上游先复核 MAP 的 30 天热度表，再跑启动、存储、工具分派与进度回归。
- **Apache-2.0 交付。** 分支沿用根 LICENSE 全文、NOTICE 中“Mika / Copyright 2026 wangzan101”以及适用的第三方版权、专利、商标和授权声明（`LICENSE:90`、`:98`、`:101`、`:107`，`NOTICE:1`，`licenses/THIRD_PARTY_NOTICES.md:1`）。在修改过的源文件/资源中加显著英文变更说明，生成/二进制资源在随附变更清单标原路径、修改者及变动。源码分发保留声明，APK 随包提供可读的 Apache-2.0 与 NOTICE，入口用“开源许可”；原作者名字按原文保留。分支品牌不表示上游背书。核对 assets/licenses 中的实际文件及 `A/ui/LicensesScreen.kt:52`，不能只改根目录许可证页。
- **契约实际边界。** `S/docs/contracts/08-app-and-web.md:7` 对 model.options 的元素、`:12`、`:13` 的摘要 envelope、`:10`、`:15` 的成功响应体、`:9` 的排序/重投未细化。客户端依明示字段实现，ack/turns 的 2xx 不要求假设的 success 字段；对 lookup 的 ref 来自请求路径，有回传 ref 时核对。需要指挥协调 S1 固化两份摘要 fixture、同一患者递增的 inbox 游标规则和 turns 按 request_id 幂等，确认/提交响应遗失时核对业务状态的行为；如需补契约由指挥改，无需 Android 修改共享内核。04 的“22”继续视作服务端命名约束，Android 内部实际是拼接总长 64（`S/docs/contracts/04-tools.md:12`，`C/cap/mcp/McpClient.kt:251`）。confirm.trial 是已经发布的卡类型（`S/docs/contracts/08-app-and-web.md:38`）。上传分属现成契约 multipart /app/v1/uploads → doc_id → doc_recognize，A1–A3 本次没有新增上传页面的验收项（同文件 16 行）。
- **执行与留证。** 实现分支在每次提交后按模块运行 `./gradlew :core:test :app:testDebugUnitTest`；出包用 `./gradlew :app:assembleDebug :app:compileDebugAndroidTestKotlin`；现有翻译检查为 `python3 tools/i18n/translations.py check`。实验机上的 Android instrumentation 由指挥在已授权的容器上运行 `./gradlew :app:connectedDebugAndroidTest` 或安装对应测试 APK 后运行 runner；沿用 PersonalHeaderTest、PersonalReplyCopyTest、ConfirmationDeviceTest 等实机覆盖。JVM 使用 MockWebServer、fake clock、fake ChatModel 与可注入存储故障，检测**真实发包次数**、请求内容与持久化结果；S1 集成用其契约 fixture 和真实 API 链路（四段顺序见 `S/contracts/fixtures/tools-walk.json:2`）；实验机使用测试患者/受控 S1，与指挥按授权配合。关键留证为包名与变体、首启录屏、预约 20 次逐项对账、断网重启前后消息 id 与气泡数、读工具响应耗时和日期/图卡截图。使用测试替代令牌验证凭证隔离，验收记录仅记方法、路径、状态、次数、无密业务关联。
