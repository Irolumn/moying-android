package com.moying.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

@Immutable
data class AppReleaseInfo(
    val versionName: String,
    val versionCode: Int,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    val apkSha256: String,
    val htmlUrl: String,
)

internal data class UpdateRouteCandidate(
    val label: String,
    val mirrorPrefix: String,
    val url: String,
)

/** 更新下载加速策略：默认「自动竞速」，也支持手动优先指定香港或国内备用节点（失败仍自动容灾）。 */
enum class UpdateMirrorPreset(val key: String, val label: String, val prefix: String) {
    AUTO("auto", "自动竞速", ""),
    HK("hk", "香港镜像", "https://hk.gh-proxy.org/"),
    CN1("cn1", "国内节点 1", "https://gh-proxy.com/"),
    CN2("cn2", "国内节点 2", "https://gh-proxy.org/"),
    ;

    companion object {
        fun fromKey(raw: String?): UpdateMirrorPreset =
            entries.firstOrNull { it.key == raw || it.name == raw } ?: AUTO
    }
}

internal data class MirrorProbeResult(
    val route: UpdateRouteCandidate,
    val bytesRead: Int,
    val elapsedMillis: Long,
) {
    val bytesPerSecond: Long
        get() = if (bytesRead <= 0) 0L else (bytesRead.toLong() * 1_000L) / elapsedMillis.coerceAtLeast(1L)
}

/**
 * 并发起跑竞速：同时对候选加速镜像发起轻量 Range (64 KB) 探针，
 * 按真实吞吐给镜像动态排序；首个高速节点到达后仅等待短暂宽限窗口即刻启程，避免拖慢起播。
 */
