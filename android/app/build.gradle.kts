plugins {
    // 娉ㄦ剰锛氳繖閲?*涓嶈兘**搴旂敤 org.jetbrains.kotlin.android锛圞GP锛夈€?
    // AGP 9 浣跨敤鍐呯疆 Kotlin锛孠GP 浼氫笌瀹冨啿绐侊紙璇﹁ gradle.properties 鐨勬敞閲婏級銆?
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// 鈹€鈹€ 娉ㄥ叆鑴氭湰鍚屾 鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€
// 娉ㄥ叆鑴氭湰鐢变粨搴撴牴鐩綍鐨?Vite 鏋勫缓浜у嚭锛堝悓涓€浠戒骇鐗╂棦鍋氭补鐚磋剼鏈€佷篃鍦ㄥ３鍐呮敞鍏ワ級銆?
// 杩欓噷鍙仛"鎷疯礉鍒?assets"锛屼笉鍦?Gradle 閲岃皟 npm锛岄伩鍏嶆瀯寤洪摼璺€﹀悎銆?
val injectScriptSrc = rootProject.projectDir.parentFile.resolve("dist/xxt-auto.user.js")
// 娉ㄦ剰锛欰ndroid SourceSet API 涓嶆帴鍙?Provider锛屽彧鑳芥槸 File/瀛楃涓茬瓑鍏蜂綋鍊?
val generatedAssetsDir: File = layout.buildDirectory.dir("generated/injectAssets").get().asFile

val syncInjectScript by tasks.registering(Copy::class) {
    description = "鎶?Vite 浜у嚭鐨勬敞鍏ヨ剼鏈悓姝ヤ负 assets/inject.js"
    from(injectScriptSrc) { rename { "inject.js" } }
    into(generatedAssetsDir)
    doFirst {
        if (!injectScriptSrc.exists()) {
            error("鎵句笉鍒版敞鍏ヨ剼鏈骇鐗╋細$injectScriptSrc\n璇峰厛鍦ㄤ粨搴撴牴鐩綍鎵ц锛歯pm run build")
        }
    }
    // 鈿狅笍 **姣忔閮介噸鏂版嫹璐?*锛?026-11-04 瀹炴祴韪╁潙锛夛細
    //    Gradle 鐨?up-to-date 妫€鏌ュ伓灏斾細婕忔帀"婧愭枃浠跺彉浜嗕絾 dist 鍙樹簡"鐨勬儏鍐碉紝
    //    缁撴灉 APK 閲屽鐨勬槸**鏃х殑娉ㄥ叆鑴氭湰** 鈫?App 璺戠殑鏄笂涓€鐗堥€昏緫锛?
    //    琛ㄧ幇涓?鎴戞槑鏄庢敼浜嗕唬鐮佷絾琛屼负娌″彉"锛屾瀬闅炬帓鏌ャ€?
    //    娉ㄥ叆鑴氭湰鍙湁鍑犲崄 KB锛屾瘡娆℃嫹璐濈殑寮€閿€鍙互蹇界暐銆?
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
         * 鈿狅笍 **鐗堟湰鍙凤紙2026-11-15 鍗囧埌 4.0.0锛?*銆?
         *
         * 浠?3.0.0 鈫?4.0.0 鐨勪緷鎹細杩欎竴鐗堢疮璁′慨浜嗗ぇ閲忓疄璐ㄩ棶棰橈紝
         * 涓嶆槸灏忚ˉ涓侊細
         * - 妯″瀷閾捐矾鏁翠綋閲嶅仛锛堟湰鏈鸿浆鍙?鈫?浜戠鐩磋繛锛?
         * - 鍒疯鍊嶉€?鑷姩璺宠妭棣栨鐪熸満璺戦€氾紙绛夋晥 21.7x锛?
         * - 鏁村嵎棰樻暟琚崟棰樻帰娴嬭鐩栵紙淇簡鍥涘锛?
         * - 鍒嗘暟瑙ｆ瀽銆侀噸鍋氭鏁般€佺瓫閫夊綊灞?
         * - 鍥剧墖棰樺弻澶勮绀?+ 鎻愪氦鏂囨璇寸湡璇?
         * - APK 浣撶Н 54MB 鈫?29.5MB
         * - 妯″瀷鍒楄〃鍙鎬с€乣**` 娓叉煋
         *
         * `versionCode` 蹇呴』**鍗曡皟閫掑**锛?4 鈫?40锛夛紝鍚﹀垯瑕嗙洊瀹夎浼氳鎷掋€?
         */
        versionCode = 103
        versionName = "4.3.31"
        resourceConfigurations += listOf("zh", "en")

        /**
         * 鈿狅笍 **鍙墦 arm 鏋舵瀯**锛?026-11-14 鍔狅紝淇€孉PK 浠?9.6MB 娑ㄥ埌 54MB銆嶏級銆?
         *
         * ## 鍘熷洜
         *
         * ML Kit 涓枃绂荤嚎 OCR锛坆undled 鐗堬級缁欐瘡涓?ABI 閮藉甫涓€浠藉師鐢熷簱锛?
         * ```
         * lib/x86_64/libmlkit_google_ocr_pipeline.so   11.6MB
         * lib/x86/libmlkit_google_ocr_pipeline.so      11.5MB
         * lib/arm64-v8a/libmlkit_google_ocr_pipeline.so 11.0MB
         * lib/armeabi-v7a/libmlkit_google_ocr_pipeline.so 6.7MB
         * ```
         * 鍥涗唤鍔犺捣鏉?40MB+锛岃€?**x86/x86_64 鍙湁妯℃嫙鍣ㄧ敤**锛岀湡鏈哄叏鏄?arm銆?
         *
         * ## 鍙栬垗
         *
         * 淇濈暀 `arm64-v8a`锛堢幇浠ｆ墜鏈猴級+ `armeabi-v7a`锛堣€佹墜鏈哄厹搴曪級锛?
         * 鐮嶆帀涓や釜 x86 鈫?**鐪佺害 23MB**銆?
         */
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // 鈹€鈹€ 绛惧悕锛圡5锛夆攢鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€鈹€
    // 鑷鍚?keystore锛堣嚜宸辩敤鐨?App锛屼笉闇€瑕佷笂鏋剁鍚嶏級銆?
    // 鍙ｄ护鍐欏湪 build.gradle.kts 閲屾槸鍒绘剰鐨勶細杩欐槸涓汉宸ュ叿锛屼笉杩涗换浣曚粨搴?鍒嗗彂娓犻亾銆?
    // 鈿狅笍 keystore 鏂囦欢鏈韩**涓嶈鎻愪氦鍒板叕寮€浠撳簱**锛?gitignore 宸叉帓闄?android/keystore锛夈€?
    signingConfigs {
        create("release") {
            // keystore 鏀惧湪 android/keystore/锛堜笌 app/ 骞崇骇锛夆啋 璺緞瑕?../keystore/
            storeFile = file("../keystore/xxtauto.jks")
            storePassword = "xxtauto2026"
            keyAlias = "xxtauto"
            keyPassword = "xxtauto2026"
            /**
             * 鈿狅笍 **琛ヤ笂 v3/v4 绛惧悕鏂规**锛?026-11-15 鍔狅紝涓鸿鍒版柊鎵嬫満锛夈€?
             *
             * 鍘熸潵 APK 鍙湁 **v2** 绛惧悕锛坄apksigner verify -v` 瀹炴祴锛夛細
             * ```
             * v1: false   v2: true   v3: false
             * ```
             *
             * Android 9+ 鏀寔 v3锛?*灏忕背 HyperOS / Android 14+ 瀵瑰彧甯?v2 鐨勫寘
             * 鍋跺彂銆岃В鏋愬寘閿欒銆?*銆傝ˉ涓婂悗鍏煎鎬ф渶濂斤紝鍚岃瘉涔﹀彲鐩存帴瑕嗙洊鍗囩骇銆?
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
            // 鐢ㄨ嚜绛惧悕锛坮elease 涓?debug 鍚岀鍚?鈫?debug 瑁呯殑鍖呰兘琚?release 鐩存帴瑕嗙洊鍗囩骇锛?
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

        // 鍥剧墖棰樿矾寰勯噷鏈?android.util.Log 璋冪敤锛涚函 JVM 鍗曟祴涓嬭繖浜涙々浼氭姏

        // 銆宯ot mocked銆嶏紝蹇呴』璁╁畠浠繑鍥為粯璁ゅ€硷紝鍚﹀垯瑙嗚閾剧殑绔埌绔祴璇曟案杩?0 棰樸€?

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

// Kotlin 缂栬瘧鐩爣锛圞GP 鐨勯《灞傛墿灞曪紱AGP 鍐呯疆 Kotlin 宸茬敤 android.builtInKotlin=false 鍏抽棴锛?
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    // 涓嶇敤 compose-bom锛欱OM 浼氭妸 compose 鎷夊埌 1.12.x锛屽叾 minCompileSdk=37锛屾湰鏈哄彧鏈?android-36.1
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // ML Kit 涓枃绂荤嚎 OCR锛坆undled 鐗堬細妯″瀷鎵撹繘 APK锛屼笉闇€瑕?Play 鏈嶅姟/杩愯鏃朵笅杞斤級
    // 鐢ㄩ€旓細鎵弿鍗风殑鍥剧墖棰樺共 鈫?鏈湴璇嗗埆鎴愭枃瀛?鈫?浜ょ粰鏂囨湰妯″瀷浣滅瓟锛堝厤瑙嗚 API锛?
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")

    // 鍗曞厓娴嬭瘯锛歰rg.json 璁?LlmClient 鑳藉湪绾?JVM 閲岃窇锛圓ndroid 鐨?org.json 鍦ㄥ崟娴嬮噷鏄┖瀹炵幇锛?
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
