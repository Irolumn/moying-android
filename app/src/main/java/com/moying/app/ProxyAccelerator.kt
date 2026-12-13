package com.moying.app

import android.content.Context
import android.util.Base64
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

internal const val PROXY_PREFS_STORE = "moying-proxy"
internal const val MIHOMO_BUNDLED_VERSION = "v1.19.35"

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
 * 纯 Kotlin Clash / Mihomo 配置与订阅规范化工具（100% JVM 可单测）：
 * - 支持 Clash YAML 订阅、Base64 机场订阅、单条/多条节点 URI（vmess/vless/trojan/ss/ssr/hy2/tuic/wireguard）及带远程 proxy-providers 的配置；
 * - 生成零 GeoIP / Country.mmdb 依赖的自包含本地运行配置，确保离线/弱网下 150ms 内秒启。
 */
internal object ClashConfigBuilder {
    const val MAIN_GROUP = "墨映加速"
    const val AUTO_GROUP = "自动测速"
    const val FALLBACK_GROUP = "故障转移"

    private val NodeSchemePrefixes = listOf(
        "vmess://", "vless://", "trojan://", "ss://", "ssr://",
        "hysteria://", "hysteria2://", "hy2://", "tuic://", "wireguard://", "wg://", "anytls://", "snell://",
    )
    private val ProxiesKeyRegex = Regex("""(?m)^\s*proxies\s*:""")
    private val ProxyProvidersRegex = Regex("""(?m)^\s*proxy-providers\s*:""")
    private val ProviderUrlRegex = Regex("""(?m)^\s*url\s*:\s*['"]?(https?://[^'"\s]+)['"]?""")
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

    fun detectInputKind(raw: String): InputKind {
        val text = raw.trim().trimStart('\uFEFF')
        if (text.isEmpty()) return InputKind.INVALID
        val firstLine = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (!text.contains('\n') && (firstLine.startsWith("http://", true) || firstLine.startsWith("https://", true))) {
            return InputKind.HTTP_URL
        }
        if (ProxiesKeyRegex.containsMatchIn(text) || ProxyProvidersRegex.containsMatchIn(text)) {
            return InputKind.RAW_YAML
        }
        if (NodeSchemePrefixes.any { firstLine.startsWith(it, ignoreCase = true) }) {
            return InputKind.NODE_URIS
        }
        val compact = text.replace("\r", "").replace("\n", "").trim()
        if (compact.length >= 16 && compact.matches(Regex("""^[A-Za-z0-9+/=_-]+$"""))) {
            return InputKind.BASE64_PAYLOAD
        }
        return InputKind.INVALID
    }

    /** 若订阅 YAML 中未直接写 proxies，而是引用远程 proxy-providers，则提取首个远端节点地址。 */
    fun extractNestedProviderUrl(rawYaml: String): String? {
        if (ProxiesKeyRegex.containsMatchIn(rawYaml)) return null
        val idx = ProxyProvidersRegex.find(rawYaml)?.range?.first ?: return null
        val tail = rawYaml.substring(idx)
        return ProviderUrlRegex.find(tail)?.groupValues?.get(1)?.trim()
    }