internal suspend fun rankDownloadRoutesByRace(
    routes: List<UpdateRouteCandidate>,
    raceTimeoutMillis: Long = 2_200L,
    graceAfterFirstFastMillis: Long = 350L,
    probe: suspend (UpdateRouteCandidate) -> MirrorProbeResult?,
): List<UpdateRouteCandidate> = coroutineScope {
    if (routes.size <= 1) return@coroutineScope routes
    val probeTargets = routes.take(4)
    val channel = Channel<MirrorProbeResult?>(probeTargets.size)
    val jobs = probeTargets.map { candidate ->
        launch {
            val result = try {
                probe(candidate)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            channel.send(result)
        }
    }
    val collected = ArrayList<MirrorProbeResult>(probeTargets.size)
    try {
        withTimeoutOrNull(raceTimeoutMillis) {
            var remaining = probeTargets.size
            var fastDeadlineMillis: Long? = null
            while (remaining > 0) {
                val waitMs = fastDeadlineMillis?.let { (it - System.currentTimeMillis()).coerceAtLeast(1L) }
                val res = if (waitMs != null) {
                    withTimeoutOrNull(waitMs) { channel.receive() } ?: break
                } else {
                    channel.receive()
                }
                remaining--
                if (res != null && res.bytesRead > 0) {
                    collected += res
                    if (fastDeadlineMillis == null && res.bytesRead >= 16 * 1024 && res.bytesPerSecond >= 200L * 1024L) {
                        fastDeadlineMillis = System.currentTimeMillis() + graceAfterFirstFastMillis
                    }
                }
            }
        }
    } finally {
        jobs.forEach { it.cancel() }
    }
    if (collected.isEmpty()) return@coroutineScope routes
    val rankedProbed = collected
        .sortedByDescending { res ->
            // 当香港节点本身流畅（>= 500 KB/s）时给予 15% 优先权重；拥堵时让真正更快的节点胜出。
            val hkBonus = if (res.route.mirrorPrefix == UpdateMirrorPreset.HK.prefix && res.bytesPerSecond >= 500L * 1024L) 1.15 else 1.0
            (res.bytesPerSecond.toDouble() * hkBonus).toLong()
        }
        .map { it.route }
    val seen = rankedProbed.mapTo(HashSet()) { it.url }
    rankedProbed + routes.filter { it.url !in seen }
}

/**
 * 下载中低速自动熔断看门狗：
 * 经过初始预热期后，若连续滑窗内平均速度低于阈值（默认 120 KB/s），立即判定该节点拥堵并切换备用节点。
 */
internal class LowSpeedWatchdog(
    startMillis: Long,
    initialBytes: Long = 0L,
    private val graceMillis: Long = DefaultGraceMillis,
    private val windowMillis: Long = DefaultWindowMillis,
    private val minBytesPerSecond: Long = DefaultMinBytesPerSecond,
) {
    private val startedAt = startMillis
    private var windowStartMillis = startMillis
    private var windowStartBytes = initialBytes

    fun isStalled(nowMillis: Long, currentTotalBytes: Long): Boolean {
        if (nowMillis - startedAt < graceMillis) return false
        val elapsed = nowMillis - windowStartMillis
        if (elapsed < windowMillis) return false
        val deltaBytes = (currentTotalBytes - windowStartBytes).coerceAtLeast(0L)
        val avgBps = (deltaBytes * 1_000L) / elapsed.coerceAtLeast(1L)
        if (avgBps < minBytesPerSecond) return true
        windowStartMillis = nowMillis
        windowStartBytes = currentTotalBytes
        return false
    }

    companion object {
        const val DefaultGraceMillis = 3_500L
        const val DefaultWindowMillis = 5_000L
        const val DefaultMinBytesPerSecond = 120L * 1024L
    }
}

private class SlowRouteException(message: String) : IOException(message)

/**
 * 官方发布和首选镜像同时并发起跑；其余节点紧凑错峰启动。
 * 拿到首个有效版本后仅等待短暂防旧宽限窗（默认 650ms），避免在 GitHub 直连被限流或阻塞时白等 6 秒超时。
 */
internal suspend fun resolveUpdate(
    candidates: List<UpdateRouteCandidate>,
    customMirror: String,
    timeoutMillis: Long = 6_000L,
    staggerMillis: Long = 180L,
    graceAfterValidMillis: Long = 650L,
    fetch: suspend (String) -> String?,
): Triple<AppReleaseInfo, String, String>? = coroutineScope {
    val official = UpdateRouteCandidate("GitHub API", customMirror, AppUpdateProtocol.GITHUB_LATEST_API_URL)
    val routes = listOf(official) + candidates
    val responses = Channel<Pair<UpdateRouteCandidate, AppReleaseInfo?>>(routes.size)
    val jobs = routes.mapIndexed { index, route ->
        launch {
            // 官方 API 与前两个主镜像零延迟并发起跑，其余备用节点 180ms 紧凑错峰。
            if (index > 2) delay((index - 2) * staggerMillis)
            val info = try {
                fetch(route.url)?.let {
                    if (route === official) AppUpdateProtocol.parseGithubLatestReleaseJson(it)
                    else AppUpdateProtocol.parseUpdateJson(it)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            responses.send(route to info)
        }
    }
    var best: Triple<AppReleaseInfo, String, String>? = null
    try {
        withTimeoutOrNull(timeoutMillis) {
            var graceDeadlineMillis: Long? = null
            for (i in routes.indices) {
                val waitMs = graceDeadlineMillis?.let { (it - System.currentTimeMillis()).coerceAtLeast(1L) }
                val received = if (waitMs != null) {
                    withTimeoutOrNull(waitMs) { responses.receive() } ?: break
                } else {
                    responses.receive()
                }
                val (route, info) = received
                if (info == null) continue
                val previous = best?.first
                if (route === official || previous == null ||
                    AppUpdateProtocol.isNewerRelease(info, previous.versionName, previous.versionCode.toLong())) {
                    best = Triple(info, route.mirrorPrefix, route.label)
                }
                if (route === official) break
                if (graceDeadlineMillis == null) {
                    graceDeadlineMillis = System.currentTimeMillis() + graceAfterValidMillis
                }
            }
        }
    } finally {
        jobs.forEach { it.cancel() }
    }
    best
}

internal sealed interface UpdateCheckOutcome {
    data class UpdateAvailable(val info: AppReleaseInfo, val matchedMirrorPrefix: String, val routeLabel: String) : UpdateCheckOutcome
    data class UpToDate(val currentVersionName: String, val latestVersionName: String) : UpdateCheckOutcome
    data class Failed(val message: String) : UpdateCheckOutcome
}

data class UpdateDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long,
    val routeLabel: String,
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * 纯 Kotlin 无服务器自动更新协议与校验工具（参考 Apache-2.0 项目 mihonapp/mihon 与国内 GitHub 加速实践，零 Android 依赖）：
 * 1. 多节点国内加速镜像自动容灾 + 用户自定义加速前缀 + GitHub Raw / Releases API 回退；
 * 2. 语义化版本比对、Release Notes 元数据解析（跳过分发证书指纹，精准提取 APK SHA-256）。
 */
internal object AppUpdateProtocol {
    const val REPO_OWNER = "Irolumn"
    const val REPO_NAME = "moying-android"
    const val RAW_UPDATE_JSON_URL = "https://raw.githubusercontent.com/$REPO_OWNER/$REPO_NAME/main/update.json"
    const val JSDELIVR_UPDATE_JSON_URL = "https://cdn.jsdelivr.net/gh/$REPO_OWNER/$REPO_NAME@main/update.json"
    const val GITHUB_LATEST_API_URL = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val GITHUB_RELEASES_URL = "https://github.com/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val EXPECTED_SIGNING_CERT_SHA256 = "6d4af550622f76eca753da11f804b01ddc4dde125e3370b467d81773defc0107"

    // 经实测按稳定性与首包延迟排序的公益加速前缀：gh-proxy.com / gh-proxy.org 优先，hk.gh-proxy.org 作为备选。
    val DEFAULT_MIRRORS: List<Pair<String, String>> = listOf(
        "国内加速镜像 1" to "https://gh-proxy.com/",
        "国内加速镜像 2" to "https://gh-proxy.org/",
        "香港加速镜像" to "https://hk.gh-proxy.org/",
    )

    /** 为 update.json 附加分钟级防缓存参数，绕过 Fastly/Cloudflare 短期 CDN 缓存，发版后 1 分钟内即可秒刷到新版本。 */
    fun cacheBustedUrl(url: String, nowMillis: Long = System.currentTimeMillis()): String {
        val bucket = (nowMillis / 60_000L).coerceAtLeast(0L)
        val sep = if ('?' in url) '&' else '?'
        return "$url${sep}_=$bucket"
    }

    private val VersionCodeNotesRegex = Regex("""(?:versionCode|版本编号)[`\s"']*[:：=]\s*[`"']*(\d+)""", RegexOption.IGNORE_CASE)
    private val Sha256HexRegex = Regex("""(?<![0-9a-fA-F])([0-9a-fA-F]{64})(?![0-9a-fA-F])""")
    private val ApkShaLineRegex = Regex("""(?i)(?:apk\s*sha-?256|sha-?256)\s*[:：]\s*[`"']*([0-9a-fA-F]{64})""")

    fun normalizeMirrorPrefix(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return ""
        }
        return if (trimmed.endsWith("/") || trimmed.endsWith("=") || trimmed.endsWith("?")) trimmed else "$trimmed/"
    }

    fun buildCandidateRoutes(
        targetUrl: String,
        customMirrorPrefix: String = "",
        preferredMirrorPrefix: String = "",
        defaultMirrors: List<Pair<String, String>> = DEFAULT_MIRRORS,
    ): List<UpdateRouteCandidate> {
        val out = ArrayList<UpdateRouteCandidate>()
        val seen = HashSet<String>()
        fun addRoute(label: String, prefix: String) {
            val normalized = if (prefix.isEmpty()) "" else normalizeMirrorPrefix(prefix)
            if (prefix.isNotEmpty() && normalized.isEmpty()) return
            val fullUrl = if (normalized.isEmpty()) targetUrl else normalized + targetUrl
            if (seen.add(fullUrl)) out += UpdateRouteCandidate(label, normalized, fullUrl)
        }
        val cleanCustom = normalizeMirrorPrefix(customMirrorPrefix)
        val cleanPreferred = normalizeMirrorPrefix(preferredMirrorPrefix)
        if (cleanCustom.isNotEmpty()) addRoute("自定义加速镜像", cleanCustom)
        if (cleanPreferred.isNotEmpty() && cleanPreferred != cleanCustom) {
            val label = defaultMirrors.firstOrNull { normalizeMirrorPrefix(it.second) == cleanPreferred }?.first ?: "上次可用镜像"
            addRoute(label, cleanPreferred)
        }
        for ((label, prefix) in defaultMirrors) {
            addRoute(label, prefix)
        }
        addRoute("GitHub 直连", "")
        return out
    }

    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").trim()

    fun compareVersionNames(remote: String, local: String): Int {
        val a = normalizeVersion(remote).split('.', '-', '_').mapNotNull { it.toIntOrNull() }
        val b = normalizeVersion(local).split('.', '-', '_').mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(a.size, b.size)
        for (i in 0 until maxLen) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av.compareTo(bv)
        }
        return 0
    }

    fun isNewerRelease(info: AppReleaseInfo, localVersionName: String, localVersionCode: Long): Boolean {
        val byName = compareVersionNames(info.versionName, localVersionName)
        if (byName != 0) return byName > 0
        return info.versionCode > 0 && localVersionCode > 0L && info.versionCode.toLong() > localVersionCode
    }

    fun parseUpdateJson(rawJson: String): AppReleaseInfo? {
        val map = XbpqRuleEngine.parseFlatJsonStringMap(rawJson) ?: return null
        val versionName = normalizeVersion(map["versionName"].orEmpty())
        val apkUrl = map["apkUrl"].orEmpty().trim()
        if (versionName.isBlank() || !apkUrl.startsWith("http", ignoreCase = true)) return null
        val versionCode = map["versionCode"]?.toIntOrNull() ?: 0
        val apkSize = map["apkSize"]?.toLongOrNull() ?: 0L
        val sha256 = map["apkSha256"].orEmpty().trim().lowercase(Locale.ROOT)
        val notes = map["notes"].orEmpty().trim()
        val htmlUrl = map["htmlUrl"].orEmpty().trim().ifBlank {
            "https://github.com/$REPO_OWNER/$REPO_NAME/releases/tag/v$versionName"
        }
        return AppReleaseInfo(
            versionName = versionName,
            versionCode = versionCode,
            notes = notes,
            apkUrl = apkUrl,
            apkSize = apkSize,
            apkSha256 = sha256,
            htmlUrl = htmlUrl,
        )
    }

    /** 兜底解析 GitHub Releases Latest API JSON（不依赖 org.json，便于 JVM 单测）。 */
    fun parseGithubLatestReleaseJson(rawJson: String): AppReleaseInfo? {
        val root = XbpqRuleEngine.parseFlatJsonStringMap(rawJson) ?: return null
        if (root["draft"].toBoolean() || root["prerelease"].toBoolean()) return null
        val tagName = root["tag_name"].orEmpty().trim()
        val versionName = normalizeVersion(tagName)
        if (versionName.isBlank()) return null
        val notes = root["body"].orEmpty().trim()
        val htmlUrl = root["html_url"].orEmpty().trim().ifBlank {
            "https://github.com/$REPO_OWNER/$REPO_NAME/releases/tag/$tagName"
        }
        val assetsRaw = root["assets"].orEmpty()
        val (apkUrl, apkSize) = extractApkAssetFromJsonArray(assetsRaw) ?: return null
        val versionCode = VersionCodeNotesRegex.find(notes)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val sha256 = extractApkSha256FromNotes(notes)
        return AppReleaseInfo(
            versionName = versionName,
            versionCode = versionCode,
            notes = notes,
            apkUrl = apkUrl,
            apkSize = apkSize,
            apkSha256 = sha256,
            htmlUrl = htmlUrl,
        )
    }

    fun extractApkSha256FromNotes(notes: String): String {
        for (match in ApkShaLineRegex.findAll(notes)) {
            val hex = match.groupValues[1].lowercase(Locale.ROOT)
            if (hex != EXPECTED_SIGNING_CERT_SHA256) return hex
        }
        for (match in Sha256HexRegex.findAll(notes)) {
            val hex = match.groupValues[1].lowercase(Locale.ROOT)
            if (hex != EXPECTED_SIGNING_CERT_SHA256) return hex
        }
        return ""
    }

    private fun extractApkAssetFromJsonArray(assetsArrayJson: String): Pair<String, Long>? {
        val objects = splitTopLevelJsonObjects(assetsArrayJson)
        for (objText in objects) {
            val map = XbpqRuleEngine.parseFlatJsonStringMap(objText) ?: continue
            val name = map["name"].orEmpty()
            val url = map["browser_download_url"].orEmpty().trim()
            if (name.endsWith(".apk", ignoreCase = true) && url.startsWith("http", ignoreCase = true)) {
                return url to (map["size"]?.toLongOrNull() ?: 0L)
            }
        }
        return null
    }

    private fun splitTopLevelJsonObjects(arrayJson: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var inStr = false
        var esc = false
        var start = -1
        for (i in arrayJson.indices) {
            val ch = arrayJson[i]
            if (inStr) {
                if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inStr = false
                continue
            }
            when (ch) {
                '"' -> inStr = true
                '{' -> {
                    if (depth == 0) start = i
                    depth++
                }
                '}' -> {
                    depth--
                    if (depth == 0 && start >= 0) {
                        out += arrayJson.substring(start, i + 1)
                        start = -1
                    }
                }
            }
        }
        return out
    }
}

internal object AppUpdatePreferences {
    private const val PrefsFile = "moying-updater"
    private const val KeyAutoCheck = "auto-check-enabled"
    private const val KeyCustomMirror = "custom-mirror-prefix"
    private const val KeyMirrorPreset = "mirror-preset"
    private const val KeyIgnoredVersion = "ignored-version"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PrefsFile, Context.MODE_PRIVATE)

    fun isAutoCheckEnabled(context: Context): Boolean = prefs(context).getBoolean(KeyAutoCheck, true)
    fun setAutoCheckEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KeyAutoCheck, enabled).apply()
    }

    fun readCustomMirror(context: Context): String = prefs(context).getString(KeyCustomMirror, "").orEmpty()
    fun writeCustomMirror(context: Context, prefix: String) {
        val clean = AppUpdateProtocol.normalizeMirrorPrefix(prefix)
        prefs(context).edit().putString(KeyCustomMirror, clean).apply()
    }

    fun readMirrorPreset(context: Context): UpdateMirrorPreset =
        UpdateMirrorPreset.fromKey(prefs(context).getString(KeyMirrorPreset, UpdateMirrorPreset.AUTO.key))

    fun writeMirrorPreset(context: Context, preset: UpdateMirrorPreset) {
        prefs(context).edit().putString(KeyMirrorPreset, preset.key).apply()
    }

    fun readIgnoredVersion(context: Context): String = prefs(context).getString(KeyIgnoredVersion, "").orEmpty()
    fun ignoreVersion(context: Context, versionName: String) {
        prefs(context).edit().putString(KeyIgnoredVersion, AppUpdateProtocol.normalizeVersion(versionName)).apply()
    }
    fun clearIgnoredVersion(context: Context) {
        prefs(context).edit().remove(KeyIgnoredVersion).apply()
    }
}

