import java.net.URL
import java.security.MessageDigest
import java.util.Properties
import javax.inject.Inject

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Build the standalone CLI from the requested FlClash fork, never a moving branch or a Flutter JNI library.
val flClashCommit = "fea29264f541cba170bb8b7dda84697aa1dbcc3b"
val flClashVersion = "Moying-FlClash-" + flClashCommit.take(8)
// No mesh networks or gVisor. The upstream default userspace stack still supports WireGuard.
val flClashTags = "no_easytier,no_zerotier,no_tailscale"
val flClashSourceSha256 = "98e20912b1fa36193a81a46a9c9fce06d40c9661f23f0b1a5e201d848e9d4812"
val flClashElfSha256 = "11d1b91ca0539d52ad0a68af40d2c13485102ccad62b8f1b8b34ea8c987b25b6"
val flClashGo = "go1.27.5"
val flClashBuildTime = "2026-11-21T05:28:09Z" // UTC timestamp of the pinned commit
val generatedMihomoJniDir = layout.buildDirectory.dir("generated/mihomoJniLibs")

fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(65536)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            digest.update(buf, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun loadMoyingSigningConfig(rootDir: File): Map<String, String> {
    val result = linkedMapOf<String, String>()
    val propsFile = File(rootDir, "signing.properties")
    if (propsFile.isFile) {
        val props = Properties()
        propsFile.inputStream().use { props.load(it.reader(Charsets.UTF_8)) }
        props.stringPropertyNames().forEach { key ->
            val v = props.getProperty(key)?.trim().orEmpty()
            if (v.isNotEmpty()) result[key] = v
        }
    }
    listOf(
        "MOYING_KEYSTORE_PATH",
        "MOYING_KEYSTORE_PASSWORD",
        "MOYING_KEY_ALIAS",
        "MOYING_KEY_PASSWORD",
        "MOYING_OFFICIAL_CERT_SHA256",
    ).forEach { envKey ->
        val envVal = System.getenv(envKey)?.trim().orEmpty()
        if (envVal.isNotEmpty()) result[envKey] = envVal
    }
    return result
}

fun xorEncodeBytesToHex(raw: ByteArray, mask: Int): String =
    raw.mapIndexed { idx, b ->
        val key = (mask + idx * 17 + (idx and 3) * 13) and 0xFF
        "%02x".format((b.toInt() and 0xFF) xor key)
    }.joinToString("")

fun decodeNormalizedHexBytes(hex: String): ByteArray {
    val clean = hex.replace(":", "").replace(" ", "").lowercase()
    if (clean.length != 64 || !clean.all { it in '0'..'9' || it in 'a'..'f' }) return ByteArray(0)
    return ByteArray(32) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}

val moyingSigning = loadMoyingSigningConfig(rootProject.projectDir)
val moyingKeystoreFile = moyingSigning["MOYING_KEYSTORE_PATH"]?.let(::File)?.takeIf { it.isFile }
val moyingOfficialCertBytes = decodeNormalizedHexBytes(moyingSigning["MOYING_OFFICIAL_CERT_SHA256"].orEmpty())
val moyingIntegrityMask = 0x5D
val moyingCertBlobHex = if (moyingOfficialCertBytes.size == 32) {
    xorEncodeBytesToHex(moyingOfficialCertBytes, moyingIntegrityMask)
} else ""
val moyingPkgBlobHex = xorEncodeBytesToHex("com.moying.app".toByteArray(Charsets.UTF_8), moyingIntegrityMask)
val moyingHasOfficialReleaseSigning = moyingKeystoreFile != null &&
    !moyingSigning["MOYING_KEYSTORE_PASSWORD"].isNullOrBlank() &&
    !moyingSigning["MOYING_KEY_ALIAS"].isNullOrBlank() &&
    !moyingSigning["MOYING_KEY_PASSWORD"].isNullOrBlank() &&
    moyingOfficialCertBytes.size == 32

interface CoreBuildOps {
    @get:Inject val archives: ArchiveOperations
    @get:Inject val files: FileSystemOperations
    @get:Inject val processes: ExecOperations
}

val prepareMihomoCore by tasks.registering {
    val outFile = generatedMihomoJniDir.map { it.file("arm64-v8a/libmihomo.so") }
    val cache = gradle.gradleUserHomeDir.resolve("moying-flclash")
    val goCommand = providers.environmentVariable("MOYING_GO").orElse("go")
    val offline = gradle.startParameter.isOffline
    val ops = objects.newInstance<CoreBuildOps>()
    val profile = layout.projectDirectory.dir("moying-core")
    val overlays = listOf("hub/route/moying_router.go", "hub/route/moying_router_test.go", "adapter/provider/moying_profile.go")
    val testCore = providers.gradleProperty("testMoyingCore").orNull.toBoolean()
    inputs.property("testCore", testCore)
    inputs.files(overlays.map { profile.file(it) })
    inputs.property("coreVersion", flClashVersion)
    inputs.property("buildTags", flClashTags)
    inputs.property("revision", flClashCommit)
    inputs.property("sourceSha256", flClashSourceSha256)
    inputs.property("elfSha256", flClashElfSha256)
    inputs.property("toolchain", flClashGo)
    inputs.property("buildTime", flClashBuildTime)
    outputs.file(outFile)
    doLast {
        val target = outFile.get().asFile
        val profileKey = overlays.joinToString("") { overlay ->
            val normalized = profile.file(overlay).asFile.readText().replace("\r\n", "\n").toByteArray(Charsets.UTF_8)
            MessageDigest.getInstance("SHA-256").digest(normalized).joinToString("") { "%02x".format(it) }.take(12)
        }
        val cached = cache.resolve("arm64-v8a-$profileKey-$flClashElfSha256.so")
        if (testCore || !cached.isFile || sha256Of(cached) != flClashElfSha256) {
            val archive = cache.resolve("$flClashCommit.zip")
            if (!archive.isFile || sha256Of(archive) != flClashSourceSha256) {
                if (offline) throw GradleException("离线缓存中缺少 $flClashVersion 源码，请先联网构建一次")
                val download = temporaryDir.resolve("source.zip")
                val url = URL("https://codeload.github.com/chen08209/Clash.Meta/zip/$flClashCommit")
                url.openConnection().apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                }.getInputStream().use { input ->
                    download.outputStream().use { input.copyTo(it) }
                }
                if (sha256Of(download) != flClashSourceSha256) throw GradleException("FlClash 源码校验失败")
                download.copyTo(archive, overwrite = true)
            }
            val sources = temporaryDir.resolve("src")
            ops.files.sync {
                from(ops.archives.zipTree(archive))
                into(sources)
            }
            // FlClash delegates listener startup to its Flutter host. Restore the CLI listener
            // in the extracted build copy only. Leave updateTun disabled.
            val core = sources.resolve("Clash.Meta-$flClashCommit")
            fun patch(path: String, before: String, after: String) {
                val file = core.resolve(path)
                val original = file.readText()
                check(before in original && original.indexOf(before) == original.lastIndexOf(before)) {
                    "FlClash 源码不匹配，请核对 $path 的墨映适配"
                }
                file.writeText(original.replaceFirst(before, after))
            }
            val call = "updateListeners(cfg.General, cfg.Listeners, force)"
            patch("hub/executor/executor.go", "//$call", call)
            overlays.forEach { path ->
                core.resolve(path).writeText(profile.file(path).asFile.readText().replace("\r\n", "\n"))
            }
            // Replace the general management router with the app's authenticated API subset.
            val server = "hub/route/server.go"
            val source = core.resolve(server).readText()
            val start = source.indexOf("func router(")
            val end = source.indexOf("func start(cfg *Config)")
            check(start >= 0 && end > start) { "请核对 FlClash 控制器入口" }
            patch(server, source.substring(start, end), "")
            patch(server, "\t\"runtime/debug\"\n", "")
            patch(server, "\t\"github.com/metacubex/chi/middleware\"\n", "")
            // A disabled adapter must not invalidate the rest of a mixed subscription.
            val loop = "for idx, mapping := range schema.Proxies {"
            patch("adapter/provider/provider.go", loop, "$loop\n\t\t\t\tif moyingUnsupported(mapping) { continue }")
            if (testCore) {
                ops.processes.exec {
                    workingDir(core)
                    environment("GOTOOLCHAIN", flClashGo)
                    environment("GOWORK", "off")
                    environment("CGO_ENABLED", "0")
                    environment("GOFLAGS", "")
                    if (offline) environment("GOPROXY", "off")
                    commandLine(goCommand.get(), "test", "-mod=readonly", "-trimpath", "-buildvcs=false",
                        "-tags", flClashTags, "-run", "^TestMoying", "-v", "./hub/route")
                }
            }
            val binary = temporaryDir.resolve("libmihomo.so")
            val constants = "github.com/metacubex/mihomo/constant"
            val flags = "-s -w -buildid= -X $constants.Version=$flClashVersion -X $constants.BuildTime=$flClashBuildTime"
            logger.lifecycle("Building $flClashVersion for Android arm64 with $flClashGo (Go 1.21+ on PATH or MOYING_GO)")
            ops.processes.exec {
                workingDir(core)
                environment("GOTOOLCHAIN", flClashGo)
                environment("GOWORK", "off")
                environment("GOOS", "android")
                environment("GOARCH", "arm64")
                environment("GOARM64", "v8.0")
                environment("CGO_ENABLED", "0")
                environment("GOFLAGS", "")
                if (offline) environment("GOPROXY", "off")
                commandLine(goCommand.get(), "build", "-mod=readonly", "-trimpath", "-buildvcs=false",
                    "-tags", flClashTags, "-ldflags", flags, "-o", binary.absolutePath, ".")
            }
            val actual = sha256Of(binary)
            if (actual != flClashElfSha256) throw GradleException("墨映 ARM64 内核校验失败，实际 SHA-256 为 $actual")
            binary.copyTo(cached, overwrite = true)
        }
        cached.copyTo(target, overwrite = true)
        if (sha256Of(target) != flClashElfSha256) throw GradleException("内置 FlClash 内核与锁定版本不符")
    }
}

