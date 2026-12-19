plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.kapt")
}
android {
    namespace = "app.cuotiben"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.cuotiben"
        minSdk = 26
        targetSdk = 35
        // versionCode 单调递增（CI 运行号，至少 3，保证能覆盖安装 0.1.2）；versionName 见 gradle.properties
        val run = (System.getenv("GITHUB_RUN_NUMBER") ?: "3").toInt()
        versionCode = maxOf(run, 3)
        versionName = providers.gradleProperty("appVersionName").getOrElse("0.2.0")
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        // 预览包（-Ppreview=true，ux-redesign 分支的 CI 用）：另一个包名，和正式版并存；名字「错题本 预览」
        val preview = providers.gradleProperty("preview").orNull == "true"
        if (preview) applicationIdSuffix = ".preview"
        manifestPlaceholders["appLabel"] = if (preview) "错题本 预览" else "@string/app_name"
        buildConfigField("boolean", "PREVIEW", preview.toString())
        // 0.5.0 百度网盘（开放平台 xpan）：AppKey 用 -PbaiduAppKey=… 或环境变量 BAIDU_APP_KEY 传入；空 = 界面显示「即将支持」。
        // 授权用简化模式（官方给无服务端移动应用的方式），不需要 SecretKey：SecretKey 故意不编进 APK（会被人从安装包里拆出来），
        // 以后要换授权码模式时放到服务端。应用目录名（/apps/{名}）用 -PbaiduAppDir，默认「错题本」。
        fun prop(k: String, env: String) = (providers.gradleProperty(k).orNull ?: System.getenv(env) ?: "").replace("\"", "")
        buildConfigField("String", "BAIDU_APP_KEY", "\"" + prop("baiduAppKey", "BAIDU_APP_KEY") + "\"")
        buildConfigField("String", "BAIDU_APP_DIR", "\"" + prop("baiduAppDir", "BAIDU_APP_DIR").ifBlank { "错题本" } + "\"")
    }
    // v1：固定的调试签名（仓库内 signing/debug.keystore，非机密），保证每次 CI 包签名一致、
    // 可覆盖安装，并且 Google OAuth 客户端的 SHA-1 不会变。
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("signing/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("debug") }
        // 正式包同样用仓库内的固定签名（v1 无需用户自己的 keystore），关闭调试、不混淆
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources { excludes += listOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*") } }
    buildFeatures { compose = true; buildConfig = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.8" }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "2g"
                // 每个测试类单独一个 JVM：Compose 的全局快照管理器等静态状态不会被前一个测试类带坏
                // （FeatureTest 里改设置会让后面 LaunchSmokeTest 的 Compose 永远等不到空闲）
                it.forkEvery = 1
                it.testLogging {
                    events("passed", "failed", "skipped", "standardOut", "standardError")
                    showStandardStreams = true
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                    showCauses = true; showStackTraces = true
                }
            }
        }
    }
}
kapt { correctErrorTypes = true }
dependencies {
    val bom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(bom)
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    kapt("androidx.room:room-compiler:2.6.1")
    implementation("androidx.work:work-runtime-ktx:2.9.0")
    implementation("com.google.android.gms:play-services-auth:21.2.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    // 0.2.0：识字（ML Kit 中文，模型打包在 APK 内，离线、无需 Play 服务）与桌面小组件（Glance）
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation("androidx.glance:glance-appwidget:1.1.1")
    testImplementation("junit:junit:4.13.2")
    // 启动冒烟测试（Robolectric 真跑 CuotiApp + MainActivity，并逐个组合四个底栏页面）
    testImplementation(bom)
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation("androidx.test.ext:junit-ktx:1.2.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.glance:glance-appwidget-testing:1.1.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
