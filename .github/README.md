# SuperLine 安卓端

SuperLine 是给长期看病的人用的手机助手：记病程、看懂化验和复查的变化、替你在手机上跑腿（打开 App、查信息、订提醒），并且记得你说过的事。

- 安卓端：本仓库，基于开源项目 [Mika](https://github.com/wangzan101/Mika)（Apache-2.0）改造，许可和第三方声明见 `LICENSE`、`NOTICE`。
- 服务端：<https://github.com/anonymous-temp/SuperLine-server>
- 下载正式版：<https://85.189.66.192/>

改代码、发版之前，先读 [`superline-docs/LESSONS.md`](../superline-docs/LESSONS.md)（犯过的错和以后怎么做）和 [`AGENTS.md`](../AGENTS.md)。

## 编译

需要 JDK 17 和 Android SDK 36。

```bash
./gradlew :app:assembleDebug -PsuperlineBaseUrl=https://85.189.66.192 -PsuperlineOpenEnrollment=true
```

- 安装包在 app/build/outputs/apk/debug 目录下。它和正式版并排安装（包名 `com.superline.mobile.dev`，桌面名「SuperLine 测试」），连的是线上服务端，第一次打开会注册一个新账号。
- 用 Android Studio 的话，把这两行写进 `~/.gradle/gradle.properties`，之后直接点运行：

  ```properties
  superlineBaseUrl=https://85.189.66.192
  superlineOpenEnrollment=true
  ```

- **不带这两个参数编出来的是原版 Mika**：有 Mika 的推广卡、用手机自带的语音识别、要自己配模型，和 SuperLine 不是一个东西。所以不带参数时编译会直接停下并提示。确实要编原版时加 `-PdevInstall`。
- 正式包要用发布签名，签名密钥不在仓库里，由维护者出包。调试包签名不同，不能覆盖安装正式版。

## 测试

```bash
./gradlew :core:testDebugUnitTest :app:testDebugUnitTest -PdevInstall
```

## 代码在哪

| 位置 | 内容 |
|---|---|
| `app/src/main/java/com/superline/app/` | SuperLine 自己的部分：账号、服务端连接、病程页面、崩溃上报、语音 |
| `app/src/main/java/com/wangzan101/mika/` | 上游 Mika。必须改时只改最小的一处，并写 `// superline:` 注释 |
| `core/` | 上游的任务循环、模型和工具 |
| `app/build.gradle.kts` | 品牌名和中文标点在编译时统一改写（`syncSuperlineResources`），不要逐个手改字符串 |
| `superline-docs/` | 错误清单 `LESSONS.md`、改造地图 `MAP.md`、设计说明 `A-DESIGN.md` |

## 崩溃怎么查

App 会把崩溃和系统的退出记录在下次打开时发到服务端的「意见反馈」（以【崩溃】开头，带堆栈）。有人说闪退，先去那里看，不要猜。
