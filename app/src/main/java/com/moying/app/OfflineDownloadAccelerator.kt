package com.moying.app

import android.os.SystemClock
import okhttp3.Call
import okhttp3.Response
import okio.BufferedSource
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * 统一的 OkHttp 持久连接响应句柄：
 * - 正常消费完响应体后调用 close()（不 cancel），底层 TCP/TLS 或 HTTP/2 连接自动归还 ConnectionPool 供下个分片 0ms 复用；
 * - 主动取消/暂停/大段截断或读流异常时调用 cancelAndClose()，立即打断阻塞 Socket 读取且不浪费带宽排空。
 */
internal class HttpMediaResponse(
    val call: Call,
    val response: Response,
) : Closeable {
    val code: Int get() = response.code
    val finalUrl: String get() = response.request.url.toString()
    val contentType: String get() = response.header("Content-Type").orEmpty()
    val contentEncoding: String get() = response.header("Content-Encoding").orEmpty()
    val contentLength: Long get() = response.body?.contentLength() ?: -1L
    fun header(name: String): String? = response.header(name)
    fun bodySource(): BufferedSource? = response.body?.source()

    override fun close() {
        runCatching { response.close() }
    }

    fun cancelAndClose() {
        runCatching { call.cancel() }
        runCatching { response.close() }
    }
}

/**
 * 按目标 Host 维度的 AIMD 自适应并发调控器：
 * - 正常稳定拉取时逐步攀升至档位上限（最高 16 路持久连接）；
 * - 用户在设置中上调并发档位时立即生效，不再受历史低档位残留拖累；
 * - 遇到 HTTP 429 / 503 立即阶梯降并发并尊重 Retry-After；偶发超时温和回退且不把主动取消误记为源站故障。
 */
internal class HostConcurrencyLimiter {
    private class HostState(initial: Int, var lastMode: DownloadConcurrencyMode) {
        var limit = initial
        var cleanSuccesses = 0
        var consecutiveTimeouts = 0
        var backoffUntilMs = 0L
        var throttled = false
    }

    private val states = ConcurrentHashMap<String, HostState>()

    fun hostOf(url: String): String =
        runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("").ifBlank { "default" }

    fun allowedConcurrency(host: String, mode: DownloadConcurrencyMode, foregroundBusy: Boolean): Int {
        if (foregroundBusy) return 1
        val state = states.computeIfAbsent(host) { HostState(mode.initialConcurrency, mode) }
        synchronized(state) {
            if (state.lastMode != mode) {
                state.lastMode = mode
                // 档位切换时立即同步目标初始并发（若未处于限流状态则直接抬升，不再停留在旧档位）。
                if (!state.throttled || mode.maxConcurrency < state.limit) {
                    state.limit = mode.initialConcurrency
                }
            }
            val now = SystemClock.elapsedRealtime()
            if (now < state.backoffUntilMs) return min(2, mode.maxConcurrency)
            if (state.limit > mode.maxConcurrency) state.limit = mode.maxConcurrency
            return state.limit.coerceIn(1, mode.maxConcurrency)
        }
    }

    fun isThrottled(host: String, mode: DownloadConcurrencyMode): Boolean {
        val state = states[host] ?: return false
        synchronized(state) {
            val now = SystemClock.elapsedRealtime()
            return now < state.backoffUntilMs || (state.throttled && state.limit < mode.initialConcurrency)
        }
    }

    fun onSuccess(host: String, mode: DownloadConcurrencyMode) {
        val state = states.computeIfAbsent(host) { HostState(mode.initialConcurrency, mode) }
        synchronized(state) {
            state.consecutiveTimeouts = 0
            if (state.limit < mode.maxConcurrency) {
                state.cleanSuccesses++
                if (state.cleanSuccesses >= 3) {
                    state.cleanSuccesses = 0
                    state.limit = (state.limit + 1).coerceAtMost(mode.maxConcurrency)
                    if (state.limit >= mode.initialConcurrency) state.throttled = false
                }
            } else {
                state.throttled = false
            }
        }
    }

