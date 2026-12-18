plugins {
    // 注意：这里**不能**应用 org.jetbrains.kotlin.android（KGP）。
    // AGP 9 使用内置 Kotlin，KGP 会与它冲突（详见 gradle.properties 的注释）。
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// ── 注入脚本同步 ───────────────────────────────────────────────────────────
// 注入脚本由仓库根目录的 Vite 构建产出（同一份产物既做油猴脚本、也在壳内注入）。
// 这里只做"拷贝到 assets"，不在 Gradle 里调 npm，避免构建链路耦合。
val injectScriptSrc = rootProject.projectDir.parentFile.resolve("dist/xxt-auto.user.js")
// 注意：Android SourceSet API 不接受 Provider，只能是 File/字符串等具体值
val generatedAssetsDir: File = layout.buildDirectory.dir("generated/injectAssets").get().asFile

val syncInjectScript by tasks.registering(Copy::class) {
    description = "把 Vite 产出的注入脚本同步为 assets/inject.js"
    from(injectScriptSrc) { rename { "inject.js" } }
    into(generatedAssetsDir)
    doFirst {
        if (!injectScriptSrc.exists()) {
            error("找不到注入脚本产物：$injectScriptSrc\n请先在仓库根目录执行：npm run build")
        }
    }
    // ⚠️ **每次都重新拷贝**（2026-11-04 实测踩坑）：
    //    Gradle 的 up-to-date 检查偶尔会漏掉"源文件变了但 dist 变了"的情况，
    //    结果 APK 里塞的是**旧的注入脚本** → App 跑的是上一版逻辑，
    //    表现为"我明明改了代码但行为没变"，极难排查。
    //    注入脚本只有几十 KB，每次拷贝的开销可以忽略。
    outputs.upToDateWhen { false }
}

android {
    namespace = "top.xxtauto.app"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }
    defaultConfig {
        applicationId = "top.xxtauto.app"
        minSdk = 24
        targetSdk = 36
        /**
         * ⚠️ **版本号（2026-11-15 升到 4.0.0）**。
         *
         * 从 3.0.0 → 4.0.0 的依据：这一版累计修了大量实质问题，
         * 不是小补丁：
         * - 模型链路整体重做（本机转发 → 云端直连）
         * - 刷课倍速/自动跳节首次真机跑通（等效 21.7x）
         * - 整卷题数被单题探测覆盖（修了四处）
         * - 分数解析、重做次数、筛选归属
         * - 图片题双处警示 + 提交文案说真话
         * - APK 体积 54MB → 29.5MB
         * - 模型列表可见性、`**` 渲染
         *
         * `versionCode` 必须**单调递增**（34 → 40），否则覆盖安装会被拒。
         */
        versionCode = 82
        versionName = "4.3.10"
        resourceConfigurations += listOf("zh", "en")

        /**
         * ⚠️ **只打 arm 架构**（2026-11-14 加，修「APK 从 9.6MB 涨到 54MB」）。
         *
         * ## 原因
         *
         * ML Kit 中文离线 OCR（bundled 版）给每个 ABI 都带一份原生库：
         * ```
         * lib/x86_64/libmlkit_google_ocr_pipeline.so   11.6MB
         * lib/x86/libmlkit_google_ocr_pipeline.so      11.5MB
         * lib/arm64-v8a/libmlkit_google_ocr_pipeline.so 11.0MB
         * lib/armeabi-v7a/libmlkit_google_ocr_pipeline.so 6.7MB
         * ```
         * 四份加起来 40MB+，而 **x86/x86_64 只有模拟器用**，真机全是 arm。
         *
         * ## 取舍
         *
         * 保留 `arm64-v8a`（现代手机）+ `armeabi-v7a`（老手机兜底），
         * 砍掉两个 x86 → **省约 23MB**。
         */
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // ── 签名（M5）─────────────────────────────────────────────
    // 自签名 keystore（自己用的 App，不需要上架签名）。
    // 口令写在 build.gradle.kts 里是刻意的：这是个人工具，不进任何仓库/分发渠道。
    // ⚠️ keystore 文件本身**不要提交到公开仓库**（.gitignore 已排除 android/keystore）。
    signingConfigs {
        create("release") {
            // keystore 放在 android/keystore/（与 app/ 平级）→ 路径要 ../keystore/
            storeFile = file("../keystore/xxtauto.jks")
            storePassword = "xxtauto2026"
            keyAlias = "xxtauto"
            keyPassword = "xxtauto2026"
            /**
             * ⚠️ **补上 v3/v4 签名方案**（2026-11-15 加，为装到新手机）。
             *
             * 原来 APK 只有 **v2** 签名（`apksigner verify -v` 实测）：
             * ```
             * v1: false   v2: true   v3: false
             * ```
             *
             * Android 9+ 支持 v3；**小米 HyperOS / Android 14+ 对只带 v2 的包
             * 偶发「解析包错误」**。补上后兼容性最好，同证书可直接覆盖升级。
             */
            enableV3Signing = true
            enableV4Signing = true
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = false
            // 用自签名（release 与 debug 同签名 → debug 装的包能被 release 直接覆盖升级）
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {

        // 图片题路径里有 android.util.Log 调用；纯 JVM 单测下这些桩会抛

        // 「not mocked」，必须让它们返回默认值，否则视觉链的端到端测试永远 0 题。

        unitTests.isReturnDefaultValues = true

    }


    buildFeatures {
        compose = true
    }

    sourceSets["main"].assets.srcDir(generatedAssetsDir)

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

tasks.named("preBuild") {
    dependsOn(syncInjectScript)
}

// Kotlin 编译目标（KGP 的顶层扩展；AGP 内置 Kotlin 已用 android.builtInKotlin=false 关闭）
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    // 不用 compose-bom：BOM 会把 compose 拉到 1.12.x，其 minCompileSdk=37，本机只有 android-36.1
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // ML Kit 中文离线 OCR（bundled 版：模型打进 APK，不需要 Play 服务/运行时下载）
    // 用途：扫描卷的图片题干 → 本地识别成文字 → 交给文本模型作答（免视觉 API）
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")

    // 单元测试：org.json 让 LlmClient 能在纯 JVM 里跑（Android 的 org.json 在单测里是空实现）
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
