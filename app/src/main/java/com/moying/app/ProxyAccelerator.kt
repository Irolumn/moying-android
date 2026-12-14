package com.moying.app

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLException

internal const val PROXY_PREFS_STORE = "moying-proxy"
internal const val MIHOMO_BUNDLED_VERSION = BuildConfig.CLASH_CORE_VERSION

internal enum class ProxyMode(val id: String, val label: String, val subtitle: String) {
    HOSTS_DOH("hosts", "Hosts / DoH（首选）", "免代理零中转：自定义 Hosts 优选 IP + 加密 DoH 抗 DNS 污染，不消耗节点流量"),
    BUILTIN_CLASH("clash", "内置 Clash", "填入 Clash / V2Ray 订阅链接或节点链接，无需安装外部代理软件"),
    EXTERNAL_HTTP("http", "HTTP 代理", "连接本机或局域网已有 HTTP 代理（如 127.0.0.1:7890）"),
    EXTERNAL_SOCKS("socks5", "SOCKS5", "连接本机或局域网已有 SOCKS5 代理（如 127.0.0.1:10808）");

    companion object {
        fun fromId(raw: String?): ProxyMode = entries.firstOrNull { it.id == raw } ?: HOSTS_DOH
    }
}

internal enum class ProxyScope(val id: String, val label: String, val subtitle: String) {
    ALL_TRAFFIC("all", "全局加速", "片源检索、视频播放、海报、弹幕与版本更新全部走代理"),
    SOURCES_AND_VIDEO("media", "仅片源与播放", "仅加速采集站接口与视频流，国内弹幕与 DoH 保持直连");

    companion object {
        fun fromId(raw: String?): ProxyScope = entries.firstOrNull { it.id == raw } ?: ALL_TRAFFIC
    }
}

/** 精准区分网络超时、连接失败、订阅过期、格式错误与内核启动失败，避免笼统报错误导排查。 */
internal enum class ProxyFailureKind(val tag: String) {
    NETWORK_TIMEOUT("网络超时"),
    NETWORK_CONNECT("连接失败"),
    SUBSCRIPTION_EXPIRED("订阅失效"),
    FORMAT_INVALID("格式错误"),
    CORE_START_FAILED("内核启动失败"),
}

internal class ProxyOperationException(
    val kind: ProxyFailureKind,
    override val message: String,
    cause: Throwable? = null,
) : IOException(message, cause) {
    fun formatted(rolledBack: Boolean = false): String {
        val base = if (message.startsWith("【")) message else "【${kind.tag}】$message"
        return if (rolledBack) "$base（已自动保留原有加速连接）" else base
    }
}

@Immutable
internal data class ProxyConfig(
    val enabled: Boolean = false,
    val mode: ProxyMode = ProxyMode.HOSTS_DOH,
    val scope: ProxyScope = ProxyScope.ALL_TRAFFIC,
    val dohEnabled: Boolean = true,
    val customHostsText: String = "",
    val hostsSubscriptionUrl: String = "",
    val hostsUpdatedAt: Long = 0L,
    val subscriptionUrl: String = "",
    val selectedNode: String = ClashConfigBuilder.AUTO_GROUP,
    val externalHost: String = "127.0.0.1",
    val externalPort: Int = 7890,
    val lastUpdatedAt: Long = 0L,
    val trafficSummary: String = "",
)

@Immutable
internal data class ProxyNodeInfo(
    val name: String,
    val type: String,
    val delayMs: Int? = null,
    val isGroup: Boolean = false,
    val providerName: String = "",
)

@Immutable
internal data class ProxyRuntimeState(
    val coreAvailable: Boolean = false,
    val running: Boolean = false,
    val starting: Boolean = false,
    val mixedPort: Int = 0,
    val controllerPort: Int = 0,
    val activeNode: String = "",
    val resolvedAutoNode: String = "",
    val nodes: List<ProxyNodeInfo> = emptyList(),
    val hostsRuleCount: Int = 0,
    val probeResult: HostsProbeResult? = null,
    val probingHost: Boolean = false,
    val statusText: String = "未开启",
    val errorText: String? = null,
    val failureKind: ProxyFailureKind? = null,
    val testingLatency: Boolean = false,
)

internal object ProxyPreferences {
    private const val KeyEnabled = "enabled"
    private const val KeyMode = "mode"
    private const val KeyScope = "scope"
    private const val KeyDohEnabled = "doh-enabled"
    private const val KeyCustomHosts = "custom-hosts"
    private const val KeyHostsSubUrl = "hosts-sub-url"
    private const val KeyHostsUpdatedAt = "hosts-updated-at"
    private const val KeySubUrl = "subscription-url"
    private const val KeyNode = "selected-node"
    private const val KeyExtHost = "external-host"
    private const val KeyExtPort = "external-port"
    private const val KeyUpdatedAt = "last-updated-at"
    private const val KeyTraffic = "traffic-summary"

    fun read(context: Context): ProxyConfig {
        val prefs = context.applicationContext.getSharedPreferences(PROXY_PREFS_STORE, Context.MODE_PRIVATE)
        return ProxyConfig(
            enabled = prefs.getBoolean(KeyEnabled, false),
            mode = ProxyMode.fromId(prefs.getString(KeyMode, null)),
            scope = ProxyScope.fromId(prefs.getString(KeyScope, null)),
            dohEnabled = prefs.getBoolean(KeyDohEnabled, true),
            customHostsText = prefs.getString(KeyCustomHosts, "").orEmpty(),
            hostsSubscriptionUrl = prefs.getString(KeyHostsSubUrl, "").orEmpty().trim(),
            hostsUpdatedAt = prefs.getLong(KeyHostsUpdatedAt, 0L),
            subscriptionUrl = prefs.getString(KeySubUrl, "").orEmpty().trim(),
            selectedNode = prefs.getString(KeyNode, ClashConfigBuilder.AUTO_GROUP).orEmpty().ifBlank { ClashConfigBuilder.AUTO_GROUP },
            externalHost = prefs.getString(KeyExtHost, "127.0.0.1").orEmpty().trim().ifBlank { "127.0.0.1" },
            externalPort = prefs.getInt(KeyExtPort, 7890).coerceIn(1, 65535),
            lastUpdatedAt = prefs.getLong(KeyUpdatedAt, 0L),
            trafficSummary = prefs.getString(KeyTraffic, "").orEmpty(),
        )
    }

    fun write(context: Context, config: ProxyConfig) {
        context.applicationContext.getSharedPreferences(PROXY_PREFS_STORE, Context.MODE_PRIVATE).edit()
            .putBoolean(KeyEnabled, config.enabled)
            .putString(KeyMode, config.mode.id)
            .putString(KeyScope, config.scope.id)
            .putBoolean(KeyDohEnabled, config.dohEnabled)
            .putString(KeyCustomHosts, config.customHostsText)
            .putString(KeyHostsSubUrl, config.hostsSubscriptionUrl.trim())
            .putLong(KeyHostsUpdatedAt, config.hostsUpdatedAt)
            .putString(KeySubUrl, config.subscriptionUrl.trim())
            .putString(KeyNode, config.selectedNode.ifBlank { ClashConfigBuilder.AUTO_GROUP })
            .putString(KeyExtHost, config.externalHost.trim().ifBlank { "127.0.0.1" })
            .putInt(KeyExtPort, config.externalPort.coerceIn(1, 65535))
            .putLong(KeyUpdatedAt, config.lastUpdatedAt)
            .putString(KeyTraffic, config.trafficSummary)
            .apply()
    }
}

/**
 * 纯 Kotlin Clash / Mihomo 配置与订阅规范化引擎（100% JVM 可单测）：
 * - 按订阅内容 SHA-256 生成独立缓存键，杜绝切换订阅时新旧缓存混用；
 * - 完整识别标准 Clash YAML、行内流式 YAML（`proxies: [{...}]` / `{proxies: [...]}` / 无头节点列表）、
 *   多远程 `proxy-providers`（即使代理组含缩进 `proxies:` 也不漏提）、带注释节点列表与 Base64 订阅；
 * - 对 Base64 解码实检内容，拦截过期提示/HTML/空配置并给出精准错误分类；
 * - 生成零 GeoIP / Country.mmdb 依赖的多 provider 本地闭环 Mihomo 配置。
 */
internal object ClashConfigBuilder {
    const val MAIN_GROUP = "墨映加速"
    const val AUTO_GROUP = "自动测速"
    const val FALLBACK_GROUP = "故障转移"
    // 对齐 FlClash 与 Mihomo 官方建议：开启 unified-delay 时使用 HTTPS 204 测速地址，避免明文 HTTP 二次 HEAD 被劫持失败。
    const val DEFAULT_DELAY_TEST_URL = "https://www.gstatic.com/generate_204"
    const val DEFAULT_DELAY_TIMEOUT_MS = 8000
    private const val MAX_REMOTE_PROVIDERS = 12

    fun encodePathSegment(raw: String): String =
        URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

    /** Mihomo v1.19.29+ 策略组批量测速接口（支持 proxy-providers 节点且单次并发完成全组测速）。 */
    fun buildGroupDelayUrl(
        controllerPort: Int,
        groupName: String,
        timeoutMs: Int = DEFAULT_DELAY_TIMEOUT_MS,
        testUrl: String = DEFAULT_DELAY_TEST_URL,
    ): String {
        val encodedGroup = encodePathSegment(groupName)
        val encodedTarget = URLEncoder.encode(testUrl, "UTF-8")
        return "http://127.0.0.1:$controllerPort/group/$encodedGroup/delay?timeout=$timeoutMs&url=$encodedTarget"
    }

    /** Mihomo v1.19.29+ 单节点测速接口：provider 节点必须走 `/providers/proxies/{provider}/{node}/healthcheck`，避免 `/proxies/{node}/delay` 返回 404 resource not found。 */
    fun buildNodeDelayProbeUrl(
        controllerPort: Int,
        node: ProxyNodeInfo,
        timeoutMs: Int = DEFAULT_DELAY_TIMEOUT_MS,
        testUrl: String = DEFAULT_DELAY_TEST_URL,
    ): String {
        val encodedTarget = URLEncoder.encode(testUrl, "UTF-8")
        val encodedNode = encodePathSegment(node.name)
        return if (node.providerName.isNotBlank()) {
            val encodedProvider = encodePathSegment(node.providerName)
            "http://127.0.0.1:$controllerPort/providers/proxies/$encodedProvider/$encodedNode/healthcheck?timeout=$timeoutMs&url=$encodedTarget"
        } else {
            "http://127.0.0.1:$controllerPort/proxies/$encodedNode/delay?timeout=$timeoutMs&url=$encodedTarget"
        }
    }