    fun onThrottled(host: String, retryAfterSeconds: Long? = null) {
        val state = states.computeIfAbsent(host) { HostState(8, DownloadConcurrencyMode.ADAPTIVE) }
        synchronized(state) {
            state.cleanSuccesses = 0
            state.throttled = true
            state.limit = max(1, state.limit / 2)
            val waitMs = ((retryAfterSeconds ?: 2L).coerceIn(1L, 12L)) * 1_000L
            state.backoffUntilMs = max(state.backoffUntilMs, SystemClock.elapsedRealtime() + waitMs)
        }
    }

    fun onTimeout(host: String) {
        val state = states.computeIfAbsent(host) { HostState(8, DownloadConcurrencyMode.ADAPTIVE) }
        synchronized(state) {
            state.cleanSuccesses = 0
            state.consecutiveTimeouts++
            if (state.consecutiveTimeouts >= 3) {
                state.consecutiveTimeouts = 0
                state.throttled = true
                state.limit = max(2, (state.limit * 3) / 4)
                state.backoffUntilMs = max(state.backoffUntilMs, SystemClock.elapsedRealtime() + 1_500L)
            }
        }
    }
}

/** 离线实时下载测速器：跨多线程原子累计有效写入字节，采用 2 秒 EMA 平滑避免数字剧烈跳动。 */
internal class OfflineSpeedMeter {
    private val totalBytes = AtomicLong(0L)
    private var lastSampleBytes = 0L
    private var lastSampleAt = 0L
    private var emaBytesPerSecond = 0.0

    fun recordBytes(count: Long) {
        if (count > 0L) totalBytes.addAndGet(count)
    }

    @Synchronized
    fun sampleBytesPerSecond(): Long {
        val now = SystemClock.elapsedRealtime()
        val current = totalBytes.get()
        if (lastSampleAt == 0L) {
            lastSampleAt = now
            lastSampleBytes = current
            return 0L
        }
        val dt = now - lastSampleAt
        if (dt < 450L) return emaBytesPerSecond.toLong().coerceAtLeast(0L)
        val delta = (current - lastSampleBytes).coerceAtLeast(0L)
        val instant = (delta.toDouble() * 1_000.0) / dt.toDouble()
        val alpha = 1.0 - exp(-dt.toDouble() / 2_000.0)
        emaBytesPerSecond = if (emaBytesPerSecond <= 1.0 && instant > 0.0) {
            instant
        } else {
            emaBytesPerSecond + alpha * (instant - emaBytesPerSecond)
        }
        if (emaBytesPerSecond < 512.0 && delta == 0L) emaBytesPerSecond = 0.0
        lastSampleAt = now
        lastSampleBytes = current
        return emaBytesPerSecond.toLong().coerceAtLeast(0L)
    }

    @Synchronized
    fun reset() {
        totalBytes.set(0L)
        lastSampleBytes = 0L
        lastSampleAt = 0L
        emaBytesPerSecond = 0.0
    }
}

/**
 * 持久化分段索引快照：保存在 `<entryId>.parts` 中，用于 IDM 多分段下载断点续传与连续前缀计算。
 */