/**
 * 应用内无服务器自动更新管理器：
 * - 多路国内加速节点检查 `update.json`，兜底回退 GitHub Releases API；
 * - 流式下载到 `cacheDir/updates/`，强制校验 APK SHA-256 与签名证书一致；
 * - Android 8–15 权限引导 + `FileProvider` 安全唤起系统覆盖安装。
 */
internal object AppUpdateManager {
    private const val UpdatesDirName = "updates"
    private const val MaxApkBytes = 64L * 1024L * 1024L

    private val checkHttp = OkHttpClient.Builder()
        .dns(MoyingHostsDns)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val probeHttp = OkHttpClient.Builder()
        .dns(MoyingHostsDns)
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .callTimeout(2_200, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    private val downloadHttp = OkHttpClient.Builder()
        .dns(MoyingHostsDns)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun currentVersion(context: Context): Pair<String, Long> = runCatching {
        val info = getInstalledPackageInfo(context)
        val name = info.versionName.orEmpty().ifBlank { "0.0.0" }
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        name to code
    }.getOrDefault("0.0.0" to 0L)

    fun cleanupStaleApks(context: Context) {
        runCatching {
            val dir = File(context.applicationContext.cacheDir, UpdatesDirName)
            if (dir.exists()) {
                dir.listFiles()?.forEach { file ->
                    if (file.isFile) runCatching { file.delete() }
                }
            }
        }
    }

    suspend fun checkForUpdate(context: Context, manual: Boolean): UpdateCheckOutcome {
        val appContext = context.applicationContext
        val (localName, localCode) = currentVersion(appContext)
        val customMirror = AppUpdatePreferences.readCustomMirror(appContext)
        val preset = AppUpdatePreferences.readMirrorPreset(appContext)
        val baseCandidates = AppUpdateProtocol.buildCandidateRoutes(
            targetUrl = AppUpdateProtocol.cacheBustedUrl(AppUpdateProtocol.RAW_UPDATE_JSON_URL),
            customMirrorPrefix = customMirror,
            preferredMirrorPrefix = preset.prefix,
        )
        val jsDelivrFallback = UpdateRouteCandidate(
            label = "jsDelivr 加速",
            mirrorPrefix = preset.prefix.ifBlank { customMirror },
            url = AppUpdateProtocol.cacheBustedUrl(AppUpdateProtocol.JSDELIVR_UPDATE_JSON_URL),
        )
        val candidates = baseCandidates.dropLast(1) + jsDelivrFallback + baseCandidates.takeLast(1)

        val resolved = resolveUpdate(candidates, customMirror, fetch = ::fetchText)

        if (resolved == null) {
            return UpdateCheckOutcome.Failed("检查更新失败，请检查网络连接或在设置中更换国内加速前缀")
        }

        val (info, mirrorPrefix, routeLabel) = resolved
        if (!AppUpdateProtocol.isNewerRelease(info, localName, localCode)) {
            return UpdateCheckOutcome.UpToDate(localName, info.versionName)
        }
        val ignored = AppUpdatePreferences.readIgnoredVersion(appContext)
        if (!manual && ignored.equals(info.versionName, ignoreCase = true)) {
            return UpdateCheckOutcome.UpToDate(localName, info.versionName)
        }
        return UpdateCheckOutcome.UpdateAvailable(info, mirrorPrefix, routeLabel)
    }

    suspend fun downloadAndVerifyApk(
        context: Context,
        info: AppReleaseInfo,
        preferredMirrorPrefix: String,
        onProgress: (UpdateDownloadProgress) -> Unit,
    ): File {
        val appContext = context.applicationContext
        val customMirror = AppUpdatePreferences.readCustomMirror(appContext)
        val preset = AppUpdatePreferences.readMirrorPreset(appContext)
        val effectivePreferred = preset.prefix.ifBlank { preferredMirrorPrefix }
        val baseRoutes = AppUpdateProtocol.buildCandidateRoutes(
            targetUrl = info.apkUrl,
            customMirrorPrefix = customMirror,
            preferredMirrorPrefix = effectivePreferred,
        )
        val updatesDir = File(appContext.cacheDir, UpdatesDirName).apply { mkdirs() }
        val finalApk = File(updatesDir, "moying-${info.versionName}.apk")
        val partFile = File(updatesDir, "moying-${info.versionName}.apk.part")
        // 清理旧版本残留包体，但保留本次即将写入的文件。
        updatesDir.listFiles()?.forEach { old ->
            if (old.isFile && old.name != finalApk.name && old.name != partFile.name) {
                runCatching { old.delete() }
            }
        }
        // 若此前已完整下载并通过双重校验，直接复用秒装！
        if (finalApk.exists() && finalApk.isFile && runCatching { verifyApkFile(appContext, finalApk, info) }.isSuccess) {
            return finalApk
        }

        // 仅在「自动竞速」且未手填自定义前缀时并发测速；手动指定节点则尊重所选顺位（仍保留慢速熔断切换）。
        val routes = if (customMirror.isBlank() && preset == UpdateMirrorPreset.AUTO) {
            onProgress(UpdateDownloadProgress(0L, info.apkSize, 0L, "测速选路"))
            rankDownloadRoutesByRace(baseRoutes, probe = ::probeDownloadRoute)
        } else {
            baseRoutes
        }

        runCatching { partFile.delete() }
        var lastError: Exception? = null
        for ((index, route) in routes.withIndex()) {
            currentCoroutineContext().ensureActive()
            val hasMoreRoutes = index < routes.lastIndex
            try {
                downloadSingleRoute(
                    route = route,
                    expectedSize = info.apkSize,
                    targetPart = partFile,
                    allowSlowAbort = hasMoreRoutes,
                    onProgress = onProgress,
                )
                verifyApkFile(appContext, partFile, info)
                if (finalApk.exists()) finalApk.delete()
                if (!partFile.renameTo(finalApk)) {
                    partFile.copyTo(finalApk, overwrite = true)
                    partFile.delete()
                }
                return finalApk
            } catch (cancelled: CancellationException) {
                runCatching { partFile.delete() }
                throw cancelled
            } catch (slow: SlowRouteException) {
                // 低速熔断时保留已下载的 .part 文件，下一节点若支持 HTTP 206 Range 可直接断点续传！
                lastError = slow
            } catch (error: SecurityException) {
                runCatching { partFile.delete() }
                lastError = error
            } catch (error: Exception) {
                // 非 Range 续传异常时清理残缺分片，防止脏数据污染下一轮。
                if (!partFile.exists() || partFile.length() == 0L) runCatching { partFile.delete() }
                lastError = error
            }
        }
        runCatching { partFile.delete() }
        throw IOException(lastError?.message ?: "所有下载通道均失败，可点击「浏览器打开」手动下载")
    }

    private suspend fun probeDownloadRoute(route: UpdateRouteCandidate): MirrorProbeResult? =
        suspendCancellableCoroutine { cont ->
            val req = try {
                Request.Builder()
                    .url(route.url)
                    .header("User-Agent", "Moying-Updater/1.0")
                    .header("Range", "bytes=0-65535")
                    .header("Accept-Encoding", "identity")
                    .get()
                    .build()
            } catch (_: IllegalArgumentException) {
                cont.resume(null)
                return@suspendCancellableCoroutine
            }
            val started = System.currentTimeMillis()
            val call = probeHttp.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use { resp ->
                            if (resp.code != 206 && resp.code != 200) return@use null
                            val ctype = resp.header("Content-Type").orEmpty()
                            if (ctype.contains("text/html", ignoreCase = true)) return@use null
                            val body = resp.body ?: return@use null
                            val buf = ByteArray(16 * 1024)
                            var total = 0
                            body.byteStream().use { input ->
                                while (total < 65_536) {
                                    val n = input.read(buf, 0, minOf(buf.size, 65_536 - total))
                                    if (n < 0) break
                                    total += n
                                }
                            }
                            if (total < 4 * 1024) null
                            else MirrorProbeResult(route, total, (System.currentTimeMillis() - started).coerceAtLeast(1L))
                        }
                    }.getOrNull()
                    if (cont.isActive) cont.resume(result)
                }
            })
        }

    private suspend fun downloadSingleRoute(
        route: UpdateRouteCandidate,
        expectedSize: Long,
        targetPart: File,
        allowSlowAbort: Boolean,
        onProgress: (UpdateDownloadProgress) -> Unit,
    ) {
        val existingBytes = if (targetPart.isFile && expectedSize > 0L && targetPart.length() in 1L until expectedSize) {
            targetPart.length()
        } else 0L
        val requestBuilder = Request.Builder()
            .url(route.url)
            .header("User-Agent", "Moying-Updater/1.0")
            .header("Accept-Encoding", "identity")
            .get()
        if (existingBytes > 0L) {
            requestBuilder.header("Range", "bytes=$existingBytes-")
        }
        downloadHttp.newCall(requestBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("${route.label}返回异常（HTTP ${response.code}）")
            }
            val ctype = response.header("Content-Type").orEmpty()
            if (ctype.contains("text/html", ignoreCase = true)) {
                throw IOException("${route.label}返回了非安装包页面")
            }
            val body = response.body ?: throw IOException("${route.label}未返回安装包内容")
            val contentRange = response.header("Content-Range").orEmpty()
            val canAppend = existingBytes > 0L &&
                response.code == 206 &&
                contentRange.startsWith("bytes $existingBytes-")
            val baseBytes = if (canAppend) existingBytes else 0L
            val contentLength = if (canAppend) {
                contentRange.substringAfterLast('/').toLongOrNull()
                    ?.takeIf { it > baseBytes }
                    ?: body.contentLength().takeIf { it > 0L }?.let { baseBytes + it }
                    ?: expectedSize
            } else {
                body.contentLength().takeIf { it > 0L } ?: expectedSize
            }
            if (contentLength > MaxApkBytes) {
                throw IOException("安装包体积异常，已中止下载")
            }
            var downloaded = baseBytes
            val nowStart = System.currentTimeMillis()
            var lastTickTime = nowStart
            var lastTickBytes = baseBytes
            var currentSpeed = 0L
            val watchdog = if (allowSlowAbort) LowSpeedWatchdog(nowStart, baseBytes) else null
            val routeDisplay = if (canAppend) "${route.label}（续传）" else route.label
            onProgress(UpdateDownloadProgress(downloaded, contentLength, 0L, routeDisplay))

            FileOutputStream(targetPart, canAppend).use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloaded += read
                        if (downloaded > MaxApkBytes) {
                            throw IOException("安装包体积超过安全上限，已中止下载")
                        }
                        output.write(buffer, 0, read)
                        val now = System.currentTimeMillis()
                        if (watchdog != null && watchdog.isStalled(now, downloaded)) {
                            output.flush()
                            throw SlowRouteException("${route.label}持续低速，自动切换更快节点")
                        }
                        val elapsed = now - lastTickTime
                        if (elapsed >= 220L) {
                            currentSpeed = ((downloaded - lastTickBytes) * 1000L / elapsed.coerceAtLeast(1L)).coerceAtLeast(0L)
                            lastTickTime = now
                            lastTickBytes = downloaded
                            onProgress(UpdateDownloadProgress(downloaded, contentLength, currentSpeed, routeDisplay))
                        }
                    }
                    output.flush()
                }
            }
            if (downloaded < 256 * 1024L) {
                throw IOException("${route.label}返回的内容不是有效 APK 安装包")
            }
            onProgress(UpdateDownloadProgress(downloaded, maxOf(contentLength, downloaded), currentSpeed, routeDisplay))
        }
    }

    private fun verifyApkFile(context: Context, apkFile: File, info: AppReleaseInfo) {
        if (info.apkSize > 0L && apkFile.length() != info.apkSize) {
            throw SecurityException("安装包大小不完整（预期 ${info.apkSize} 字节，实际 ${apkFile.length()} 字节）")
        }
        val actualSha = computeFileSha256(apkFile)
        if (info.apkSha256.isNotBlank() && !actualSha.equals(info.apkSha256, ignoreCase = true)) {
            throw SecurityException("安装包 SHA-256 校验未通过，已自动丢弃以防篡改")
        }
        val pm = context.packageManager
        val archiveInfo = getArchivePackageInfo(pm, apkFile.absolutePath)
            ?: throw SecurityException("下载文件无法解析为有效 Android 安装包")
        if (archiveInfo.packageName != context.packageName) {
            throw SecurityException("安装包应用 ID 不匹配，已拒绝安装")
        }
        val installedCerts = extractCertSha256Set(getInstalledPackageInfo(context))
        val archiveCerts = extractCertSha256Set(archiveInfo)
        val trustedCerts = if (installedCerts.isNotEmpty()) installedCerts else setOf(AppUpdateProtocol.EXPECTED_SIGNING_CERT_SHA256)
        if (archiveCerts.isEmpty() || archiveCerts.none { it in trustedCerts }) {
            throw SecurityException("安装包签名证书与当前应用不一致，已拒绝安装")
        }
    }

    fun canRequestPackageInstalls(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.applicationContext.packageManager.canRequestPackageInstalls()
        } else true

    fun openUnknownSourcesSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun launchApkInstall(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun openInBrowser(context: Context, url: String) {
        val safeUrl = url.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
            ?: AppUpdateProtocol.GITHUB_RELEASES_URL
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    private suspend fun fetchText(url: String): String? = suspendCancellableCoroutine { result ->
        val req = try { Request.Builder()
            .url(url)
            .header("User-Agent", "Moying-Updater/1.0")
            .header("Accept", "application/json, text/plain, */*")
            .get()
            .build()
        } catch (_: IllegalArgumentException) {
            result.resume(null)
            return@suspendCancellableCoroutine
        }
        val call = checkHttp.newCall(req)
        result.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (result.isActive) result.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                val text = runCatching {
                    response.use { resp ->
                        val body = resp.body ?: return@use null
                        if (!resp.isSuccessful || body.source().request(512L * 1024 + 1)) return@use null
                        body.string().takeIf { it.trimStart().startsWith("{") }
                    }
                }.getOrNull()
                if (result.isActive) result.resume(text)
            }
        })
    }

    private fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    private fun getInstalledPackageInfo(context: Context): PackageInfo {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageInfo(context.packageName, flags)
        }
    }

    @Suppress("DEPRECATION")
    private fun getArchivePackageInfo(pm: PackageManager, apkPath: String): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkPath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageArchiveInfo(apkPath, flags)
        }
    }

    @Suppress("DEPRECATION")
    private fun extractCertSha256Set(info: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners else signingInfo.signingCertificateHistory
        } else {
            info.signatures
        } ?: return emptySet()
        return sigs.map { sig ->
            MessageDigest.getInstance("SHA-256")
                .digest(sig.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }
}
