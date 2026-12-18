package com.moying.app

import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

internal const val GITHUB520_HOSTS_URL = "https://raw.hellogithub.com/hosts"

/**
 * 纯 Kotlin 标准 Hosts 解析与通配符匹配表（100% JVM 可单测）：
 * - 支持标准 hosts 语法（`IP domain1 domain2 # 注释`）、通配符（`*.example.com`）与 GitHub520 JSON（`[[ip, host], ...]`）；
 * - 拒绝非法 IP 与环回污染记录，按精准域名优先、其次最长后缀通配符匹配。
 */
internal class HostsRuleTable private constructor(
    private val exact: Map<String, List<String>>,
    private val wildcards: List<Pair<String, List<String>>>,
) {
    val ruleCount: Int = exact.size + wildcards.size
    val isEmpty: Boolean get() = ruleCount == 0

    fun lookupIps(hostname: String): List<String> {
        if (isEmpty) return emptyList()
        val host = hostname.trim().lowercase(Locale.ROOT).trimEnd('.')
        if (host.isEmpty()) return emptyList()
        exact[host]?.let { return it }
        for ((suffix, ips) in wildcards) {
            if (host.endsWith(suffix) && host.length > suffix.length) {
                return ips
            }
        }
        return emptyList()
    }

    companion object {
        val Empty = HostsRuleTable(emptyMap(), emptyList())
        private val WhitespaceRegex = Regex("""\s+""")
        private val Ipv4Regex = Regex("""^(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(?:\.(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)){3}$""")
        private val Ipv6Regex = Regex("""^[0-9a-fA-F:]+$""")

        fun isValidIpLiteral(raw: String): Boolean {
            val ip = raw.trim()
            if (ip.isEmpty()) return false
            if (Ipv4Regex.matches(ip)) return true
            return ip.contains(':') && ip.length in 2..45 && Ipv6Regex.matches(ip)
        }

        fun parse(raw: String): HostsRuleTable {
            val trimmed = raw.trim().trimStart('\uFEFF')
            if (trimmed.isEmpty()) return Empty
            val exactMap = LinkedHashMap<String, LinkedHashSet<String>>()
            val wildcardMap = LinkedHashMap<String, LinkedHashSet<String>>()

            fun addEntry(ipRaw: String, domainRaw: String) {
                val ip = ipRaw.trim()
                val domain = domainRaw.trim().lowercase(Locale.ROOT).trimEnd('.')
                if (!isValidIpLiteral(ip) || domain.isEmpty()) return
                if (ip == "0.0.0.0" || ip == "28.0.0.25") return
                if (domain.startsWith("*.")) {
                    val suffix = domain.substring(1) // ".example.com"
                    if (suffix.length >= 4 && suffix.count { it == '.' } >= 2) {
                        wildcardMap.getOrPut(suffix) { LinkedHashSet() }.add(ip)
                    }
                } else if (!domain.contains('*') && !domain.contains('/')) {
                    exactMap.getOrPut(domain) { LinkedHashSet() }.add(ip)
                }
            }

            // 兼容 GitHub520 hosts.json: [["140.82.113.26", "github.com"], ...]
            if (trimmed.startsWith("[")) {
                runCatching {
                    val arr = JSONArray(trimmed)
                    for (i in 0 until arr.length()) {
                        val row = arr.optJSONArray(i) ?: continue
                        if (row.length() >= 2) {
                            addEntry(row.optString(0), row.optString(1))
                        }
                    }
                }
            } else {
                for (rawLine in trimmed.lineSequence()) {
                    val noComment = rawLine.substringBefore('#').trim()
                    if (noComment.isEmpty()) continue
                    val parts = noComment.split(WhitespaceRegex)
                    if (parts.size < 2) continue
                    val ip = parts[0]
                    if (!isValidIpLiteral(ip)) continue
                    for (i in 1 until parts.size) {
                        addEntry(ip, parts[i])
                    }
                }
            }

            if (exactMap.isEmpty() && wildcardMap.isEmpty()) return Empty
            return HostsRuleTable(
                exact = exactMap.mapValues { it.value.toList() },
                wildcards = wildcardMap.entries
                    .sortedByDescending { it.key.length }
                    .map { it.key to it.value.toList() },
            )
        }
    }
}

internal data class HostsProbeResult(
    val host: String,
    val sourceLabel: String,
    val ips: List<String>,
    val tcpLatencyMs: Int?,
)

/**
 * 全局应用内 Hosts + 加密 DoH 解析引擎（实现 okhttp3.Dns）：
 * 优先级：自定义 Hosts（含通配符） > 远端 Hosts 订阅（如 GitHub520） > 加密 DoH（AliDNS / DNSPod / 1.12.12.12） > 系统 DNS。
 * 全程保留原始 TLS SNI 与 HTTP Host 头，零 Root、零 VPN 权限即可直连优选 IP 与抗 DNS 污染。
 */