    private val NodeSchemePrefixes = listOf(
        "vmess://", "vless://", "trojan://", "ss://", "ssr://",
        "hysteria://", "hysteria2://", "hy2://", "tuic://", "wireguard://", "wg://", "anytls://", "snell://",
    )
    // 严格只匹配顶层（0 缩进）proxies / proxy-providers，避免误命中 proxy-groups 内部的缩进 proxies:。
    private val TopLevelProxiesRegex = Regex("""(?m)^proxies\s*:""")
    private val TopLevelProxyProvidersRegex = Regex("""(?m)^proxy-providers\s*:""")
    private val InlineRootProxiesRegex = Regex("""^\{\s*["']?proxies["']?\s*:\s*\[""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val InlineRootProvidersRegex = Regex("""^\{\s*["']?proxy-providers["']?\s*:\s*\{""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val BareProxyItemRegex = Regex("""(?m)^-\s*(?:\{[^}]*(?:server|type)\s*:|(?:name|type|server)\s*:)""")
    private val ProviderUrlRegex = Regex("""(?:^|[\s,{])["']?url["']?\s*:\s*["']?(https?://[^"'\s,}]+)["']?""", RegexOption.IGNORE_CASE)
    private val Base64CharsRegex = Regex("""^[A-Za-z0-9+/=_\-\s]+$""")
    private val VlessFlowNoneRegex = Regex("""([?&])flow=none(&|$)""", RegexOption.IGNORE_CASE)
    private val ExpiredHintKeywords = listOf(
        "过期", "到期", "续费", "流量已用完", "流量耗尽", "流量不足", "已禁用", "无效订阅", "订阅无效",
        "套餐已", "账号异常", "已失效", "expired", "renew", "invalid token", "token invalid",
        "subscription expired", "no traffic", "quota exceeded", "account suspended", "unauthorized",
        "access denied", "not found", "disabled",
    )
    private val DirectOnlyBypassHosts = setOf(
        "comment.bilibili.com",
        "api.bilibili.com",
        "www.bilibili.com",
        "dm.video.qq.com",
        "pbaccess.video.qq.com",
        "cmts.iqiyi.com",
        "mesh.if.iqiyi.com",
        "223.5.5.5",
        "1.1.1.1",
    )

    internal enum class InputKind {
        HTTP_URL,
        RAW_YAML,
        NODE_URIS,
        BASE64_PAYLOAD,
        INVALID,
    }

    /** 根据订阅输入原文生成稳定 16 位十六进制缓存键，确保不同订阅彻底隔离缓存。 */
    fun subscriptionCacheKey(rawInput: String): String {
        val normalized = rawInput.trim().replace("\r\n", "\n")
        val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun isCommentOrBlank(line: String): Boolean {
        val t = line.trim()
        return t.isEmpty() || t.startsWith("#") || t.startsWith("//") || t.startsWith(";")
    }

    /** 清理部分机场在 VLESS WS/TLS 链接里附带的无效 `flow=none` 参数，避免 Mihomo 校验报错。 */
    internal fun sanitizeNodeUri(uri: String): String {
        if (!uri.startsWith("vless://", ignoreCase = true)) return uri
        val hashIdx = uri.indexOf('#')
        val base = if (hashIdx >= 0) uri.substring(0, hashIdx) else uri
        val frag = if (hashIdx >= 0) uri.substring(hashIdx) else ""
        val cleanedBase = VlessFlowNoneRegex.replace(base) { match ->
            val prefix = match.groupValues[1]
            val suffix = match.groupValues[2]
            when {
                prefix == "?" && suffix == "&" -> "?"
                prefix == "&" && suffix == "&" -> "&"
                else -> ""
            }
        }
        return cleanedBase + frag
    }

    fun extractValidNodeUris(raw: String): List<String> =
        raw.replace("\r\n", "\n").lineSequence()
            .map { it.trim() }
            .filter { line -> !isCommentOrBlank(line) }
            .filter { line ->
                val scheme = NodeSchemePrefixes.firstOrNull { line.startsWith(it, ignoreCase = true) }
                scheme != null && line.length > scheme.length + 3
            }
            .map(::sanitizeNodeUri)
            .toList()

    /** 检测文本中是否存在顶层且非空的内联 `proxies:` 节点定义（忽略缩进在 proxy-groups 里的 proxies:）。 */
    fun hasTopLevelInlineProxies(rawYaml: String): Boolean {
        val cleaned = rawYaml.trimStart('\uFEFF').replace("\r\n", "\n").trim()
        if (cleaned.isEmpty()) return false
        if (InlineRootProxiesRegex.containsMatchIn(cleaned)) {
            val afterBracket = cleaned.substringAfter('[').trimStart()
            return afterBracket.isNotEmpty() && !afterBracket.startsWith("]")
        }
        val lines = cleaned.lines()
        val headerIdx = lines.indexOfFirst { it.matches(Regex("""^proxies\s*:.*""")) }
        if (headerIdx < 0) return false
        val sameLineValue = lines[headerIdx].substringAfter(':').substringBefore('#').trim()
        if (sameLineValue.isNotEmpty()) {
            if (sameLineValue == "[]" || sameLineValue.equals("null", true) || sameLineValue == "~") return false
            if (sameLineValue.startsWith("[")) {
                // 支持单行或多行流式数组 proxies: [{name: ..., server: ...}]
                val joined = lines.subList(headerIdx, minOf(lines.size, headerIdx + 20)).joinToString("\n")
                val inside = joined.substringAfter('[').substringBefore(']').trim()
                return inside.isNotEmpty()
            }
            return true
        }
        for (i in (headerIdx + 1) until lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            // 遇到下一个顶层（0 缩进）且非列表项的 key 即结束 proxies 块
            if (!line[0].isWhitespace() && !trimmed.startsWith("-")) break
            if (trimmed.startsWith("-")) return true
        }
        return false
    }

    /** 提取 YAML 中 `proxy-providers:` 段内的全部远程 HTTP(S) 提供器 URL（最多 12 个，保序去重）。 */
    fun extractRemoteProviderUrls(rawYaml: String): List<String> {
        val cleaned = rawYaml.trimStart('\uFEFF').replace("\r\n", "\n").trim()
        if (cleaned.isEmpty()) return emptyList()
        val urls = LinkedHashSet<String>()

        // 1. 单行/行内流式 root: {proxy-providers: {a: {url: "https://..."}, b: {url: "https://..."}}}
        if (InlineRootProvidersRegex.containsMatchIn(cleaned)) {
            for (m in ProviderUrlRegex.findAll(cleaned)) {
                val u = m.groupValues[1].trim()
                if (u.startsWith("http://", true) || u.startsWith("https://", true)) urls += u
                if (urls.size >= MAX_REMOTE_PROVIDERS) break
            }
            return urls.toList()
        }

        // 2. 标准多行 YAML 顶层 proxy-providers: 块（精确按缩进切段，不串入 rule-providers）
        val lines = cleaned.lines()
        val sectionLines = ArrayList<String>()
        var inSection = false
        for (line in lines) {
            if (!inSection) {
                if (line.matches(Regex("""^proxy-providers\s*:.*"""))) {
                    inSection = true
                    val tail = line.substringAfter(':').trim()
                    if (tail.isNotEmpty()) sectionLines += tail
                }
            } else {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                if (!line[0].isWhitespace()) break
                sectionLines += line
            }
        }
        if (sectionLines.isEmpty()) return emptyList()
        val block = sectionLines.joinToString("\n")
        for (m in ProviderUrlRegex.findAll(block)) {
            val u = m.groupValues[1].trim()
            if (u.startsWith("http://", true) || u.startsWith("https://", true)) urls += u
            if (urls.size >= MAX_REMOTE_PROVIDERS) break
        }
        return urls.toList()
    }

    /** 若正文是 Base64 编码的 Clash YAML，则先解包为纯文本 YAML 以便完整提取内联 proxies 与全部远程 proxy-providers。 */
    fun unwrapBase64YamlIfNeeded(raw: String): String {
        val cleaned = raw.trimStart('\uFEFF').replace("\r\n", "\n").trim()
        if (cleaned.isEmpty()) return cleaned
        if (TopLevelProxiesRegex.containsMatchIn(cleaned) ||
            TopLevelProxyProvidersRegex.containsMatchIn(cleaned) ||
            InlineRootProxiesRegex.containsMatchIn(cleaned) ||
            InlineRootProvidersRegex.containsMatchIn(cleaned) ||
            BareProxyItemRegex.containsMatchIn(cleaned)
        ) {
            return cleaned
        }
        val decoded = decodeBase64Flexible(cleaned)?.trimStart('\uFEFF')?.replace("\r\n", "\n")?.trim() ?: return cleaned
        return if (TopLevelProxiesRegex.containsMatchIn(decoded) ||
            TopLevelProxyProvidersRegex.containsMatchIn(decoded) ||
            InlineRootProxiesRegex.containsMatchIn(decoded) ||
            InlineRootProvidersRegex.containsMatchIn(decoded) ||
            BareProxyItemRegex.containsMatchIn(decoded)
        ) decoded else cleaned
    }

    /** 兼容旧调用方：返回首个远程提供器 URL。 */
    fun extractNestedProviderUrl(rawYaml: String): String? =
        extractRemoteProviderUrls(rawYaml).firstOrNull()

    fun decodeBase64Flexible(raw: String): String? {
        val compact = raw.trim().replace("\r", "").replace("\n", "").replace(" ", "")
        if (compact.length < 8 || !Base64CharsRegex.matches(compact)) return null
        val standard = compact.replace('-', '+').replace('_', '/')
        val padLen = (4 - (standard.length % 4)) % 4
        val padded = standard + "=".repeat(padLen)
        return runCatching {
            val bytes = Base64.getDecoder().decode(padded)
            if (bytes.isEmpty()) return@runCatching null
            String(bytes, Charsets.UTF_8)
        }.getOrNull()
    }

    fun looksLikeExpiredMessage(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return false
        return ExpiredHintKeywords.any { it in lower }
    }

    private fun looksLikeHtml(text: String): Boolean {
        val lower = text.trimStart('\uFEFF').trim().take(512).lowercase(Locale.ROOT)
        return lower.startsWith("<!doctype html") || lower.startsWith("<html") || lower.contains("<head>") || lower.contains("<body")
    }

    fun detectInputKind(raw: String): InputKind {
        val text = raw.trim().trimStart('\uFEFF').replace("\r\n", "\n")
        if (text.isEmpty()) return InputKind.INVALID
        val activeLines = text.lineSequence().map { it.trim() }.filter { !isCommentOrBlank(it) }.toList()
        if (activeLines.isEmpty()) return InputKind.INVALID
        if (activeLines.size == 1 && (activeLines[0].startsWith("http://", true) || activeLines[0].startsWith("https://", true))) {
            return InputKind.HTTP_URL
        }
        if (TopLevelProxiesRegex.containsMatchIn(text) ||
            TopLevelProxyProvidersRegex.containsMatchIn(text) ||
            InlineRootProxiesRegex.containsMatchIn(text) ||
            InlineRootProvidersRegex.containsMatchIn(text) ||
            BareProxyItemRegex.containsMatchIn(text)
        ) {
            return InputKind.RAW_YAML
        }
        if (extractValidNodeUris(text).isNotEmpty()) {
            return InputKind.NODE_URIS
        }
        val compact = text.replace("\n", "").replace(" ", "")
        if (compact.length >= 16 && Base64CharsRegex.matches(compact) && decodeBase64Flexible(compact) != null) {
            return InputKind.BASE64_PAYLOAD
        }
        return InputKind.INVALID
    }

    /**
     * 严格校验并规范化即将写入 provider 文件的订阅正文：
     * - 拒绝 HTML 页面、Base64 编码的过期提示/错误信息与无节点文本，抛出带 ProxyFailureKind 的明确异常；
     * - 支持标准/流式 YAML、无顶层 `proxies:` 头的节点列表、带注释节点 URI 列表与 Base64 编码的 YAML/URI。
     */
    fun normalizeProviderPayload(
        raw: String,
        base64Encoder: (ByteArray) -> String = { bytes -> Base64.getEncoder().encodeToString(bytes) },
    ): String {
        val cleaned = raw.trimStart('\uFEFF').replace("\r\n", "\n").trim()
        if (cleaned.isEmpty()) {
            throw ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "订阅内容为空")
        }
        if (looksLikeHtml(cleaned)) {
            if (looksLikeExpiredMessage(cleaned)) {
                throw ProxyOperationException(ProxyFailureKind.SUBSCRIPTION_EXPIRED, "订阅链接返回了过期或鉴权失败网页，请检查订阅状态或重新获取链接")
            }
            throw ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "订阅链接返回了网页而非代理配置，请确认订阅地址有效")
        }

        // 1. 完整 / 流式 Clash YAML（顶层 proxies: 或 {proxies: [...]}）
        if (hasTopLevelInlineProxies(cleaned)) {
            return cleaned + "\n"
        }

        // 2. 粘贴的无头 YAML 节点列表（如 `- {name: HK, type: ss, server: ...}` 或 `- name: HK`）
        if (BareProxyItemRegex.containsMatchIn(cleaned) && !TopLevelProxyProvidersRegex.containsMatchIn(cleaned)) {
            return "proxies:\n$cleaned\n"
        }

        // 3. 明文节点 URI 列表（自动跳过 # / // / ; 注释行）
        val directUris = extractValidNodeUris(cleaned)
        if (directUris.isNotEmpty()) {
            return base64Encoder(directUris.joinToString("\n").toByteArray(Charsets.UTF_8)) + "\n"
        }

        // 4. Base64 编码负载：必须解码后实检，防止过期提示/错误信息伪装为合法订阅！
        val decoded = decodeBase64Flexible(cleaned)
        if (decoded != null) {
            val decodedTrimmed = decoded.trimStart('\uFEFF').replace("\r\n", "\n").trim()
            if (looksLikeHtml(decodedTrimmed)) {
                throw ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "Base64 解码后为网页内容，非有效订阅节点")
            }
            val decodedUris = extractValidNodeUris(decodedTrimmed)
            if (decodedUris.isNotEmpty()) {
                return base64Encoder(decodedUris.joinToString("\n").toByteArray(Charsets.UTF_8)) + "\n"
            }
            if (hasTopLevelInlineProxies(decodedTrimmed)) {
                return decodedTrimmed + "\n"
            }
            if (BareProxyItemRegex.containsMatchIn(decodedTrimmed)) {
                return "proxies:\n$decodedTrimmed\n"
            }
            if (looksLikeExpiredMessage(decodedTrimmed)) {
                val snippet = decodedTrimmed.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(72)
                throw ProxyOperationException(ProxyFailureKind.SUBSCRIPTION_EXPIRED, "订阅已过期或无效：$snippet")
            }
            throw ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "Base64 解码后未包含有效代理节点或 Clash 配置")
        }

        // 5. 既不是 YAML 也不是节点/Base64：检查是否明文过期提示或 JSON 错误
        if (looksLikeExpiredMessage(cleaned)) {
            val snippet = cleaned.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(72)
            throw ProxyOperationException(ProxyFailureKind.SUBSCRIPTION_EXPIRED, "订阅已过期或无效：$snippet")
        }
        throw ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "无法识别的订阅格式，请提供 Clash YAML、Base64 订阅链接或节点链接（vmess/vless/ss/trojan/hy2）")
    }

    /** 生成支持多 provider 文件、零 GeoIP 依赖的本地闭环 Mihomo 运行配置。 */
    fun buildRuntimeConfigYaml(
        mixedPort: Int,
        controllerPort: Int,
        secret: String,
        providerFileNames: List<String> = listOf("provider_0.yaml"),
    ): String {
        val safeFiles = providerFileNames.filter { it.isNotBlank() }.ifEmpty { listOf("provider_0.yaml") }
        val providerIds = safeFiles.indices.map { "sub_$it" }
        return buildString {
            appendLine("mixed-port: $mixedPort")
            appendLine("allow-lan: false")
            appendLine("bind-address: 127.0.0.1")
            appendLine("mode: rule")
            appendLine("log-level: warning")
            appendLine("ipv6: false")
            // 对齐 FlClash 默认内核性能参数：
            // - unified-delay 消除首次 TCP/TLS 冷握手叠加误差，真实反映隧道内单次 RTT；
            // - tcp-concurrent 并发竞速多 IP 节点（如 *.ai00.de 多入口），自动连上运营商最快出口；
            // - keep-alive 保持连接池热复用，减少看剧切片重连开销。
            appendLine("unified-delay: true")
            appendLine("tcp-concurrent: true")
            appendLine("keep-alive-idle: 15")
            appendLine("keep-alive-interval: 30")
            appendLine("external-controller: 127.0.0.1:$controllerPort")
            appendLine("secret: \"$secret\"")
            // Android 上不存在 /etc/resolv.conf，若关闭内置 DNS，Go 编译的 libmihomo.so 会回退到 [::1]:53 导致全部域名节点超时。
            // 开启内置 DNS（不配置 listen，避免无 Root 占用 53 端口），使用纯 IP 与 IP-DoH 直接解析节点域名。
            appendLine("dns:")
            appendLine("  enable: true")
            appendLine("  ipv6: false")
            appendLine("  enhanced-mode: redir-host")
            appendLine("  default-nameserver:")
            appendLine("    - 119.29.29.29")
            appendLine("    - 223.5.5.5")
            appendLine("  proxy-server-nameserver:")
            appendLine("    - 119.29.29.29")
            appendLine("    - 223.5.5.5")
            appendLine("    - https://1.12.12.12/dns-query")
            appendLine("    - https://223.6.6.6/dns-query")
            appendLine("  nameserver:")
            appendLine("    - 119.29.29.29")
            appendLine("    - 223.5.5.5")
            appendLine("    - https://1.12.12.12/dns-query")
            appendLine("    - https://223.6.6.6/dns-query")
            appendLine("proxy-providers:")
            safeFiles.forEachIndexed { idx, fileName ->
                appendLine("  ${providerIds[idx]}:")
                appendLine("    type: file")
                appendLine("    path: ./$fileName")
                appendLine("    health-check:")
                appendLine("      enable: true")
                appendLine("      interval: 300")
                appendLine("      lazy: true")
                appendLine("      url: $DEFAULT_DELAY_TEST_URL")
            }
            appendLine("proxy-groups:")
            appendLine("  - name: \"$MAIN_GROUP\"")
            appendLine("    type: select")
            appendLine("    proxies:")
            appendLine("      - \"$AUTO_GROUP\"")
            appendLine("      - \"$FALLBACK_GROUP\"")
            appendLine("    use:")
            providerIds.forEach { appendLine("      - $it") }
            appendLine("  - name: \"$AUTO_GROUP\"")
            appendLine("    type: url-test")
            appendLine("    use:")
            providerIds.forEach { appendLine("      - $it") }
            appendLine("    url: $DEFAULT_DELAY_TEST_URL")
            appendLine("    interval: 300")
            appendLine("    tolerance: 80")
            appendLine("  - name: \"$FALLBACK_GROUP\"")
            appendLine("    type: fallback")
            appendLine("    use:")
            providerIds.forEach { appendLine("      - $it") }
            appendLine("    url: $DEFAULT_DELAY_TEST_URL")
            appendLine("    interval: 300")
            appendLine("rules:")
            appendLine("  - IP-CIDR,127.0.0.0/8,DIRECT,no-resolve")
            appendLine("  - IP-CIDR,10.0.0.0/8,DIRECT,no-resolve")
            appendLine("  - IP-CIDR,172.16.0.0/12,DIRECT,no-resolve")
            appendLine("  - IP-CIDR,192.168.0.0/16,DIRECT,no-resolve")
            appendLine("  - MATCH,$MAIN_GROUP")
        }
    }

    /** 解析机场通用响应头 Subscription-Userinfo: upload=...; download=...; total=...; expire=... */
    fun formatSubscriptionUserInfo(header: String?): String {
        if (header.isNullOrBlank()) return ""
        val pairs = header.split(';').mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) null else part.substring(0, idx).trim().lowercase(Locale.ROOT) to (part.substring(idx + 1).trim().toLongOrNull() ?: 0L)
        }.toMap()
        val total = pairs["total"] ?: return ""
        if (total <= 0L) return ""
        val used = (pairs["upload"] ?: 0L) + (pairs["download"] ?: 0L)
        fun fmtGb(bytes: Long): String = String.format(Locale.US, "%.1f GB", bytes.toDouble() / (1024.0 * 1024.0 * 1024.0))
        return "流量已用 ${fmtGb(used)} / ${fmtGb(total)}"
    }

    /** 检查 Subscription-Userinfo 响应头是否已明确过期或流量耗尽。 */
    fun isSubscriptionHeaderExpired(header: String?, nowMillis: Long = System.currentTimeMillis()): Boolean {
        if (header.isNullOrBlank()) return false
        val pairs = header.split(';').mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) null else part.substring(0, idx).trim().lowercase(Locale.ROOT) to (part.substring(idx + 1).trim().toLongOrNull() ?: 0L)
        }.toMap()
        val expireSec = pairs["expire"] ?: 0L
        if (expireSec > 1_000_000_000L && expireSec * 1000L < nowMillis) return true
        val total = pairs["total"] ?: 0L
        val used = (pairs["upload"] ?: 0L) + (pairs["download"] ?: 0L)
        return total > 0L && used >= total
    }

    /** 将底层网络/IO 异常归类为面向用户的精准错误类型。 */
    fun classifyDownloadException(err: Throwable): ProxyOperationException {
        if (err is ProxyOperationException) return err
        val root = generateSequence(err) { it.cause }.lastOrNull() ?: err
        val msg = (err.message ?: root.message).orEmpty()
        val lower = msg.lowercase(Locale.ROOT)
        return when {
            err is SocketTimeoutException || root is SocketTimeoutException ||
                err is InterruptedIOException || "timeout" in lower || "timed out" in lower ->
                ProxyOperationException(
                    ProxyFailureKind.NETWORK_TIMEOUT,
                    "拉取订阅超时（已尝试直连 DoH 与多 UA 重试），请检查网络或复制订阅正文直接粘贴",
                    err,
                )
            err is UnknownHostException || root is UnknownHostException ||
                err is ConnectException || root is ConnectException ||
                err is SSLException || root is SSLException ||
                "failed to connect" in lower || "unable to resolve" in lower ->
                ProxyOperationException(
                    ProxyFailureKind.NETWORK_CONNECT,
                    "无法连接订阅服务器（可能域名被 DNS 污染、停用或阻断：${msg.take(64)}），可尝试复制订阅正文直接粘贴",
                    err,
                )
            else ->
                ProxyOperationException(
                    ProxyFailureKind.NETWORK_CONNECT,
                    msg.ifBlank { "拉取订阅失败，请检查网络连接" },
                    err,
                )
        }
    }

    /** 判断目标主机是否必须直连（永远放行回环与局域网 IP，保障本地缓存代理、DLNA 投屏与内核控台不回环）。 */
    fun shouldBypass(host: String?, scope: ProxyScope): Boolean {
        val h = host?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (h.isEmpty()) return true
        if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "[::1]" || h == "0.0.0.0" || h.endsWith(".local")) {
            return true
        }
        if (isPrivateIpv4(h)) return true
        if (scope == ProxyScope.SOURCES_AND_VIDEO && h in DirectOnlyBypassHosts) return true
        return false
    }

    private fun isPrivateIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        val c = parts[2].toIntOrNull() ?: return false
        val d = parts[3].toIntOrNull() ?: return false
        if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) return false
        return a == 127 || a == 10 || (a == 192 && b == 168) || (a == 169 && b == 254) || (a == 172 && b in 16..31)
    }
}