internal data class SegmentedPartsSnapshot(
    val totalLength: Long,
    val validator: String,
    val mime: String,
    val resolvedUrl: String,
    /** 已完成区间列表，每项为 [start, endExclusive)，保证互不重叠且按 start 升序。 */
    val completedSpans: List<Pair<Long, Long>>,
) {
    val contiguousPrefix: Long
        get() {
            var prefix = 0L
            for ((s, e) in completedSpans) {
                if (s <= prefix && e > prefix) prefix = e
                else if (s > prefix) break
            }
            return prefix.coerceIn(0L, totalLength)
        }

    val downloadedBytes: Long
        get() = completedSpans.sumOf { (s, e) -> (e - s).coerceAtLeast(0L) }.coerceIn(0L, totalLength)

    val isComplete: Boolean
        get() = totalLength > 0L && contiguousPrefix == totalLength

    companion object {
        fun mergeSpans(raw: List<Pair<Long, Long>>, totalLength: Long): List<Pair<Long, Long>> {
            val cleaned = raw.mapNotNull { (s, e) ->
                val cs = s.coerceIn(0L, totalLength)
                val ce = e.coerceIn(0L, totalLength)
                if (ce > cs) cs to ce else null
            }.sortedBy { it.first }
            if (cleaned.isEmpty()) return emptyList()
            val merged = ArrayList<Pair<Long, Long>>(cleaned.size)
            var curStart = cleaned[0].first
            var curEnd = cleaned[0].second
            for (i in 1 until cleaned.size) {
                val (ns, ne) = cleaned[i]
                if (ns <= curEnd) {
                    if (ne > curEnd) curEnd = ne
                } else {
                    merged += curStart to curEnd
                    curStart = ns
                    curEnd = ne
                }
            }
            merged += curStart to curEnd
            return merged
        }

        fun read(file: File): SegmentedPartsSnapshot? {
            if (!file.isFile) return null
            return runCatching {
                val props = Properties().apply { file.inputStream().use { load(it) } }
                if (props.getProperty("version") != "1") return@runCatching null
                val totalLength = props.getProperty("length")?.toLongOrNull() ?: return@runCatching null
                if (totalLength <= 0L) return@runCatching null
                val validator = props.getProperty("validator").orEmpty()
                if (validator.isBlank()) return@runCatching null
                val mime = props.getProperty("mime").orEmpty().ifBlank { "application/octet-stream" }
                val resolvedUrl = props.getProperty("resolvedUrl").orEmpty()
                val spansRaw = props.getProperty("spans").orEmpty()
                val spans = if (spansRaw.isBlank()) emptyList() else spansRaw.split(';').mapNotNull { token ->
                    val sep = token.indexOf('-')
                    if (sep <= 0) return@mapNotNull null
                    val s = token.substring(0, sep).toLongOrNull() ?: return@mapNotNull null
                    val e = token.substring(sep + 1).toLongOrNull() ?: return@mapNotNull null
                    if (e > s) s to e else null
                }
                SegmentedPartsSnapshot(totalLength, validator, mime, resolvedUrl, mergeSpans(spans, totalLength))
            }.getOrNull()
        }

        fun writeAtomic(file: File, snapshot: SegmentedPartsSnapshot) {
            val props = Properties().apply {
                setProperty("version", "1")
                setProperty("length", snapshot.totalLength.toString())
                setProperty("validator", snapshot.validator)
                setProperty("mime", snapshot.mime)
                if (snapshot.resolvedUrl.isNotBlank()) setProperty("resolvedUrl", snapshot.resolvedUrl)
                setProperty("spans", snapshot.completedSpans.joinToString(";") { "${it.first}-${it.second}" })
            }
            val tmp = File(file.parentFile, file.name + ".tmp")
            try {
                tmp.outputStream().use { props.store(it, null) }
                if (!tmp.renameTo(file)) throw IOException("Failed to persist parts file")
            } finally {
                tmp.delete()
            }
        }
    }
}

/**
 * IDM 级多 Range 动态分段下载器（基于 OkHttp 4.12 持久连接池）：
 * - 206 + 大文件（>= 4 MiB）自动启用；
 * - 最高 16 路并发 Range 请求，经 FileChannel.write(buf, offset) 原地零合并落盘；
 * - 空闲 worker 自动对半切分最慢剩余分段（Work-Stealing，两半均 >= 512 KiB）；
 * - 实时推进连续前缀（供播放器无损读）与总并集字节（供进度条与 MB/s 测速）；
 * - 随时暂停/强杀后可基于 `.parts` 精准断点续传；不满足条件时优雅返回 FALLBACK 走原单连接路径。
 */
internal object SegmentedRangeDownloader {
    const val MinSegmentedBytes = 4L * 1_024L * 1_024L
    const val MinSplitPieceBytes = 512L * 1_024L
    private const val BufferSize = 128 * 1_024
    private const val CheckpointIntervalMs = 1_500L
    private const val CleanCloseTailBytes = 64L * 1_024L

    enum class Outcome {
        COMPLETED,
        PAUSED_OR_CANCELLED,
        FALLBACK_SINGLE,
        FAILED_RETRYABLE,
        FAILED_TERMINAL,
    }

    data class RunResult(
        val outcome: Outcome,
        val errorMessage: String? = null,
    )

    private class SegmentTask(
        val start: Long,
        @Volatile var cursor: Long,
        @Volatile var endExclusive: Long,
        var claimed: Boolean = false,
    ) {
        val remaining: Long get() = (endExclusive - cursor).coerceAtLeast(0L)
    }

