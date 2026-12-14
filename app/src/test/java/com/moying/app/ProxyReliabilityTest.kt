package com.moying.app

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.Dns
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class ProxyReliabilityTest {
    private val groups = listOf("自动测速", "故障转移").map { ProxyNodeInfo(it, "Selector", isGroup = true) }
    private val nodes = (1..73).map { ProxyNodeInfo("线路-$it", if (it == 73) "VLESS" else "Trojan") }

    @Test fun allRowsAreReachableAndStrategiesAreNotCounted() {
        val items = groups + nodes
        assertEquals(nodes, proxyNodeSections(items, "").flatten())
        assertEquals(listOf(nodes.last()), proxyNodeSections(items, " 线路-73 ").flatten())
        assertEquals(listOf(nodes.last()), proxyNodeSections(items, "vless").flatten())
        assertTrue(proxyNodeSections(items, "自动测速").isEmpty())
    }

    @Test fun onlyMissingOrInvalidGroupResultsAreRetested() = runBlocking {
        val observed = mutableListOf<String>()
        val partial = mutableListOf<List<ProxyNodeInfo>>()
        val results = measureProxyNodes(
            groups + nodes.take(4).map { it.copy(delayMs = 999) },
            mapOf("线路-1" to 110, "线路-2" to 0, "线路-3" to -1),
            { partial.add(it) },
        ) { node ->
            observed += node.name
            when (node.name) {
                "线路-2" -> NodeProbeResult.fromController(200, 42)
                "线路-3" -> NodeProbeResult.fromController(503)
                else -> NodeProbeResult.fromController(504)
            }
        }
        assertEquals(nodes.drop(1).take(3).map { it.name }.toSet(), observed.toSet())
        assertEquals("成功 1 · 待测 3", latencySummary(partial.first()))
        assertEquals(groups, results.take(2))
        assertEquals(listOf(42, 110, null, null), results.drop(2).map { it.delayMs })
        assertEquals("成功 2 · 超时 1 · 失败 1", latencySummary(results))
    }

    @Test fun failedBatchChecksEvenTheLastNodeAndLimitsConcurrency() = runBlocking {
        var running = 0
        var peak = 0
        val results = measureProxyNodes(groups + nodes, emptyMap(), {}) { node ->
            peak = maxOf(peak, ++running)
            delay(1)
            running--
            NodeProbeResult(if (node == nodes.last()) 45 else 90)
        }
        assertTrue(peak in 2..8)
        assertEquals("成功 73", latencySummary(results))
        assertEquals(nodes.last().name, results[2].name)
    }

    @Test fun cancelledTestDoesNotScheduleMoreBatches() = runBlocking {
        var count = 0
        val job = launch {
            measureProxyNodes(nodes, emptyMap(), {}) {
                count++
                awaitCancellation()
            }
        }
        while (count == 0 && job.isActive) yield()
        job.cancelAndJoin()
        assertTrue(count in 1..8)
    }

    @Test fun controllerFailureAndEmptyDelayAreNotTimeouts() {
        for (status in listOf(0, 200, 404, 500)) {
            assertEquals(ProbeFailure.CONTROL, NodeProbeResult.fromController(status, 0).failure)
        }
        assertEquals(ProbeFailure.UNAVAILABLE, NodeProbeResult.fromController(503).failure)
        assertEquals(ProbeFailure.TIMEOUT, NodeProbeResult.fromController(504).failure)
        assertNull(resolvedProxyName(" COMPATIBLE "))
        assertEquals("线路-73", resolvedProxyName("线路-73"))
    }

    private fun dns(vararg ips: String) = object : Dns {
        override fun lookup(hostname: String) = ips.map { InetAddress.getByName(it) }
    }

    private fun withServer(test: suspend (String, AtomicInteger) -> Unit) {
        val count = AtomicInteger()
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true) {
            try {
                while (!server.isClosed) {
                    server.accept().use { socket ->
                        socket.soTimeout = 2000
                        count.incrementAndGet()
                        val lines = socket.getInputStream().bufferedReader()
                        val headers = generateSequence { lines.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        val status = when {
                            "User-Agent: expired" in headers -> "410 Gone"
                            "User-Agent: web" in headers -> "406 Not Acceptable"
                            else -> "200 OK"
                        }
                        val body = "proxies: []"
                        val reply = "HTTP/1.1 $status\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                        socket.getOutputStream().write(reply.toByteArray())
                    }
                }
            } catch (closed: SocketException) {
                if (!server.isClosed) throw closed
            }
        }
        try {
            runBlocking { test("http://unit.invalid:${server.localPort}/test", count) }
        } finally {
            server.close()
            worker.join(2000)
        }
    }

    @Test fun nextAddressIsUsedBeforeChangingDns() = withServer { url, count ->
        MoyingHostsDns.configure(true, true, "127.0.0.2 unit.invalid\n127.0.0.1 unit.invalid", "")
        try {
            val addresses = MoyingHostsDns.subscriptionAddresses("unit.invalid")
            assertEquals(listOf("127.0.0.2", "127.0.0.1"), addresses.map { it.hostAddress })
            val downloader = SubscriptionDownloader(systemDns = dns())
            assertEquals("proxies: []", downloader.fetch(url, 0, listOf("test")).first)
            assertEquals(1, count.get())
        } finally {
            MoyingHostsDns.configure(false, true, "", "")
        }
    }

    @Test fun systemDnsCanRecoverFromTimeoutAndRetryClientIdentity() = withServer { url, count ->
        val queries = AtomicInteger()
        val failingDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                queries.incrementAndGet()
                throw UnknownHostException(hostname).apply { initCause(SocketTimeoutException()) }
            }
        }
        val downloader = SubscriptionDownloader(failingDns, dns("127.0.0.1"))
        assertEquals("proxies: []", downloader.fetch(url, 0, listOf("web", "test")).first)
        assertEquals(1, queries.get())
        assertEquals(2, count.get())
    }

    @Test fun expiredResponseDoesNotRetryOtherRoutesOrAgents() = withServer { url, count ->
        val local = dns("127.0.0.1")
        val error = runCatching { SubscriptionDownloader(local, local).fetch(url, 0, listOf("expired", "test")) }
        assertEquals(ProxyFailureKind.SUBSCRIPTION_EXPIRED, (error.exceptionOrNull() as ProxyOperationException).kind)
        assertEquals(1, count.get())
    }

    @Test fun wholeDownloadHasADeadlineEvenWhenDnsIsBlocking() = runBlocking {
        val slow = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                Thread.sleep(500)
                throw UnknownHostException(hostname)
            }
        }
        val downloader = SubscriptionDownloader(slow, slow, budgetMs = 100)
        val result = runCatching { downloader.fetch("https://unit.invalid/private", 0, listOf("test")) }
        val error = result.exceptionOrNull() as ProxyOperationException
        assertEquals(ProxyFailureKind.NETWORK_TIMEOUT, error.kind)
        assertTrue(error.message.contains("unit.invalid"))
        assertFalse(error.message.contains("private"))
    }

    @Test fun networkErrorsDoNotEchoSubscriptionPaths() {
        for (error in listOf(IOException("path/private"), UnknownHostException("path/private"), SocketTimeoutException("path/private"))) {
            assertFalse(ClashConfigBuilder.classifyDownloadException(error).formatted().contains("private"))
        }
    }
}