/**
 * 全局动态 ProxySelector：
 * 统一接管应用内所有 OkHttpClient、HttpURLConnection 与 Media3 数据源，
 * 安装时先保存系统原始 ProxySelector（用于订阅下载直连失败时的系统代理兜底）。
 */
internal object MoyingProxySelector : ProxySelector() {
    @Volatile private var originalSystemSelector: ProxySelector? = null
    @Volatile private var activeProxy: Proxy = Proxy.NO_PROXY
    @Volatile private var activeScope: ProxyScope = ProxyScope.ALL_TRAFFIC
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun installAsDefault() {
        val current = ProxySelector.getDefault()
        if (current != null && current !== this && originalSystemSelector == null) {
            originalSystemSelector = current
        }
        ProxySelector.setDefault(this)
    }

    /** 返回安装墨映分流器之前由系统设置的 ProxySelector（例如 Wi-Fi HTTP 代理）。 */
    fun systemFallbackSelector(): ProxySelector? = originalSystemSelector

    fun addRouteChangeListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun updateRoute(proxy: Proxy, scope: ProxyScope) {
        activeProxy = proxy
        activeScope = scope
        listeners.forEach { runCatching { it() } }
    }

    fun clearRoute() {
        updateRoute(Proxy.NO_PROXY, ProxyScope.ALL_TRAFFIC)
    }