    private data class ProbeInfo(
        val totalLength: Long,
        val validator: String,
        val httpIfRange: String?,
        val mime: String,
        val resolvedUrl: String,
    ) {
        /** 仅当源站返回强 ETag 或 Last-Modified 时允许跨重启/暂停安全断点续传，防止同 URL 换等长新文件拼坏数据。 */
        val hasReliableValidator: Boolean get() = !httpIfRange.isNullOrBlank()
    }

    private const val UnverifiedValidator = "unverified"
    private val ContentRangeRegex = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)

    fun run(
        targetFile: File,
        partsFile: File,
        existingPrefix: Long,
        existingValidator: String?,
        existingLength: Long,
        pool: ExecutorService,
        limiter: HostConcurrencyLimiter,
        concurrencyMode: () -> DownloadConcurrencyMode,
        foregroundBusy: () -> Boolean,
        shouldContinue: () -> Boolean,
        hasDiskSpace: (Long) -> Boolean,
        openRange: (start: Long, endInclusive: Long, ifRange: String?) -> HttpMediaResponse,
        onPrepared: (totalLength: Long, mime: String, validator: String?, resolvedUrl: String, contiguousPrefix: Long, downloadedBytes: Long) -> Unit,
        onProgress: (contiguousPrefix: Long, totalDownloaded: Long, totalLength: Long, mime: String, validator: String?, activeWorkers: Int, host: String) -> Unit,
        onBytesWritten: (Long) -> Unit,
        onCallEnded: (Call) -> Unit,
    ): RunResult {
        if (!shouldContinue()) return RunResult(Outcome.PAUSED_OR_CANCELLED)
        // 1. 极轻 1 字节探测：确认 206 Partial Content + 明确总长 + 非网页/非清单，读完 1 字节直接归还暖连接。
        val probe = probeRangeCapability(
            openRange = openRange,
            onCallEnded = onCallEnded,
        ) ?: return RunResult(Outcome.FALLBACK_SINGLE)

        // 源站未返回强 ETag / Last-Modified 时绝不启用多 Range 并行分段，直接回退单流从零下载，彻底杜绝等长换版拼坏文件。
        if (probe.totalLength < MinSegmentedBytes || !probe.hasReliableValidator) {
            return RunResult(Outcome.FALLBACK_SINGLE)
        }

        // 2. 先严格校验版本标识并合并有效断点。
        val targetLenOnDisk = if (targetFile.isFile) targetFile.length() else 0L
        val priorParts = SegmentedPartsSnapshot.read(partsFile)?.takeIf {
            it.totalLength == probe.totalLength &&
                it.validator == probe.httpIfRange &&
                targetLenOnDisk == probe.totalLength
        }
        val initialCompleted = when {
            priorParts != null -> priorParts.completedSpans
            existingPrefix in 1L..probe.totalLength &&
                existingValidator == probe.httpIfRange &&
                targetLenOnDisk >= existingPrefix &&
                (existingPrefix < probe.totalLength || targetLenOnDisk == probe.totalLength) &&
                (existingLength < 0L || existingLength == probe.totalLength) ->
                listOf(0L to existingPrefix)
            else -> emptyList()
        }

        val initialSnap = SegmentedPartsSnapshot(
            totalLength = probe.totalLength,
            validator = probe.validator,
            mime = probe.mime,
            resolvedUrl = probe.resolvedUrl,
            completedSpans = SegmentedPartsSnapshot.mergeSpans(initialCompleted, probe.totalLength),
        )
        val host = limiter.hostOf(probe.resolvedUrl)
        if (initialSnap.isComplete && targetLenOnDisk == probe.totalLength) {
            // 保留 .parts 直到上层原子提交主元数据 complete=true 后再由上层删除，防止完成瞬间强杀丢进度。
            onProgress(probe.totalLength, probe.totalLength, probe.totalLength, probe.mime, probe.httpIfRange, 0, host)
            return RunResult(Outcome.COMPLETED)
        }

        // 3. 按全部有效区间合并后的实际缺口检查可用磁盘空间，避免已有高比例非连续分段时误判空间不足。
        val missingBytes = (probe.totalLength - initialSnap.downloadedBytes).coerceAtLeast(0L)
        if (!hasDiskSpace(missingBytes)) {
            return RunResult(Outcome.FAILED_TERMINAL, "存储空间不足，释放空间后可重试")
        }

        // 计算所有未下载缺口，并按初始并发度拆分为前段优先的互不重叠区间。
        val gaps = computeGaps(initialSnap.completedSpans, probe.totalLength)
        if (gaps.isEmpty()) {
            partsFile.delete()
            return RunResult(Outcome.FALLBACK_SINGLE)
        }

        val initialWorkers = limiter.allowedConcurrency(host, concurrencyMode(), foregroundBusy())
            .coerceIn(2, 16)
        val tasks = ArrayList<SegmentTask>()
        val initialSegments = partitionGaps(gaps, initialWorkers)
        for ((s, e) in initialSegments) {
            tasks += SegmentTask(start = s, cursor = s, endExclusive = e, claimed = false)
        }

        // 先原子落盘稀疏模式 .parts 与主元数据（.properties），再预分配文件并启动写线程，强杀重启绝不丢进度。
        runCatching { SegmentedPartsSnapshot.writeAtomic(partsFile, initialSnap) }
            .onFailure { return RunResult(Outcome.FALLBACK_SINGLE) }
        onPrepared(
            probe.totalLength,
            probe.mime,
            probe.httpIfRange,
            probe.resolvedUrl,
            initialSnap.contiguousPrefix,
            initialSnap.downloadedBytes,
        )

        val lock = Any()
        val completedMutable = initialSnap.completedSpans.toMutableList()
        val fatalFallback = AtomicBoolean(false)
        val fatalTerminalError = AtomicBoolean(false)
        var terminalMessage: String? = null
        val retryableFailureCount = AtomicInteger(0)
        val activeWorkers = AtomicInteger(0)
        val stopSignal = AtomicBoolean(false)
        val lastCheckpointAt = AtomicLong(SystemClock.elapsedRealtime())

        fun snapshotLocked(): SegmentedPartsSnapshot {
            val allDone = ArrayList<Pair<Long, Long>>(completedMutable.size + tasks.size)
            allDone.addAll(completedMutable)
            for (t in tasks) {
                if (t.cursor > t.start) allDone += t.start to t.cursor
            }
            return SegmentedPartsSnapshot(
                totalLength = probe.totalLength,
                validator = probe.validator,
                mime = probe.mime,
                resolvedUrl = probe.resolvedUrl,
                completedSpans = SegmentedPartsSnapshot.mergeSpans(allDone, probe.totalLength),
            )
        }

        fun claimNextTask(): SegmentTask? = synchronized(lock) {
            // 优先按顺序认领最靠前的未认领分段（利于前段连续前缀快速推进）。
            val pending = tasks.firstOrNull { !it.claimed && it.remaining > 0L }
            if (pending != null) {
                pending.claimed = true
                return@synchronized pending
            }
            // IDM 动态对半切分（Work-Stealing）：挑剩余字节最长的在途分段，从后半段劈出一半接力！
            val donor = tasks.filter { it.claimed && it.remaining >= MinSplitPieceBytes * 2L }
                .maxByOrNull { it.remaining } ?: return@synchronized null
            val splitAt = donor.cursor + (donor.remaining / 2L)
            val stolenEnd = donor.endExclusive
            if (splitAt <= donor.cursor || stolenEnd - splitAt < MinSplitPieceBytes) return@synchronized null
            donor.endExclusive = splitAt
            val stolen = SegmentTask(start = splitAt, cursor = splitAt, endExclusive = stolenEnd, claimed = true)
            tasks += stolen
            stolen
        }

        val raf = try {
            RandomAccessFile(targetFile, "rw").also { file ->
                if (file.length() != probe.totalLength) file.setLength(probe.totalLength)
            }
        } catch (_: IOException) {
            return RunResult(Outcome.FAILED_TERMINAL, "无法创建离线缓存文件，请检查存储空间")
        }

        val channel: FileChannel = raf.channel
        val workerCount = concurrencyMode().maxConcurrency.coerceIn(2, 16)
        val doneLatch = CountDownLatch(workerCount)

        try {
            val initContiguous = initialSnap.contiguousPrefix
            onProgress(initContiguous, initialSnap.downloadedBytes, probe.totalLength, probe.mime, probe.httpIfRange, 0, host)

            for (workerIndex in 0 until workerCount) {
                pool.execute {
                    try {
                        val buffer = ByteArray(BufferSize)
                        while (!stopSignal.get() && shouldContinue()) {
                            // 动态遵循 Host AIMD 并发上限与前台播放让路策略。
                            val allowed = limiter.allowedConcurrency(host, concurrencyMode(), foregroundBusy())
                            if (workerIndex >= allowed) {
                                val anyLeft = synchronized(lock) { tasks.any { it.remaining > 0L } }
                                if (!anyLeft) break
                                Thread.sleep(200L)
                                continue
                            }

                            val task = claimNextTask() ?: break
                            activeWorkers.incrementAndGet()
                            var stream: HttpMediaResponse? = null
                            var completedCleanly = false
                            var reuseSocket = false
                            try {
                                val reqStart = task.cursor
                                val reqEnd = task.endExclusive - 1L
                                if (reqEnd < reqStart) {
                                    completedCleanly = true
                                    continue
                                }
                                stream = openRange(reqStart, reqEnd, probe.httpIfRange)
                                val respHost = limiter.hostOf(stream.finalUrl).ifBlank { host }
                                if (stopSignal.get() || !shouldContinue()) break

                                val status = stream.code
                                if (status == 429 || status == 503) {
                                    val retryAfter = stream.header("Retry-After")?.toLongOrNull()
                                    limiter.onThrottled(respHost, retryAfter)
                                    reuseSocket = true
                                    synchronized(lock) { task.claimed = false }
                                    Thread.sleep(500L)
                                    continue
                                }
                                if (status == 401 || status == 403 || status == 404 || status == 410) {
                                    reuseSocket = true
                                    synchronized(lock) {
                                        terminalMessage = "片源拒绝或已失效（HTTP $status），请刷新片源或换线路"
                                        fatalTerminalError.set(true)
                                        stopSignal.set(true)
                                    }
                                    break
                                }
                                val respValidator = strongValidator(stream)
                                val validatorChanged = probe.httpIfRange != null && respValidator != null && respValidator != probe.httpIfRange
                                val encoding = stream.contentEncoding.trim()
                                val badEncoding = encoding.isNotEmpty() && !encoding.equals("identity", ignoreCase = true)
                                if (status != 206 || validatorChanged || badEncoding) {
                                    fatalFallback.set(true)
                                    stopSignal.set(true)
                                    break
                                }
                                val cr = ContentRangeRegex.matchEntire(stream.header("Content-Range").orEmpty().trim())
                                val crStart = cr?.groupValues?.get(1)?.toLongOrNull()
                                val crEnd = cr?.groupValues?.get(2)?.toLongOrNull()
                                val crTotal = cr?.groupValues?.get(3)?.toLongOrNull()
                                if (crStart != reqStart || crEnd == null || crEnd < reqStart || crTotal != probe.totalLength) {
                                    fatalFallback.set(true)
                                    stopSignal.set(true)
                                    break
                                }

                                val source = stream.bodySource() ?: throw IOException("Empty range body")
                                while (!stopSignal.get() && shouldContinue()) {
                                    val limitEnd = min(task.endExclusive, crEnd + 1L)
                                    val left = limitEnd - task.cursor
                                    if (left <= 0L) break
                                    val toRead = min(buffer.size.toLong(), left).toInt()
                                    val read = source.read(buffer, 0, toRead)
                                    if (read < 0) break
                                    if (read == 0) continue

                                    val writeOffset = task.cursor
                                    val byteBuf = ByteBuffer.wrap(buffer, 0, read)
                                    var pos = writeOffset
                                    while (byteBuf.hasRemaining()) {
                                        val written = channel.write(byteBuf, pos)
                                        if (written <= 0) throw IOException("Short channel write")
                                        pos += written
                                    }
                                    val nextCursor = writeOffset + read
                                    var snapToReport: SegmentedPartsSnapshot? = null
                                    var shouldSaveParts = false
                                    synchronized(lock) {
                                        task.cursor = nextCursor
                                        val now = SystemClock.elapsedRealtime()
                                        if (now - lastCheckpointAt.get() >= CheckpointIntervalMs) {
                                            lastCheckpointAt.set(now)
                                            shouldSaveParts = true
                                            snapToReport = snapshotLocked()
                                        }
                                    }
                                    onBytesWritten(read.toLong())
                                    if (shouldSaveParts && snapToReport != null) {
                                        val snap = snapToReport!!
                                        runCatching { SegmentedPartsSnapshot.writeAtomic(partsFile, snap) }
                                        onProgress(
                                            snap.contiguousPrefix,
                                            snap.downloadedBytes,
                                            probe.totalLength,
                                            probe.mime,
                                            probe.httpIfRange,
                                            activeWorkers.get(),
                                            respHost,
                                        )
                                    }
                                }

                                // 仅当完整消费响应体或仅剩极短尾字节时归还暖连接；被 Work-Stealing 大幅截断时直接 cancel 止损。
                                val unreadUpstream = (crEnd + 1L) - task.cursor
                                if (unreadUpstream <= CleanCloseTailBytes) {
                                    reuseSocket = true
                                }

                                if (task.cursor >= task.endExclusive) {
                                    completedCleanly = true
                                    limiter.onSuccess(respHost, concurrencyMode())
                                    synchronized(lock) {
                                        completedMutable += task.start to task.cursor
                                        tasks.remove(task)
                                    }
                                } else {
                                    synchronized(lock) {
                                        if (task.cursor > task.start) completedMutable += task.start to task.cursor
                                        tasks.remove(task)
                                        if (task.cursor < task.endExclusive) {
                                            tasks += SegmentTask(task.cursor, task.cursor, task.endExclusive, claimed = false)
                                        }
                                    }
                                    if (!stopSignal.get() && shouldContinue() && !stream.call.isCanceled()) {
                                        limiter.onTimeout(respHost)
                                        if (retryableFailureCount.incrementAndGet() >= 16) {
                                            stopSignal.set(true)
                                        }
                                    }
                                }
                            } catch (_: Exception) {
                                synchronized(lock) {
                                    if (task.cursor > task.start) completedMutable += task.start to task.cursor
                                    tasks.remove(task)
                                    if (task.cursor < task.endExclusive) {
                                        tasks += SegmentTask(task.cursor, task.cursor, task.endExclusive, claimed = false)
                                    }
                                }
                                val intentionalCancel = stopSignal.get() || !shouldContinue() || stream?.call?.isCanceled() == true
                                if (!intentionalCancel) {
                                    limiter.onTimeout(host)
                                    if (retryableFailureCount.incrementAndGet() >= 16) {
                                        stopSignal.set(true)
                                    } else {
                                        runCatching { Thread.sleep(300L) }
                                    }
                                }
                            } finally {
                                stream?.let { res ->
                                    if (reuseSocket && !stopSignal.get() && shouldContinue()) res.close()
                                    else res.cancelAndClose()
                                    onCallEnded(res.call)
                                }
                                activeWorkers.decrementAndGet()
                                if (completedCleanly) {
                                    val snap = synchronized(lock) { snapshotLocked() }
                                    onProgress(
                                        snap.contiguousPrefix,
                                        snap.downloadedBytes,
                                        probe.totalLength,
                                        probe.mime,
                                        probe.httpIfRange,
                                        activeWorkers.get(),
                                        host,
                                    )
                                }
                            }
                        }
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }

            doneLatch.await()
            val finalSnap = synchronized(lock) { snapshotLocked() }
            runCatching { channel.force(false) }

            return when {
                fatalTerminalError.get() -> {
                    runCatching { SegmentedPartsSnapshot.writeAtomic(partsFile, finalSnap) }
                    RunResult(Outcome.FAILED_TERMINAL, terminalMessage ?: "片源下载失败，请换线路")
                }
                fatalFallback.get() -> {
                    runCatching { SegmentedPartsSnapshot.writeAtomic(partsFile, finalSnap) }
                    onProgress(finalSnap.contiguousPrefix, finalSnap.downloadedBytes, probe.totalLength, probe.mime, probe.httpIfRange, 0, host)
                    RunResult(Outcome.FALLBACK_SINGLE)
                }
                finalSnap.isComplete && targetFile.length() == probe.totalLength -> {
                    runCatching { channel.force(true) }
                    // 先持久化完整分段快照，不在此处删除 .parts；由调用方在 saveInfo(complete=true) 落盘后再清理。
                    runCatching { SegmentedPartsSnapshot.writeAtomic(partsFile, finalSnap) }
                    onProgress(probe.totalLength, probe.totalLength, probe.totalLength, probe.mime, probe.httpIfRange, 0, host)
                    RunResult(Outcome.COMPLETED)
                }
                !shouldContinue() -> {
                    runCatching { SegmentedPartsSnapshot.writeAtomic(partsFile, finalSnap) }
                    onProgress(finalSnap.contiguousPrefix, finalSnap.downloadedBytes, probe.totalLength, probe.mime, probe.httpIfRange, 0, host)
                    RunResult(Outcome.PAUSED_OR_CANCELLED)
                }
                else -> {
                    runCatching { SegmentedPartsSnapshot.writeAtomic(partsFile, finalSnap) }
                    onProgress(finalSnap.contiguousPrefix, finalSnap.downloadedBytes, probe.totalLength, probe.mime, probe.httpIfRange, 0, host)
                    RunResult(Outcome.FAILED_RETRYABLE, "多线程传输暂时中断，已保留断点进度")
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            stopSignal.set(true)
            val snap = synchronized(lock) { snapshotLocked() }
            runCatching { channel.force(false) }
            runCatching { SegmentedPartsSnapshot.writeAtomic(partsFile, snap) }
            return RunResult(Outcome.PAUSED_OR_CANCELLED)
        } finally {
            runCatching { channel.close() }
            runCatching { raf.close() }
        }
    }

    private fun probeRangeCapability(
        openRange: (start: Long, endInclusive: Long, ifRange: String?) -> HttpMediaResponse,
        onCallEnded: (Call) -> Unit,
    ): ProbeInfo? {
        var stream: HttpMediaResponse? = null
        var reuseSocket = false
        return try {
            stream = openRange(0L, 0L, null)
            if (stream.code != 206) return null
            val mime = stream.contentType.substringBefore(';').trim()
            if (mime.equals("text/html", true) || mime.contains("json", true) || mime.contains("mpegurl", true)) return null
            val encoding = stream.contentEncoding.trim()
            if (encoding.isNotEmpty() && !encoding.equals("identity", ignoreCase = true)) return null
            val cr = ContentRangeRegex.matchEntire(stream.header("Content-Range").orEmpty().trim()) ?: return null
            val start = cr.groupValues[1].toLongOrNull() ?: return null
            val end = cr.groupValues[2].toLongOrNull() ?: return null
            val total = cr.groupValues[3].toLongOrNull() ?: return null
            if (start != 0L || end != 0L || total < MinSegmentedBytes) return null
            val httpIfRange = strongValidator(stream)
            val validator = httpIfRange ?: UnverifiedValidator
            val source = stream.bodySource() ?: return null
            val one = ByteArray(1)
            val read = source.read(one)
            if (read != 1) return null
            val firstByte = one[0].toInt() and 0xFF
            if (firstByte == '#'.code || firstByte == '<'.code) return null
            // 1 字节响应已消费完毕，归还暖连接给后续并发 worker 复用。
            reuseSocket = true
            ProbeInfo(total, validator, httpIfRange, mime.ifBlank { "video/mp4" }, stream.finalUrl)
        } catch (_: Exception) {
            null
        } finally {
            stream?.let { res ->
                if (reuseSocket) res.close() else res.cancelAndClose()
                onCallEnded(res.call)
            }
        }
    }

    private fun strongValidator(stream: HttpMediaResponse): String? {
        val etag = stream.header("ETag")?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("W/") }
        if (etag != null) return etag
        return stream.header("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun computeGaps(completed: List<Pair<Long, Long>>, totalLength: Long): List<Pair<Long, Long>> {
        val gaps = ArrayList<Pair<Long, Long>>()
        var cursor = 0L
        for ((s, e) in completed) {
            if (s > cursor) gaps += cursor to s
            if (e > cursor) cursor = e
        }
        if (cursor < totalLength) gaps += cursor to totalLength
        return gaps
    }

    private fun partitionGaps(gaps: List<Pair<Long, Long>>, targetParts: Int): List<Pair<Long, Long>> {
        val totalGap = gaps.sumOf { it.second - it.first }
        if (totalGap <= MinSplitPieceBytes * 2L || targetParts <= 1) return gaps
        val desiredChunk = max(MinSplitPieceBytes, (totalGap + targetParts - 1) / targetParts)
        val result = ArrayList<Pair<Long, Long>>()
        for ((start, end) in gaps) {
            var pos = start
            while (pos < end) {
                val next = if (end - pos < desiredChunk + MinSplitPieceBytes) end else pos + desiredChunk
                result += pos to next
                pos = next
            }
        }
        return result
    }
}
