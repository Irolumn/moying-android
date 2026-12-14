package com.moying.app

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

internal enum class ProbeFailure(val label: String) {
    TIMEOUT("超时"), UNAVAILABLE("连接失败"), CONTROL("测速失败"),
}

internal data class NodeProbeResult(val delayMs: Int? = null, val failure: ProbeFailure? = null) {
    companion object {
        // Only a single-node 504 confirms a deadline. A group response omits all failed nodes.
        fun fromController(code: Int, delay: Int? = null): NodeProbeResult = when {
            code == 504 -> NodeProbeResult(failure = ProbeFailure.TIMEOUT)
            code == 503 -> NodeProbeResult(failure = ProbeFailure.UNAVAILABLE)
            code in 200..299 && delay != null && delay > 0 -> NodeProbeResult(delay)
            else -> NodeProbeResult(failure = ProbeFailure.CONTROL)
        }
    }
}

/** Capture port and secret together. A cancelled probe must not continue against the next core. */
internal class MihomoNodeChecks(
    private val client: OkHttpClient,
    private val port: Int,
    private val secret: String,
) {
    private data class Reply(val code: Int, val json: JSONObject? = null)

    private suspend fun get(url: String): Reply = try {
        val request = Request.Builder().url(url).header("Authorization", "Bearer $secret").build()
        client.newCall(request).readProxyResponse { response ->
            val json = if (response.isSuccessful) {
                runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrNull()
            } else null
            Reply(response.code, json)
        }
    } catch (_: IOException) {
        Reply(0)
    }

    suspend fun group(): Map<String, Int> {
        val reply = get(ClashConfigBuilder.buildGroupDelayUrl(port, ClashConfigBuilder.AUTO_GROUP))
        val values = reply.json ?: return emptyMap()
        return buildMap {
            for (name in values.keys()) {
                val delay = values.optInt(name, 0)
                if (delay > 0) put(name, delay)
            }
        }
    }

    suspend fun single(node: ProxyNodeInfo): NodeProbeResult {
        var reply = get(ClashConfigBuilder.buildNodeDelayProbeUrl(port, node))
        if (reply.code == 404) {
            val alternative = node.copy(providerName = if (node.providerName.isBlank()) "sub_0" else "")
            reply = get(ClashConfigBuilder.buildNodeDelayProbeUrl(port, alternative))
        }
        return NodeProbeResult.fromController(reply.code, reply.json?.optInt("delay"))
    }
}

internal fun latencySummary(nodes: List<ProxyNodeInfo>): String {
    val real = nodes.filterNot { it.isGroup }
    val ok = real.count { it.delayMs != null }
    val timeouts = real.count { it.probeFailure == ProbeFailure.TIMEOUT }
    val failed = real.count { it.probeFailure != null } - timeouts
    val remaining = real.size - ok - timeouts - failed
    return buildList {
        add("成功 $ok")
        if (timeouts > 0) add("超时 $timeouts")
        if (failed > 0) add("失败 $failed")
        if (remaining > 0) add("待测 $remaining")
    }.joinToString(" · ")
}

internal fun resolvedProxyName(name: String?): String? =
    name?.trim()?.takeUnless { it.isEmpty() || it.equals("COMPATIBLE", ignoreCase = true) }

internal fun proxyNodeSections(nodes: List<ProxyNodeInfo>, query: String): List<List<ProxyNodeInfo>> {
    val filter = query.trim()
    return nodes.asSequence().filterNot { it.isGroup }.filter { node ->
        filter.isEmpty() || node.name.contains(filter, ignoreCase = true) || node.type.contains(filter, ignoreCase = true)
    }.chunked(12).toList()
}

/** Keep the original order while measuring. Sort only once so the row under a finger stays put. */
internal suspend fun measureProxyNodes(
    nodes: List<ProxyNodeInfo>,
    groupDelays: Map<String, Int>,
    onProgress: suspend (List<ProxyNodeInfo>) -> Unit,
    probe: suspend (ProxyNodeInfo) -> NodeProbeResult,
): List<ProxyNodeInfo> {
    val measured = nodes.map { node ->
        if (node.isGroup) node else node.copy(
            delayMs = groupDelays[node.name]?.takeIf { it > 0 }, probeFailure = null,
        )
    }.toMutableList()
    val missing = measured.indices.filter { !measured[it].isGroup && measured[it].delayMs == null }
    if (missing.isNotEmpty()) onProgress(measured.toList())
    for (batch in missing.chunked(8)) {
        currentCoroutineContext().ensureActive()
        val results = coroutineScope {
            batch.map { index -> async { index to probe(measured[index]) } }.awaitAll()
        }
        for ((index, result) in results) {
            measured[index] = measured[index].copy(delayMs = result.delayMs, probeFailure = result.failure)
        }
        if (batch.last() != missing.last()) onProgress(measured.toList())
    }
    return measured.sortedWith(compareBy<ProxyNodeInfo> { !it.isGroup }.thenBy { it.delayMs ?: Int.MAX_VALUE })
}
