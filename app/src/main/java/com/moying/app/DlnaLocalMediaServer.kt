package com.moying.app

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URI
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal sealed interface DlnaByteRange {
    data object Full : DlnaByteRange
    data class Partial(val start: Long, val endInclusive: Long) : DlnaByteRange
    data object Unsatisfiable : DlnaByteRange
}

/**
 * 局域网投屏本地 HTTP 中继纯 Kotlin 编解码工具（架构借鉴自 MIT 开源项目 yinnho/UPnPCast LocalFileServer，
 * 零外部服务器依赖，直接复用应用内 OkHttp 与标准 ServerSocket）。
 */
internal object DlnaLocalMediaHelper {
    private val M3u8UriAttrRegex = Regex("""URI="([^"]+)"""")

    fun detectMimeType(pathOrUrl: String): String {
        val clean = pathOrUrl.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            clean.endsWith(".m3u8") || clean.endsWith(".m3u") -> "application/vnd.apple.mpegurl"
            clean.endsWith(".mp4") || clean.endsWith(".m4v") -> "video/mp4"
            clean.endsWith(".mkv") -> "video/x-matroska"
            clean.endsWith(".ts") -> "video/mp2t"
            clean.endsWith(".webm") -> "video/webm"
            clean.endsWith(".mov") -> "video/quicktime"
            clean.endsWith(".flv") -> "video/x-flv"
            clean.endsWith(".avi") -> "video/x-msvideo"
            clean.endsWith(".mp3") -> "audio/mpeg"
            clean.endsWith(".aac") -> "audio/aac"
            clean.endsWith(".srt") -> "text/srt; charset=utf-8"
            clean.endsWith(".vtt") -> "text/vtt; charset=utf-8"
            else -> "video/mp4"
        }
    }

    fun extensionForUrl(pathOrUrl: String): String {
        val clean = pathOrUrl.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        val dot = clean.lastIndexOf('.')
        if (dot <= clean.lastIndexOf('/')) return "mp4"
        val ext = clean.substring(dot + 1)
        return if (ext in setOf("m3u8", "mp4", "mkv", "ts", "webm", "mov", "flv", "avi", "m4v", "mp3", "aac")) ext else "mp4"
    }

    fun parseByteRange(rangeHeader: String?, totalLength: Long): DlnaByteRange {
        if (rangeHeader.isNullOrBlank() || totalLength <= 0L) return DlnaByteRange.Full
        val trimmed = rangeHeader.trim()
        if (!trimmed.startsWith("bytes=", ignoreCase = true)) return DlnaByteRange.Full
        val spec = trimmed.substring(6).substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return DlnaByteRange.Full
        val startPart = spec.substring(0, dash).trim()
        val endPart = spec.substring(dash + 1).trim()
        return try {
            if (startPart.isEmpty()) {
                val suffix = endPart.toLong()
                if (suffix <= 0L) return DlnaByteRange.Unsatisfiable
                val start = (totalLength - suffix).coerceAtLeast(0L)
                DlnaByteRange.Partial(start, totalLength - 1L)
            } else {
                val start = startPart.toLong()
                if (start < 0L || start >= totalLength) return DlnaByteRange.Unsatisfiable
                val end = if (endPart.isEmpty()) totalLength - 1L else endPart.toLong().coerceAtMost(totalLength - 1L)
                if (end < start) DlnaByteRange.Unsatisfiable else DlnaByteRange.Partial(start, end)
            }
        } catch (_: NumberFormatException) {
            DlnaByteRange.Full
        }
    }

    /** 将已加载的任意格式外挂字幕（SRT/ASS/VTT）规范化为 UTF-8 SubRip (.srt)，供电视 DLNA 端加载。 */
    fun serializeSubtitleToSrt(track: SubtitleTrack, offsetMillis: Long = 0L): String {
        val out = StringBuilder(track.cues.size * 64)
        var index = 1
        for (cue in track.cues) {
            val start = (cue.startMillis - offsetMillis).coerceAtLeast(0L)
            val end = (cue.endMillis - offsetMillis).coerceAtLeast(start + 100L)
            val text = cue.text.trim()
            if (text.isEmpty()) continue
            out.append(index++).append("\r\n")
            out.append(formatSrtTimestamp(start)).append(" --> ").append(formatSrtTimestamp(end)).append("\r\n")
            out.append(text.replace("\r\n", "\n").replace("\n", "\r\n")).append("\r\n\r\n")
        }
        return out.toString()
    }

