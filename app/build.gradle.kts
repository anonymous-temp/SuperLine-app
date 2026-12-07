import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    // 插件 manifest/注册表用 kotlinx.serialization(依赖已经在 libs 里,core 也在用)
    alias(libs.plugins.kotlin.serialization)
}

// 关于页上的构建编号:当前提交的短哈希;没有 git(如从源码包编译)时写 dev
val gitHash: String = runCatching {
    providers.exec { commandLine("git", "rev-parse", "--short=7", "HEAD") }.standardOutput.asText.get().trim()
}.getOrNull()?.takeIf { it.isNotEmpty() } ?: "dev"

// superline: Only Gradle properties supply the managed install configuration.
val baseProperty = "superlineBaseUrl"
val tokenProperty = "superlineDeviceToken"
val superlineBaseUrl = providers.gradleProperty("superlineBaseUrl").orNull.orEmpty()
val superlineDeviceToken = providers.gradleProperty("superlineDeviceToken").orNull.orEmpty()
val openEnrollment = providers.gradleProperty("superlineOpenEnrollment").orNull == "true"
val signingFile = providers.environmentVariable("SUPERLINE_RELEASE_SIGNING_FILE").orNull
val releaseSigning = signingFile?.let { path ->
    Properties().apply { file(path).inputStream().use(::load) }
}

