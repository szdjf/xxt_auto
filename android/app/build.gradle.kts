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
        versionCode = 34
        versionName = "3.0.0"
        resourceConfigurations += listOf("zh", "en")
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