    private fun formatSrtTimestamp(millis: Long): String {
        val safe = millis.coerceAtLeast(0L)
        val h = safe / 3_600_000L
        val m = (safe % 3_600_000L) / 60_000L
        val s = (safe % 60_000L) / 1_000L
        val ms = safe % 1_000L
        return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", h, m, s, ms)
    }

    /** 改写 HLS m3u8 清单中的相对地址与 URI 属性，使局域网电视可通过本机代理拉取受鉴权或本地离线缓存分片。 */
    fun rewriteM3u8ForRelay(playlist: String, baseUrl: String, mapUrl: (String) -> String): String {
        val baseUri = runCatching { URI(baseUrl) }.getOrNull() ?: return playlist
        return playlist.lineSequence().joinToString("\n") { rawLine ->
            val trimmed = rawLine.trim()
            when {
                trimmed.isEmpty() -> rawLine
                trimmed.startsWith("#") -> M3u8UriAttrRegex.replace(rawLine) { match ->
                    val resolved = runCatching { baseUri.resolve(match.groupValues[1]).toString() }.getOrNull()
                    if (resolved != null) """URI="${mapUrl(resolved)}"""" else match.value
                }
                else -> {
                    val resolved = runCatching { baseUri.resolve(trimmed).toString() }.getOrNull()
                    if (resolved != null) mapUrl(resolved) else rawLine
                }
            }
        }
    }

    /** 优先选择 Wi-Fi / 以太网上的 RFC-1918 私网 IPv4，避开蜂窝网络 (rmnet) 与 VPN (tun/wg)。 */
    fun selectPreferredLanIpv4(candidates: List<Pair<String, String>>): String? {
        if (candidates.isEmpty()) return null
        return candidates
            .filterNot { (ifName, ip) ->
                val lower = ifName.lowercase(Locale.ROOT)
                ip.startsWith("127.") || ip.startsWith("169.254.") ||
                    lower.startsWith("tun") || lower.startsWith("tap") ||
                    lower.startsWith("ppp") || lower.startsWith("wg") ||
                    lower.startsWith("rmnet") || lower.startsWith("ccmni") ||
                    lower.startsWith("pdp")
            }
            .sortedByDescending { (ifName, ip) ->
                val lower = ifName.lowercase(Locale.ROOT)
                var score = 0
                if (lower.startsWith("wlan") || lower.startsWith("wifi") || lower.startsWith("ap")) score += 100
                else if (lower.startsWith("eth") || lower.startsWith("en")) score += 80
                if (isPrivateLanIpv4(ip)) score += 50
                score
            }
            .firstOrNull()?.second
    }

    private fun isPrivateLanIpv4(ip: String): Boolean {
        if (ip.startsWith("192.168.") || ip.startsWith("10.")) return true
        if (ip.startsWith("172.")) {
            val second = ip.removePrefix("172.").substringBefore('.').toIntOrNull() ?: return false
            return second in 16..31
        }
        return false
    }
}

/**
 * 轻量级纯 Kotlin 局域网投屏 HTTP 服务器：
 * 1. 本地文件 (`file://`) 支持 RFC-7233 Range / 206 Partial Content 与 HEAD；
 * 2. 鉴权远程流（含 Referer / Cookie / User-Agent）与离线缓存回环流透明中继（自动改写 HLS 子分片地址）；
 * 3. 外挂字幕自动转为 UTF-8 `.srt` 并随投屏提供给局域网电视。
 */
internal object DlnaLocalMediaServer {
    private const val MAX_ENTRIES = 64

    private sealed interface Resource {
        data class LocalFile(val file: File, val mimeType: String) : Resource
        data class HttpRelay(val upstreamUrl: String, val headers: Map<String, String>, val mimeType: String) : Resource
        data class StaticBytes(val bytes: ByteArray, val mimeType: String) : Resource
    }