fun javaString(value: String, property: String): String {
    if (value.any { it.isISOControl() }) throw GradleException(property)
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

fun requireManagedConfig() {
    if (superlineBaseUrl.isBlank()) throw GradleException(baseProperty)
    if (!openEnrollment && superlineDeviceToken.isBlank()) throw GradleException(tokenProperty)
    if (openEnrollment && superlineDeviceToken.isNotEmpty()) throw GradleException(tokenProperty)
    if (openEnrollment && !superlineBaseUrl.startsWith("https://")) throw GradleException(baseProperty)
}

if (openEnrollment || providers.gradleProperty(baseProperty).isPresent || providers.gradleProperty(tokenProperty).isPresent) {
    requireManagedConfig()
}

val validateManagedConfig = tasks.register("validateSuperlineManagedConfig") {
    doLast { requireManagedConfig() }
}

tasks.matching { it.name == "generateReleaseBuildConfig" || it.name == "generatePerfBuildConfig" }.configureEach {
    dependsOn(validateManagedConfig)
}

// superline: A debug APK packaged without the SuperLine properties is plain Mika: its promotion cards, the phone's own speech
// recognizer and a model the user brings. A team build of that was tested as SuperLine, so packaging refuses it unless
// -PdevInstall asks for the upstream variant on purpose (the lab's compile and test lanes pass it).
val validateSuperlineDebugApk = tasks.register("validateSuperlineDebugApk") {
    val provisioned = superlineBaseUrl.isNotEmpty()
    val upstreamOnPurpose = providers.gradleProperty("devInstall").isPresent
    doLast {
        if (!provisioned && !upstreamOnPurpose) throw GradleException(
            "This APK would be plain Mika, not SuperLine. Build with " +
                "-PsuperlineBaseUrl=https://85.189.66.192 -PsuperlineOpenEnrollment=true (see .github/README.md), " +
                "or add -PdevInstall to build the upstream variant on purpose."
        )
    }
}
tasks.matching { it.name == "packageDebug" }.configureEach { dependsOn(validateSuperlineDebugApk) }

val validateReleaseSigning = tasks.register("validateSuperlineReleaseSigning") {
    doLast {
        if (!openEnrollment || releaseSigning == null) {
            throw GradleException("superline release requires open enrollment and SUPERLINE_RELEASE_SIGNING_FILE")
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(validateReleaseSigning) }

val superlineApplicationId = if (openEnrollment || superlineDeviceToken.startsWith("enroll_")) "com.superline.mobile" else "com.superline.app"

// superline: the product name as people see it (owner, 2026-11-29: 「SuperLine」).
val BRAND = "SuperLine"

/**
 * superline: Chinese copy reads with full-width punctuation and a space between Chinese and a Latin word.
 * Upstream writes ASCII `,;:?!()` inside Chinese sentences; this only touches marks that follow (or, for an
 * opening parenthesis, touch) a Chinese character, so times, versions, URLs and format specifiers stay as they are.
 */
fun chineseTypography(text: String): String {
    fun han(ch: Char?) = ch != null && (Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN || ch in "」』）》】”。")
    val wide = mapOf(',' to '，', ';' to '；', ':' to '：', '?' to '？', '!' to '！')
    val out = StringBuilder()
    var open = 0
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        val prev = out.lastOrNull()
        val next = text.getOrNull(i + 1)
        when {
            ch in wide && han(prev) && !(ch == ':' && next == '/') -> {
                out.append(wide.getValue(ch))
                while (text.getOrNull(i + 1) == ' ') i++
            }
            ch == '(' && (han(prev) || han(next)) -> { open++; out.append('（') }
            ch == ')' && (open > 0 || han(prev)) -> { if (open > 0) open--; out.append('）') }
            else -> out.append(ch)
        }
        i++
    }
    // A space between Chinese and the product name, as upstream writes 「打开 Mika 的无障碍」.
    return out.toString()
        .replace(Regex("(?<=\\p{IsHan})$BRAND"), " $BRAND")
        .replace(Regex("$BRAND(?=\\p{IsHan})"), "$BRAND ")
}

// superline: Keep upstream translations as source resources. Managed variants use the product's vocabulary.
val managedResourcesDir = layout.buildDirectory.dir("generated/superline/main-res")
val managedResources = tasks.register<Sync>("syncSuperlineResources") {
    from("src/main/res")
    into(managedResourcesDir)
    // The rewrite rules live in this script, not in the copied files: without this input Gradle keeps the old output.
    inputs.file(project.buildFile)
    inputs.property("brand", BRAND)
    val wordmark = Regex("(?i)Mika|米卡|мика|میکا|小茵|Super-Line|(?<![/A-Za-z0-9_])superline(?![/A-Za-z0-9_])")
    val webUrl = Regex("https?://[^\\s<]+")
    val stringElement = Regex("(<(?:string|item)\\b[^>]*>)([^<]*)(</(?:string|item)>)")
    filesMatching("values*/strings*.xml") {
        val usePlainChinese = path.startsWith("values-zh/") && name != "strings_calls.xml"
        val resourceName = Regex("name=\"([^\"]+)\"")
        filter { line: String ->
            stringElement.replace(line) { element ->
                val (start, content, end) = element.destructured
                val key = resourceName.find(start)?.groupValues?.get(1)
                val urls = webUrl.findAll(content).map { it.range }.toList()
                val translated = if (key == "superline_license_attribution") content else wordmark.replace(content) { name ->
                    if (urls.any { name.range.first in it }) name.value else BRAND
                }
                val copy = if (!usePlainChinese) translated else when (key) {
                    "chat_empty_prompt" -> "想让 $BRAND 帮你做什么？"
                    "drawer_personal" -> "和 $BRAND 聊天"
                    // A patient does not know 风控; the model also picks this reason for an app stuck on its start screen.
                    "takeover_reason_access_blocked" -> "App 不让继续"
                    else -> chineseTypography(translated.replace("您", "你").replace("演示", "示例"))
                }
                start + copy + end
            }
        }
    }
}

android {
    namespace = "com.wangzan101.mika"
    compileSdk = 36

    if (superlineBaseUrl.isNotEmpty()) {
        sourceSets.getByName("main").res.setSrcDirs(listOf(managedResourcesDir))
    }

    defaultConfig {
        // superline: Use a separate install identity while retaining the component namespace.
        applicationId = superlineApplicationId
        val scheduleAction = "$superlineApplicationId.SCHEDULE"
        manifestPlaceholders["superlineScheduleAction"] = scheduleAction
        buildConfigField("String", "SUPERLINE_SCHEDULE_ACTION", "\"$scheduleAction\"")
        minSdk = 29
        targetSdk = 35
        // superline: 107 is the first build the server offers the realtime call (bootstrap `voice.realtime_call`).
        versionCode = 114
        versionName = "1.0.14"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GIT_HASH", "\"$gitHash\"")
        // 关于页版本号后的 Beta 标记;出正式版时改成 false
        buildConfigField("String", "SUPERLINE_BASE_URL", javaString(superlineBaseUrl, baseProperty))
        buildConfigField("String", "SUPERLINE_DEVICE_TOKEN", javaString(superlineDeviceToken, tokenProperty))
        buildConfigField("boolean", "SUPERLINE_OPEN_ENROLLMENT", openEnrollment.toString())
        buildConfigField("boolean", "BETA", (!openEnrollment).toString())
        buildConfigField("boolean", "ADB_LOGS", "false")
    }

    // 沙箱程序只有 arm64 版本(jniLibs/arm64-v8a);APK 不限 ABI,别的设备照常安装、显示「此设备不支持沙箱」。
    // 沙箱程序要从 nativeLibraryDir 直接执行,安装时必须解到磁盘
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // 离线识别(sherpa-onnx AAR)只用 arm64-v8a;AAR 里另外几种架构的库不打进 APK,别的设备显示「此设备不支持离线识别」。
            // 按文件名前缀排除(以后版本多出的 sherpa/onnxruntime 库也排除);不整目录排除,ML Kit 等别的库这些架构照常带
            excludes += listOf("armeabi-v7a", "x86", "x86_64").flatMap { abi -> listOf("lib/$abi/libsherpa-onnx*.so", "lib/$abi/libonnxruntime*.so") }
        }
    }

    // 发布用的包(perf、release)按架构再出一份:除了全架构包,另出只带 arm64-v8a 原生库的小包。
    // 两个包代码、资源、版本号、签名都一样,只差 lib/ 下的其他架构;各自是完整 APK,不是一起安装的拆分包。
    // 产物:app-universal-<类型>.apk、app-arm64-v8a-<类型>.apk。拆分对所有构建类型生效,
    // 所以只在这次构建要出 perf/release 包时打开,单独构建调试包时产物仍是 app-debug.apk。
    splits {
        abi {
            isEnable = gradle.startParameter.taskNames.any { Regex("(?i)(perf|release)").containsMatchIn(it) }
            reset()
            include("arm64-v8a")
            isUniversalApk = true
        }
    }
    // 自带的运行环境(assets/runtime/rootfs.tar.xz,tools/sandbox/build-runtime.py 生成)已是 xz,不再压一遍
    // 组件库的开发页 assets/miniapp-lib/1/test.html 留在源码里(在那个目录起本地服务器就能打开),不进 APK;
    // 写了这一项就不再套 aapt 的缺省规则,前面几条照抄缺省(隐藏文件、版本库目录、备份文件)
    androidResources {
        noCompress += "xz"
        ignoreAssetsPatterns += listOf(
            "!.svn", "!.git", "!.ds_store", "!*.scc", ".*", "<dir>_*", "!CVS", "!thumbs.db", "!picasa.ini", "!*~",
            "!test.html",
        )
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // 评测任务集(仓库根目录 eval/tasks)打进测试包的 assets,真机评测跑器从那里读题
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("eval/tasks"))

    if (releaseSigning != null) {
        signingConfigs.create("superlineRelease") {
            storeFile = file(releaseSigning.getProperty("storeFile"))
            storePassword = releaseSigning.getProperty("storePassword")
            keyAlias = releaseSigning.getProperty("keyAlias")
            keyPassword = releaseSigning.getProperty("keyPassword")
        }
    }

    buildTypes {
        getByName("release") {
            // Mika's release uses the Android plugin defaults for both settings.
            isMinifyEnabled = false
            isShrinkResources = false
            if (releaseSigning != null) signingConfig = signingConfigs.getByName("superlineRelease")
        }
        // 真机验收时并排安装,保留发行版和用户数据;默认构建标识不变。
        // superline: A provisioned debug APK always installs beside the release app.
        if (providers.gradleProperty("devInstall").isPresent || superlineBaseUrl.isNotEmpty()) getByName("debug") {
            applicationIdSuffix = ".dev"
            resValue("string", "app_name", "SuperLine 测试")
        }
        // 看流畅度用的包:和发布版一样不可调试(调试包不做预先编译,界面慢好几倍,手感不作数),
        // 用本机调试签名,能直接覆盖调试包、保留数据;可被性能工具采样。./gradlew :app:assemblePerf
        create("perf") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isProfileable = true
            matchingFallbacks += "release"
            // 真机比较滑动手感也用优化包,仍覆盖 .dev 测试版并保留它的数据。
            if (providers.gradleProperty("devInstall").isPresent) {
                applicationIdSuffix = ".dev"
                resValue("string", "app_name", "SuperLine 测试")
            }
        }
        // 本地日志检查包：并排安装，允许 adb run-as，首次启动即记录详细 Trace。
        create("logs") {
            initWith(getByName("perf"))
            applicationIdSuffix = ".logs"
            versionNameSuffix = "-logs"
            isDebuggable = true
            isProfileable = false
            resValue("string", "app_name", "SuperLine 测试")
            buildConfigField("boolean", "ADB_LOGS", "true")
            matchingFallbacks += "release"
        }
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
}