    val isProxying: Boolean get() = activeProxy != Proxy.NO_PROXY

    override fun select(uri: URI?): List<Proxy> {
        val current = activeProxy
        if (current == Proxy.NO_PROXY || uri == null) return listOf(Proxy.NO_PROXY)
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        if (scheme != "http" && scheme != "https" && scheme != "socket") return listOf(Proxy.NO_PROXY)
        if (ClashConfigBuilder.shouldBypass(uri.host, activeScope)) return listOf(Proxy.NO_PROXY)
        return listOf(current)
    }

    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
        // 连接失败交由调用方重试或切源，不在选择器层静默吞异常。
    }
}

/** 订阅下载专用抗污染 DNS：优先使用实测可用的国内 DoH 返回 IPv4，失败再回退系统 DNS（并排前 IPv4 避开不通 IPv6）。 */
private object SubscriptionDownloadDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val dohIp = MoyingHostsDns.resolveFirstIpv4(hostname)
        if (dohIp != null) {
            runCatching {
                val parsed = InetAddress.getByName(dohIp)
                return listOf(InetAddress.getByAddress(hostname, parsed.address))
            }
        }
        val sys = Dns.SYSTEM.lookup(hostname)
        return sys.sortedBy { if (it is Inet4Address) 0 else 1 }
    }
}

/**
 * 内置 Clash (MetaCubeX/mihomo) 生命周期与网络加速总控：
 * - 独立缓存：按订阅内容 SHA-256 隔离目录（workDir/subs/<hash>/），杜绝新旧订阅混用；
 * - 串行调度：所有启停/切模式/更新订阅任务统一经单写 Mutex + generation 代次串行执行并取消旧任务，杜绝并发竞态；
 * - 原子切换与失败回退：新订阅在独立临时目录和全新端口上启动并验出有效节点后，才原子切换路由并停止旧进程；
 *   任何阶段失败均自动保留原有运行中的加速连接并展示精准错误分类；
 * - 多级容错下载：直连 DoH（IPv4 优先）→ 切换多 UA 重试 → 复用意在运行的内置 Clash 或系统代理兜底。
 */