android {
    namespace = "com.moying.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.moying.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 204
        versionName = "3.1.11"
        buildConfigField("String", "CLASH_CORE_VERSION", "\"$flClashVersion\"")
        buildConfigField("int", "INTEGRITY_MASK", "$moyingIntegrityMask")
        buildConfigField("String", "INTEGRITY_CERT_BLOB", "\"$moyingCertBlobHex\"")
        buildConfigField("String", "INTEGRITY_PKG_BLOB", "\"$moyingPkgBlobHex\"")
        buildConfigField("boolean", "OFFICIAL_RELEASE_ENFORCED", "false")
        testInstrumentationRunner = "com.moying.app.SourceDeletionInstrumentation"
    }
    signingConfigs {
        if (moyingHasOfficialReleaseSigning && moyingKeystoreFile != null) {
            create("release") {
                storeFile = moyingKeystoreFile
                storePassword = moyingSigning["MOYING_KEYSTORE_PASSWORD"]
                keyAlias = moyingSigning["MOYING_KEY_ALIAS"]
                keyPassword = moyingSigning["MOYING_KEY_PASSWORD"]
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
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
            buildConfigField("boolean", "OFFICIAL_RELEASE_ENFORCED", "${moyingOfficialCertBytes.size == 32}")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // 官方构建通过本地 signing.properties 或 CI 环境变量使用专属锁定证书；开源社区自编译无私钥时自动回退 debug 签名。
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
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