if (superlineBaseUrl.isNotEmpty()) tasks.named("preBuild") { dependsOn(managedResources) }
tasks.withType<Test>().configureEach { dependsOn(managedResources) }

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(libs.protobuf.lite)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.window)
    implementation(libs.androidx.webkit)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.xz)
    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)
    implementation(libs.commonmark.ext.gfm.strikethrough)
    // 两种识别模型都随 APK 安装；首次使用不依赖 Play 服务下载。
    implementation(libs.mlkit.text.recognition)
    implementation(libs.mlkit.text.recognition.chinese)
    // 微信绑定二维码只在本机编码，不调用在线图片服务。
    implementation(libs.zxing.core)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    // 离线语音识别:sherpa-onnx 2.0.3(静态链接 onnxruntime),不在 Maven 上,放在 app/libs,校验值见 app/libs/README.md
    implementation(files("libs/sherpa-onnx-2.0.3-static.aar"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    // 沙箱路径契约(core 的 testFixtures):AndroidSandbox 在 JVM 与真机上都跑同一套
    testImplementation(testFixtures(project(":core")))
    androidTestImplementation(testFixtures(project(":core")))

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    // Compose BOM 的旧传递版本在 Android 17 上调用已移除的 InputManager.getInstance。
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.junit)
}

// JVM 单测只在 debug 上跑:release/perf/logs 的代码与 debug 相同,各编一遍、跑一遍只是重复(裸 :app:test 还会因此内存不够)
androidComponents {
    beforeVariants { variant -> if (variant.buildType != "debug") variant.enableUnitTest = false }
}

// LicensesTest 读仓库的 licenses/THIRD_PARTY_NOTICES.md:让它参与测试的增量判断
tasks.withType<Test>().configureEach {
    inputs.file(rootProject.file("licenses/THIRD_PARTY_NOTICES.md")).withPropertyName("thirdPartyNotices")
}