    /** 校验并规范化即将写入 sub.yaml 的订阅正文；拒绝 HTML 报错页，自动对明文节点 URI 做 Base64 封装供 Mihomo 订阅容器解析。 */
    fun normalizeProviderPayload(raw: String, base64Encoder: (ByteArray) -> String = { bytes ->
        java.util.Base64.getEncoder().encodeToString(bytes)
    }): String {
        val cleaned = raw.trimStart('\uFEFF').replace("\r\n", "\n").trim()
        if (cleaned.isEmpty()) throw IllegalArgumentException("订阅内容为空")
        val lowerHead = cleaned.take(256).lowercase(Locale.ROOT)
        if (lowerHead.startsWith("<!doctype html") || lowerHead.startsWith("<html") || lowerHead.contains("<head>")) {
            throw IllegalArgumentException("订阅链接返回了网页而非代理配置，请检查订阅地址是否有效或已过期")
        }
        if (ProxiesKeyRegex.containsMatchIn(cleaned)) {
            return cleaned + "\n"
        }
        val lines = cleaned.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.any { line -> NodeSchemePrefixes.any { line.startsWith(it, ignoreCase = true) } }) {
            val uriBlock = lines.filter { line -> NodeSchemePrefixes.any { line.startsWith(it, ignoreCase = true) } }
                .joinToString("\n")
            return base64Encoder(uriBlock.toByteArray(Charsets.UTF_8)) + "\n"
        }
        val compact = cleaned.replace("\n", "").replace(" ", "")
        if (compact.length >= 16 && compact.matches(Regex("""^[A-Za-z0-9+/=_-]+$"""))) {
            return compact + "\n"
        }
        throw IllegalArgumentException("无法识别的订阅格式，请提供 Clash YAML、Base64 订阅链接或节点链接（vmess/vless/ss/trojan/hy2）")
    }

    /** 生成零 GeoIP 依赖的本地闭环 Mihomo 运行配置。 */
    fun buildRuntimeConfigYaml(
        mixedPort: Int,
        controllerPort: Int,
        secret: String,
        providerFileName: String = "sub.yaml",
    ): String = buildString {
        appendLine("mixed-port: $mixedPort")
        appendLine("allow-lan: false")
        appendLine("bind-address: 127.0.0.1")
        appendLine("mode: rule")
        appendLine("log-level: warning")
        appendLine("ipv6: false")
        appendLine("external-controller: 127.0.0.1:$controllerPort")
        appendLine("secret: \"$secret\"")
        appendLine("dns:")
        appendLine("  enable: false")
        appendLine("proxy-providers:")
        appendLine("  sub:")
        appendLine("    type: file")
        appendLine("    path: ./$providerFileName")
        appendLine("    health-check:")
        appendLine("      enable: true")
        appendLine("      interval: 300")
        appendLine("      lazy: true")
        appendLine("      url: http://www.gstatic.com/generate_204")
        appendLine("proxy-groups:")
        appendLine("  - name: \"$MAIN_GROUP\"")
        appendLine("    type: select")
        appendLine("    proxies:")
        appendLine("      - \"$AUTO_GROUP\"")
        appendLine("      - \"$FALLBACK_GROUP\"")
        appendLine("    use:")
        appendLine("      - sub")
        appendLine("  - name: \"$AUTO_GROUP\"")
        appendLine("    type: url-test")
        appendLine("    use:")
        appendLine("      - sub")
        appendLine("    url: http://www.gstatic.com/generate_204")
        appendLine("    interval: 300")
        appendLine("    tolerance: 80")
        appendLine("  - name: \"$FALLBACK_GROUP\"")
        appendLine("    type: fallback")
        appendLine("    use:")
        appendLine("      - sub")
        appendLine("    url: http://www.gstatic.com/generate_204")
        appendLine("    interval: 300")
        appendLine("rules:")
        appendLine("  - IP-CIDR,127.0.0.0/8,DIRECT,no-resolve")
        appendLine("  - IP-CIDR,10.0.0.0/8,DIRECT,no-resolve")
        appendLine("  - IP-CIDR,172.16.0.0/12,DIRECT,no-resolve")
        appendLine("  - IP-CIDR,192.168.0.0/16,DIRECT,no-resolve")
        appendLine("  - MATCH,$MAIN_GROUP")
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
 * 统一接管应用内所有 OkHttpClient、HttpURLConnection 与 Media3 DefaultHttpDataSource，
 * 支持毫秒级热开关、节点切换以及本机/局域网智能直连放行，无需任何 VPN 权限。
 */
internal object MoyingProxySelector : ProxySelector() {
    @Volatile private var activeProxy: Proxy = Proxy.NO_PROXY
    @Volatile private var activeScope: ProxyScope = ProxyScope.ALL_TRAFFIC
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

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

/**
 * 内置 Clash (MetaCubeX/mihomo) 生命周期与代理加速总控：
 * - 自动从 nativeLibraryDir 拉起 libmihomo.so 子进程并绑定随机空闲回环端口；
 * - 通过带随机 secret 的本地 REST API 管理节点列表、实时测速与秒级切点；
 * - 进程异常退出时自动清空 MoyingProxySelector，避免断网黑洞。
 */
@Stable
internal class ProxyAcceleratorManager private constructor(private val appContext: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workDir = File(appContext.filesDir, "mihomo-core")
    private val subFile = File(workDir, "sub.yaml")
    private val configFile = File(workDir, "config.yaml")
    private val hostsDir = File(appContext.filesDir, "moying-hosts")
    private val remoteHostsFile = File(hostsDir, "remote.hosts")
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val directHttp: OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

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
            scope.launch { startInternal(current, forceRefreshSub = false) }
        }
    }

    fun updateScope(newScope: ProxyScope) {
        val next = config.copy(scope = newScope)
        persistConfig(next)
        if (runtime.running) {
            applyActiveRoute(next, runtime.mixedPort)
        }
    }

    fun updateMode(newMode: ProxyMode) {
        val next = config.copy(mode = newMode)
        persistConfig(next)
        if (next.enabled) {
            scope.launch { startInternal(next, forceRefreshSub = false) }
        } else {
            runtime = runtime.copy(errorText = null, statusText = "未开启")
        }
    }

    fun setEnabled(enabled: Boolean) {
        val next = config.copy(enabled = enabled)
        persistConfig(next)
        if (enabled) {
            scope.launch { startInternal(next, forceRefreshSub = false) }
        } else {
            scope.launch { stopInternal("已关闭代理加速") }
        }
    }

    fun saveAndStartHosts(
        dohEnabled: Boolean,
        customHostsText: String,
        hostsSubscriptionUrl: String,
        forceRefreshRemote: Boolean = true,
    ) {
        val next = config.copy(
            enabled = true,
            mode = ProxyMode.HOSTS_DOH,
            dohEnabled = dohEnabled,
            customHostsText = customHostsText,
            hostsSubscriptionUrl = hostsSubscriptionUrl.trim(),
        )
        persistConfig(next)
        scope.launch { startInternal(next, forceRefreshSub = forceRefreshRemote) }
    }

    fun probeHostsDomain(rawHost: String) {
        if (runtime.probingHost) return
        scope.launch {
            withContext(Dispatchers.Main) {
                runtime = runtime.copy(probingHost = true, errorText = null)
            }
            val res = runCatching { MoyingHostsDns.probeDomain(rawHost) }
            withContext(Dispatchers.Main) {
                res.onSuccess { result ->
                    runtime = runtime.copy(probingHost = false, probeResult = result, errorText = null)
                }.onFailure { err ->
                    runtime = runtime.copy(probingHost = false, errorText = err.message ?: "域名解析测试失败")
                }
            }
        }
    }

    fun saveAndStartClash(rawInput: String, forceRefreshSub: Boolean = true) {
        val next = config.copy(
            enabled = true,
            mode = ProxyMode.BUILTIN_CLASH,
            subscriptionUrl = rawInput.trim(),
        )
        persistConfig(next)
        scope.launch { startInternal(next, forceRefreshSub = forceRefreshSub) }
    }

    fun saveAndStartExternal(mode: ProxyMode, host: String, port: Int) {
        val next = config.copy(
            enabled = true,
            mode = mode,
            externalHost = host.trim().ifBlank { "127.0.0.1" },
            externalPort = port.coerceIn(1, 65535),
        )
        persistConfig(next)
        scope.launch { startInternal(next, forceRefreshSub = false) }
    }

    private fun encodePathSegment(raw: String): String =
        URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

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
                directHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("切换节点失败 (HTTP ${resp.code})")
                }
                refreshNodesFromController(currentCtrl)
                // 切换节点后立刻清理闲置连接池，让后续分片秒切新节点。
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
                runtime = runtime.copy(testingLatency = true, errorText = null)
            }
            val gate = Semaphore(6)
            val delays = coroutineScope {
                targets.map { node ->
                    async {
                        gate.withPermit {
                            node.name to probeMihomoNodeDelay(ctrl, node.name)
                        }
                    }
                }.awaitAll().toMap()
            }
            val autoNow = fetchGroupNow(ctrl, ClashConfigBuilder.AUTO_GROUP)
            withContext(Dispatchers.Main) {
                val updatedNodes = runtime.nodes.map { n ->
                    if (n.isGroup) n else n.copy(delayMs = delays[n.name] ?: -1)
                }.sortedWith(
                    compareBy<ProxyNodeInfo> { !it.isGroup }
                        .thenBy { if (it.isGroup) 0 else if ((it.delayMs ?: -1) > 0) 1 else 2 }
                        .thenBy { if (it.isGroup) 0 else (it.delayMs ?: Int.MAX_VALUE) },
                )
                runtime = runtime.copy(
                    testingLatency = false,
                    nodes = updatedNodes,
                    resolvedAutoNode = autoNow ?: runtime.resolvedAutoNode,
                )
            }
        }
    }

    fun testExternalConnectivity() {
        val current = config
        if (current.mode == ProxyMode.BUILTIN_CLASH || runtime.testingLatency) return
        scope.launch {
            withContext(Dispatchers.Main) {
                runtime = runtime.copy(testingLatency = true, errorText = null, statusText = "正在测试代理连通性…")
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
                        statusText = "外部代理连通正常 · ${ms} ms（${current.externalHost}:${current.externalPort}）",
                    )
                }.onFailure { err ->
                    runtime = runtime.copy(
                        testingLatency = false,
                        errorText = "连通性测试失败：${err.message ?: "无法连接外部代理"}",
                    )
                }
            }
        }
    }

    private suspend fun startInternal(targetConfig: ProxyConfig, forceRefreshSub: Boolean) {
        withContext(Dispatchers.Main) {
            runtime = runtime.copy(starting = true, errorText = null, statusText = "正在启动加速内核…")
        }
        try {
            if (targetConfig.mode == ProxyMode.HOSTS_DOH) {
                stopCoreProcessOnly()
                MoyingProxySelector.clearRoute()
                var updatedHostsCfg = targetConfig
                var remoteRaw = if (remoteHostsFile.isFile) runCatching { remoteHostsFile.readText(Charsets.UTF_8) }.getOrDefault("") else ""
                val subUrl = targetConfig.hostsSubscriptionUrl.trim()
                if (subUrl.isEmpty()) {
                    remoteRaw = ""
                    runCatching { if (remoteHostsFile.isFile) remoteHostsFile.delete() }
                } else if (forceRefreshSub || remoteRaw.isBlank()) {
                    withContext(Dispatchers.Main) {
                        runtime = runtime.copy(statusText = "正在拉取远端 Hosts 规则…")
                    }
                    val req = Request.Builder()
                        .url(subUrl)
                        .header("User-Agent", "Moying-Android/2.2")
                        .build()
                    val downloaded = directHttp.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) throw IOException("下载 Hosts 订阅失败（HTTP ${resp.code}）")
                        resp.body?.string().orEmpty()
                    }
                    val parsed = HostsRuleTable.parse(downloaded)
                    if (parsed.isEmpty) throw IllegalArgumentException("远端地址未解析到有效 Hosts 规则（需 IP 域名 格式或 GitHub520 JSON）")
                    hostsDir.mkdirs()
                    remoteHostsFile.writeText(downloaded, Charsets.UTF_8)
                    remoteRaw = downloaded
                    updatedHostsCfg = targetConfig.copy(hostsUpdatedAt = System.currentTimeMillis())
                    persistConfig(updatedHostsCfg)
                }

                MoyingHostsDns.configure(
                    enabled = true,
                    useDoh = updatedHostsCfg.dohEnabled,
                    customHostsRaw = updatedHostsCfg.customHostsText,
                    remoteHostsRaw = remoteRaw,
                )
                val count = MoyingHostsDns.totalRuleCount
                if (count == 0 && !updatedHostsCfg.dohEnabled) {
                    MoyingHostsDns.disable()
                    throw IllegalArgumentException("请至少开启「内置加密 DoH」或填入自定义/远端 Hosts 规则")
                }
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
                    )
                }
                return
            }

            // 切换到代理模式时关闭本地 Hosts/DoH，交由代理节点远端解析避免双解析冲突。
            MoyingHostsDns.disable()

            if (targetConfig.mode != ProxyMode.BUILTIN_CLASH) {
                stopCoreProcessOnly()
                applyActiveRoute(targetConfig, 0)
                withContext(Dispatchers.Main) {
                    runtime = ProxyRuntimeState(
                        coreAvailable = locateMihomoBinary() != null,
                        running = true,
                        starting = false,
                        activeNode = "${targetConfig.externalHost}:${targetConfig.externalPort}",
                        statusText = "已启用 ${targetConfig.mode.label}（${targetConfig.externalHost}:${targetConfig.externalPort}）",
                    )
                }
                return
            }

            val binary = locateMihomoBinary()
                ?: throw IOException("当前设备架构不包含内置 Clash 内核（需 arm64-v8a），请改用外部 HTTP / SOCKS5 代理")
            val rawInput = targetConfig.subscriptionUrl.trim()
            if (rawInput.isEmpty()) throw IllegalArgumentException("请先粘贴 Clash 订阅链接或节点链接")

            workDir.mkdirs()
            val inputKind = ClashConfigBuilder.detectInputKind(rawInput)
            if (inputKind == ClashConfigBuilder.InputKind.INVALID) {
                throw IllegalArgumentException("链接格式无效，请粘贴 http(s):// 订阅链接、Clash YAML 或节点链接")
            }

            var updatedConfig = targetConfig
            if (forceRefreshSub || !subFile.isFile || subFile.length() < 16L || inputKind != ClashConfigBuilder.InputKind.HTTP_URL) {
                withContext(Dispatchers.Main) {
                    runtime = runtime.copy(statusText = if (inputKind == ClashConfigBuilder.InputKind.HTTP_URL) "正在拉取订阅节点…" else "正在解析节点配置…")
                }
                val (payload, trafficInfo) = resolveSubscriptionPayload(rawInput, inputKind)
                val normalized = ClashConfigBuilder.normalizeProviderPayload(payload) { bytes ->
                    Base64.encodeToString(bytes, Base64.NO_WRAP)
                }
                subFile.writeText(normalized, Charsets.UTF_8)
                updatedConfig = targetConfig.copy(
                    lastUpdatedAt = System.currentTimeMillis(),
                    trafficSummary = trafficInfo.ifBlank { targetConfig.trafficSummary },
                )
                persistConfig(updatedConfig)
            }

            stopCoreProcessOnly()
            val mixedPort = pickFreeLocalPort()
            val controllerPort = pickFreeLocalPort(exclude = mixedPort)
            val secret = UUID.randomUUID().toString().replace("-", "").take(20)
            sessionSecret = secret
            configFile.writeText(
                ClashConfigBuilder.buildRuntimeConfigYaml(mixedPort, controllerPort, secret),
                Charsets.UTF_8,
            )

            withContext(Dispatchers.Main) {
                runtime = runtime.copy(statusText = "正在启动 Mihomo $MIHOMO_BUNDLED_VERSION 内核…")
            }
            val proc = ProcessBuilder(binary.absolutePath, "-d", workDir.absolutePath, "-f", configFile.absolutePath)
                .directory(workDir)
                .redirectErrorStream(true)
                .start()
            synchronized(processLock) {
                coreProcess = proc
                lastLogs = ArrayDeque()
            }
            spawnLogDrainer(proc)

            // 轮询控制器就绪（最长 6 秒）
            var ready = false
            for (attempt in 0 until 50) {
                if (!proc.isAlive) break
                if (isControllerAlive(controllerPort, secret)) {
                    ready = true
                    break
                }
                delay(120L)
            }
            if (!ready) {
                val tail = synchronized(processLock) { lastLogs.takeLast(3).joinToString(" | ") }
                stopCoreProcessOnly()
                throw IOException("内核启动失败${if (tail.isNotBlank()) "：$tail" else "，请确认订阅中包含有效节点"}")
            }

            val nodes = readNodesFromController(controllerPort, secret)
            val realNodes = nodes.filter { !it.isGroup }
            if (realNodes.isEmpty()) {
                stopCoreProcessOnly()
                throw IOException("订阅已加载但未发现可用代理节点，请检查订阅链接是否有效")
            }

            // 恢复用户先前选择的节点（若不存在则回退自动测速）
            val preferred = updatedConfig.selectedNode
            val targetNode = if (nodes.any { it.name == preferred }) preferred else ClashConfigBuilder.AUTO_GROUP
            if (targetNode != ClashConfigBuilder.AUTO_GROUP) {
                runCatching {
                    val encodedGroup = encodePathSegment(ClashConfigBuilder.MAIN_GROUP)
                    val req = Request.Builder()
                        .url("http://127.0.0.1:$controllerPort/proxies/$encodedGroup")
                        .header("Authorization", "Bearer $sessionSecret")
                        .put(JSONObject().put("name", targetNode).toString().toRequestBody(jsonMediaType))
                        .build()
                    directHttp.newCall(req).execute().close()
                }
            }
            val autoNow = fetchGroupNow(controllerPort, ClashConfigBuilder.AUTO_GROUP).orEmpty()
            applyActiveRoute(updatedConfig, mixedPort)
            spawnExitWatchdog(proc)

            withContext(Dispatchers.Main) {
                runtime = ProxyRuntimeState(
                    coreAvailable = true,
                    running = true,
                    starting = false,
                    mixedPort = mixedPort,
                    controllerPort = controllerPort,
                    activeNode = targetNode,
                    resolvedAutoNode = autoNow,
                    nodes = nodes,
                    statusText = buildRunningStatus(targetNode, autoNow, realNodes.size, mixedPort),
                    errorText = null,
                )
            }
        } catch (err: Exception) {
            MoyingProxySelector.clearRoute()
            val disabled = config.copy(enabled = false)
            persistConfig(disabled)
            withContext(Dispatchers.Main) {
                runtime = runtime.copy(
                    running = false,
                    starting = false,
                    mixedPort = 0,
                    controllerPort = 0,
                    statusText = "未开启",
                    errorText = err.message ?: "启动代理加速失败",
                )
            }
        }
    }

    private suspend fun stopInternal(status: String) {
        MoyingHostsDns.disable()
        MoyingProxySelector.clearRoute()
        stopCoreProcessOnly()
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
            )
        }
    }

    private fun stopCoreProcessOnly() {
        val old = synchronized(processLock) {
            val p = coreProcess
            coreProcess = null
            p
        } ?: return
        runCatching {
            old.destroy()
            if (!old.waitFor(400L, TimeUnit.MILLISECONDS)) {
                old.destroyForcibly()
            }
        }
    }

    private fun spawnLogDrainer(proc: Process) {
        Thread({
            runCatching {
                BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        val trimmed = line.trim()
                        if (trimmed.isNotEmpty()) {
                            synchronized(processLock) {
                                if (lastLogs.size >= 24) lastLogs.removeFirst()
                                lastLogs.addLast(trimmed)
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

    private fun resolveSubscriptionPayload(rawInput: String, kind: ClashConfigBuilder.InputKind): Pair<String, String> {
        if (kind != ClashConfigBuilder.InputKind.HTTP_URL) return rawInput to ""
        val (body, userInfo) = fetchSubscriptionHttp(rawInput)
        val nestedUrl = ClashConfigBuilder.extractNestedProviderUrl(body)
        if (nestedUrl != null) {
            val (nestedBody, nestedInfo) = fetchSubscriptionHttp(nestedUrl)
            return nestedBody to (userInfo.ifBlank { nestedInfo })
        }
        return body to userInfo
    }

    private fun fetchSubscriptionHttp(url: String): Pair<String, String> {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "clash-verge/v2.0.0 ClashMeta/$MIHOMO_BUNDLED_VERSION")
            .header("Accept", "*/*")
            .build()
        directHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("下载订阅失败（HTTP ${resp.code}）")
            val text = resp.body?.string().orEmpty()
            val userInfo = ClashConfigBuilder.formatSubscriptionUserInfo(resp.header("Subscription-Userinfo"))
            return text to userInfo
        }
    }

    private fun isControllerAlive(controllerPort: Int, secret: String): Boolean = runCatching {
        val req = Request.Builder()
            .url("http://127.0.0.1:$controllerPort/version")
            .header("Authorization", "Bearer $secret")
            .build()
        directHttp.newCall(req).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    private fun readNodesFromController(controllerPort: Int, secret: String): List<ProxyNodeInfo> {
        val req = Request.Builder()
            .url("http://127.0.0.1:$controllerPort/proxies")
            .header("Authorization", "Bearer $secret")
            .build()
        val body = directHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("读取节点列表失败 (HTTP ${resp.code})")
            resp.body?.string().orEmpty()
        }
        val proxiesObj = JSONObject(body).optJSONObject("proxies") ?: return emptyList()
        val mainGroup = proxiesObj.optJSONObject(ClashConfigBuilder.MAIN_GROUP) ?: return emptyList()
        val all = mainGroup.optJSONArray("all") ?: return emptyList()
        val out = ArrayList<ProxyNodeInfo>(all.length())
        for (i in 0 until all.length()) {
            val name = all.optString(i).trim()
            if (name.isEmpty()) continue
            val detail = proxiesObj.optJSONObject(name)
            val type = detail?.optString("type").orEmpty()
            val isGroup = name == ClashConfigBuilder.AUTO_GROUP || name == ClashConfigBuilder.FALLBACK_GROUP ||
                type.equals("URLTest", true) || type.equals("Fallback", true) || type.equals("Selector", true)
            val history = detail?.optJSONArray("history")
            val lastDelay = if (history != null && history.length() > 0) {
                history.optJSONObject(history.length() - 1)?.optInt("delay", 0)?.takeIf { it > 0 }
            } else null
            out += ProxyNodeInfo(name = name, type = type, delayMs = lastDelay, isGroup = isGroup)
        }
        return out
    }

    private fun fetchGroupNow(controllerPort: Int, groupName: String): String? = runCatching {
        val encoded = encodePathSegment(groupName)
        val req = Request.Builder()
            .url("http://127.0.0.1:$controllerPort/proxies/$encoded")
            .header("Authorization", "Bearer $sessionSecret")
            .build()
        directHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            JSONObject(resp.body?.string().orEmpty()).optString("now").trim().takeIf { it.isNotEmpty() }
        }
    }.getOrNull()

    private fun probeMihomoNodeDelay(controllerPort: Int, nodeName: String): Int = runCatching {
        val encoded = encodePathSegment(nodeName)
        val url = "http://127.0.0.1:$controllerPort/proxies/$encoded/delay?timeout=5000&url=http%3A%2F%2Fwww.gstatic.com%2Fgenerate_204"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $sessionSecret")
            .build()
        directHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching -1
            JSONObject(resp.body?.string().orEmpty()).optInt("delay", -1)
        }
    }.getOrDefault(-1)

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
        @Volatile private var instance: ProxyAcceleratorManager? = null

        fun get(context: Context): ProxyAcceleratorManager = instance ?: synchronized(this) {
            instance ?: ProxyAcceleratorManager(context.applicationContext).also { instance = it }
        }
    }
}