internal object MoyingHostsDns : Dns {
    private data class CachedDoH(val ips: List<String>, val expiresAtMs: Long)

    private val DohEndpoints = listOf(
        "https://doh.pub/resolve",
        "https://1.12.12.12/resolve",
        "https://dns.alidns.com/resolve",
    )
    private val BootstrapBypassHosts = setOf(
        "dns.alidns.com",
        "doh.pub",
        "1.12.12.12",
        "223.5.5.5",
        "1.1.1.1",
        "dns.google",
    )
    private val PoisonedIps = setOf(
        "0.0.0.0",
        "127.0.0.1",
        "28.0.0.25",
        "198.18.0.1",
        "8.7.198.46",
        "46.82.174.68",
        "59.24.3.173",
        "203.98.7.65",
        "159.106.121.75",
        "37.61.54.158",
        "243.185.187.39",
        "93.46.8.89",
    )

    @Volatile private var active: Boolean = false
    @Volatile private var dohEnabled: Boolean = true
    @Volatile private var customTable: HostsRuleTable = HostsRuleTable.Empty
    @Volatile private var remoteTable: HostsRuleTable = HostsRuleTable.Empty

    private val dohCache = ConcurrentHashMap<String, CachedDoH>()
    private val changeListeners = CopyOnWriteArrayList<() -> Unit>()