@Stable
internal class ProxyAcceleratorManager private constructor(private val appContext: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workDir = File(appContext.filesDir, "mihomo-core")
    private val subsRootDir = File(workDir, "subs")
    private val hostsDir = File(appContext.filesDir, "moying-hosts")
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val controllerHttp: OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(14, TimeUnit.SECONDS)
        .callTimeout(16, TimeUnit.SECONDS)
        .build()

    private val subscriptionDirectHttp: OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .dns(SubscriptionDownloadDns)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(18, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val operationMutex = Mutex()
    private val operationGeneration = AtomicLong(0L)
    @Volatile private var activeOperationJob: Job? = null

    private val processLock = Any()
    @Volatile private var coreProcess: Process? = null
    @Volatile private var sessionSecret: String = ""
    @Volatile private var lastLogs: ArrayDeque<String> = ArrayDeque()

    var config by mutableStateOf(ProxyPreferences.read(appContext))
        private set

    var runtime by mutableStateOf(
        ProxyRuntimeState(
            coreAvailable = locateMihomoBinary() != null,
            statusText = if (config.enabled) "等待启动…" else "未开启",
        ),
    )
        private set

    init {
        // 清理旧版共享的单文件缓存，彻底杜绝老版本遗留的 sub.yaml / remote.hosts 污染。
        runCatching { File(workDir, "sub.yaml").takeIf { it.isFile }?.delete() }
        runCatching { File(hostsDir, "remote.hosts").takeIf { it.isFile }?.delete() }
    }

    private fun locateMihomoBinary(): File? {
        val dir = appContext.applicationInfo.nativeLibraryDir ?: return null
        val file = File(dir, "libmihomo.so")
        return file.takeIf { it.isFile && it.length() > 1_000_000L }
    }

    fun reloadFromPreferences() {
        config = ProxyPreferences.read(appContext)
    }

    fun restoreIfEnabled() {
        val current = ProxyPreferences.read(appContext)
        config = current
        if (current.enabled) {
            enqueueOperation { gen -> startInternal(current, forceRefreshSub = false, gen = gen) }
        }
    }

    fun updateScope(newScope: ProxyScope) {
        val next = config.copy(scope = newScope)
        persistConfig(next)
        if (runtime.running && next.mode != ProxyMode.HOSTS_DOH) {
            applyActiveRoute(next, runtime.mixedPort)
        }
    }

    fun updateMode(newMode: ProxyMode) {
        val next = config.copy(mode = newMode)
        if (!runtime.running) {
            persistConfig(next)
            if (next.enabled) {
                enqueueOperation { gen -> startInternal(next, forceRefreshSub = false, gen = gen) }
            } else {
                runtime = runtime.copy(errorText = null, failureKind = null, statusText = "未开启")
            }
            return
        }
        // 已在运行中切到尚无订阅链接的内置 Clash 标签时，仅切面板显示，保持现有加速连接不断流。
        if (newMode == ProxyMode.BUILTIN_CLASH && next.subscriptionUrl.isBlank()) {
            config = next
            runtime = runtime.copy(errorText = null, failureKind = null)
            return
        }
        config = next
        enqueueOperation { gen -> startInternal(next, forceRefreshSub = false, gen = gen) }
    }

    fun setEnabled(enabled: Boolean) {
        val target = config.copy(enabled = enabled)
        if (enabled) {
            enqueueOperation { gen -> startInternal(target, forceRefreshSub = false, gen = gen) }
        } else {
            persistConfig(target)
            enqueueOperation { stopInternal("已关闭网络加速") }
        }
    }

    fun saveAndStartHosts(
        dohEnabled: Boolean,
        customHostsText: String,
        hostsSubscriptionUrl: String,
        forceRefreshRemote: Boolean = true,
    ) {
        val target = config.copy(
            enabled = true,
            mode = ProxyMode.HOSTS_DOH,
            dohEnabled = dohEnabled,
            customHostsText = customHostsText,
            hostsSubscriptionUrl = hostsSubscriptionUrl.trim(),
        )
        enqueueOperation { gen -> startInternal(target, forceRefreshSub = forceRefreshRemote, gen = gen) }
    }

    fun probeHostsDomain(rawHost: String) {
        if (runtime.probingHost) return
        scope.launch {
            withContext(Dispatchers.Main) {
                runtime = runtime.copy(probingHost = true, errorText = null, failureKind = null)
            }
            val res = runCatching { MoyingHostsDns.probeDomain(rawHost) }
            withContext(Dispatchers.Main) {
                res.onSuccess { result ->
                    runtime = runtime.copy(probingHost = false, probeResult = result, errorText = null, failureKind = null)
                }.onFailure { err ->
                    runtime = runtime.copy(probingHost = false, errorText = err.message ?: "域名解析测试失败")
                }
            }
        }
    }

    fun saveAndStartClash(rawInput: String, forceRefreshSub: Boolean = true) {
        val target = config.copy(
            enabled = true,
            mode = ProxyMode.BUILTIN_CLASH,
            subscriptionUrl = rawInput.trim(),
        )
        enqueueOperation { gen -> startInternal(target, forceRefreshSub = forceRefreshSub, gen = gen) }
    }

    fun saveAndStartExternal(mode: ProxyMode, host: String, port: Int) {
        val target = config.copy(
            enabled = true,
            mode = mode,
            externalHost = host.trim().ifBlank { "127.0.0.1" },
            externalPort = port.coerceIn(1, 65535),
        )
        enqueueOperation { gen -> startInternal(target, forceRefreshSub = false, gen = gen) }
    }

    private fun enqueueOperation(block: suspend (gen: Long) -> Unit) {
        val myGen = operationGeneration.incrementAndGet()
        activeOperationJob?.cancel()
        activeOperationJob = scope.launch {
            operationMutex.withLock {
                if (operationGeneration.get() != myGen) return@withLock
                try {
                    block(myGen)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                }
            }
        }
    }

    private fun isStale(gen: Long): Boolean = operationGeneration.get() != gen

    private fun encodePathSegment(raw: String): String = ClashConfigBuilder.encodePathSegment(raw)

    fun selectNode(nodeName: String) {
        val currentCtrl = runtime.controllerPort
        if (!runtime.running || config.mode != ProxyMode.BUILTIN_CLASH || currentCtrl <= 0) return
        val next = config.copy(selectedNode = nodeName)
        persistConfig(next)
        scope.launch {
            runCatching {
                val encodedGroup = encodePathSegment(ClashConfigBuilder.MAIN_GROUP)
                val body = JSONObject().put("name", nodeName).toString().toRequestBody(jsonMediaType)
                val req = Request.Builder()
                    .url("http://127.0.0.1:$currentCtrl/proxies/$encodedGroup")
                    .header("Authorization", "Bearer $sessionSecret")
                    .put(body)
                    .build()
                controllerHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("切换节点失败 (HTTP ${resp.code})")
                }
                refreshNodesFromController(currentCtrl)
                applyActiveRoute(next, runtime.mixedPort)
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    runtime = runtime.copy(errorText = err.message ?: "切换节点失败")
                }
            }
        }
    }

    fun testAllNodesLatency() {
        val ctrl = runtime.controllerPort
        val targets = runtime.nodes.filter { !it.isGroup }
        if (!runtime.running || config.mode != ProxyMode.BUILTIN_CLASH || ctrl <= 0 || targets.isEmpty() || runtime.testingLatency) {
            return
        }
        scope.launch {
            withContext(Dispatchers.Main) {
                runtime = runtime.copy(testingLatency = true, errorText = null, failureKind = null)
            }
            // 1. 优先调用 Mihomo v1.19+ 原生策略组批量测速（GET /group/自动测速/delay），
            //    完美支持 proxy-providers 节点、零路径转义风险，并同步刷新自动测速最快节点。
            val groupProbe = probeMihomoGroupDelay(ctrl, ClashConfigBuilder.AUTO_GROUP)
            val delayByName = LinkedHashMap<String, Int>()
            var sampleError: String? = null

            if (groupProbe.delays.isNotEmpty()) {
                delayByName.putAll(groupProbe.delays)
            } else {
                // 2. 组测速全超时或报错时，回退至单节点 provider healthcheck（/providers/proxies/{provider}/{node}/healthcheck）获取逐节点延迟与真实报错详情
                val gate = Semaphore(6)
                val probeTargets = if (targets.size <= 16) targets else targets.take(16)
                val results = coroutineScope {
                    probeTargets.map { node ->
                        async {
                            gate.withPermit {
                                node.name to probeMihomoNodeDelay(ctrl, node)
                            }
                        }
                    }.awaitAll().toMap()
                }
                results.forEach { (name, res) -> delayByName[name] = res.delayMs }
                if (results.values.none { it.delayMs > 0 }) {
                    sampleError = results.values.firstNotNullOfOrNull { it.errorDetail?.takeIf(String::isNotBlank) }
                        ?: groupProbe.errorDetail
                }
            }

            val autoNow = fetchGroupNow(ctrl, ClashConfigBuilder.AUTO_GROUP)
            withContext(Dispatchers.Main) {
                val updatedNodes = runtime.nodes.map { n ->
                    if (n.isGroup) n else n.copy(delayMs = delayByName[n.name]?.takeIf { it > 0 } ?: -1)
                }.sortedWith(
                    compareBy<ProxyNodeInfo> { !it.isGroup }
                        .thenBy { if (it.isGroup) 0 else if ((it.delayMs ?: -1) > 0) 1 else 2 }
                        .thenBy { if (it.isGroup) 0 else (it.delayMs ?: Int.MAX_VALUE) },
                )
                val resolvedAuto = autoNow ?: runtime.resolvedAutoNode
                val realCount = updatedNodes.count { !it.isGroup }
                runtime = runtime.copy(
                    testingLatency = false,
                    nodes = updatedNodes,
                    resolvedAutoNode = resolvedAuto,
                    statusText = buildRunningStatus(runtime.activeNode, resolvedAuto, realCount, runtime.mixedPort),
                    errorText = sampleError?.let { "全部节点测速超时：$it" },
                )
            }
        }
    }

    fun testExternalConnectivity() {
        val current = config
        if (current.mode == ProxyMode.BUILTIN_CLASH || current.mode == ProxyMode.HOSTS_DOH || runtime.testingLatency) return
        scope.launch {
            withContext(Dispatchers.Main) {
                runtime = runtime.copy(testingLatency = true, errorText = null, failureKind = null, statusText = "正在测试代理连通性…")
            }
            val proxyType = if (current.mode == ProxyMode.EXTERNAL_SOCKS) Proxy.Type.SOCKS else Proxy.Type.HTTP
            val testClient = OkHttpClient.Builder()
                .proxy(Proxy(proxyType, InetSocketAddress(current.externalHost, current.externalPort)))
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(6, TimeUnit.SECONDS)
                .callTimeout(8, TimeUnit.SECONDS)
                .build()
            val started = System.nanoTime()
            val res = runCatching {
                val req = Request.Builder().url("http://www.gstatic.com/generate_204").build()
                testClient.newCall(req).execute().use { resp ->
                    if (resp.code !in 200..399) throw IOException("代理返回 HTTP ${resp.code}")
                }
                ((System.nanoTime() - started) / 1_000_000L).toInt().coerceAtLeast(1)
            }
            withContext(Dispatchers.Main) {
                res.onSuccess { ms ->
                    runtime = runtime.copy(
                        testingLatency = false,
                        errorText = null,
                        failureKind = null,
                        statusText = "外部代理连通正常 · ${ms} ms（${current.externalHost}:${current.externalPort}）",
                    )
                }.onFailure { err ->
                    val classified = ClashConfigBuilder.classifyDownloadException(err)
                    runtime = runtime.copy(
                        testingLatency = false,
                        failureKind = classified.kind,
                        errorText = classified.formatted(),
                    )
                }
            }
        }
    }

    private suspend fun startInternal(targetConfig: ProxyConfig, forceRefreshSub: Boolean, gen: Long) {
        val previousConfig = config
        val previousRuntime = runtime
        val hadWorkingSession = previousRuntime.running
        val existingClashMixedPort = if (previousRuntime.running && previousConfig.mode == ProxyMode.BUILTIN_CLASH) {
            previousRuntime.mixedPort
        } else 0

        withContext(Dispatchers.Main) {
            runtime = runtime.copy(starting = true, errorText = null, failureKind = null, statusText = "正在准备网络加速…")
        }

        var stagingDir: File? = null
        var candidateProc: Process? = null

        try {
            when (targetConfig.mode) {
                ProxyMode.HOSTS_DOH -> {
                    val subUrl = targetConfig.hostsSubscriptionUrl.trim()
                    var remoteRaw = ""
                    var updatedHostsCfg = targetConfig
                    if (subUrl.isNotEmpty()) {
                        val cacheKey = ClashConfigBuilder.subscriptionCacheKey(subUrl)
                        val cachedFile = File(hostsDir, "remote-$cacheKey.hosts")
                        if (!forceRefreshSub && cachedFile.isFile && cachedFile.length() > 0L) {
                            remoteRaw = runCatching { cachedFile.readText(Charsets.UTF_8) }.getOrDefault("")
                        }
                        if (remoteRaw.isBlank()) {
                            withContext(Dispatchers.Main) {
                                runtime = runtime.copy(statusText = "正在拉取远端 Hosts 规则…")
                            }
                            val (downloaded, _) = fetchSubscriptionWithFallback(
                                url = subUrl,
                                clashMixedPort = existingClashMixedPort,
                                userAgents = listOf("Moying-Android/2.2", "Mozilla/5.0 (Linux; Android 14)"),
                            )
                            val parsed = HostsRuleTable.parse(downloaded)
                            if (parsed.isEmpty) {
                                throw ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "远端地址未解析到有效 Hosts 规则（需 IP 域名 格式或 GitHub520 JSON）")
                            }
                            hostsDir.mkdirs()
                            cachedFile.writeText(downloaded, Charsets.UTF_8)
                            pruneOldHostsCaches(keepFileName = cachedFile.name)
                            remoteRaw = downloaded
                            updatedHostsCfg = targetConfig.copy(hostsUpdatedAt = System.currentTimeMillis())
                        }
                    }

                    val previewCount = HostsRuleTable.parse(updatedHostsCfg.customHostsText).ruleCount +
                        HostsRuleTable.parse(remoteRaw).ruleCount
                    if (previewCount == 0 && !updatedHostsCfg.dohEnabled) {
                        throw ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "请至少开启「内置加密 DoH」或填入自定义/远端 Hosts 规则")
                    }
                    if (isStale(gen)) return

                    // 验证全部通过后再原子切换：停旧代理、激活 Hosts/DoH。
                    MoyingProxySelector.clearRoute()
                    stopCoreProcessOnly()
                    MoyingHostsDns.configure(
                        enabled = true,
                        useDoh = updatedHostsCfg.dohEnabled,
                        customHostsRaw = updatedHostsCfg.customHostsText,
                        remoteHostsRaw = remoteRaw,
                    )
                    persistConfig(updatedHostsCfg)
                    val count = MoyingHostsDns.totalRuleCount
                    val statusLabel = when {
                        count > 0 && updatedHostsCfg.dohEnabled -> "Hosts / DoH 运行中 · 已生效 $count 条规则 + 加密 DoH（零中转）"
                        count > 0 -> "自定义 Hosts 运行中 · 已生效 $count 条规则（零中转）"
                        else -> "加密 DoH 运行中 · 抗 DNS 污染（AliDNS / DNSPod，零中转）"
                    }
                    withContext(Dispatchers.Main) {
                        runtime = ProxyRuntimeState(
                            coreAvailable = locateMihomoBinary() != null,
                            running = true,
                            starting = false,
                            hostsRuleCount = count,
                            activeNode = if (count > 0) "Hosts (${count}条)" else "加密 DoH",
                            statusText = statusLabel,
                            errorText = null,
                            failureKind = null,
                        )
                    }
                    return
                }

                ProxyMode.EXTERNAL_HTTP, ProxyMode.EXTERNAL_SOCKS -> {
                    if (targetConfig.externalHost.isBlank() || targetConfig.externalPort !in 1..65535) {
                        throw ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "外部代理主机或端口无效")
                    }
                    if (isStale(gen)) return
                    MoyingHostsDns.disable()
                    stopCoreProcessOnly()
                    applyActiveRoute(targetConfig, 0)
                    persistConfig(targetConfig)
                    withContext(Dispatchers.Main) {
                        runtime = ProxyRuntimeState(
                            coreAvailable = locateMihomoBinary() != null,
                            running = true,
                            starting = false,
                            activeNode = "${targetConfig.externalHost}:${targetConfig.externalPort}",
                            statusText = "已启用 ${targetConfig.mode.label}（${targetConfig.externalHost}:${targetConfig.externalPort}）",
                            errorText = null,
                            failureKind = null,
                        )
                    }
                    return
                }

                ProxyMode.BUILTIN_CLASH -> {
                    val binary = locateMihomoBinary()
                        ?: throw ProxyOperationException(
                            ProxyFailureKind.CORE_START_FAILED,
                            "当前设备架构不包含内置 Clash 内核（需 arm64-v8a），请改用「Hosts / DoH」或外部代理",
                        )
                    val rawInput = targetConfig.subscriptionUrl.trim()
                    if (rawInput.isEmpty()) {
                        throw ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "请先粘贴 Clash 订阅链接或节点链接")
                    }
                    val inputKind = ClashConfigBuilder.detectInputKind(rawInput)
                    if (inputKind == ClashConfigBuilder.InputKind.INVALID) {
                        throw ProxyOperationException(
                            ProxyFailureKind.FORMAT_INVALID,
                            "无法识别输入格式，请粘贴 http(s):// 订阅链接、Clash YAML（含行内/无头格式）或节点链接",
                        )
                    }

                    val cacheKey = ClashConfigBuilder.subscriptionCacheKey(rawInput)
                    val isolatedCacheDir = File(subsRootDir, cacheKey)
                    val cachedProviders = if (!forceRefreshSub && inputKind == ClashConfigBuilder.InputKind.HTTP_URL) {
                        loadCachedProviders(isolatedCacheDir)
                    } else null

                    var updatedConfig = targetConfig
                    val providerPayloads: List<Pair<String, String>>
                    if (cachedProviders != null && cachedProviders.providers.isNotEmpty()) {
                        providerPayloads = cachedProviders.providers
                        if (cachedProviders.trafficSummary.isNotBlank()) {
                            updatedConfig = targetConfig.copy(
                                trafficSummary = cachedProviders.trafficSummary,
                                lastUpdatedAt = cachedProviders.updatedAt,
                            )
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            runtime = runtime.copy(
                                statusText = if (inputKind == ClashConfigBuilder.InputKind.HTTP_URL) "正在拉取并校验订阅节点…" else "正在解析节点配置…",
                            )
                        }
                        val resolved = resolveAllProviders(rawInput, inputKind, existingClashMixedPort)
                        providerPayloads = resolved.providers
                        updatedConfig = targetConfig.copy(
                            lastUpdatedAt = System.currentTimeMillis(),
                            trafficSummary = resolved.trafficSummary.ifBlank {
                                if (previousConfig.subscriptionUrl == targetConfig.subscriptionUrl) previousConfig.trafficSummary else ""
                            },
                        )
                    }

                    if (isStale(gen)) return

                    // 1. 写入独立临时 staging 目录，绝不覆盖当前正在运行的旧配置！
                    workDir.mkdirs()
                    val stage = File(workDir, "staging-${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
                    stagingDir = stage
                    val providerFileNames = ArrayList<String>(providerPayloads.size)
                    providerPayloads.forEach { (fileName, content) ->
                        File(stage, fileName).writeText(content, Charsets.UTF_8)
                        providerFileNames += fileName
                    }

                    val newMixedPort = pickFreeLocalPort(exclude = existingClashMixedPort)
                    val newControllerPort = pickFreeLocalPort(exclude = newMixedPort)
                    val newSecret = UUID.randomUUID().toString().replace("-", "").take(20)
                    val stageConfigFile = File(stage, "config.yaml")
                    stageConfigFile.writeText(
                        ClashConfigBuilder.buildRuntimeConfigYaml(
                            mixedPort = newMixedPort,
                            controllerPort = newControllerPort,
                            secret = newSecret,
                            providerFileNames = providerFileNames,
                        ),
                        Charsets.UTF_8,
                    )

                    withContext(Dispatchers.Main) {
                        runtime = runtime.copy(statusText = "正在启动墨映轻量内核并校验节点…")
                    }

                    // 2. 启动全新候选进程并捕获其独立日志（旧进程此刻仍保持正常服务！）
                    val candidateLogs = ArrayDeque<String>()
                    val procBuilder = ProcessBuilder(binary.absolutePath, "-d", stage.absolutePath, "-f", stageConfigFile.absolutePath)
                        .directory(stage)
                        .redirectErrorStream(true)
                    resolveAndroidCaCertDir().takeIf { it.isNotEmpty() }?.let { certDir ->
                        // Android 14+ 将系统根证书迁移到 APEX Conscrypt，显式注入 SSL_CERT_DIR 避免 Go TLS 校验报错。
                        procBuilder.environment()["SSL_CERT_DIR"] = certDir
                    }
                    val proc = procBuilder.start()
                    candidateProc = proc
                    spawnLogDrainer(proc, candidateLogs)

                    // 控制接口先于混合端口和节点列表就绪，三者都可用后再交接路由。
                    var versionVerified = false
                    var listenerReady = false
                    var nodes = emptyList<ProxyNodeInfo>()
                    for (attempt in 0 until 55) {
                        currentCoroutineContext().ensureActive()
                        if (!proc.isAlive) break
                        if (!versionVerified) {
                            val version = readControllerInfo(newControllerPort, newSecret, "version")?.optString("version")
                            if (version != null && version != MIHOMO_BUNDLED_VERSION) {
                                throw ProxyOperationException(
                                    ProxyFailureKind.CORE_START_FAILED,
                                    "内核版本与安装包不符，请重新安装墨映",
                                )
                            }
                            versionVerified = version != null
                        }
                        if (versionVerified && !listenerReady) {
                            val info = readControllerInfo(newControllerPort, newSecret, "configs")
                            listenerReady = info != null && info.optInt("mixed-port") == newMixedPort &&
                                info.optString("bind-address") == "127.0.0.1" && !info.optBoolean("allow-lan", true)
                        }
                        if (listenerReady) {
                            nodes = readNodesFromController(newControllerPort, newSecret)
                            if (nodes.any { !it.isGroup }) break
                        }
                        delay(120L)
                    }
                    if (!versionVerified || !proc.isAlive) {
                        val tail = synchronized(candidateLogs) { candidateLogs.takeLast(3).joinToString(" | ") }
                        throw ProxyOperationException(
                            ProxyFailureKind.CORE_START_FAILED,
                            "Mihomo 内核未能就绪${if (tail.isNotBlank()) "：$tail" else "，请检查订阅格式或节点配置"}",
                        )
                    }

                    if (!listenerReady || !canConnectToLocalPort(newMixedPort)) {
                        throw ProxyOperationException(
                            ProxyFailureKind.CORE_START_FAILED,
                            "FlClash 未能开启本机代理端口，请重试",
                        )
                    }
                    val realNodes = nodes.filter { !it.isGroup }
                    if (realNodes.isEmpty()) {
                        throw ProxyOperationException(
                            ProxyFailureKind.CORE_START_FAILED,
                            "没有可用节点。请检查订阅格式，若仅含组网或指定 gVisor 的节点，请改用外部代理。",
                        )
                    }

                    if (isStale(gen)) {
                        killProcessQuietly(proc)
                        return
                    }

                    // 3. 新订阅与新内核已 100% 校验通过！现在持久化独立缓存并原子切换路由！
                    saveCachedProviders(isolatedCacheDir, providerPayloads, updatedConfig.trafficSummary, updatedConfig.lastUpdatedAt)
                    pruneOldSubCaches(keepKey = cacheKey)

                    val preferred = updatedConfig.selectedNode
                    val targetNode = if (nodes.any { it.name == preferred }) preferred else ClashConfigBuilder.AUTO_GROUP
                    if (targetNode != ClashConfigBuilder.AUTO_GROUP) {
                        runCatching {
                            val encodedGroup = encodePathSegment(ClashConfigBuilder.MAIN_GROUP)
                            val req = Request.Builder()
                                .url("http://127.0.0.1:$newControllerPort/proxies/$encodedGroup")
                                .header("Authorization", "Bearer $newSecret")
                                .put(JSONObject().put("name", targetNode).toString().toRequestBody(jsonMediaType))
                                .build()
                            controllerHttp.newCall(req).execute().close()
                        }
                    }
                    val autoNow = fetchGroupNow(newControllerPort, ClashConfigBuilder.AUTO_GROUP, newSecret).orEmpty()

                    // 先切换全局路由到新端口，再平滑停止旧内核，实现零断流热替换！
                    MoyingHostsDns.disable()
                    val oldProc = synchronized(processLock) {
                        val prev = coreProcess
                        coreProcess = proc
                        sessionSecret = newSecret
                        lastLogs = candidateLogs
                        prev
                    }
                    candidateProc = null
                    stagingDir = null // 已正式运行中，切勿在 finally 删除其工作目录
                    applyActiveRoute(updatedConfig, newMixedPort)
                    persistConfig(updatedConfig.copy(selectedNode = targetNode))
                    if (oldProc != null && oldProc !== proc) {
                        killProcessQuietly(oldProc)
                    }
                    cleanupInactiveStagingDirs(keepDir = stage)
                    spawnExitWatchdog(proc)

                    withContext(Dispatchers.Main) {
                        runtime = ProxyRuntimeState(
                            coreAvailable = true,
                            running = true,
                            starting = false,
                            mixedPort = newMixedPort,
                            controllerPort = newControllerPort,
                            activeNode = targetNode,
                            resolvedAutoNode = autoNow,
                            nodes = nodes,
                            statusText = buildRunningStatus(targetNode, autoNow, realNodes.size, newMixedPort),
                            errorText = null,
                            failureKind = null,
                        )
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            candidateProc?.let(::killProcessQuietly)
            stagingDir?.let { runCatching { it.deleteRecursively() } }
            throw cancelled
        } catch (err: Exception) {
            candidateProc?.let(::killProcessQuietly)
            stagingDir?.let { runCatching { it.deleteRecursively() } }
            val classified = ClashConfigBuilder.classifyDownloadException(err)

            if (hadWorkingSession) {
                // 失败自动回退：保留原先正常运行的加速连接，不中断观影！
                withContext(Dispatchers.Main) {
                    runtime = previousRuntime.copy(
                        starting = false,
                        failureKind = classified.kind,
                        errorText = classified.formatted(rolledBack = true),
                    )
                }
            } else {
                MoyingHostsDns.disable()
                MoyingProxySelector.clearRoute()
                val disabled = previousConfig.copy(
                    enabled = false,
                    mode = targetConfig.mode,
                    subscriptionUrl = targetConfig.subscriptionUrl,
                    customHostsText = targetConfig.customHostsText,
                    hostsSubscriptionUrl = targetConfig.hostsSubscriptionUrl,
                    dohEnabled = targetConfig.dohEnabled,
                    externalHost = targetConfig.externalHost,
                    externalPort = targetConfig.externalPort,
                )
                persistConfig(disabled)
                withContext(Dispatchers.Main) {
                    runtime = runtime.copy(
                        running = false,
                        starting = false,
                        mixedPort = 0,
                        controllerPort = 0,
                        statusText = "未开启",
                        failureKind = classified.kind,
                        errorText = classified.formatted(rolledBack = false),
                    )
                }
            }
        }
    }

    private suspend fun stopInternal(status: String) {
        MoyingHostsDns.disable()
        MoyingProxySelector.clearRoute()
        stopCoreProcessOnly()
        cleanupInactiveStagingDirs(keepDir = null)
        withContext(Dispatchers.Main) {
            runtime = runtime.copy(
                running = false,
                starting = false,
                mixedPort = 0,
                controllerPort = 0,
                activeNode = "",
                resolvedAutoNode = "",
                testingLatency = false,
                statusText = status,
                errorText = null,
                failureKind = null,
            )
        }
    }

    private fun stopCoreProcessOnly() {
        val old = synchronized(processLock) {
            val p = coreProcess
            coreProcess = null
            p
        } ?: return
        killProcessQuietly(old)
    }

    private fun killProcessQuietly(proc: Process) {
        runCatching {
            proc.destroy()
            if (!proc.waitFor(400L, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly()
            }
        }
    }

    private fun spawnLogDrainer(proc: Process, logBuffer: ArrayDeque<String>) {
        Thread({
            runCatching {
                BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        val trimmed = line.trim()
                        if (trimmed.isNotEmpty()) {
                            synchronized(logBuffer) {
                                if (logBuffer.size >= 24) logBuffer.removeFirst()
                                logBuffer.addLast(trimmed)
                            }
                        }
                    }
                }
            }
        }, "Moying-Mihomo-Log").apply { isDaemon = true }.start()
    }

    private fun spawnExitWatchdog(proc: Process) {
        Thread({
            val code = runCatching { proc.waitFor() }.getOrDefault(-1)
            val wasActive = synchronized(processLock) {
                if (coreProcess === proc) {
                    coreProcess = null
                    true
                } else false
            }
            if (wasActive) {
                MoyingProxySelector.clearRoute()
                scope.launch(Dispatchers.Main) {
                    runtime = runtime.copy(
                        running = false,
                        starting = false,
                        mixedPort = 0,
                        controllerPort = 0,
                        statusText = "内核已停止（退出码 $code），已自动回退直连",
                    )
                }
            }
        }, "Moying-Mihomo-Watchdog").apply { isDaemon = true }.start()
    }

    // --- 独立订阅缓存读写 ---

    private data class ResolvedProviders(
        val providers: List<Pair<String, String>>,
        val trafficSummary: String,
        val updatedAt: Long = 0L,
    )

    private fun loadCachedProviders(dir: File): ResolvedProviders? {
        val metaFile = File(dir, "meta.json")
        if (!metaFile.isFile) return null
        return runCatching {
            val meta = JSONObject(metaFile.readText(Charsets.UTF_8))
            val files = meta.optJSONArray("files") ?: return null
            val list = ArrayList<Pair<String, String>>(files.length())
            for (i in 0 until files.length()) {
                val name = files.optString(i).trim()
                val f = File(dir, name)
                if (name.isEmpty() || !f.isFile || f.length() < 8L) return null
                list += name to f.readText(Charsets.UTF_8)
            }
            if (list.isEmpty()) null else ResolvedProviders(
                providers = list,
                trafficSummary = meta.optString("traffic").orEmpty(),
                updatedAt = meta.optLong("updatedAt", 0L),
            )
        }.getOrNull()
    }

    private fun saveCachedProviders(
        dir: File,
        providers: List<Pair<String, String>>,
        trafficSummary: String,
        updatedAt: Long,
    ) {
        val tmpDir = File(dir.parentFile ?: subsRootDir, "${dir.name}.tmp-${UUID.randomUUID().toString().take(6)}")
        runCatching {
            tmpDir.mkdirs()
            val arr = JSONArray()
            providers.forEach { (name, content) ->
                File(tmpDir, name).writeText(content, Charsets.UTF_8)
                arr.put(name)
            }
            val meta = JSONObject()
                .put("files", arr)
                .put("traffic", trafficSummary)
                .put("updatedAt", updatedAt)
            File(tmpDir, "meta.json").writeText(meta.toString(), Charsets.UTF_8)
            if (dir.exists()) dir.deleteRecursively()
            if (!tmpDir.renameTo(dir)) {
                dir.mkdirs()
                tmpDir.listFiles()?.forEach { it.copyTo(File(dir, it.name), overwrite = true) }
                tmpDir.deleteRecursively()
            }
        }.onFailure {
            runCatching { tmpDir.deleteRecursively() }
        }
    }

    private fun pruneOldSubCaches(keepKey: String) {
        runCatching {
            val dirs = subsRootDir.listFiles()?.filter { it.isDirectory && !it.name.contains(".tmp-") } ?: return
            if (dirs.size <= 8) return
            dirs.filter { it.name != keepKey }
                .sortedBy { it.lastModified() }
                .take(dirs.size - 8)
                .forEach { it.deleteRecursively() }
        }
    }

    private fun pruneOldHostsCaches(keepFileName: String) {
        runCatching {
            val files = hostsDir.listFiles()?.filter { it.isFile && it.name.startsWith("remote-") } ?: return
            if (files.size <= 6) return
            files.filter { it.name != keepFileName }
                .sortedBy { it.lastModified() }
                .take(files.size - 6)
                .forEach { it.delete() }
        }
    }

    private fun cleanupInactiveStagingDirs(keepDir: File?) {
        runCatching {
            workDir.listFiles()?.forEach { f ->
                if (f.isDirectory && f.name.startsWith("staging-") && f.canonicalPath != keepDir?.canonicalPath) {
                    f.deleteRecursively()
                }
            }
        }
    }

    // --- 多提供器解析 + 分级容错下载 ---

    private suspend fun resolveAllProviders(
        rawInput: String,
        kind: ClashConfigBuilder.InputKind,
        existingClashMixedPort: Int,
    ): ResolvedProviders {
        val (primaryBody, primaryTraffic) = if (kind == ClashConfigBuilder.InputKind.HTTP_URL) {
            fetchSubscriptionWithFallback(
                url = rawInput,
                clashMixedPort = existingClashMixedPort,
                userAgents = SubscriptionUserAgents,
            )
        } else {
            rawInput to ""
        }

        val effectiveBody = ClashConfigBuilder.unwrapBase64YamlIfNeeded(primaryBody)
        val providers = ArrayList<Pair<String, String>>()
        val remoteUrls = ClashConfigBuilder.extractRemoteProviderUrls(effectiveBody)
        var trafficInfo = primaryTraffic

        // 1. 若主正文含顶层内联 proxies（即使同时还有 proxy-providers），先保留内联节点！
        if (remoteUrls.isEmpty() || ClashConfigBuilder.hasTopLevelInlineProxies(effectiveBody)) {
            val normalizedPrimary = ClashConfigBuilder.normalizeProviderPayload(effectiveBody)
            providers += "provider_${providers.size}.yaml" to normalizedPrimary
        }

        // 2. 并发拉取所有远程 proxy-providers（支持多提供器，单个失败不影响其余成功加载）
        if (remoteUrls.isNotEmpty()) {
            val gate = Semaphore(4)
            val fetched = coroutineScope {
                remoteUrls.map { providerUrl ->
                    async {
                        gate.withPermit {
                            runCatching {
                                val (pBody, pInfo) = fetchSubscriptionWithFallback(
                                    url = providerUrl,
                                    clashMixedPort = existingClashMixedPort,
                                    userAgents = SubscriptionUserAgents,
                                )
                                ClashConfigBuilder.normalizeProviderPayload(pBody) to pInfo
                            }
                        }
                    }
                }.awaitAll()
            }
            var firstErr: Throwable? = null
            for (res in fetched) {
                res.onSuccess { (normalized, pInfo) ->
                    providers += "provider_${providers.size}.yaml" to normalized
                    if (trafficInfo.isBlank() && pInfo.isNotBlank()) trafficInfo = pInfo
                }.onFailure { err ->
                    if (firstErr == null) firstErr = err
                }
            }
            if (providers.isEmpty()) {
                throw firstErr?.let(ClashConfigBuilder::classifyDownloadException)
                    ?: ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "所有远程节点提供器均加载失败")
            }
        }

        if (providers.isEmpty()) {
            throw ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "未在订阅中解析出有效节点提供器")
        }
        return ResolvedProviders(providers, trafficInfo)
    }

    /**
     * 分级容错下载：
     * 1. 直连 + 抗污染 DoH（IPv4 优先），依次尝试多款主流客户端 UA；
     * 2. 若直连超时/被阻断，自动依次回退：当前运行中的内置 Clash 节点 → 系统 Wi-Fi/环境代理；
     * 3. 识别 HTTP 401/403/404/410 与过期响应头，抛出带明确分类的 ProxyOperationException。
     */
    private fun fetchSubscriptionWithFallback(
        url: String,
        clashMixedPort: Int,
        userAgents: List<String>,
    ): Pair<String, String> {
        val clients = buildList<Pair<String, OkHttpClient>> {
            add("direct-doh" to subscriptionDirectHttp)
            if (clashMixedPort > 0) {
                add(
                    "running-clash" to OkHttpClient.Builder()
                        .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", clashMixedPort)))
                        .connectTimeout(10, TimeUnit.SECONDS)
                        .readTimeout(14, TimeUnit.SECONDS)
                        .callTimeout(20, TimeUnit.SECONDS)
                        .followRedirects(true)
                        .build(),
                )
            }
            MoyingProxySelector.systemFallbackSelector()?.let { sysSelector ->
                val hasSysProxy = runCatching {
                    sysSelector.select(URI(url)).any { it != Proxy.NO_PROXY }
                }.getOrDefault(false)
                if (hasSysProxy) {
                    add(
                        "system-proxy" to OkHttpClient.Builder()
                            .proxySelector(sysSelector)
                            .connectTimeout(10, TimeUnit.SECONDS)
                            .readTimeout(14, TimeUnit.SECONDS)
                            .callTimeout(20, TimeUnit.SECONDS)
                            .followRedirects(true)
                            .build(),
                    )
                }
            }
        }

        var lastError: Throwable? = null
        for ((routeIndex, pair) in clients.withIndex()) {
            val client = pair.second
            val uasForRoute = if (routeIndex == 0) userAgents else listOf(userAgents.first())
            for (ua in uasForRoute) {
                try {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", ua)
                        .header("Accept", "*/*")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val code = resp.code
                        if (code == 401 || code == 404 || code == 410) {
                            throw ProxyOperationException(
                                ProxyFailureKind.SUBSCRIPTION_EXPIRED,
                                "订阅链接已失效或令牌过期（HTTP $code），请前往服务商重新获取",
                            )
                        }
                        if (code == 403 || code == 406) {
                            lastError = ProxyOperationException(
                                ProxyFailureKind.SUBSCRIPTION_EXPIRED,
                                "订阅接口拒绝访问（HTTP $code），可能已过期或限制客户端标识",
                            )
                            // 继续尝试下一个 UA
                            return@use
                        }
                        if (!resp.isSuccessful) {
                            lastError = IOException("下载订阅失败（HTTP $code）")
                            return@use
                        }
                        val text = resp.body?.string().orEmpty()
                        val rawUserInfo = resp.header("Subscription-Userinfo")
                        val userInfo = ClashConfigBuilder.formatSubscriptionUserInfo(rawUserInfo)
                        if (text.isBlank()) {
                            if (ClashConfigBuilder.isSubscriptionHeaderExpired(rawUserInfo)) {
                                throw ProxyOperationException(ProxyFailureKind.SUBSCRIPTION_EXPIRED, "订阅已到期或流量已用尽，服务器返回空节点")
                            }
                            lastError = ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "订阅服务器返回空白内容")
                            return@use
                        }
                        // 若返回 HTML 且仍有备用 UA（例如机场按 UA 返回网页/YAML），继续试下一个 UA
                        val lowerHead = text.trimStart('\uFEFF').trim().take(256).lowercase(Locale.ROOT)
                        if ((lowerHead.startsWith("<!doctype html") || lowerHead.startsWith("<html")) && ua != uasForRoute.last()) {
                            lastError = ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "订阅链接返回了网页而非配置")
                            return@use
                        }
                        return text to userInfo
                    }
                } catch (op: ProxyOperationException) {
                    if (op.kind == ProxyFailureKind.SUBSCRIPTION_EXPIRED) throw op
                    lastError = op
                } catch (err: Exception) {
                    lastError = err
                    // 网络级建连/超时错误直接切下一条路由（不再用同一条不通的直连路线重复等 3 次 UA）
                    break
                }
            }
        }
        throw lastError?.let(ClashConfigBuilder::classifyDownloadException)
            ?: ProxyOperationException(ProxyFailureKind.NETWORK_CONNECT, "无法下载订阅链接")
    }

    // UDP 端口绑定失败时，内核可能仍在 /configs 中报告已关闭的 TCP 监听器。
    private fun canConnectToLocalPort(port: Int): Boolean = try {
        Socket(Proxy.NO_PROXY).use { it.connect(InetSocketAddress("127.0.0.1", port), 500) }
        true
    } catch (_: IOException) {
        false
    }

    private fun readControllerInfo(controllerPort: Int, secret: String, endpoint: String): JSONObject? = runCatching {
        val req = Request.Builder()
            .url("http://127.0.0.1:$controllerPort/$endpoint")
            .header("Authorization", "Bearer $secret")
            .build()
        controllerHttp.newCall(req).execute().use { response ->
            if (!response.isSuccessful) return@use null
            JSONObject(response.body?.string().orEmpty())
        }
    }.getOrNull()

    private data class ProviderNodeMeta(
        val providerName: String,
        val type: String,
        val delayMs: Int?,
    )

    private fun readProviderNodesMeta(controllerPort: Int, secret: String): Map<String, ProviderNodeMeta> = runCatching {
        val req = Request.Builder()
            .url("http://127.0.0.1:$controllerPort/providers/proxies")
            .header("Authorization", "Bearer $secret")
            .build()
        val body = controllerHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching emptyMap()
            resp.body?.string().orEmpty()
        }
        val providersObj = JSONObject(body).optJSONObject("providers") ?: return@runCatching emptyMap()
        val result = LinkedHashMap<String, ProviderNodeMeta>()
        val providerNames = providersObj.keys()
        while (providerNames.hasNext()) {
            val providerName = providerNames.next()
            val providerObj = providersObj.optJSONObject(providerName) ?: continue
            val proxiesArr = providerObj.optJSONArray("proxies") ?: continue
            for (i in 0 until proxiesArr.length()) {
                val item = proxiesArr.optJSONObject(i) ?: continue
                val nodeName = item.optString("name").trim()
                if (nodeName.isEmpty()) continue
                val type = item.optString("type").trim()
                val history = item.optJSONArray("history")
                val lastDelay = if (history != null && history.length() > 0) {
                    history.optJSONObject(history.length() - 1)?.optInt("delay", 0)?.takeIf { it > 0 }
                } else null
                result.putIfAbsent(nodeName, ProviderNodeMeta(providerName = providerName, type = type, delayMs = lastDelay))
            }
        }
        result
    }.getOrDefault(emptyMap())

    private fun readNodesFromController(controllerPort: Int, secret: String): List<ProxyNodeInfo> {
        val req = Request.Builder()
            .url("http://127.0.0.1:$controllerPort/proxies")
            .header("Authorization", "Bearer $secret")
            .build()
        val body = controllerHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("读取节点列表失败 (HTTP ${resp.code})")
            resp.body?.string().orEmpty()
        }
        val proxiesObj = JSONObject(body).optJSONObject("proxies") ?: return emptyList()
        val mainGroup = proxiesObj.optJSONObject(ClashConfigBuilder.MAIN_GROUP) ?: return emptyList()
        val all = mainGroup.optJSONArray("all") ?: return emptyList()
        // Mihomo v1.19.29+ 不再把 proxy-providers 节点合入顶层 /proxies，需补充读取 /providers/proxies 获取协议类型与归属提供器
        val providerMeta = readProviderNodesMeta(controllerPort, secret)
        val out = ArrayList<ProxyNodeInfo>(all.length())
        for (i in 0 until all.length()) {
            val name = all.optString(i).trim()
            if (name.isEmpty()) continue
            val detail = proxiesObj.optJSONObject(name)
            val meta = providerMeta[name]
            val type = detail?.optString("type").orEmpty().ifBlank { meta?.type.orEmpty() }
            val isGroup = name == ClashConfigBuilder.AUTO_GROUP || name == ClashConfigBuilder.FALLBACK_GROUP ||
                type.equals("URLTest", true) || type.equals("Fallback", true) || type.equals("Selector", true)
            val history = detail?.optJSONArray("history")
            val lastDelay = if (history != null && history.length() > 0) {
                history.optJSONObject(history.length() - 1)?.optInt("delay", 0)?.takeIf { it > 0 }
            } else meta?.delayMs
            out += ProxyNodeInfo(
                name = name,
                type = type,
                delayMs = lastDelay,
                isGroup = isGroup,
                providerName = if (isGroup) "" else meta?.providerName.orEmpty(),
            )
        }
        return out
    }

    private fun fetchGroupNow(
        controllerPort: Int,
        groupName: String,
        secret: String = sessionSecret,
    ): String? = runCatching {
        val encoded = encodePathSegment(groupName)
        val req = Request.Builder()
            .url("http://127.0.0.1:$controllerPort/proxies/$encoded")
            .header("Authorization", "Bearer $secret")
            .build()
        controllerHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            JSONObject(resp.body?.string().orEmpty()).optString("now").trim().takeIf { it.isNotEmpty() }
        }
    }.getOrNull()

    private data class NodeDelayResult(val delayMs: Int, val errorDetail: String? = null)
    private data class GroupDelayResult(val delays: Map<String, Int>, val errorDetail: String? = null)

    private fun resolveAndroidCaCertDir(): String = listOf(
        "/apex/com.android.conscrypt/cacerts",
        "/system/etc/security/cacerts",
    ).filter { path ->
        val dir = File(path)
        dir.isDirectory && (dir.list()?.isNotEmpty() == true)
    }.joinToString(File.pathSeparator)

    private fun probeMihomoGroupDelay(controllerPort: Int, groupName: String): GroupDelayResult = runCatching {
        val url = ClashConfigBuilder.buildGroupDelayUrl(controllerPort, groupName)
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $sessionSecret")
            .build()
        controllerHttp.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val detail = runCatching { JSONObject(body).optString("message").trim() }.getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?: "HTTP ${resp.code}"
                return@runCatching GroupDelayResult(emptyMap(), detail.take(120))
            }
            val obj = JSONObject(body)
            val delays = LinkedHashMap<String, Int>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val ms = obj.optInt(k, -1)
                if (ms > 0) delays[k] = ms
            }
            GroupDelayResult(delays, if (delays.isEmpty()) "测速无可用节点" else null)
        }
    }.getOrElse { err ->
        GroupDelayResult(emptyMap(), (err.message ?: "组测速请求异常").take(120))
    }

    private fun executeSingleDelayRequest(url: String): Pair<Int, NodeDelayResult> {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $sessionSecret")
            .build()
        return controllerHttp.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val detail = runCatching { JSONObject(body).optString("message").trim() }.getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?: "HTTP ${resp.code}"
                resp.code to NodeDelayResult(-1, detail.take(120))
            } else {
                val ms = JSONObject(body).optInt("delay", -1)
                resp.code to NodeDelayResult(ms, if (ms > 0) null else "测速无响应")
            }
        }
    }

    private fun probeMihomoNodeDelay(controllerPort: Int, node: ProxyNodeInfo): NodeDelayResult = runCatching {
        val primaryUrl = ClashConfigBuilder.buildNodeDelayProbeUrl(controllerPort, node)
        val (code, res) = executeSingleDelayRequest(primaryUrl)
        if (code != 404) return@runCatching res
        // 兼容回退：若主接口返回 404，按归属情况切换到另一路由再试一次
        val fallbackNode = if (node.providerName.isNotBlank()) node.copy(providerName = "") else node.copy(providerName = "sub_0")
        val fallbackUrl = ClashConfigBuilder.buildNodeDelayProbeUrl(controllerPort, fallbackNode)
        executeSingleDelayRequest(fallbackUrl).second
    }.getOrElse { err ->
        NodeDelayResult(-1, (err.message ?: "测速请求异常").take(120))
    }

    private suspend fun refreshNodesFromController(controllerPort: Int) {
        val nodes = runCatching { readNodesFromController(controllerPort, sessionSecret) }.getOrNull() ?: return
        val active = fetchGroupNow(controllerPort, ClashConfigBuilder.MAIN_GROUP).orEmpty()
        val autoNow = fetchGroupNow(controllerPort, ClashConfigBuilder.AUTO_GROUP).orEmpty()
        val realCount = nodes.count { !it.isGroup }
        withContext(Dispatchers.Main) {
            runtime = runtime.copy(
                activeNode = active.ifBlank { config.selectedNode },
                resolvedAutoNode = autoNow,
                nodes = nodes,
                statusText = buildRunningStatus(active.ifBlank { config.selectedNode }, autoNow, realCount, runtime.mixedPort),
                errorText = null,
                failureKind = null,
            )
        }
    }

    private fun applyActiveRoute(cfg: ProxyConfig, mixedPort: Int) {
        val proxy = when (cfg.mode) {
            ProxyMode.HOSTS_DOH -> Proxy.NO_PROXY
            ProxyMode.BUILTIN_CLASH -> if (mixedPort > 0) Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", mixedPort)) else Proxy.NO_PROXY
            ProxyMode.EXTERNAL_HTTP -> Proxy(Proxy.Type.HTTP, InetSocketAddress(cfg.externalHost, cfg.externalPort))
            ProxyMode.EXTERNAL_SOCKS -> Proxy(Proxy.Type.SOCKS, InetSocketAddress(cfg.externalHost, cfg.externalPort))
        }
        MoyingProxySelector.updateRoute(proxy, cfg.scope)
    }

    private fun buildRunningStatus(activeNode: String, autoNow: String, realNodeCount: Int, mixedPort: Int): String {
        val nodeDesc = if (activeNode == ClashConfigBuilder.AUTO_GROUP && autoNow.isNotBlank()) {
            "$activeNode（当前：$autoNow）"
        } else {
            activeNode.ifBlank { ClashConfigBuilder.AUTO_GROUP }
        }
        return "加速运行中 · $nodeDesc · 共 $realNodeCount 个节点（127.0.0.1:$mixedPort）"
    }

    private fun pickFreeLocalPort(exclude: Int = -1): Int {
        repeat(6) {
            val port = ServerSocket(0).use { it.localPort }
            if (port != exclude && port > 1024) return port
        }
        return ServerSocket(0).use { it.localPort }
    }

    private fun persistConfig(next: ProxyConfig) {
        config = next
        ProxyPreferences.write(appContext, next)
    }

    fun badgeLabel(): String = when {
        runtime.starting -> "启动中…"
        runtime.running -> when (config.mode) {
            ProxyMode.HOSTS_DOH -> if (runtime.hostsRuleCount > 0) "已开启 · Hosts (${runtime.hostsRuleCount}条)" else "已开启 · 加密 DoH"
            ProxyMode.BUILTIN_CLASH -> {
                val show = if (runtime.activeNode == ClashConfigBuilder.AUTO_GROUP && runtime.resolvedAutoNode.isNotBlank()) {
                    runtime.resolvedAutoNode
                } else {
                    runtime.activeNode.ifBlank { "内置 Clash" }
                }
                "已开启 · $show"
            }
            ProxyMode.EXTERNAL_HTTP -> "已开启 · HTTP"
            ProxyMode.EXTERNAL_SOCKS -> "已开启 · SOCKS5"
        }
        else -> "未开启"
    }

    companion object {
        private val SubscriptionUserAgents = listOf(
            "clash-verge/v2.2.0",
            // 保留订阅服务识别的上游版本格式，定制标识只用于本机校验。
            "ClashMeta/${MIHOMO_BUNDLED_VERSION.removePrefix("Moying-")}",
            "v2rayN/6.60",
        )
        @Volatile private var instance: ProxyAcceleratorManager? = null

        fun get(context: Context): ProxyAcceleratorManager = instance ?: synchronized(this) {
            instance ?: ProxyAcceleratorManager(context.applicationContext).also { instance = it }
        }
    }
}
