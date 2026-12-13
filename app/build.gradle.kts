import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val mihomoVersion = "v1.19.35"
val mihomoGzSha256 = "e4392f29e9f9858772570c5bac5e5e21d64e8cd7794759c2fdffad17a3201824"
val mihomoElfSha256 = "e46bfa99847ccfd88e68cd5b3afc522d90b132fd7b699ea92f4527ef13f86a79"
val generatedMihomoJniDir = layout.buildDirectory.dir("generated/mihomoJniLibs")

fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
        val buf = ByteArray(16384)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            digest.update(buf, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

val prepareMihomoCore by tasks.registering {
    val outFile = generatedMihomoJniDir.map { it.file("arm64-v8a/libmihomo.so") }
    outputs.file(outFile)
    doLast {
        val target = outFile.get().asFile
        if (target.isFile && sha256Of(target) == mihomoElfSha256) return@doLast

        val cacheDir = gradle.gradleUserHomeDir.resolve("moying-mihomo-cache").apply { mkdirs() }
        val cachedSo = cacheDir.resolve("libmihomo-arm64-v8a-$mihomoVersion.so")
        val cachedGz = cacheDir.resolve("mihomo-android-arm64-v8-$mihomoVersion.gz")

        if (!cachedSo.isFile || sha256Of(cachedSo) != mihomoElfSha256) {
            if (!cachedGz.isFile || sha256Of(cachedGz) != mihomoGzSha256) {
                val urls = listOf(
                    "https://github.com/MetaCubeX/mihomo/releases/download/$mihomoVersion/mihomo-android-arm64-v8-$mihomoVersion.gz",
                    "https://gh-proxy.org/https://github.com/MetaCubeX/mihomo/releases/download/$mihomoVersion/mihomo-android-arm64-v8-$mihomoVersion.gz",
                    "https://hk.gh-proxy.org/https://github.com/MetaCubeX/mihomo/releases/download/$mihomoVersion/mihomo-android-arm64-v8-$mihomoVersion.gz",
                )
                var downloaded = false
                var lastErr: Throwable? = null
                for (u in urls) {
                    try {
                        val tmp = cacheDir.resolve("mihomo.tmp.gz")
                        val conn = (URL(u).openConnection() as HttpURLConnection).apply {
                            instanceFollowRedirects = true
                            connectTimeout = 15_000
                            readTimeout = 60_000
                            setRequestProperty("User-Agent", "Moying-Gradle-Build")
                        }
                        conn.inputStream.use { inp -> FileOutputStream(tmp).use { out -> inp.copyTo(out) } }
                        if (sha256Of(tmp) == mihomoGzSha256) {
                            tmp.copyTo(cachedGz, overwrite = true)
                            tmp.delete()
                            downloaded = true
                            break
                        }
                        tmp.delete()
                    } catch (err: Throwable) {
                        lastErr = err
                    }
                }
                if (!downloaded) throw GradleException("无法下载或校验 MetaCubeX/mihomo $mihomoVersion 内核", lastErr)
            }
            val tmpSo = cacheDir.resolve("libmihomo.tmp.so")
            GZIPInputStream(FileInputStream(cachedGz)).use { gz ->
                FileOutputStream(tmpSo).use { out -> gz.copyTo(out) }
            }
            val actualSha = sha256Of(tmpSo)
            if (actualSha != mihomoElfSha256) {
                tmpSo.delete()
                throw GradleException("Mihomo ELF 校验失败: $actualSha")
            }
            tmpSo.copyTo(cachedSo, overwrite = true)
            tmpSo.delete()
        }

        target.parentFile.mkdirs()
        cachedSo.copyTo(target, overwrite = true)
    }
}

android {
    namespace = "com.moying.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.moying.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 158
        versionName = "2.2.33"
        testInstrumentationRunner = "com.moying.app.SourceDeletionInstrumentation"
    }
    buildFeatures { compose = true }
    sourceSets["main"].jniLibs.srcDir(generatedMihomoJniDir)
    packaging {
        jniLibs {
            // Android 10+ 仅允许从 nativeLibraryDir 执行内核二进制，开启 legacy 提取以支持内置 Clash (mihomo) 进程。
            useLegacyPackaging = true
            keepDebugSymbols += "**/libmihomo.so"
        }
    }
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
    // Media3 ExoPlayer 核心、HLS 与 OkHttp 数据源（使直连视频流同样支持自定义 Hosts/DoH 与内置代理）。
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.1")
    // OkHttp 4.12：提供真正的 HTTP/2 + Keep-Alive 持久连接池，彻底摆脱系统 HttpURLConnection 5 连接上限。
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
    dependsOn(prepareMihomoCore)
}
