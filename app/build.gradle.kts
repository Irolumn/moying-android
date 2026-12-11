plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.moying.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.moying.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 145
        versionName = "2.2.20"
        testInstrumentationRunner = "com.moying.app.SourceDeletionInstrumentation"
    }
    buildFeatures { compose = true }
    buildTypes {
        getByName("release") {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // 本地分发沿用已有证书，覆盖安装时保留用户片源和观看记录。
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    // 稳定 BOM 将 UI / Foundation / Runtime 固定在 1.7.6。
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.runtime:runtime")
    implementation("androidx.compose.ui:ui-tooling-preview")
    // 预编译 Baseline Profile 安装器，加快冷启动与首次瀑布流滑动 AOT 命中率。
    implementation("androidx.profileinstaller:profileinstaller:1.3.1")
    // 窗口尺寸类：按窗口宽度/高度断点分支，不依赖设备型号。
    implementation("androidx.window:window-core:1.5.0")
    // Media3 ExoPlayer 核心与 HLS 支持（不引入 media3-ui，严控包体增量）。
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    // OkHttp 4.12：提供真正的 HTTP/2 + Keep-Alive 持久连接池，彻底摆脱系统 HttpURLConnection 5 连接上限。
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}