    private val random = SecureRandom()
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val workerPool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "Moying-DlnaRelay").apply { isDaemon = true }
    }
    private val relayHttp = OkHttpClient.Builder()
        .dns(MoyingHostsDns)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val registryLock = Any()
    private val registry = object : LinkedHashMap<String, Resource>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Resource>?): Boolean =
            size > MAX_ENTRIES
    }
    private val relayUrlTokens = LinkedHashMap<String, String>()

    @Synchronized
    private fun ensureStarted(): Int {
        serverSocket?.takeIf { !it.isClosed }?.let { return it.localPort }
        val socket = ServerSocket(0)
        serverSocket = socket
        running.set(true)
        val acceptThread = Thread({
            while (running.get() && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: IOException) {
                    continue
                }
                workerPool.execute { handleClient(client) }
            }
        }, "Moying-DlnaServerAccept").apply { isDaemon = true }
        acceptThread.start()
        return socket.localPort
    }

    fun registerFile(file: File, mimeType: String? = null): String? {
        if (!file.exists() || !file.isFile || !file.canRead()) return null
        val lanIp = findLanIpv4Address() ?: return null
        val port = runCatching { ensureStarted() }.getOrNull() ?: return null
        val ext = DlnaLocalMediaHelper.extensionForUrl(file.name)
        val token = "${generateToken()}.$ext"
        val resolvedMime = mimeType ?: DlnaLocalMediaHelper.detectMimeType(file.name)
        synchronized(registryLock) {
            registry[token] = Resource.LocalFile(file, resolvedMime)
        }
        return "http://$lanIp:$port/media/$token"
    }

    fun registerHttpRelay(url: String, headers: Map<String, String>, mimeType: String? = null): String? {
        val lanIp = findLanIpv4Address() ?: return null
        val port = runCatching { ensureStarted() }.getOrNull() ?: return null
        return registerRelayInternal(lanIp, port, url, headers, mimeType)
    }

    fun registerSubtitle(track: SubtitleTrack, offsetMillis: Long = 0L): String? {
        val srt = DlnaLocalMediaHelper.serializeSubtitleToSrt(track, offsetMillis)
        if (srt.isBlank()) return null
        val lanIp = findLanIpv4Address() ?: return null
        val port = runCatching { ensureStarted() }.getOrNull() ?: return null
        val token = "${generateToken()}.srt"
        synchronized(registryLock) {
            registry[token] = Resource.StaticBytes(srt.toByteArray(Charsets.UTF_8), "text/srt; charset=utf-8")
        }
        return "http://$lanIp:$port/media/$token"
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        synchronized(registryLock) {
            registry.clear()
            relayUrlTokens.clear()
        }
    }

    private fun registerRelayInternal(
        lanIp: String,
        port: Int,
        url: String,
        headers: Map<String, String>,
        mimeType: String? = null,
    ): String {
        val cacheKey = "$url|${headers.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${it.value}" }}"
        val token = synchronized(registryLock) {
            val existing = relayUrlTokens[cacheKey]
            if (existing != null && registry.containsKey(existing)) {
                existing
            } else {
                val ext = DlnaLocalMediaHelper.extensionForUrl(url)
                val fresh = "${generateToken()}.$ext"
                registry[fresh] = Resource.HttpRelay(url, headers, mimeType ?: DlnaLocalMediaHelper.detectMimeType(url))
                relayUrlTokens[cacheKey] = fresh
                if (relayUrlTokens.size > MAX_ENTRIES) {
                    val firstKey = relayUrlTokens.keys.firstOrNull()
                    if (firstKey != null) relayUrlTokens.remove(firstKey)
                }
                fresh
            }
        }
        return "http://$lanIp:$port/media/$token"
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            socket.soTimeout = 15_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase(Locale.ROOT)
            val rawPath = parts[1].substringBefore('?')
            val reqHeaders = LinkedHashMap<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    reqHeaders[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                        line.substring(colon + 1).trim()
                }
            }
            if (method == "OPTIONS") {
                writeStatus(output, "204 No Content", "text/plain", 0L)
                return
            }
            if (method != "GET" && method != "HEAD") {
                writeSimpleError(output, "405 Method Not Allowed", "Method not allowed")
                return
            }
            if (!rawPath.startsWith("/media/")) {
                writeSimpleError(output, "404 Not Found", "Not found")
                return
            }
            val token = rawPath.removePrefix("/media/")
            val resource = synchronized(registryLock) { registry[token] }
            if (resource == null) {
                writeSimpleError(output, "404 Not Found", "Expired or unknown token")
                return
            }
            val headOnly = method == "HEAD"
            val rangeHeader = reqHeaders["range"]
            when (resource) {
                is Resource.LocalFile -> serveLocalFile(output, resource, rangeHeader, headOnly)
                is Resource.StaticBytes -> serveStaticBytes(output, resource, rangeHeader, headOnly)
                is Resource.HttpRelay -> serveHttpRelay(output, resource, rangeHeader, headOnly, reqHeaders["host"])
            }
        }
    }

    private fun serveLocalFile(
        output: OutputStream,
        resource: Resource.LocalFile,
        rangeHeader: String?,
        headOnly: Boolean,
    ) {
        val file = resource.file
        if (!file.exists() || !file.isFile) {
            writeSimpleError(output, "404 Not Found", "File missing")
            return
        }
        val total = file.length()
        when (val range = DlnaLocalMediaHelper.parseByteRange(rangeHeader, total)) {
            DlnaByteRange.Unsatisfiable -> {
                writeStatus(output, "416 Range Not Satisfiable", "text/plain", 0L, extra = mapOf("Content-Range" to "bytes */$total"))
            }
            DlnaByteRange.Full -> {
                writeStatus(output, "200 OK", resource.mimeType, total)
                if (!headOnly) streamFileSlice(file, 0L, total, output)
            }
            is DlnaByteRange.Partial -> {
                val len = range.endInclusive - range.start + 1L
                writeStatus(
                    output,
                    "206 Partial Content",
                    resource.mimeType,
                    len,
                    extra = mapOf("Content-Range" to "bytes ${range.start}-${range.endInclusive}/$total"),
                )
                if (!headOnly) streamFileSlice(file, range.start, len, output)
            }
        }
    }

    private fun serveStaticBytes(
        output: OutputStream,
        resource: Resource.StaticBytes,
        rangeHeader: String?,
        headOnly: Boolean,
    ) {
        val total = resource.bytes.size.toLong()
        when (val range = DlnaLocalMediaHelper.parseByteRange(rangeHeader, total)) {
            DlnaByteRange.Unsatisfiable -> {
                writeStatus(output, "416 Range Not Satisfiable", "text/plain", 0L, extra = mapOf("Content-Range" to "bytes */$total"))
            }
            DlnaByteRange.Full -> {
                writeStatus(output, "200 OK", resource.mimeType, total)
                if (!headOnly) {
                    output.write(resource.bytes)
                    output.flush()
                }
            }
            is DlnaByteRange.Partial -> {
                val len = (range.endInclusive - range.start + 1L).toInt()
                writeStatus(
                    output,
                    "206 Partial Content",
                    resource.mimeType,
                    len.toLong(),
                    extra = mapOf("Content-Range" to "bytes ${range.start}-${range.endInclusive}/$total"),
                )
                if (!headOnly) {
                    output.write(resource.bytes, range.start.toInt(), len)
                    output.flush()
                }
            }
        }
    }

    private fun serveHttpRelay(
        output: OutputStream,
        resource: Resource.HttpRelay,
        rangeHeader: String?,
        headOnly: Boolean,
        requestHostHeader: String?,
    ) {
        val reqBuilder = Request.Builder().url(resource.upstreamUrl)
        resource.headers.forEach { (k, v) ->
            if (!k.equals("Host", ignoreCase = true) && !k.equals("Range", ignoreCase = true)) {
                reqBuilder.header(k, v)
            }
        }
        if (!rangeHeader.isNullOrBlank()) reqBuilder.header("Range", rangeHeader)
        if (headOnly) reqBuilder.head() else reqBuilder.get()

        try {
            relayHttp.newCall(reqBuilder.build()).execute().use { resp ->
                val contentType = resp.header("Content-Type") ?: resource.mimeType
                val isPlaylist = resource.upstreamUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true) ||
                    contentType.contains("mpegurl", ignoreCase = true)
                if (isPlaylist && resp.isSuccessful && !headOnly) {
                    val bodyText = resp.body?.string().orEmpty()
                    val lanPort = serverSocket?.localPort ?: return
                    val hostAndPort = requestHostHeader?.takeIf { it.contains(':') }
                    val lanIp = hostAndPort?.substringBefore(':') ?: findLanIpv4Address() ?: "127.0.0.1"
                    val effectivePort = hostAndPort?.substringAfter(':')?.toIntOrNull() ?: lanPort
                    val rewritten = DlnaLocalMediaHelper.rewriteM3u8ForRelay(bodyText, resp.request.url.toString()) { childUrl ->
                        val needsChildProxy = resource.headers.isNotEmpty() ||
                            childUrl.startsWith("http://127.0.0.1", ignoreCase = true) ||
                            childUrl.startsWith("http://localhost", ignoreCase = true)
                        if (needsChildProxy) {
                            registerRelayInternal(lanIp, effectivePort, childUrl, resource.headers)
                        } else childUrl
                    }
                    val bytes = rewritten.toByteArray(Charsets.UTF_8)
                    writeStatus(output, "200 OK", "application/vnd.apple.mpegurl", bytes.size.toLong())
                    output.write(bytes)
                    output.flush()
                    return
                }
                val statusLine = "${resp.code} ${resp.message.ifBlank { if (resp.code == 206) "Partial Content" else "OK" }}"
                val extra = LinkedHashMap<String, String>()
                resp.header("Content-Range")?.let { extra["Content-Range"] = it }
                val len = resp.body?.contentLength()?.takeIf { it >= 0L }
                writeStatus(output, statusLine, contentType, len, extra)
                if (!headOnly) {
                    resp.body?.byteStream()?.use { stream ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val read = stream.read(buf)
                            if (read < 0) break
                            output.write(buf, 0, read)
                        }
                        output.flush()
                    }
                }
            }
        } catch (_: IOException) {
            runCatching { writeSimpleError(output, "502 Bad Gateway", "Upstream relay error") }
        }
    }

    private fun streamFileSlice(file: File, offset: Long, length: Long, output: OutputStream) {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            val buf = ByteArray(32 * 1024)
            var remaining = length
            while (remaining > 0L) {
                val read = raf.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (read < 0) break
                output.write(buf, 0, read)
                remaining -= read
            }
            output.flush()
        }
    }

    private fun writeStatus(
        output: OutputStream,
        status: String,
        contentType: String,
        contentLength: Long?,
        extra: Map<String, String> = emptyMap(),
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        if (contentLength != null && contentLength >= 0L) {
            sb.append("Content-Length: ").append(contentLength).append("\r\n")
        }
        sb.append("Accept-Ranges: bytes\r\n")
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n")
        sb.append("Access-Control-Allow-Headers: Range\r\n")
        sb.append("Connection: close\r\n")
        extra.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        output.flush()
    }

    private fun writeSimpleError(output: OutputStream, status: String, message: String) {
        val bytes = message.toByteArray(Charsets.UTF_8)
        writeStatus(output, status, "text/plain; charset=utf-8", bytes.size.toLong())
        output.write(bytes)
        output.flush()
    }

    private fun readAsciiLine(input: InputStream): String? {
        val out = ByteArrayOutputStream(128)
        var sawAny = false
        while (out.size() < 8192) {
            val b = input.read()
            if (b < 0) return if (sawAny) out.toString(Charsets.ISO_8859_1.name()) else null
            sawAny = true
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return out.toString(Charsets.ISO_8859_1.name())
    }

    private fun findLanIpv4Address(): String? {
        val candidates = ArrayList<Pair<String, String>>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        addr.hostAddress?.let { ip -> candidates += iface.name to ip }
                    }
                }
            }
        }
        return DlnaLocalMediaHelper.selectPreferredLanIpv4(candidates)
    }

    private fun generateToken(): String {
        val bytes = ByteArray(10)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