    private val dohHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(Dns.SYSTEM)
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(3000, TimeUnit.MILLISECONDS)
            .callTimeout(3500, TimeUnit.MILLISECONDS)
            .build()
    }

    val isActive: Boolean get() = active
    val totalRuleCount: Int get() = customTable.ruleCount + remoteTable.ruleCount

    fun addChangeListener(listener: () -> Unit) {
        changeListeners.addIfAbsent(listener)
    }

    fun removeChangeListener(listener: () -> Unit) {
        changeListeners.remove(listener)
    }

    fun configure(
        enabled: Boolean,
        useDoh: Boolean,
        customHostsRaw: String,
        remoteHostsRaw: String,
    ) {
        active = enabled
        dohEnabled = useDoh
        customTable = HostsRuleTable.parse(customHostsRaw)
        remoteTable = HostsRuleTable.parse(remoteHostsRaw)
        dohCache.clear()
        changeListeners.forEach { runCatching { it() } }
    }

    fun disable() {
        active = false
        dohCache.clear()
        changeListeners.forEach { runCatching { it() } }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val normalized = hostname.trim().lowercase(Locale.ROOT).trimEnd('.')
        if (normalized.isEmpty() || !active || shouldSkipCustomDns(normalized)) {
            return Dns.SYSTEM.lookup(hostname)
        }
        // 1. 手动自定义 Hosts（最高优先级）
        customTable.lookupIps(normalized).takeIf { it.isNotEmpty() }?.let { ips ->
            val resolved = buildInetAddresses(hostname, ips)
            if (resolved.isNotEmpty()) return resolved
        }
        // 2. 远端 Hosts 订阅（如 GitHub520 或自定义片源优选 IP 表）
        remoteTable.lookupIps(normalized).takeIf { it.isNotEmpty() }?.let { ips ->
            val resolved = buildInetAddresses(hostname, ips)
            if (resolved.isNotEmpty()) return resolved
        }
        // 3. 加密 DoH 抗污染解析（带 TTL 内存缓存）
        if (dohEnabled) {
            resolveViaDohCached(normalized).takeIf { it.isNotEmpty() }?.let { ips ->
                val resolved = buildInetAddresses(hostname, ips)
                if (resolved.isNotEmpty()) return resolved
            }
        }
        // 4. 系统 DNS 兜底
        return Dns.SYSTEM.lookup(hostname)
    }

    /** 供海报兜底与设置页解析验证调用：返回命中来源、解析出的 IP 列表及真实 TCP 443 握手耗时。 */
    fun probeDomain(rawHost: String): HostsProbeResult {
        val host = rawHost.trim()
            .removePrefix("https://").removePrefix("http://")
            .substringBefore('/').substringBefore(':').lowercase(Locale.ROOT).trimEnd('.')
        if (host.isEmpty()) throw IllegalArgumentException("请输入要测试的域名，例如 bfzyapi.com 或 github.com")

        val (sourceLabel, ips) = when {
            customTable.lookupIps(host).isNotEmpty() -> "自定义 Hosts" to customTable.lookupIps(host)
            remoteTable.lookupIps(host).isNotEmpty() -> "远端 Hosts" to remoteTable.lookupIps(host)
            dohEnabled -> {
                val dohIps = resolveViaDohUncached(host)
                if (dohIps.isNotEmpty()) "加密 DoH" to dohIps
                else "系统 DNS" to systemIps(host)
            }
            else -> "系统 DNS" to systemIps(host)
        }
        val latency = ips.firstOrNull()?.let { measureTcpConnectMs(it, 443) ?: measureTcpConnectMs(it, 80) }
        return HostsProbeResult(host = host, sourceLabel = sourceLabel, ips = ips, tcpLatencyMs = latency)
    }

    /** 供 Net.kt 图床防污染兜底复用：直接走实测可用的国内 DoH + 自定义 Hosts。 */
    fun resolveFirstIpv4(hostname: String): String? = resolveIpv4s(hostname).firstOrNull()

    // Let OkHttp retry other endpoints of the same hostname while retaining TLS host verification.
    fun subscriptionAddresses(hostname: String): List<InetAddress> =
        buildInetAddresses(hostname, resolveIpv4s(hostname).distinct())

    private fun resolveIpv4s(hostname: String): List<String> {
        val host = hostname.trim().lowercase(Locale.ROOT).trimEnd('.')
        if (host.isEmpty() || shouldSkipCustomDns(host)) return emptyList()
        customTable.lookupIps(host).filterNot { ':' in it }.takeIf { it.isNotEmpty() }?.let { return it }
        remoteTable.lookupIps(host).filterNot { ':' in it }.takeIf { it.isNotEmpty() }?.let { return it }
        return resolveViaDohCached(host).filterNot { ':' in it }
    }

    private fun shouldSkipCustomDns(host: String): Boolean {
        if (HostsRuleTable.isValidIpLiteral(host)) return true
        if (host == "localhost" || host.endsWith(".local")) return true
        if (host in BootstrapBypassHosts) return true
        return false
    }

    private fun resolveViaDohCached(host: String): List<String> {
        val now = System.currentTimeMillis()
        dohCache[host]?.takeIf { it.expiresAtMs > now }?.let { return it.ips }
        val fresh = resolveViaDohUncached(host)
        if (fresh.isNotEmpty()) {
            if (dohCache.size > 512) dohCache.clear()
            dohCache[host] = CachedDoH(fresh, now + 180_000L)
        }
        return fresh
    }

    private fun resolveViaDohUncached(host: String): List<String> {
        val encoded = URLEncoder.encode(host, "UTF-8")
        for (endpoint in DohEndpoints) {
            val ips = runCatching {
                val req = okhttp3.Request.Builder()
                    .url("$endpoint?name=$encoded&type=A")
                    .header("Accept", "application/dns-json")
                    .header("User-Agent", "Moying-Android/2.2")
                    .build()
                dohHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use emptyList<String>()
                    val body = resp.body?.string().orEmpty()
                    parseDohJsonIps(body)
                }
            }.getOrDefault(emptyList())
            if (ips.isNotEmpty()) return ips
        }
        return emptyList()
    }

    internal fun parseDohJsonIps(jsonText: String): List<String> {
        val answers = runCatching { JSONObject(jsonText).optJSONArray("Answer") }.getOrNull() ?: return emptyList()
        val out = ArrayList<String>(4)
        for (i in 0 until answers.length()) {
            val row = answers.optJSONObject(i) ?: continue
            if (row.optInt("type", 0) != 1) continue
            val data = row.optString("data").trim()
            if (HostsRuleTable.isValidIpLiteral(data) && data !in PoisonedIps) {
                out += data
            }
        }
        return out
    }

    private fun buildInetAddresses(hostname: String, ips: List<String>): List<InetAddress> =
        ips.mapNotNull { ip ->
            runCatching {
                val parsed = InetAddress.getByName(ip)
                InetAddress.getByAddress(hostname, parsed.address)
            }.getOrNull()
        }

    private fun systemIps(host: String): List<String> = runCatching {
        Dns.SYSTEM.lookup(host).mapNotNull { it.hostAddress }
    }.getOrDefault(emptyList())

    private fun measureTcpConnectMs(ip: String, port: Int): Int? = runCatching {
        val started = System.nanoTime()
        Socket().use { sock ->
            sock.connect(InetSocketAddress(ip, port), 2500)
        }
        ((System.nanoTime() - started) / 1_000_000L).toInt().coerceAtLeast(1)
    }.getOrNull()
}

/**
 * 墨映统一网络客户端：
 * 同时挂载全局 Hosts+DoH（MoyingHostsDns）与动态代理分流器（MoyingProxySelector），
 * 供 Media3 ExoPlayer、片源订阅、线路检测与海报拉取统一共享，切源/改 Hosts 时自动刷新连接池。
 */
internal object MoyingNetwork {
    val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(MoyingHostsDns)
            .proxySelector(MoyingProxySelector)
            .connectionPool(ConnectionPool(24, 3, TimeUnit.MINUTES))
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build().also(::attachEvictionListeners)
    }

    val mediaClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(MoyingHostsDns)
            .proxySelector(MoyingProxySelector)
            .connectionPool(ConnectionPool(24, 3, TimeUnit.MINUTES))
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build().also(::attachEvictionListeners)
    }

    private fun attachEvictionListeners(client: OkHttpClient) {
        val evict: () -> Unit = { runCatching { client.connectionPool.evictAll() } }
        MoyingProxySelector.addRouteChangeListener(evict)
        MoyingHostsDns.addChangeListener(evict)
    }
}
