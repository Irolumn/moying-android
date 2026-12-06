package com.moying.app

import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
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
 * 按目标 Host 维度的 AIMD 自适应并发调控器：
 * - 正常稳定拉取时逐步恢复至档位上限（4/8 路）；
 * - 遇到 HTTP 429 / 503 或连续超时立即阶梯降并发（8 -> 4 -> 2 -> 1），并尊重 Retry-After；
 * - 避免盲目满并发触发免费 CDN 防刷封锁。
 */
internal class HostConcurrencyLimiter {
    private class HostState(initial: Int) {
        var limit = initial
        var cleanSuccesses = 0
        var consecutiveTimeouts = 0
        var backoffUntilMs = 0L
    }

    private val states = ConcurrentHashMap<String, HostState>()

    fun hostOf(url: String): String =
        runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("").ifBlank { "default" }

    fun allowedConcurrency(host: String, mode: DownloadConcurrencyMode, foregroundBusy: Boolean): Int {
        if (foregroundBusy) return 1
        val state = states.computeIfAbsent(host) { HostState(mode.initialConcurrency) }
        synchronized(state) {
            val now = SystemClock.elapsedRealtime()
            if (now < state.backoffUntilMs) return 1
            if (state.limit > mode.maxConcurrency) state.limit = mode.maxConcurrency
            return state.limit.coerceIn(1, mode.maxConcurrency)
        }
    }

    fun onSuccess(host: String, mode: DownloadConcurrencyMode) {
        val state = states.computeIfAbsent(host) { HostState(mode.initialConcurrency) }
        synchronized(state) {
            state.consecutiveTimeouts = 0
            if (state.limit < mode.maxConcurrency) {
                state.cleanSuccesses++
                if (state.cleanSuccesses >= 4) {
                    state.cleanSuccesses = 0
                    state.limit = (state.limit + 1).coerceAtMost(mode.maxConcurrency)
                }
            }
        }
    }

    fun onThrottled(host: String, retryAfterSeconds: Long? = null) {
        val state = states.computeIfAbsent(host) { HostState(4) }
        synchronized(state) {
            state.cleanSuccesses = 0
            state.limit = max(1, state.limit / 2)
            val waitMs = ((retryAfterSeconds ?: 3L).coerceIn(1L, 15L)) * 1_000L
            state.backoffUntilMs = max(state.backoffUntilMs, SystemClock.elapsedRealtime() + waitMs)
        }
    }

