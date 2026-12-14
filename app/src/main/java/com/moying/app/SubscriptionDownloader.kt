package com.moying.app

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/** Cancel the underlying call on timeout or when a different subscription is selected. */
internal suspend fun <T> Call.readProxyResponse(read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching { response.use(read) })
            }
        })
    }

private object SubscriptionDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        MoyingHostsDns.subscriptionAddresses(hostname).ifEmpty { throw UnknownHostException(hostname) }
}

private object SystemSubscriptionDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        Dns.SYSTEM.lookup(hostname).sortedBy { if (it is Inet4Address) 0 else 1 }
}

internal class SubscriptionDownloader(
    primaryDns: Dns = SubscriptionDns,
    systemDns: Dns = SystemSubscriptionDns,
    private val attemptMs: Long = 11_000L,
    private val budgetMs: Long = 30_000L,
) {
    private val direct = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .dns(primaryDns)
        .connectTimeout(3500, TimeUnit.MILLISECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
    private val system = direct.newBuilder().dns(systemDns).build()

    private fun routes(url: HttpUrl, mixedPort: Int): List<OkHttpClient> = buildList {
        add(direct)
        add(system)
        if (mixedPort > 0) {
            val local = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", mixedPort))
            add(system.newBuilder().proxy(local).build())
        }
        MoyingProxySelector.systemFallbackSelector()?.let { selector ->
            val hasProxy = runCatching { selector.select(url.toUri()).any { it != Proxy.NO_PROXY } }.getOrDefault(false)
            if (hasProxy) add(system.newBuilder().proxy(null).proxySelector(selector).build())
        }
    }

    suspend fun fetch(url: String, clashMixedPort: Int, userAgents: List<String>): Pair<String, String> {
        val address = url.toHttpUrlOrNull()
            ?: throw ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "订阅地址格式错误，请检查链接")
        // One deadline covers DNS, every redirect, UA switch and proxy fallback for this URL.
        return withTimeoutOrNull(budgetMs) {
            download(address, clashMixedPort, userAgents)
        } ?: throw ClashConfigBuilder.classifyDownloadException(SocketTimeoutException(), address.host)
    }

    private suspend fun download(url: HttpUrl, port: Int, agents: List<String>): Pair<String, String> {
        var lastError: IOException? = null
        var receivedReply = false
        for (client in routes(url, port)) {
            // Changing DNS cannot fix an explicit HTTP rejection. A network failure can.
            if (client === system && receivedReply) continue
            val variants = if (receivedReply) agents.take(1) else agents
            for (ua in variants) {
                currentCoroutineContext().ensureActive()
                val request = Request.Builder().url(url).header("User-Agent", ua).header("Accept", "*/*").build()
                try {
                    return withTimeoutOrNull(attemptMs) {
                        client.newCall(request).readProxyResponse { response -> parse(response, ua != variants.last()) }
                    } ?: throw SocketTimeoutException()
                } catch (error: ProxyOperationException) {
                    if (error.kind == ProxyFailureKind.SUBSCRIPTION_EXPIRED) throw error
                    receivedReply = true
                    lastError = error
                    if (error.kind == ProxyFailureKind.NETWORK_TIMEOUT) break
                } catch (error: IOException) {
                    lastError = error
                    break // Try a different network path without repeating the same failed connection per UA.
                }
            }
        }
        throw ClashConfigBuilder.classifyDownloadException(lastError ?: IOException(), url.host)
    }

    private fun parse(response: Response, hasNextAgent: Boolean): Pair<String, String> {
        val code = response.code
        when (code) {
            401, 404, 410 -> throw ProxyOperationException(
                ProxyFailureKind.SUBSCRIPTION_EXPIRED, "订阅链接不可用（HTTP $code），请前往服务商核对链接和有效期",
            )
            403, 406 -> throw ProxyOperationException(
                ProxyFailureKind.NETWORK_CONNECT, "订阅接口拒绝访问（HTTP $code），请检查订阅权限和客户端限制",
            )
            408, 504 -> throw ProxyOperationException(ProxyFailureKind.NETWORK_TIMEOUT, "订阅服务器响应超时（HTTP $code）")
        }
        if (!response.isSuccessful) throw IOException("HTTP $code")
        val text = response.body?.string().orEmpty()
        val info = response.header("Subscription-Userinfo")
        if (text.isBlank()) {
            if (ClashConfigBuilder.isSubscriptionHeaderExpired(info)) {
                throw ProxyOperationException(ProxyFailureKind.SUBSCRIPTION_EXPIRED, "订阅已到期或流量已用尽，服务器返回空节点")
            }
            throw ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "订阅服务器返回空白内容")
        }
        val head = text.trimStart('\uFEFF').trimStart()
        if (hasNextAgent && (head.startsWith("<!doctype html", true) || head.startsWith("<html", true))) {
            throw ProxyOperationException(ProxyFailureKind.FORMAT_INVALID, "订阅链接返回了网页，请检查链接")
        }
        return text to ClashConfigBuilder.formatSubscriptionUserInfo(info)
    }
}