    fun onTimeout(host: String) {
        val state = states.computeIfAbsent(host) { HostState(4) }
        synchronized(state) {
            state.cleanSuccesses = 0
            state.consecutiveTimeouts++
            if (state.consecutiveTimeouts >= 2) {
                state.consecutiveTimeouts = 0
                state.limit = max(1, state.limit / 2)
                state.backoffUntilMs = max(state.backoffUntilMs, SystemClock.elapsedRealtime() + 2_000L)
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
 * IDM 级多 Range 动态分段下载器：
 * - 206 + 强校验器（ETag / Last-Modified）+ 大文件（>= 6 MiB）自动启用；
 * - 4~8 路并发 Range 请求，经 FileChannel.write(buf, offset) 原地零合并落盘；
 * - 空闲 worker 自动对半切分最慢剩余分段（Work-Stealing，两半均 >= 1 MiB）；
 * - 实时推进连续前缀（供播放器无损读）与总并集字节（供进度条与 MB/s 测速）；
 * - 随时暂停/强杀后可基于 `.parts` 精准断点续传；不满足条件时优雅返回 FALLBACK 走原单连接路径。
 */
internal object SegmentedRangeDownloader {
    const val MinSegmentedBytes = 4L * 1_024L * 1_024L
    const val MinSplitPieceBytes = 512L * 1_024L
    private const val BufferSize = 64 * 1_024
    private const val CheckpointIntervalMs = 1_500L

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
    )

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
        openRange: (start: Long, endInclusive: Long, ifRange: String?) -> HttpURLConnection,
        onProgress: (contiguousPrefix: Long, totalDownloaded: Long, totalLength: Long, mime: String, validator: String, activeWorkers: Int) -> Unit,
        onBytesWritten: (Long) -> Unit,
        onRegisterConnection: (HttpURLConnection) -> Unit,
        onUnregisterConnection: (HttpURLConnection) -> Unit,
    ): RunResult {
        if (!shouldContinue()) return RunResult(Outcome.PAUSED_OR_CANCELLED)
        // 1. 极轻 1 字节探测：确认 206 Partial Content + 明确总长 + 强校验器 + 非网页/非清单。
        val probe = probeRangeCapability(
            openRange = openRange,
            onRegisterConnection = onRegisterConnection,
            onUnregisterConnection = onUnregisterConnection,
        ) ?: return RunResult(Outcome.FALLBACK_SINGLE)

        if (probe.totalLength < MinSegmentedBytes) return RunResult(Outcome.FALLBACK_SINGLE)
        if (!hasDiskSpace(probe.totalLength - existingPrefix.coerceAtLeast(0L))) {
            return RunResult(Outcome.FAILED_TERMINAL, "存储空间不足，释放空间后可重试")
        }

        // 2. 合并已有断点（优先读取 .parts，若首次切换则承接已有顺序前缀 [0, existingPrefix)）。
        val priorParts = SegmentedPartsSnapshot.read(partsFile)?.takeIf {
            it.totalLength == probe.totalLength && it.validator == probe.validator
        }
        val initialCompleted = when {
            priorParts != null -> priorParts.completedSpans
            existingPrefix in 1L until probe.totalLength &&
                (existingValidator == null || existingValidator == probe.validator) &&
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
        if (initialSnap.isComplete && targetFile.length() == probe.totalLength) {
            partsFile.delete()
            onProgress(probe.totalLength, probe.totalLength, probe.totalLength, probe.mime, probe.validator, 0)
            return RunResult(Outcome.COMPLETED)
        }

        // 计算所有未下载缺口，并按初始并发度拆分为前段优先的互不重叠区间。
        val gaps = computeGaps(initialSnap.completedSpans, probe.totalLength)
        if (gaps.isEmpty()) {
            partsFile.delete()
            return RunResult(Outcome.FALLBACK_SINGLE)
        }

        val host = limiter.hostOf(probe.resolvedUrl)
        val initialWorkers = limiter.allowedConcurrency(host, concurrencyMode(), foregroundBusy())
            .coerceIn(2, 12)
        val tasks = ArrayList<SegmentTask>()
        val initialSegments = partitionGaps(gaps, initialWorkers)
        for ((s, e) in initialSegments) {
            tasks += SegmentTask(start = s, cursor = s, endExclusive = e, claimed = false)
        }

        // 先落盘稀疏模式 .parts，再打开 RandomAccessFile 并行原地写入，确保强杀后恢复逻辑绝不把稀疏洞当有效前缀。
        runCatching { SegmentedPartsSnapshot.writeAtomic(partsFile, initialSnap) }
            .onFailure { return RunResult(Outcome.FALLBACK_SINGLE) }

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
        val workerCount = concurrencyMode().maxConcurrency.coerceIn(2, 12)
        val doneLatch = CountDownLatch(workerCount)

        try {
            val initContiguous = initialSnap.contiguousPrefix
            onProgress(initContiguous, initialSnap.downloadedBytes, probe.totalLength, probe.mime, probe.validator, 0)

            for (workerIndex in 0 until workerCount) {
                pool.execute {
                    try {
                        val buffer = ByteArray(BufferSize)
                        while (!stopSignal.get() && shouldContinue()) {
                            // 动态遵循 Host AIMD 并发上限与前台播放让路策略。
                            val allowed = limiter.allowedConcurrency(host, concurrencyMode(), foregroundBusy())
                            if (workerIndex >= allowed) {
                                // 如果所有任务已完成则直接退出；否则短暂退让等待配额回升。
                                val anyLeft = synchronized(lock) { tasks.any { it.remaining > 0L } }
                                if (!anyLeft) break
                                Thread.sleep(250L)
                                continue
                            }

                            val task = claimNextTask() ?: break
                            activeWorkers.incrementAndGet()
                            var conn: HttpURLConnection? = null
                            var completedCleanly = false
                            try {
                                val reqStart = task.cursor
                                val reqEnd = task.endExclusive - 1L
                                if (reqEnd < reqStart) {
                                    completedCleanly = true
                                    continue
                                }
                                conn = openRange(reqStart, reqEnd, probe.httpIfRange)
                                onRegisterConnection(conn)
                                if (stopSignal.get() || !shouldContinue()) break

                                val status = conn.responseCode
                                if (status == 429 || status == 503) {
                                    val retryAfter = conn.getHeaderField("Retry-After")?.toLongOrNull()
                                    limiter.onThrottled(host, retryAfter)
                                    drainErrorStream(conn)
                                    synchronized(lock) { task.claimed = false }
                                    Thread.sleep(600L)
                                    continue
                                }
                                if (status == 401 || status == 403 || status == 404 || status == 410) {
                                    drainErrorStream(conn)
                                    synchronized(lock) {
                                        terminalMessage = "片源拒绝或已失效（HTTP $status），请刷新片源或换线路"
                                        fatalTerminalError.set(true)
                                        stopSignal.set(true)
                                    }
                                    break
                                }
                                // 若源站忽略 Range 返回 200 或拒绝分段 416，或真实校验器变化，立即优雅退回单连接。
                                val respValidator = strongValidator(conn)
                                val validatorChanged = probe.httpIfRange != null && respValidator != null && respValidator != probe.httpIfRange
                                val encoding = conn.contentEncoding.orEmpty().trim()
                                val badEncoding = encoding.isNotEmpty() && !encoding.equals("identity", ignoreCase = true)
                                if (status != HttpURLConnection.HTTP_PARTIAL || validatorChanged || badEncoding) {
                                    drainErrorStream(conn)
                                    fatalFallback.set(true)
                                    stopSignal.set(true)
                                    break
                                }
                                val cr = ContentRangeRegex.matchEntire(conn.getHeaderField("Content-Range").orEmpty().trim())
                                val crStart = cr?.groupValues?.get(1)?.toLongOrNull()
                                val crEnd = cr?.groupValues?.get(2)?.toLongOrNull()
                                val crTotal = cr?.groupValues?.get(3)?.toLongOrNull()
                                if (crStart != reqStart || crEnd == null || crEnd < reqStart || crTotal != probe.totalLength) {
                                    drainErrorStream(conn)
                                    fatalFallback.set(true)
                                    stopSignal.set(true)
                                    break
                                }

                                conn.inputStream.use { input ->
                                    while (!stopSignal.get() && shouldContinue()) {
                                        val limitEnd = min(task.endExclusive, crEnd + 1L)
                                        val left = limitEnd - task.cursor
                                        if (left <= 0L) break
                                        val toRead = min(buffer.size.toLong(), left).toInt()
                                        val read = input.read(buffer, 0, toRead)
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
                                                probe.validator,
                                                activeWorkers.get(),
                                            )
                                        }
                                    }
                                }

                                if (task.cursor >= task.endExclusive) {
                                    completedCleanly = true
                                    limiter.onSuccess(host, concurrencyMode())
                                    synchronized(lock) {
                                        completedMutable += task.start to task.cursor
                                        tasks.remove(task)
                                    }
                                } else {
                                    // 连接提前断开或被窃取：保留已落盘进度并释放剩余段继续重拉。
                                    synchronized(lock) {
                                        if (task.cursor > task.start) completedMutable += task.start to task.cursor
                                        tasks.remove(task)
                                        if (task.cursor < task.endExclusive) {
                                            tasks += SegmentTask(task.cursor, task.cursor, task.endExclusive, claimed = false)
                                        }
                                    }
                                    if (!stopSignal.get() && shouldContinue()) {
                                        limiter.onTimeout(host)
                                        if (retryableFailureCount.incrementAndGet() >= 12) {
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
                                if (!stopSignal.get() && shouldContinue()) {
                                    limiter.onTimeout(host)
                                    if (retryableFailureCount.incrementAndGet() >= 12) {
                                        stopSignal.set(true)
                                    } else {
                                        runCatching { Thread.sleep(350L) }
                                    }
                                }
                            } finally {
                                conn?.let {
                                    onUnregisterConnection(it)
                                    runCatching { it.disconnect() }
                                }
                                activeWorkers.decrementAndGet()
                                if (completedCleanly) {
                                    val snap = synchronized(lock) { snapshotLocked() }
                                    onProgress(
                                        snap.contiguousPrefix,
                                        snap.downloadedBytes,
                                        probe.totalLength,
                                        probe.mime,
                                        probe.validator,
                                        activeWorkers.get(),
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
                    // 若回退前尚无任何非连续写入，清理 .parts；保留已验证的连续前缀供单连接续传。
                    runCatching { SegmentedPartsSnapshot.writeAtomic(partsFile, finalSnap) }
                    onProgress(finalSnap.contiguousPrefix, finalSnap.downloadedBytes, probe.totalLength, probe.mime, probe.validator, 0)
                    RunResult(Outcome.FALLBACK_SINGLE)
                }
                finalSnap.isComplete && targetFile.length() == probe.totalLength -> {
                    runCatching { channel.force(true) }
                    partsFile.delete()
                    onProgress(probe.totalLength, probe.totalLength, probe.totalLength, probe.mime, probe.validator, 0)
                    RunResult(Outcome.COMPLETED)
                }
                !shouldContinue() -> {
                    runCatching { SegmentedPartsSnapshot.writeAtomic(partsFile, finalSnap) }
                    onProgress(finalSnap.contiguousPrefix, finalSnap.downloadedBytes, probe.totalLength, probe.mime, probe.validator, 0)
                    RunResult(Outcome.PAUSED_OR_CANCELLED)
                }
                else -> {
                    runCatching { SegmentedPartsSnapshot.writeAtomic(partsFile, finalSnap) }
                    onProgress(finalSnap.contiguousPrefix, finalSnap.downloadedBytes, probe.totalLength, probe.mime, probe.validator, 0)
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
        openRange: (start: Long, endInclusive: Long, ifRange: String?) -> HttpURLConnection,
        onRegisterConnection: (HttpURLConnection) -> Unit,
        onUnregisterConnection: (HttpURLConnection) -> Unit,
    ): ProbeInfo? {
        var conn: HttpURLConnection? = null
        return try {
            conn = openRange(0L, 0L, null)
            onRegisterConnection(conn)
            if (conn.responseCode != HttpURLConnection.HTTP_PARTIAL) return null
            val mime = conn.contentType.orEmpty().substringBefore(';').trim()
            if (mime.equals("text/html", true) || mime.contains("json", true) || mime.contains("mpegurl", true)) return null
            val encoding = conn.contentEncoding.orEmpty().trim()
            if (encoding.isNotEmpty() && !encoding.equals("identity", ignoreCase = true)) return null
            val cr = ContentRangeRegex.matchEntire(conn.getHeaderField("Content-Range").orEmpty().trim()) ?: return null
            val start = cr.groupValues[1].toLongOrNull() ?: return null
            val end = cr.groupValues[2].toLongOrNull() ?: return null
            val total = cr.groupValues[3].toLongOrNull() ?: return null
            if (start != 0L || end != 0L || total < MinSegmentedBytes) return null
            // 优先使用强 ETag / Last-Modified；对于省略校验头但正确支持 206 的直链 CDN，以声明总长作为回退指纹。
            val httpIfRange = strongValidator(conn)
            val weakEtag = conn.getHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() }
            val validator = httpIfRange ?: weakEtag ?: "len:$total"
            // 读取并排空单字节响应体，确保底层 Keep-Alive 连接可被系统复用。
            val firstByte = conn.inputStream.use { it.read() }
            if (firstByte < 0 || firstByte == '#'.code || firstByte == '<'.code) return null
            ProbeInfo(total, validator, httpIfRange, mime.ifBlank { "video/mp4" }, conn.url.toString())
        } catch (_: Exception) {
            null
        } finally {
            conn?.let {
                onUnregisterConnection(it)
                runCatching { it.disconnect() }
            }
        }
    }

    private fun strongValidator(conn: HttpURLConnection): String? {
        val etag = conn.getHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("W/") }
        if (etag != null) return etag
        return conn.getHeaderField("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun drainErrorStream(conn: HttpURLConnection) {
        runCatching { conn.errorStream?.use { it.readBytes() } }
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
