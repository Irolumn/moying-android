package com.moying.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.URI
import java.net.URL
import java.util.Properties
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

internal object StreamCacheTuning {
    /** 在线播放临时缓存预算：固定 256 MiB 并存于 cacheDir，防止无节制膨胀且支持系统一键清缓存。 */
    const val BudgetBytes = 256L * 1024L * 1024L
    const val ReserveDiskBytes = 128L * 1024L * 1024L
    const val ReadBytes = 128 * 1_024
    const val ManifestLimitBytes = 4 * 1_024 * 1_024
    const val ConnectMillis = 8_000
    const val ReadMillis = 12_000
    const val WaitMillis = 100L
    const val RetryMillis = 3_000L
    const val ManifestRefreshMillis = 3_000L
    /** 下一集预取的最低当前集余量：实际已缓存的时间与字节任一满足即可。 */
    const val CurrentAheadMillis = 20_000L
    const val RequestWaitMillis = 15_000L
    const val PastKeepMillis = 30_000L
    /** 当前集预取窗口：时间与字节双上限，字节按角色跨分片累计；倍速不放大窗口。 */
    const val CurrentWindowMillis = 30_000L
    const val CurrentAheadBytes = 6L * 1_024L * 1_024L
    /** 多路并行缓冲（Wi-Fi 默认开启）：60s / 18 MiB 宽窗口 + 6 路 HLS 并发 + 3 路 MP4 滑动分块预取。 */
    const val MultiStreamWindowMillis = 60_000L
    const val MultiStreamAheadBytes = 18L * 1_024L * 1_024L
    const val MultiStreamSegmentsPerTrack = 6
    const val MultiStreamRangeLookahead = 3
    /** 下一集预取窗口：只做小幅提前准备。 */
    const val NextWindowMillis = 10_000L
    const val NextAheadBytes = 2L * 1_024L * 1_024L
    /** 默认“仅 Wi-Fi 预缓存”在移动网络下把当前集收缩为更短的滚动窗口。 */
    const val MeteredWindowMillis = 10_000L
    const val MeteredAheadBytes = 2L * 1_024L * 1_024L
    /** 网络计费状态缓存时长，避免每个下载分块都查询 ConnectivityManager。 */
    const val NetworkCheckMillis = 1_000L
    const val SegmentsPerTrack = 2
    const val RangeChunkBytes = 1L * 1_024L * 1_024L
    /** 片源内容保鲜期：超过后重新回源，避免换片后长期命中旧缓存。 */
    const val SourceTtlMillis = 6L * 60L * 60L * 1_000L
    /** 主动缓存连续无进度超过该时长才判定失败，给慢速源留出重试窗口。 */
    const val OfflineIdleMillis = 30_000L
    const val FullRestartLimit = 3
    const val MaxRedirects = 5
    val Redirects = setOf(301, 302, 303, 307, 308)
    val ContentRange = Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)", RegexOption.IGNORE_CASE)
}

internal data class StreamCacheStats(val durationMillis: Long = 0L, val totalDurationMillis: Long = 0L, val bytes: Long = 0L, val complete: Boolean = false)

internal data class OfflineDownloadProgress(
    val fraction: Float?,
    val bytes: Long,
    val bytesPerSecond: Long = 0L,
    val activeConnections: Int = 0,
    val segmented: Boolean = false,
    val throttled: Boolean = false,
)
internal data class OfflineDownloadResult(val rootId: String = "", val success: Boolean = false, val cancelled: Boolean = false, val error: String? = null, val waitingForNetwork: Boolean = false)

internal data class OfflineCacheOwner(val url: String, val contentKey: String, val headers: Map<String, String> = emptyMap())

/**
 * 输入：远程媒体地址；输出：仅本应用会话使用的回环 HTTP 地址。
 * 平台 MediaPlayer 继续解码；后台持续写磁盘，播放器读取同一份逐渐增长的文件。
 * HLS 的播放列表、相对分片、AES key 和 init map 均经同一代理，不把媒体装进内存。
 */
internal class StreamingCacheProxy(
    context: Context,
    private val offlinePolicyOverride: (() -> Boolean)? = null,
    playbackBudgetBytes: Long = CacheLimitTuning.allocateCacheBudget(
        PlaybackNetworkPreferences.readCacheLimitMb(context.applicationContext),
    ).playbackBudgetBytes,
    private val diskAvailableBytesOverride: (() -> Long)? = null,
) : Closeable {
    @Volatile private var playbackBudgetBytes: Long = playbackBudgetBytes.coerceAtLeast(1L)
    private data class RequestIdentity(val url: String, val fingerprint: String)

    private class Entry(val request: RequestIdentity, val id: String, initialDir: File, headers: Map<String, String>?) {
        val url get() = request.url
        val hasRequestContext get() = request.fingerprint.isNotEmpty()
        @Volatile var requestHeaders = headers
        @Volatile var storageDir: File = initialDir
        val file: File get() = File(storageDir, "$id.bin")
        val info: File get() = File(storageDir, "$id.properties")
        val partsFile: File get() = File(storageDir, "$id.parts")
        val signal = Object()
        @Volatile var initialized = false
        @Volatile var available = 0L
        @Volatile var length = -1L
        @Volatile var mime = "application/octet-stream"
        @Volatile var complete = false
        @Volatile var downloading = false
        @Volatile var limited = false
        @Volatile var lastAttempt = 0L
        @Volatile var fetchedAt = 0L
        @Volatile var savedAt = 0L
        @Volatile var lastAccess = System.currentTimeMillis()
        @Volatile var roles = 0
        val requestCount = AtomicInteger()
        val requests get() = requestCount.get()
        @Volatile var timelineEnd = Long.MAX_VALUE
        @Volatile var timelineStart = Long.MAX_VALUE
        @Volatile var manifest: Manifest? = null
        @Volatile var activeCall: Call? = null
        @Volatile var selectedVariant: Entry? = null
        @Volatile var selectedAudio: Entry? = null
        @Volatile var mediaDurationMillis = 0L
        @Volatile var resolvedBase = url
        @Volatile var bypass = false
        // Only for initial playback reads. Never persist a failed response or apply it to a new epoch.
        @Volatile var startFailure: Pair<Long, Int>? = null
        /** HLS 密钥/init map 等辅助资源：体积小，不做 Range 预检，避免无谓的整条直连。 */
        @Volatile var auxiliary = false
        /** 用户主动缓存：永久保留，不参与保鲜期和逐出。 */
        @Volatile var pinned = false
        /** 主动缓存任务正在运行；暂停/取消后为 false，磁盘前缀仍保留供续传。 */
        @Volatile var offlineRun = false
        @Volatile var offlineIssue: OfflineIssue? = null
        /** HLS 播放列表子分片标记：避免对几百个 .ts 分片重复触发单文件多 Range 探测。 */
        @Volatile var isPlaylistSegment = false
        @Volatile var segmentedMode = false
        @Volatile var segmentedDownloadedBytes = 0L
        @Volatile var segmentedActiveWorkers = 0
        @Volatile var segmentedHost = ""
        @Volatile var segmentedFallback = false
        val segmentedCalls = ConcurrentHashMap.newKeySet<Call>()
        var fullRestartHighWater = 0L
        var stalledFullRestarts = 0
        @Volatile var deleteWhenUnused = false
        /** 离线播放只使用这两条已完整下载的变体/音轨，重启后按 id 复原。 */
        @Volatile var offlineVariantId: String? = null
        @Volatile var offlineAudioId: String? = null
        @Volatile var epoch = 0L
        @Volatile var prefixSuppressed = false
        @Volatile var readPosition = 0L
        @Volatile var validator: String? = null
        @Volatile var rangesInitialized = false
        val ranges = ConcurrentSkipListMap<Long, RangeSpan>()
        val sockets = ConcurrentHashMap.newKeySet<Socket>()
        val relayCalls = ConcurrentHashMap.newKeySet<Call>()
        val parentMasters = ConcurrentHashMap.newKeySet<Entry>()
        val parentAudioMasters = ConcurrentHashMap.newKeySet<Entry>()
    }
    private data class OfflineIssue(val message: String, val terminal: Boolean = false)

    private class OfflineResponseException(message: String) : IOException(message)

    private class RangeSpan(val start: Long, val file: File) {
        val info = File(file.parentFile, file.nameWithoutExtension + ".properties")
        @Volatile var available = 0L
        @Volatile var total = -1L
        @Volatile var validator: String? = null
        val prefetching = AtomicBoolean(false)
    }
    private data class Segment(val entry: Entry, val start: Long, val duration: Long, val neededEnd: Long?, val dependencies: List<Entry>)
    private data class Manifest(val text: String, val segments: List<Segment>, val variants: List<Entry>, val resources: List<Entry>, val live: Boolean, val defaultAudio: Entry? = null) {
        val duration get() = segments.sumOf { it.duration }
    }

    private val appContext = context.applicationContext
    /** 主动离线下载存于 filesDir（不受系统低存储回收影响）；在线播放临时缓存存于 cacheDir（支持系统一键清缓存）。 */
    private val offlineDirectory = File(appContext.filesDir, "video-stream-cache")
    private val playbackDirectory = File(appContext.cacheDir, "video-playback-cache")
    private val legacyCacheDirectory = File(appContext.cacheDir, "video-stream-cache")
    private val network = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val entries = ConcurrentHashMap<RequestIdentity, Entry>()
    private val byId = ConcurrentHashMap<String, Entry>()
    private val registration = Any()
    private val playbackSelection = Any()
    /** Records own roots by content identity even when URLs/subresources share one physical entry. */
    private val offlineRoots = ConcurrentHashMap<String, Entry>()
    private val threads = java.util.concurrent.ThreadFactory { task -> Thread(task, "Moying-VideoCache").apply { isDaemon = true } }
    /** 播放高优先级缓冲池：8 线程（预留 2 槽专供前台实时读流，其余最多 6 路并发预缓冲），空闲 30s 自动回收。 */
    private val downloads = ThreadPoolExecutor(8, 8, 30L, TimeUnit.SECONDS, PriorityBlockingQueue(), threads).apply {
        allowCoreThreadTimeOut(true)
    }
    /** 直链 MP4 滑动窗口多路分块预取池：与主播放池隔离，空闲 30s 自动回收零常驻线程。 */
    private val playbackRangePool = ThreadPoolExecutor(4, 4, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(), threads).apply {
        allowCoreThreadTimeOut(true)
    }
    /** 离线下载独立高并发池（与前台播放 4 线程池物理隔离，空闲 30s 自动回收零常驻线程）。 */
    private val offlineDownloads = ThreadPoolExecutor(16, 16, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(), threads).apply {
        allowCoreThreadTimeOut(true)
    }
    /** IDM 单文件多 Range 并行子工作池（与调度池隔离，彻底杜绝线程池自饥饿死锁）。 */
    private val offlineRangePool = ThreadPoolExecutor(16, 16, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(), threads).apply {
        allowCoreThreadTimeOut(true)
    }
    /** 持久连接 HTTP 客户端：48 条空闲连接池 + HTTP/2 多路复用 + 真正 Keep-Alive 复用，并受控于全局 Hosts/DoH 与动态代理分流器。 */
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .dns(MoyingHostsDns)
        .proxySelector(MoyingProxySelector)
        .connectionPool(ConnectionPool(48, 5, TimeUnit.MINUTES))
        .dispatcher(Dispatcher().apply {
            maxRequests = 96
            maxRequestsPerHost = 32
        })
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(StreamCacheTuning.ConnectMillis.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(StreamCacheTuning.ReadMillis.toLong(), TimeUnit.MILLISECONDS)
        .writeTimeout(StreamCacheTuning.ReadMillis.toLong(), TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(true)
        .build().also { client ->
            val evict: () -> Unit = { runCatching { client.connectionPool.evictAll() } }
            MoyingProxySelector.addRouteChangeListener(evict)
            MoyingHostsDns.addChangeListener(evict)
        }
    private val offlineWakeSignal = Object()
    private val playbackWakeSignal = Object()
    private val hostLimiter = HostConcurrencyLimiter()
    private val offlineSpeedMeter = OfflineSpeedMeter()
    private val playbackSpeedMeter = OfflineSpeedMeter()
    private val diskBytesLock = Any()
    @Volatile private var cachedDiskBytes = -1L
    @Volatile private var cachedDiskCheckedAt = 0L
    private val writtenSinceDiskCheck = AtomicLong(0L)
    private val control = Executors.newSingleThreadExecutor(threads)
    private val controlPending = AtomicBoolean(false)
    private val sequence = AtomicLong()
    private val initialized = CountDownLatch(1)
    private val activeRangeFiles = ConcurrentHashMap<String, AtomicLong>()
    private val rangeFiles = ConcurrentHashMap<String, RangeSpan>()
    private val jobs = Executors.newFixedThreadPool(2, threads)
    private val clients = ThreadPoolExecutor(
        4,
        6,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(24),
        threads,
        ThreadPoolExecutor.AbortPolicy(),
    )
    private val acceptedSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val acceptor = Executors.newSingleThreadExecutor(threads)
    private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val playbackBytes = AtomicLong(0L)
    @Volatile private var closed = false
    @Volatile private var current: Entry? = null
    @Volatile private var next: Entry? = null
    @Volatile var positionMillis = 0L
    @Volatile var nativeBufferedPosition = 0L
    @Volatile var playbackSpeed = 1f
    @Volatile var foregroundBuffering = false
        set(value) { field = value; requestPriorityUpdate() }
    @Volatile private var restrictedNetworkCache = false
    @Volatile private var restrictedNetworkCheckedAt = 0L
    @Volatile private var wifiNetworkCache = false
    @Volatile private var nextPrefetchCache = false
    @Volatile private var nextPrefetchCheckedAt = 0L
    @Volatile private var multiStreamBufferCache = true
    @Volatile private var multiStreamBufferCheckedAt = 0L
    @Volatile private var offlinePolicyCheckedAt = 0L
    @Volatile private var offlinePolicyAllowed = false
    private var currentJob: Future<*>? = null
    private var nextJob: Future<*>? = null

    init {
        control.execute {
            try {
                offlineDirectory.mkdirs()
                playbackDirectory.mkdirs()
                legacyCacheDirectory.deleteRecursively()
                purgeLegacyCache()
                restorePinnedEntries()
                purgeLegacyUnpinnedInOfflineDir()
                purgeExpiredPlaybackFiles()
                IntroAudioExtractor.purgeOrphanTempFiles(appContext)
                val playbackFiles = playbackDirectory.listFiles()?.filter { it.isFile && it.extension == "bin" }
                playbackBytes.set(playbackFiles?.sumOf { it.length() } ?: 0L)
                if (playbackBytes.get() > playbackBudgetBytes) trim(null)
            } finally { initialized.countDown() }
        }
        acceptor.execute {
            while (!closed) {
                val socket = try { server.accept() } catch (_: Exception) { break }
                runCatching { socket.soTimeout = StreamCacheTuning.ReadMillis }
                acceptedSockets.add(socket)
                runCatching {
                    clients.execute {
                        try {
                            socket.use { serve(it) }
                        } finally {
                            acceptedSockets.remove(socket)
                            runCatching { socket.close() }
                        }
                    }
                }.onFailure {
                    acceptedSockets.remove(socket)
                    runCatching { socket.close() }
                }
            }
        }
    }

    /** 升级兼容：旧版以 SHA-256(URL) 命名，新版按内容身份命名；启动时清掉旧键文件，避免磁盘堆积无法命中的缓存。 */
    private fun purgeLegacyCache() {
        listOf(offlineDirectory, playbackDirectory).forEach { dir ->
            dir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                if (file.extension != "bin" && file.extension != "properties" && file.extension != "parts") return@forEach
                val base = file.nameWithoutExtension.substringBefore("-range-")
                if (ContentCacheKey.isLegacyId(base)) file.delete()
            }
        }
    }

    /** 升级迁移清理：旧版本把非离线播放缓存和 range 分块混放在 filesDir，启动时即时回收，不再占用「用户数据」。 */
    private fun purgeLegacyUnpinnedInOfflineDir() {
        val pinnedIds = byId.values.filter { it.pinned }.map { it.id }.toSet()
        fun belongsToPinned(baseId: String): Boolean {
            if (baseId in pinnedIds) return true
            var prefix = baseId
            while (prefix.contains('-')) {
                prefix = prefix.substringBeforeLast('-')
                if (prefix in pinnedIds) return true
            }
            return false
        }
        offlineDirectory.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val stem = file.nameWithoutExtension
            if (file.extension == "tmp" || stem.contains("-range-") || !belongsToPinned(stem)) {
                file.delete()
            }
        }
    }

    /** 启动清理已超过 6 小时保鲜期的在线播放缓存与中断残留临时文件。 */
    private fun purgeExpiredPlaybackFiles() {
        val now = System.currentTimeMillis()
        val files = playbackDirectory.listFiles()?.filter { it.isFile }.orEmpty()
        val expiredStems = HashSet<String>()
        val validStems = HashSet<String>()
        files.forEach { file ->
            when (file.extension) {
                "tmp", "parts" -> file.delete()
                "properties" -> {
                    val stem = file.nameWithoutExtension
                    if (stem.contains("-range-")) {
                        if (now - file.lastModified() > StreamCacheTuning.SourceTtlMillis) expiredStems += stem
                        else validStems += stem
                    } else {
                        val savedAt = runCatching {
                            Properties().apply { file.inputStream().use { load(it) } }
                                .getProperty("savedAt")?.toLongOrNull() ?: 0L
                        }.getOrDefault(0L)
                        if (savedAt <= 0L || now - savedAt > StreamCacheTuning.SourceTtlMillis) expiredStems += stem
                        else validStems += stem
                    }
                }
            }
        }
        files.forEach { file ->
            val stem = file.nameWithoutExtension
            if (stem in expiredStems || (file.extension == "bin" && stem !in validStems && now - file.lastModified() > StreamCacheTuning.SourceTtlMillis)) {
                file.delete()
            }
        }
    }

    /** 输入：当前集/续播位置与内容身份键；输出：启动当前集连续缓存，已有磁盘数据可复用。 */
    fun setCurrent(url: String, position: Long, contentKey: String, headers: Map<String, String> = emptyMap()) = synchronized(playbackSelection) {
        if (url.isDeviceMediaUri()) return@synchronized releasePlayback()
        val entry = entry(url, contentKey, headers)
        current = entry
        positionMillis = position
        nativeBufferedPosition = position
        if (next === entry) next = null
        playbackSpeedMeter.reset()
        refreshRoles()
        requestPriorityUpdate()
        currentJob?.cancel(true)
        currentJob = jobs.submit { prefetchLoop(entry, false) }
        wakePlaybackPrefetch()
    }

    /** 输入：下一集地址与内容身份键，空地址取消；输出：满足开关、网络与余量条件后才持续预缓存下一集。 */
    fun setNext(url: String, contentKey: String = "", headers: Map<String, String> = emptyMap()) = synchronized(playbackSelection) {
        val candidate = url.takeIf { it.isNotBlank() && nextPrefetchAllowed() }
            ?.let { entry(it, contentKey, headers) }?.takeUnless { it === current }
        if (candidate === next) return
        next = candidate
        nextJob?.cancel(true)
        refreshRoles()
        requestPriorityUpdate()
        nextJob = candidate?.let { jobs.submit { prefetchLoop(it, true) } }
    }

    fun proxyUrl(url: String, contentKey: String = "", headers: Map<String, String> = emptyMap()): String =
        if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
            entry(url, contentKey, headers).let {
                if (it.bypass && !it.pinned && !it.hasRequestContext) url else localUrl(it)
            }
        } else url

    /** 输入：播放页释放或换页；输出：只停止播放窗口的缓存，不关闭进程级代理，主动缓存下载不受影响。 */
    fun releasePlayback() = synchronized(playbackSelection) {
        currentJob?.cancel(true)
        nextJob?.cancel(true)
        currentJob = null
        nextJob = null
        current = null
        next = null
        positionMillis = 0L
        playbackSpeedMeter.reset()
        refreshRoles()
        requestPriorityUpdate()
        wakePlaybackPrefetch()
    }

    /** 在线播放上游实测缓冲速率（字节/秒）。 */
    fun playbackBytesPerSecond(): Long = playbackSpeedMeter.sampleBytesPerSecond()

    // MediaPlayer can silently keep preparing even after the local server sent an HTTP error.
    internal fun initialPlaybackError(url: String, headers: Map<String, String>): Int? {
        val entry = current ?: return null
        val (epoch, status) = entry.startFailure ?: return null
        return status.takeIf {
            entry.epoch == epoch && entry.url == url && entry.requestHeaders == headers &&
                !entry.pinned && !entry.bypass && entry.available == 0L && entry.manifest == null
        }
    }

    /** 当前是否满足多路并行缓冲激活条件（开关开启且处于非受限网络）。 */
    fun multiStreamBufferActive(): Boolean = multiStreamBufferEnabled() && !restrictedNetwork()

    private fun wakePlaybackPrefetch() {
        synchronized(playbackWakeSignal) { playbackWakeSignal.notifyAll() }
    }

    /** 输入：媒体地址；输出：真实缓存字节和 HLS 连续分片时间，不按字节比例伪造时长。 */
    fun stats(url: String, contentKey: String = "", headers: Map<String, String> = emptyMap()): StreamCacheStats =
        findEntry(url, contentKey, headers)?.let { stats(it, 0) } ?: StreamCacheStats()

    /** 只读当前已选线路，不创建代理条目，不改变播放位置、预取窗口或下载任务。 */
    internal fun previewAsset(url: String, key: String, headers: Map<String, String>, at: Long): PreviewAsset? {
        var item = findEntry(url, key, headers) ?: return null
        var offset = at
        repeat(5) {
            val manifest = item.manifest
            if (manifest == null) {
                if (item.mime.contains("mpegurl", true) || item.url.contains(".m3u", true)) return null
                return PreviewAsset(item.file, item.available, item.length, item.url,
                    item.requestHeaders.orEmpty(), offset)
            }
            if (manifest.live) return null
            if (manifest.variants.isNotEmpty()) {
                item = item.selectedVariant ?: return null
            } else {
                val segment = manifest.segments.firstOrNull { at >= it.start && at - it.start < it.duration }
                    ?: return null
                // 依赖密钥、初始化段或字节区间的分片不能作为独立视频解码。
                if (segment.dependencies.isNotEmpty() || segment.neededEnd != null) return null
                item = segment.entry
                offset = at - segment.start
            }
        }
        return null
    }

    /** 若代理已嗅探到 HLS 清单（manifest 或 mpegurl MIME），直接告知 Media3 避免无扩展名代理 URL 误判。 */
    fun isKnownHls(url: String, contentKey: String = "", headers: Map<String, String> = emptyMap()): Boolean {
        val item = findEntry(url, contentKey, headers) ?: return false
        return item.manifest != null ||
            item.mime.contains("mpegurl", ignoreCase = true) ||
            item.url.contains(".m3u", ignoreCase = true)
    }

    fun availableDiskBytes(forceRefresh: Boolean = false): Long? {
        diskAvailableBytesOverride?.let { return it.invoke() }
        val now = SystemClock.elapsedRealtime()
        val cached = cachedDiskBytes
        val written = writtenSinceDiskCheck.get()
        val nearReserve = cached >= 0L && (cached - written) < StreamCacheTuning.ReserveDiskBytes * 2L
        if (!forceRefresh && cached >= 0L && !nearReserve && now - cachedDiskCheckedAt < 1_500L) {
            return (cached - written).coerceAtLeast(0L)
        }
        val fresh = (if (offlineDirectory.isDirectory) offlineDirectory else appContext.filesDir).usableSpace
        synchronized(diskBytesLock) {
            cachedDiskBytes = fresh
            cachedDiskCheckedAt = now
            writtenSinceDiskCheck.set(0L)
        }
        return fresh
    }

    private fun recordDiskWrite(bytes: Long) {
        if (bytes > 0L && diskAvailableBytesOverride == null) {
            writtenSinceDiskCheck.addAndGet(bytes)
        }
    }

    private fun diskHasSpace(bytes: Long = 0L): Boolean =
        (availableDiskBytes() ?: 0L) >= StreamCacheTuning.ReserveDiskBytes + bytes

    private fun writeHasSpace(offline: Boolean, bytes: Long): Boolean =
        diskHasSpace(bytes) && (offline || playbackBytes.get() + bytes <= playbackBudgetBytes)

    private inline fun writeWithinPlaybackBudget(bytes: Long, write: () -> Unit): Boolean {
        if (bytes > 0L) {
            while (true) {
                val used = playbackBytes.get()
                if (bytes > playbackBudgetBytes - used) return false
                if (playbackBytes.compareAndSet(used, used + bytes)) break
            }
        }
        try {
            write()
        } catch (failure: Exception) {
            if (bytes > 0L) playbackBytes.addAndGet(-bytes)
            throw failure
        }
        if (bytes < 0L) playbackBytes.addAndGet(bytes)
        return true
    }

    private fun isPlaybackEntry(value: Entry): Boolean = value.storageDir == playbackDirectory

    private fun adjustPlaybackBytes(delta: Long) {
        if (delta == 0L) return
        while (true) {
            val currentVal = playbackBytes.get()
            val nextVal = (currentVal + delta).coerceAtLeast(0L)
            if (playbackBytes.compareAndSet(currentVal, nextVal)) return
        }
    }

    private fun moveFile(source: File, target: File): Boolean {
        if (!source.isFile) return false
        target.parentFile?.mkdirs()
        if (target.exists() && !target.delete()) return false
        if (source.renameTo(target)) return true
        val temp = File(target.parentFile, target.name + ".tmp")
        return try {
            source.inputStream().use { input ->
                temp.outputStream().use { output -> input.copyTo(output, StreamCacheTuning.ReadBytes) }
            }
            if (!temp.renameTo(target)) return false
            source.delete()
            true
        } catch (_: Exception) {
            temp.delete()
            false
        }
    }

    // 调用方持有条目锁。playbackBytes 严格只统计 playbackDirectory 中的 .bin 文件，与离线目录完全隔离。
    private fun setPinned(value: Entry, pinned: Boolean) {
        if (pinned && value.storageDir != offlineDirectory) {
            val oldFile = File(playbackDirectory, "${value.id}.bin")
            val oldInfo = File(playbackDirectory, "${value.id}.properties")
            val oldParts = File(playbackDirectory, "${value.id}.parts")
            val oldBytes = if (oldFile.isFile) oldFile.length() else 0L
            if (!value.downloading) {
                offlineDirectory.mkdirs()
                val newFile = File(offlineDirectory, "${value.id}.bin")
                val migrated = if (oldBytes > 0L) moveFile(oldFile, newFile) else { oldFile.delete(); true }
                oldInfo.delete()
                oldParts.delete()
                if (oldBytes > 0L && !oldFile.exists()) adjustPlaybackBytes(-oldBytes)
                value.storageDir = offlineDirectory
                if (!migrated) {
                    value.available = 0L
                    value.complete = false
                    value.initialized = false
                    value.segmentedMode = false
                    value.segmentedDownloadedBytes = 0L
                }
            } else {
                // 播放下载线程正持有 playbackDirectory 旧文件句柄：中断旧写流并将条目切换到离线目录重开。
                value.epoch++
                runCatching { value.activeCall?.cancel() }
                value.storageDir = offlineDirectory
                value.available = 0L
                value.complete = false
                value.initialized = false
                value.segmentedMode = false
                value.segmentedDownloadedBytes = 0L
            }
        }
        value.pinned = pinned
    }

    /** 输入：无；输出：把离线目录中标有 pinned 的条目预登记，供离线队列启动对账与零回源播放复用。 */
    private fun restorePinnedEntries() {
        offlineDirectory.listFiles()?.filter { it.isFile && it.extension == "properties" }?.forEach { file ->
            val properties = runCatching {
                Properties().apply { file.inputStream().use { load(it) } }
            }.getOrNull() ?: return@forEach
            if (properties.getProperty("pinned") != "true") return@forEach
            val url = properties.getProperty("sourceUrl")?.takeIf { it.isNotBlank() } ?: return@forEach
            val id = file.nameWithoutExtension.substringBefore("-range-")
            if (ContentCacheKey.isLegacyId(id)) return@forEach
            val fingerprint = properties.getProperty("requestFingerprint").orEmpty()
            val headers = emptyMap<String, String>().takeIf { fingerprint.isEmpty() }
            registerEntry(RequestIdentity(url, fingerprint), id, headers, offlineDirectory).pinned = true
        }
    }

    private fun rootCacheId(request: RequestIdentity, contentKey: String): String {
        val base = contentKey.ifBlank { ContentCacheKey.fallback(request.url) }
        return if (request.fingerprint.isEmpty()) base else ContentCacheKey.root(base, request.fingerprint, 0)
    }

    private fun entry(url: String, contentKey: String, headers: Map<String, String> = emptyMap(), initialDir: File = playbackDirectory): Entry {
        val normalized = MediaRequestHeaders.normalize(headers)
        val request = RequestIdentity(url, MediaRequestHeaders.fingerprint(normalized))
        return findOrRegisterEntry(request, normalized, initialDir = initialDir) { rootCacheId(request, contentKey) }
    }

    private fun offlineEntry(url: String, contentKey: String, headers: Map<String, String> = emptyMap()): Entry =
        entry(url, contentKey, headers, initialDir = offlineDirectory)

    /** 输入：父条目与 HLS 子清单/分片地址；输出：叠加变体标识的独立缓存条目。 */
    private fun childEntry(parent: Entry, url: String, headers: Map<String, String>): Entry {
        val fingerprint = if (headers == parent.requestHeaders) parent.request.fingerprint
            else "redirected-${parent.request.fingerprint}"
        val targetDir = if (parent.pinned || parent.storageDir == offlineDirectory) offlineDirectory else playbackDirectory
        return findOrRegisterEntry(RequestIdentity(url, fingerprint), headers, parent.pinned, initialDir = targetDir) {
            ContentCacheKey.child(parent.id, url)
        }
    }

    private inline fun findOrRegisterEntry(
        request: RequestIdentity,
        headers: Map<String, String>,
        retain: Boolean = false,
        initialDir: File = playbackDirectory,
        preferredId: () -> String,
    ): Entry = synchronized(registration) {
        val value = entries[request] ?: (
            // Recover URL-shared files written by the previous release.
            byId.values.firstOrNull { restored -> restored.request == request && restored.pinned }
                ?: registerEntry(request, preferredId(), headers, initialDir)
            ).also { entries[request] = it }
        if (value.requestHeaders == null) value.requestHeaders = headers
        if (retain) value.deleteWhenUnused = false
        value
    }

    /** 输入：回源地址与期望键；输出：同键已被其它地址占用时追加后缀，避免两个回源共用同一份文件。 */
    private fun registerEntry(request: RequestIdentity, preferredId: String, headers: Map<String, String>?, initialDir: File = playbackDirectory): Entry {
        synchronized(registration) {
            var id = preferredId
            var attempt = 0
            while (true) {
                val existing = byId[id]
                if (existing == null || existing.request == request) break
                attempt++
                id = "$preferredId-$attempt"
            }
            return byId[id] ?: Entry(request, id, initialDir, headers).also { byId[id] = it }
        }
    }

    private fun findEntry(url: String, contentKey: String, headers: Map<String, String>): Entry? {
        val normalized = MediaRequestHeaders.normalize(headers)
        val request = RequestIdentity(url, MediaRequestHeaders.fingerprint(normalized))
        val value = offlineRoots[contentKey]?.takeIf { it.request == request }
            ?: entries[request]
            ?: byId[rootCacheId(request, contentKey)]?.takeIf { it.request == request }
        if (value != null && value.requestHeaders == null) value.requestHeaders = normalized
        return value
    }
    private fun localUrl(value: Entry) = "http://127.0.0.1:${server.localPort}/${value.id}/media${if (value.url.contains(".m3u", true)) ".m3u8" else ".bin"}"
    private fun online() = runCatching { network.activeNetwork != null }.getOrDefault(false)

    /** 输入：无；输出：是否降级预取（离线，或“仅 Wi-Fi 预缓存”且当前不是 Wi-Fi）。 */
    private fun restrictedNetwork(): Boolean {
        refreshNetworkFlags()
        return restrictedNetworkCache
    }

    /** 输入：无；输出：当前实际是否在 Wi-Fi 上；下一集预取只在 Wi-Fi 下进行。 */
    private fun onWifi(): Boolean {
        refreshNetworkFlags()
        return wifiNetworkCache
    }

    private fun refreshNetworkFlags() {
        val now = SystemClock.uptimeMillis()
        if (now - restrictedNetworkCheckedAt < StreamCacheTuning.NetworkCheckMillis) return
        restrictedNetworkCheckedAt = now
        val capabilities = runCatching { network.getNetworkCapabilities(network.activeNetwork) }.getOrNull()
        wifiNetworkCache = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        restrictedNetworkCache = when {
            !online() -> true
            // 用户显式允许移动数据预缓存时不再收缩当前集窗口。
            !PlaybackNetworkPreferences.read(appContext) -> false
            else -> !wifiNetworkCache
        }
    }

    /** 输入：无；输出：下一集预取开关，默认关闭，设置变更在一秒内生效。 */
    private fun nextPrefetchEnabled(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - nextPrefetchCheckedAt >= StreamCacheTuning.NetworkCheckMillis) {
            nextPrefetchCheckedAt = now
            nextPrefetchCache = PlaybackNetworkPreferences.readNextEpisode(appContext)
        }
        return nextPrefetchCache
    }

    /** 输入：无；输出：多路并行缓冲开关，默认开启，设置变更在一秒内生效。 */
    private fun multiStreamBufferEnabled(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - multiStreamBufferCheckedAt >= StreamCacheTuning.NetworkCheckMillis) {
            multiStreamBufferCheckedAt = now
            multiStreamBufferCache = PlaybackNetworkPreferences.readMultiStreamBuffer(appContext)
        }
        return multiStreamBufferCache
    }

    private fun currentWindowMillis(): Long = when {
        restrictedNetwork() -> StreamCacheTuning.MeteredWindowMillis
        multiStreamBufferEnabled() -> StreamCacheTuning.MultiStreamWindowMillis
        else -> StreamCacheTuning.CurrentWindowMillis
    }

    private fun currentAheadBytes(): Long = when {
        restrictedNetwork() -> StreamCacheTuning.MeteredAheadBytes
        multiStreamBufferEnabled() -> StreamCacheTuning.MultiStreamAheadBytes
        else -> StreamCacheTuning.CurrentAheadBytes
    }

    /** 输入：角色 1（当前集）或 2（下一集）；输出：该角色已缓存但尚未消费的字节总量（跨分片累计）。 */
    private fun roleAheadBytes(role: Int): Long = entries.values.sumOf { value ->
        if (value.bypass || value.manifest != null || value.roles and role == 0) 0L
        else if (role == 2) value.available
        else when {
            value.timelineStart == Long.MAX_VALUE -> (value.available - value.readPosition).coerceAtLeast(0L)
            value.timelineEnd <= positionMillis -> 0L
            else -> value.available
        }
    }

    /** 输入：待下载条目；输出：该条目的角色字节预算是否已经用尽。 */
    private fun budgetExhausted(value: Entry): Boolean {
        // 用户主动缓存不参与播放窗口预算，只受磁盘余量约束。
        if (offlineDemand(value)) return false
        val role = when {
            value.roles and 1 != 0 -> 1
            value.roles and 2 != 0 -> 2
            else -> 1
        }
        val budget = when {
            role == 2 -> StreamCacheTuning.NextAheadBytes
            else -> currentAheadBytes()
        }
        return roleAheadBytes(role) >= budget
    }

    /** 输入：待调度条目；输出：预取预算是否已满；播放器正在读取的分片与连续文件不因此中断。 */
    private fun prefetchBudgetExhausted(value: Entry): Boolean =
        budgetExhausted(value) && (value.requests == 0 || value.timelineStart == Long.MAX_VALUE)

    /** 输入：无；输出：下一集预取是否允许（显式开关 + 当前集降级容差 + 实际 Wi-Fi）。 */
    private fun nextPrefetchAllowed(): Boolean = nextPrefetchEnabled() && !restrictedNetwork() && onWifi()
    private fun offlineAllowed(): Boolean {
        offlinePolicyOverride?.let { return runCatching(it).getOrDefault(false) }
        val now = SystemClock.uptimeMillis()
        if (now - offlinePolicyCheckedAt >= 100L) {
            offlinePolicyCheckedAt = now
            val capabilities = runCatching { network.getNetworkCapabilities(network.activeNetwork) }.getOrNull()
            offlinePolicyAllowed = capabilities != null && (!PlaybackNetworkPreferences.read(appContext) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
        return offlinePolicyAllowed
    }
    private fun offlineDemand(value: Entry) = value.pinned && value.offlineRun && offlineAllowed()
    private fun needed(value: Entry) = !closed && (value.roles != 0 || value.requests > 0 || offlineDemand(value))
    fun canPreload(): Boolean = nextPrefetchAllowed() && !foregroundBuffering && allowedNext()
    private fun allowedNext() = nextPrefetchAllowed() && !foregroundBuffering && (current?.let {
        val state = stats(it, positionMillis)
        val required = StreamCacheTuning.CurrentAheadMillis
        state.complete || state.durationMillis >= required || nativeBufferedPosition - positionMillis >= required ||
            (positionMillis == 0L && it.manifest == null && !it.prefixSuppressed &&
                it.available - it.readPosition >= StreamCacheTuning.CurrentAheadBytes)
    } ?: true)

    fun updatePosition(position: Long) {
        val prev = positionMillis
        if (kotlin.math.abs(position - prev) > 10_000L) nativeBufferedPosition = position
        positionMillis = position.coerceAtLeast(0L)
        requestPriorityUpdate()
        if (kotlin.math.abs(positionMillis - prev) >= 1_000L) wakePlaybackPrefetch()
    }

    private fun requestPriorityUpdate() {
        if (closed || !controlPending.compareAndSet(false, true)) return
        runCatching { control.execute {
            try {
                val blockNext = !allowedNext()
                entries.values.forEach { value ->
                    // 主动缓存由离线队列驱动，播放窗口变化不能中断它。
                    if (offlineDemand(value)) return@forEach
                    val outsideWindow = value.roles == 1 && value.requests == 0 && value.timelineStart != Long.MAX_VALUE &&
                        (value.timelineEnd < positionMillis - StreamCacheTuning.PastKeepMillis ||
                            value.timelineStart > positionMillis + currentWindowMillis())
                    if (value.roles == 0 || (value.roles == 2 && blockNext) || value.prefixSuppressed || outsideWindow) {
                        value.epoch++
                        runCatching { value.activeCall?.cancel() }
                        if (value.roles == 0 || (value.roles == 2 && blockNext)) {
                            value.relayCalls.forEach { runCatching { it.cancel() } }
                            if (value.roles == 0) value.sockets.forEach { runCatching { it.close() } }
                        }
                        value.lastAttempt = 0L
                        synchronized(value.signal) { value.signal.notifyAll() }
                    }
                }
            } finally { controlPending.set(false) }
        } }.onFailure { controlPending.set(false) }
    }

    private inner class DownloadTask(val value: Entry, val refresh: Boolean, val epoch: Long) : Runnable, Comparable<DownloadTask> {
        private val priority = when {
            value.requests > 0 -> 0
            // 主动缓存排在临时预取之前，但仍让正在播放的读取优先。
            offlineDemand(value) -> 1
            value.roles == 2 -> 2
            else -> 1
        }
        private val order = sequence.incrementAndGet()
        override fun compareTo(other: DownloadTask): Int = priority.compareTo(other.priority).takeIf { it != 0 } ?: order.compareTo(other.order)
        override fun run() {
            if (value.epoch != epoch || !needed(value) || (value.roles == 2 && value.requests == 0 && !offlineDemand(value) && !allowedNext()) ||
                (!offlineDemand(value) && prefetchBudgetExhausted(value))) {
                value.downloading = false
                synchronized(value.signal) { value.signal.notifyAll() }
                return
            }
            download(value, refresh, epoch)
        }
    }

    /** 先在独立映射中计算完整角色快照再一次写入，避免锁外读取线程看到当前集被短暂清零而误断流。 */
    private fun refreshRoles() {
        val nextRoles = HashMap<Entry, Int>()
        fun mark(value: Entry, role: Int, seen: MutableSet<Entry>) {
            if (!seen.add(value)) return
            nextRoles[value] = (nextRoles[value] ?: 0) or role
            value.manifest?.let { manifest ->
                manifest.resources.forEach { mark(it, role, seen) }
                manifest.variants.forEach { mark(it, role, seen) }
                manifest.segments.forEach { mark(it.entry, role, seen) }
            }
        }
        current?.let { mark(it, 1, mutableSetOf()) }
        next?.let { mark(it, 2, mutableSetOf()) }
        entries.values.forEach { entry ->
            val targetRole = nextRoles[entry] ?: 0
            if (entry.roles != targetRole) entry.roles = targetRole
        }
        pruneInactiveEntries()
        scheduleDeletedCleanup()
    }

    /** 长时间追剧后按最近访问顺序裁剪非活跃内存注册表，防止热路径扫描表随观看时长无限增长。 */
    private fun pruneInactiveEntries() {
        if (entries.size <= 128) return
        val victims = entries.values
            .filter { !it.pinned && !it.offlineRun && it.roles == 0 && it.requests == 0 && !it.downloading && it.sockets.isEmpty() && it.relayCalls.isEmpty() }
            .sortedBy { it.lastAccess }
        val excess = (entries.size - 96).coerceAtLeast(0)
        if (excess <= 0 || victims.isEmpty()) return
        synchronized(registration) {
            victims.take(excess).forEach { candidate ->
                if (!candidate.pinned && !candidate.offlineRun && candidate.roles == 0 && candidate.requests == 0 && !candidate.downloading) {
                    entries.remove(candidate.request, candidate)
                    byId.remove(candidate.id, candidate)
                    candidate.ranges.values.forEach { span -> rangeFiles.remove(span.file.absolutePath, span) }
                }
            }
        }
    }

    /** 当上游媒体版本校验值（ETag / Last-Modified）发生变化时，立即作废旧稀疏区间，避免混入旧版本分片。 */
    private fun invalidateMismatchedSpans(value: Entry, validator: String?) {
        if (validator == null || value.ranges.isEmpty()) return
        synchronized(value.ranges) {
            value.ranges.values.forEach { span ->
                if (span.validator != validator) {
                    synchronized(span) {
                        if (span.validator != validator) {
                            span.available = 0L
                            span.validator = null
                        }
                    }
                }
            }
        }
    }

    private fun prefetchLoop(root: Entry, upcoming: Boolean) {
        try {
            while (!closed && !Thread.currentThread().isInterrupted && (if (upcoming) next === root else current === root)) {
                if (online() && (!upcoming || allowedNext())) prefetch(root, upcoming, 0)
                synchronized(playbackWakeSignal) { playbackWakeSignal.wait(400L) }
            }
        } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }

    private fun prefetch(
        value: Entry,
        upcoming: Boolean,
        depth: Int,
        activeLookahead: AtomicInteger = AtomicInteger(0),
    ) {
        if (depth > 4 || !needed(value)) return
        ensure(value)
        val manifest = value.manifest ?: return
        if (manifest.variants.isNotEmpty()) {
            // 只跟随播放器已选中的变体/音轨；未选中时仅保留清单，避免重复下载错误变体。
            val children = listOfNotNull(value.selectedVariant, value.selectedAudio).distinct()
            if (children.isEmpty()) return
            children.forEach(::ensure)
            children.forEach { prefetch(it, upcoming, depth + 1, activeLookahead) }
            return
        }
        val start = if (upcoming) 0L else positionMillis
        val end = start + if (upcoming) StreamCacheTuning.NextWindowMillis else currentWindowMillis()
        val windowSegments = manifest.segments.filter { it.start + it.duration > start && it.start < end && !segmentReady(it) }
        if (windowSegments.isEmpty()) return
        val multiStream = !upcoming && multiStreamBufferActive()
        val sampleHost = hostLimiter.hostOf(windowSegments.first().entry.resolvedBase.ifBlank { windowSegments.first().entry.url })
        val maxConcurrent = if (multiStream) {
            hostLimiter.allowedConcurrency(sampleHost, DownloadConcurrencyMode.STANDARD, foregroundBusy = false)
                .coerceIn(StreamCacheTuning.SegmentsPerTrack, StreamCacheTuning.MultiStreamSegmentsPerTrack)
        } else {
            StreamCacheTuning.SegmentsPerTrack
        }
        val alreadyInFlight = windowSegments.count { it.entry.downloading }
        val totalBudget = activeLookahead.addAndGet(alreadyInFlight)
        var slotsRemaining = (maxConcurrent - totalBudget).coerceAtLeast(0)
        if (slotsRemaining == 0) return
        for (segment in windowSegments) {
            if (slotsRemaining <= 0) break
            if (!needed(value) || Thread.currentThread().isInterrupted) return
            if (upcoming && !allowedNext()) return
            if (segment.entry.downloading) continue
            if (prefetchBudgetExhausted(segment.entry)) break
            segment.dependencies.forEach(::ensure)
            ensure(segment.entry)
            if (segment.entry.downloading) {
                activeLookahead.incrementAndGet()
                slotsRemaining--
            }
        }
    }

    private fun ensure(value: Entry) {
        synchronized(value.signal) {
            val now = System.currentTimeMillis()
            val refresh = value.manifest?.live == true && now - value.fetchedAt >= StreamCacheTuning.ManifestRefreshMillis
            val offline = offlineDemand(value)
            val retryCooldown = when {
                offline -> 800L
                value.requests > 0 && value.startFailure != null -> 1_000L
                else -> StreamCacheTuning.RetryMillis
            }
            if ((!offline && value.bypass) || (offline && value.offlineIssue?.terminal == true) ||
                value.downloading || (value.initialized && value.complete && !refresh) ||
                now - value.lastAttempt < retryCooldown || !needed(value) || !online()) return
            if ((value.roles == 2 && value.requests == 0 && !offline && !allowedNext()) ||
                (value.prefixSuppressed && value.manifest == null && !offline)) return
            if (!offline && value.initialized && value.manifest == null && prefetchBudgetExhausted(value)) return
            if (value.limited && !writeHasSpace(offline, 1L)) return
            value.limited = false
            value.startFailure = null
            value.downloading = true
            value.lastAttempt = now
            // 只要当前没有播放器读流占用，所有离线任务（含刚暂停的当前集）全部走 12 路离线独立高并发池。
            val targetPool = if (offline && value.requests == 0) offlineDownloads else downloads
            runCatching { targetPool.execute(DownloadTask(value, refresh, value.epoch)) }.onFailure { value.downloading = false }
        }
    }

    /** 输入：不支持 Range 的源；输出：放弃后续缓存并让播放器直连，已缓存的合法前缀仍可读取。 */
    private fun abandon(value: Entry) {
        value.bypass = true
        value.epoch++
        value.complete = false
        value.lastAttempt = 0L
        value.limited = false
        synchronized(value.signal) { value.signal.notifyAll() }
    }

    private fun initialize(value: Entry) = synchronized(value.signal) {
        if (value.initialized) return
        initialized.await()
        value.storageDir.mkdirs()
        if (!value.file.exists()) value.file.createNewFile()
        var promotedCompletedFromParts = false
        val restored = if (value.info.exists() && value.file.exists()) {
            runCatching {
                val properties = Properties().apply { value.info.inputStream().use { load(it) } }
                val savedAt = properties.getProperty("savedAt")?.toLongOrNull() ?: 0L
                val sourcePath = properties.getProperty("sourcePath").orEmpty()
                val currentPath = ContentCacheKey.sourcePath(value.url)
                val pinned = properties.getProperty("pinned") == "true"
                setPinned(value, pinned || value.offlineRun)
                value.offlineVariantId = properties.getProperty("offlineVariantId")?.takeIf { it.isNotBlank() }
                value.offlineAudioId = properties.getProperty("offlineAudioId")?.takeIf { it.isNotBlank() }
                // 主动缓存不设保鲜期：用户点选的离线内容必须跨进程重启和换片周期保留。
                if (savedAt <= 0L) return@runCatching false
                if (!pinned && (System.currentTimeMillis() - savedAt > StreamCacheTuning.SourceTtlMillis ||
                        (sourcePath.isNotBlank() && sourcePath != currentPath))) return@runCatching false
                value.savedAt = savedAt
                value.length = properties.getProperty("length", "-1").toLong()
                value.mime = properties.getProperty("mime", value.mime)
                value.resolvedBase = properties.getProperty("resolvedBase", value.url)
                value.validator = sanitizeStrongValidator(properties.getProperty("validator"))
                val propComplete = properties.getProperty("complete") == "true"
                val fileLen = value.file.length()
                if (propComplete && value.length >= 0L && fileLen == value.length) {
                    // 主元数据已原子落盘 complete=true；若上次完成瞬间强杀残留 .parts，直接清理即可。
                    if (value.partsFile.exists()) value.partsFile.delete()
                    value.segmentedMode = false
                    value.available = fileLen
                    value.segmentedDownloadedBytes = fileLen
                    value.complete = true
                } else {
                    val partsSnap = SegmentedPartsSnapshot.read(value.partsFile)
                    if (partsSnap != null) {
                        value.length = partsSnap.totalLength
                        value.validator = sanitizeStrongValidator(partsSnap.validator)
                        value.mime = partsSnap.mime
                        if (partsSnap.resolvedUrl.isNotBlank()) value.resolvedBase = partsSnap.resolvedUrl
                        if (partsSnap.isComplete && partsSnap.totalLength > 0L && fileLen == partsSnap.totalLength) {
                            // 上次分段下载已完成 fsync 与完整 .parts 落盘，仅在主元数据提交前强杀；直接晋升完成态。
                            value.segmentedMode = false
                            value.available = partsSnap.totalLength
                            value.segmentedDownloadedBytes = partsSnap.totalLength
                            value.complete = true
                            promotedCompletedFromParts = true
                        } else {
                            // 稀疏分段模式恢复：available 严格只取已校验的连续前缀且不超过物理文件长度，绝不把预分配空洞当作可读数据。
                            value.segmentedMode = true
                            value.available = partsSnap.contiguousPrefix.coerceAtMost(fileLen)
                            value.segmentedDownloadedBytes = partsSnap.downloadedBytes.coerceAtMost(fileLen)
                            value.complete = false
                        }
                    } else {
                        value.segmentedMode = false
                        value.available = fileLen
                        value.segmentedDownloadedBytes = fileLen
                        value.complete = false
                    }
                }
                if (properties.getProperty("manifest") == "true" && value.complete) {
                    value.manifest = parseManifest(value, value.file.readText(), value.resolvedBase)
                }
                true
            }.getOrDefault(false)
        } else false
        if (!restored) {
            // 保鲜期已过/换片/旧格式：清空磁盘前缀与元数据，下一次请求重新回源。
            value.info.delete()
            value.partsFile.delete()
            value.segmentedMode = false
            value.segmentedDownloadedBytes = 0L
            value.segmentedFallback = false
            value.length = -1L
            value.mime = "application/octet-stream"
            value.manifest = null
            value.validator = null
            value.resolvedBase = value.url
            value.savedAt = 0L
            value.complete = false
            val bytes = value.file.length()
            if (bytes > 0L) {
                FileOutputStream(value.file, false).use { }
                if (isPlaybackEntry(value)) adjustPlaybackBytes(-bytes)
            }
            value.available = 0L
        }
        value.initialized = true
        if (restored && promotedCompletedFromParts && runCatching { saveInfo(value) }.isSuccess) {
            value.partsFile.delete()
        }
    }

    private fun recordOfflineIssue(value: Entry, epoch: Long, issue: OfflineIssue) {
        synchronized(value.signal) {
            if (value.epoch == epoch && value.offlineRun) value.offlineIssue = issue
        }
    }

    private fun httpOfflineIssue(status: Int): OfflineIssue = when (status) {
        401, 403 -> OfflineIssue("片源拒绝下载（HTTP $status），请刷新片源或换线路", terminal = true)
        404, 410 -> OfflineIssue("视频地址已失效（HTTP $status），请刷新片源或换线路", terminal = true)
        408, 425, 429 -> OfflineIssue("片源暂时无法响应（HTTP $status），请稍后重试")
        in 500..599 -> OfflineIssue("片源服务器暂时不可用（HTTP $status），请稍后重试")
        else -> OfflineIssue("片源无法提供下载（HTTP $status），请换线路", terminal = true)
    }

    private fun currentConcurrencyMode(): DownloadConcurrencyMode =
        PlaybackNetworkPreferences.readDownloadConcurrency(appContext)

    private fun isForegroundPlaybackBusy(): Boolean = current != null && foregroundBuffering

    /**
     * 对符合条件的大体量直链 MP4 启用 IDM 多 Range 动态分块下载；
     * 返回 true 表示本轮已由多线程引擎接管结束（完成/暂停/终态/可重试错误），
     * 返回 false 表示源站不支持 206 或非直链大文件，应无感回退现有单连接下载。
     */
    private fun trySegmentedOfflineDownload(value: Entry, epoch: Long): Boolean {
        val result = SegmentedRangeDownloader.run(
            targetFile = value.file,
            partsFile = value.partsFile,
            existingPrefix = value.available,
            existingValidator = value.validator,
            existingLength = value.length,
            pool = offlineRangePool,
            limiter = hostLimiter,
            concurrencyMode = ::currentConcurrencyMode,
            foregroundBusy = ::isForegroundPlaybackBusy,
            shouldContinue = {
                !closed && value.epoch == epoch && offlineDemand(value) &&
                    value.requests == 0 && online() && !Thread.currentThread().isInterrupted
            },
            hasDiskSpace = { neededBytes -> diskHasSpace(neededBytes.coerceAtLeast(0L)) },
            openRange = { start, endInclusive, ifRange ->
                open(
                    value = value,
                    start = start,
                    end = endInclusive,
                    validator = ifRange,
                    onCallStart = { call ->
                        value.segmentedCalls += call
                        if (closed || value.epoch != epoch || !offlineDemand(value)) {
                            call.cancel()
                            throw IOException("Segmented range cancelled")
                        }
                    },
                    onCallEnd = { call -> value.segmentedCalls -= call },
                )
            },
            onPrepared = { totalLength, mime, validator, resolvedUrl, contiguousPrefix, downloadedBytes ->
                val updated = synchronized(value.signal) {
                    if (value.epoch != epoch) return@synchronized false
                    value.segmentedMode = true
                    value.length = totalLength
                    value.mime = mime
                    value.validator = validator
                    if (resolvedUrl.isNotBlank()) value.resolvedBase = resolvedUrl
                    value.available = contiguousPrefix
                    value.segmentedDownloadedBytes = downloadedBytes
                    value.signal.notifyAll()
                    true
                }
                // 预分配文件与启动并发线程前即原子落盘主元数据 .properties，进程强杀后重启可完整续传。
                if (updated) saveInfo(value)
            },
            onProgress = { contiguousPrefix, totalDownloaded, totalLength, mime, validator, activeWorkers, host ->
                synchronized(value.signal) {
                    if (value.epoch != epoch) return@synchronized
                    value.segmentedMode = true
                    value.length = totalLength
                    value.mime = mime
                    value.validator = validator
                    value.available = contiguousPrefix
                    value.segmentedDownloadedBytes = totalDownloaded
                    value.segmentedActiveWorkers = activeWorkers
                    if (host.isNotBlank()) value.segmentedHost = host
                    value.signal.notifyAll()
                }
            },
            onBytesWritten = { count ->
                recordDiskWrite(count)
                offlineSpeedMeter.recordBytes(count)
            },
            onCallEnded = { call -> value.segmentedCalls -= call },
        )
        synchronized(value.signal) { value.segmentedActiveWorkers = 0 }
        when (result.outcome) {
            SegmentedRangeDownloader.Outcome.COMPLETED -> {
                val committed = synchronized(value.signal) {
                    if (value.epoch != epoch) return@synchronized false
                    value.segmentedMode = false
                    value.complete = true
                    value.available = value.length
                    value.segmentedDownloadedBytes = value.length
                    value.bypass = false
                    value.offlineIssue = null
                    value.signal.notifyAll()
                    true
                }
                if (committed) {
                    value.fetchedAt = System.currentTimeMillis()
                    saveInfo(value)
                    // 仅在主元数据 .properties 原子提交 complete=true 后才清理 .parts，保证完成瞬间强杀零重下。
                    value.partsFile.delete()
                    if (!diskHasSpace(0L)) trim(value, offline = true)
                }
                return true
            }
            SegmentedRangeDownloader.Outcome.PAUSED_OR_CANCELLED -> {
                saveInfo(value)
                return true
            }
            SegmentedRangeDownloader.Outcome.FAILED_TERMINAL -> {
                recordOfflineIssue(value, epoch, OfflineIssue(result.errorMessage ?: "片源下载失败，请换线路", terminal = true))
                saveInfo(value)
                return true
            }
            SegmentedRangeDownloader.Outcome.FAILED_RETRYABLE -> {
                recordOfflineIssue(value, epoch, OfflineIssue(result.errorMessage ?: "多线程下载暂时中断，请重试"))
                saveInfo(value)
                return true
            }
            SegmentedRangeDownloader.Outcome.FALLBACK_SINGLE -> {
                val exited = exitSegmentedModeForSequentialWrite(value, markFallback = true)
                if (!exited) {
                    recordOfflineIssue(value, epoch, OfflineIssue("离线缓存文件整理失败，请稍后重试"))
                    return true
                }
                return false
            }
        }
    }

    /**
     * 从稀疏并行分段模式安全切换回顺序追加写入：
     * 必须在确认截断到已验证连续前缀成功后才删除 .parts 并解除 segmentedMode；截断失败则中止顺序写入，防止文件留洞损坏。
     */
    private fun exitSegmentedModeForSequentialWrite(value: Entry, markFallback: Boolean = false): Boolean {
        val exited = synchronized(value.signal) {
            if (value.segmentedActiveWorkers > 0) return@synchronized false
            if (value.segmentedMode || value.partsFile.exists()) {
                val safePrefix = value.available.coerceAtLeast(0L)
                val truncated = runCatching {
                    RandomAccessFile(value.file, "rw").use { raf ->
                        if (raf.length() > safePrefix) raf.setLength(safePrefix)
                    }
                    value.file.length() <= safePrefix
                }.getOrDefault(false)
                if (!truncated) return@synchronized false
                val actualLen = value.file.length().coerceAtMost(safePrefix)
                value.partsFile.delete()
                value.segmentedMode = false
                value.available = actualLen
                value.segmentedDownloadedBytes = actualLen
            }
            if (markFallback) value.segmentedFallback = true
            true
        }
        if (exited) saveInfoSafely(value)
        return exited
    }

    private fun download(value: Entry, refresh: Boolean, epoch: Long) {
        var stream: HttpMediaResponse? = null
        var currentCall: Call? = null
        var keepSocketAlive = false
        val offline = offlineDemand(value)
        var requestHost = hostLimiter.hostOf(value.resolvedBase.ifBlank { value.url })
        try {
            initialize(value)
            if (value.epoch != epoch || !needed(value) || (value.roles == 2 && value.requests == 0 && !offlineDemand(value) && !allowedNext()) ||
                (value.prefixSuppressed && !offlineDemand(value))) return
            if (value.complete && !refresh) return
            if (!online()) return
            // 仅对独立直链大文件启用 IDM 多 Range 并行分块；严禁对 HLS 子分片（.ts 等）做额外 0-0 探测造成双倍请求！
            if (offline && !refresh && !value.isPlaylistSegment && value.manifest == null && !value.auxiliary &&
                !value.segmentedFallback && value.requests == 0 && !isForegroundPlaybackBusy() &&
                !value.url.contains(".m3u", ignoreCase = true) && !value.mime.contains("mpegurl", ignoreCase = true)) {
                if (trySegmentedOfflineDownload(value, epoch)) return
                if (value.epoch != epoch || !needed(value) || value.complete) return
            }
            // 进入任何顺序写入路径前，若条目仍处于稀疏分段状态（如并行下载中途开始播放同一视频），必须先截断到连续前缀并清理 .parts。
            if (value.segmentedMode || value.partsFile.exists()) {
                if (!exitSegmentedModeForSequentialWrite(value)) {
                    if (offline) recordOfflineIssue(value, epoch, OfflineIssue("请停止当前视频播放后重试缓存"))
                    return
                }
            }
            val existingAvailable = if (refresh) 0L else value.available
            val previousValidator = sanitizeStrongValidator(value.validator)
            // 离线断点续传必须具备强校验器（强 ETag / Last-Modified）；无可靠校验器时绝不拼接旧前缀，从零单流下载。
            val canResumeOffline = !offline || previousValidator != null
            if (offline && existingAvailable > 0L && !canResumeOffline && value.requests > 0) {
                recordOfflineIssue(value, epoch, OfflineIssue("请停止当前视频播放后重试缓存"))
                return
            }
            val prefix = if (canResumeOffline) existingAvailable else 0L
            // HLS 子分片直接发起普通 GET（零 Range 探测回源惩罚，最大化命中 CDN 边缘缓存）；断点续传才带 Range。
            val probeRange = prefix == 0L && !refresh && value.manifest == null && !value.auxiliary && !value.isPlaylistSegment && (!offline || canResumeOffline)
            stream = open(
                value = value,
                start = when {
                    prefix > 0L -> prefix
                    probeRange -> 0L
                    else -> null
                },
                end = null,
                validator = previousValidator,
                onCallStart = { call ->
                    currentCall = call
                    value.activeCall = call
                    if (value.epoch != epoch || !needed(value)) {
                        call.cancel()
                        throw IOException("Media request cancelled")
                    }
                },
                onCallEnd = { call ->
                    if (value.activeCall === call) value.activeCall = null
                },
            )
            if (value.epoch != epoch || !needed(value)) return
            val finalUrl = stream.finalUrl
            if (finalUrl.isNotBlank()) {
                requestHost = hostLimiter.hostOf(finalUrl)
                if (value.manifest == null) value.resolvedBase = finalUrl
            }
            val status = stream.code
            val responseValidator = sanitizeStrongValidator(stream.header("ETag"))
                ?: sanitizeStrongValidator(stream.header("Last-Modified"))
            val sameRepresentation = if (offline) {
                previousValidator != null && (responseValidator == null || previousValidator == responseValidator)
            } else {
                previousValidator == null || responseValidator == null || previousValidator == responseValidator
            }
            if (status == 416 && prefix > 0 && stream.header("Content-Range") == "bytes */$prefix" &&
                (!offline || sameRepresentation && (value.length < 0L || value.length == prefix))) {
                keepSocketAlive = true
                value.length = prefix
                value.complete = true
                if (offline) value.bypass = false
                saveInfo(value)
                return
            }
            if (status !in 200..299 || offline && status != 200 && status != 206) {
                keepSocketAlive = true
                if (status == 429 || status == 503) {
                    val retryAfter = stream.header("Retry-After")?.toLongOrNull()
                    hostLimiter.onThrottled(requestHost, retryAfter)
                }
                if (offline) {
                    recordOfflineIssue(value, epoch, httpOfflineIssue(status))
                } else if (value.available == 0L && value.manifest == null &&
                    (retryablePlaybackStatus(status) || status in listOf(401, 403, 404, 410))) {
                    value.startFailure = epoch to status
                }
                return
            }
            if (!offline) {
                value.validator = responseValidator
                invalidateMismatchedSpans(value, responseValidator)
            }
            val mime = stream.contentType.substringBefore(';').trim()
            if (offline && (mime.equals("text/html", true) || mime.contains("json", true))) {
                throw OfflineResponseException("片源返回了网页或错误信息，请刷新片源或换线路")
            }
            val source = stream.bodySource() ?: throw IOException("Empty response")
            var isManifest = mime.contains("mpegurl", true) || value.manifest != null
            if (prefix == 0L || offline && status == 200) {
                // 使用 Okio peek() 零拷贝嗅探前 32 字节，无需额外 BufferedInputStream 包装。
                val peek = source.peek()
                val probe = ByteArray(32)
                val count = peek.read(probe)
                val header = if (count > 0) probe.decodeToString(endIndex = count).trimStart('\uFEFF', ' ', '\r', '\n', '\t') else ""
                if (header.startsWith("#EXTM3U")) isManifest = true
                if (offline) {
                    if (count < 0) throw IOException("Empty response")
                    if (header.startsWith("<!doctype", true) || header.startsWith("<html", true)) {
                        throw OfflineResponseException("片源返回了网页或错误信息，请刷新片源或换线路")
                    }
                }
                if (!offline && probeRange && status != 206 && !isManifest) {
                    // No Range support. Retain the total for suffix requests through the header-aware relay.
                    if (value.hasRequestContext) value.length = stream.contentLength
                    abandon(value)
                    return
                }
            }
            if (isManifest) {
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(StreamCacheTuning.ReadBytes)
                while (output.size() <= StreamCacheTuning.ManifestLimitBytes) {
                    val count = source.read(buffer, 0, buffer.size)
                    if (count < 0) {
                        keepSocketAlive = true
                        break
                    }
                    output.write(buffer, 0, count)
                }
                val bytes = output.toByteArray()
                if (bytes.size > StreamCacheTuning.ManifestLimitBytes) {
                    throw OfflineResponseException("片源的播放列表过大，无法离线缓存")
                }
                val text = bytes.toString(Charsets.UTF_8)
                val normalized = text.removePrefix("\uFEFF")
                if (!normalized.trimStart().startsWith("#EXTM3U")) {
                    throw OfflineResponseException("片源返回了无效的播放列表，请换线路")
                }
                if (value.epoch != epoch || !needed(value)) return
                val data = normalized.toByteArray()
                val manifest = parseManifest(value, normalized, finalUrl)
                val manifestBytes = (data.size - value.available).coerceAtLeast(0L)
                if (!writeHasSpace(offline, manifestBytes) || !diskHasSpace(data.size.toLong())) {
                    trim(value, offline, manifestBytes, diskBytes = data.size.toLong())
                }
                synchronized(value.signal) {
                    if (value.epoch != epoch || !needed(value)) return
                    if (offline && prefix > 0L && value.requests > 0) {
                        value.offlineIssue = OfflineIssue("请停止当前视频播放后重试缓存")
                        return
                    }
                    val oldLength = value.available
                    if (!writeHasSpace(offline, (data.size - oldLength).coerceAtLeast(0L)) ||
                        !diskHasSpace(data.size.toLong())) {
                        value.limited = true
                        return
                    }
                    val growth = if (isPlaybackEntry(value)) data.size - oldLength else 0L
                    if (!writeWithinPlaybackBudget(growth) { replaceCacheFile(value.file) { it.writeBytes(data) } }) {
                        value.limited = true
                        return
                    }
                    recordDiskWrite(manifestBytes)
                    value.mime = "application/vnd.apple.mpegurl"
                    value.resolvedBase = finalUrl
                    value.manifest = manifest
                    value.available = data.size.toLong()
                    value.length = data.size.toLong()
                    value.validator = responseValidator
                    invalidateMismatchedSpans(value, responseValidator)
                    value.complete = true
                }
                if (!offline && value.roles != 0) wakePlaybackPrefetch()
            } else {
                val rangeHeader = stream.header("Content-Range").orEmpty()
                val contentLength = stream.contentLength
                var rangeEnd: Long? = null
                if (status == 206) {
                    if (offline) {
                        val range = StreamCacheTuning.ContentRange.matchEntire(rangeHeader)?.groupValues
                        val start = range?.get(1)?.toLongOrNull()
                        val end = range?.get(2)?.toLongOrNull()
                        val total = range?.get(3)?.toLongOrNull()
                        if (start != prefix || end == null || end < prefix || end == Long.MAX_VALUE ||
                            (total != null && end >= total) || (contentLength >= 0L && contentLength != end - prefix + 1L) ||
                            (prefix > 0L && (!sameRepresentation || total != null && value.length >= 0L && total != value.length))) {
                            throw OfflineResponseException("片源返回的分段数据与缓存不一致，请换线路")
                        }
                        rangeEnd = end
                    } else if (prefix > 0L) {
                        val returnedStart = Regex("bytes (\\d+)-").find(rangeHeader)?.groupValues?.get(1)?.toLongOrNull()
                        if (returnedStart != prefix) {
                            // 非法 206：保留合法前缀，停止播放预取。
                            abandon(value)
                            throw IOException("Mismatched Content-Range")
                        }
                    }
                }
                val resumed = prefix > 0L && status == 206
                if (prefix > 0L && !resumed && !offline) {
                    // 播放预取保留合法前缀，将忽略 Range 的地址交回播放器直连。
                    abandon(value)
                    return
                }
                val start = if (resumed) prefix else 0L
                val contentRange = if (!offline || status == 206) {
                    rangeHeader.substringAfterLast('/', "").toLongOrNull()
                } else null
                val length = contentRange ?: contentLength.takeIf { it >= 0L }?.let { start + it } ?: -1L
                val output = synchronized(value.signal) {
                    if (value.epoch != epoch || !needed(value)) return
                    val priorPrefix = value.available.coerceAtLeast(prefix)
                    val restarting = offline && priorPrefix > 0L && !resumed
                    if (restarting && value.requests > 0) {
                        // 已发出响应头的播放请求读完前，保留其正在读取的旧文件。
                        value.offlineIssue = OfflineIssue("请停止当前视频播放后重试缓存")
                        return
                    }
                    if (restarting && priorPrefix <= value.fullRestartHighWater &&
                        value.stalledFullRestarts >= StreamCacheTuning.FullRestartLimit) {
                        throw OfflineResponseException("片源多次中断且无法续传，请重试或换线路")
                    }
                    val diskLen = value.file.length()
                    if (resumed && diskLen != prefix) {
                        // 二次兜底：仅当磁盘比已验证前缀更长（残留尾段）时截断对齐；短于前缀绝不零填充，直接中止续传。
                        val aligned = diskLen > prefix && runCatching {
                            RandomAccessFile(value.file, "rw").use { it.setLength(prefix) }
                            value.file.length() == prefix
                        }.getOrDefault(false)
                        if (!aligned) {
                            if (offline) value.offlineIssue = OfflineIssue("缓存文件校验异常，请重试")
                            return
                        }
                    }
                    FileOutputStream(value.file, resumed).also {
                        if (restarting) {
                            if (priorPrefix > value.fullRestartHighWater) {
                                value.fullRestartHighWater = priorPrefix
                                value.stalledFullRestarts = 0
                            } else {
                                value.stalledFullRestarts++
                            }
                            // 完整响应已校验，从零重写并扣除旧前缀的占用。
                            value.available = 0L
                            value.segmentedDownloadedBytes = 0L
                            if (isPlaybackEntry(value)) adjustPlaybackBytes(-priorPrefix)
                        }
                        value.length = length
                        value.mime = mime.ifBlank { "application/octet-stream" }
                        if (offline) {
                            value.validator = if (resumed) responseValidator ?: previousValidator else responseValidator
                            invalidateMismatchedSpans(value, value.validator)
                        }
                        value.signal.notifyAll()
                    }
                }
                output.use { fileOut ->
                    // HLS 子分片写完后统一 saveInfo 一次，省去每片额外一次 .tmp 创建与 rename 磁盘开销。
                    if (offline && !value.isPlaylistSegment) saveInfo(value)
                    val buffer = ByteArray(StreamCacheTuning.ReadBytes)
                    while (needed(value) && value.epoch == epoch && (!value.prefixSuppressed || offlineDemand(value)) && !Thread.currentThread().isInterrupted) {
                        if (value.roles == 2 && value.requests == 0 && !offlineDemand(value) && !allowedNext()) break
                        if (!offlineDemand(value) && prefetchBudgetExhausted(value)) { value.lastAttempt = 0L; break }
                        if (offline && value.length > 0L && value.available == value.length) {
                            if (contentLength < 0L) {
                                val extra = ByteArray(1)
                                if (source.read(extra, 0, 1) >= 0) {
                                    throw OfflineResponseException("片源返回的内容超出声明长度，请换线路")
                                }
                            }
                            keepSocketAlive = true
                            value.complete = true
                            break
                        }
                        val count = source.read(buffer, 0, buffer.size)
                        if (count < 0) {
                            keepSocketAlive = true
                            if (offline && (value.available == start || rangeEnd?.let { value.available <= it } == true ||
                                    status == 200 && length >= 0L && value.available != length)) {
                                throw IOException("Incomplete response")
                            }
                            value.complete = value.length < 0L || value.available == value.length
                            if (value.length < 0L) value.length = value.available
                            break
                        }
                        if (offline && (value.epoch != epoch || !needed(value))) break
                        if (rangeEnd?.let { count > it - value.available + 1L } == true) {
                            throw OfflineResponseException("片源返回的分段数据超出声明范围，请换线路")
                        }
                        val bytes = count.toLong()
                        val writingOffline = offlineDemand(value)
                        if (!writeHasSpace(writingOffline, bytes)) trim(value, writingOffline, bytes)
                        val written = synchronized(value.signal) {
                            if (value.epoch != epoch || (offline && !needed(value))) return@synchronized false
                            if (!writeHasSpace(writingOffline, bytes)) {
                                value.limited = true
                                return@synchronized false
                            }
                            val growth = if (isPlaybackEntry(value)) bytes else 0L
                            try {
                                if (!writeWithinPlaybackBudget(growth) { fileOut.write(buffer, 0, count) }) {
                                    value.limited = true
                                    return@synchronized false
                                }
                            } catch (failure: IOException) {
                                // 部分写入时保留已确认的连续前缀，避免下次续传重复追加。
                                runCatching { fileOut.channel.truncate(value.available) }
                                if (!diskHasSpace(bytes)) value.limited = true
                                throw failure
                            }
                            value.available += count
                            if (offline) value.segmentedDownloadedBytes = value.available
                            value.signal.notifyAll()
                            true
                        }
                        if (!written) break
                        recordDiskWrite(bytes)
                        if (offline) offlineSpeedMeter.recordBytes(bytes)
                        else playbackSpeedMeter.recordBytes(bytes)
                    }
                }
            }
            if (value.complete && value.epoch == epoch) {
                if (offline) {
                    value.bypass = false
                    value.offlineIssue = null
                    hostLimiter.onSuccess(requestHost, currentConcurrencyMode())
                } else {
                    hostLimiter.onSuccess(requestHost, DownloadConcurrencyMode.STANDARD)
                }
            }
            value.fetchedAt = System.currentTimeMillis()
            if (value.complete && value.manifest == null && (value === current || value === next)) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(value.file.absolutePath)
                    value.mediaDurationMillis = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                } catch (_: Exception) { /* 未知格式保持字节显示，不猜测时长。 */ }
                finally { runCatching { retriever.release() } }
            }
            saveInfo(value)
            // 离线模式磁盘充裕时不再在每片末尾争抢全局 @Synchronized trim 锁，避免 16 路并发串行化。
            if (!offline || !diskHasSpace(0L)) trim(value, offline)
        } catch (error: Exception) {
            val intentionalCancel = currentCall?.isCanceled() == true || closed || value.epoch != epoch || !offlineDemand(value)
            if (offline && !intentionalCancel) {
                if (error is SocketTimeoutException) hostLimiter.onTimeout(requestHost)
                if (error is IOException && !diskHasSpace(1L)) value.limited = true
                val issue = when (error) {
                    is OfflineResponseException -> OfflineIssue(error.message.orEmpty(), terminal = true)
                    is SocketTimeoutException -> OfflineIssue("片源连接或读取超时，请重试或换线路")
                    is UnknownHostException -> OfflineIssue("无法解析片源地址，请检查网络或换线路")
                    else -> OfflineIssue("视频数据传输中断，请重试或换线路")
                }
                recordOfflineIssue(value, epoch, issue)
            }
            // 保留已有部分落盘数据的元数据，确保暂停/重启后准确续传。
            if (value.available > 0L || !value.isPlaylistSegment) {
                runCatching { saveInfo(value) }
            }
        } finally {
            stream?.let { res ->
                if (keepSocketAlive) res.close() else res.cancelAndClose()
                if (value.activeCall === res.call) value.activeCall = null
            }
            if (value.activeCall === currentCall) value.activeCall = null
            value.downloading = false
            synchronized(value.signal) { value.signal.notifyAll() }
            if (offline) synchronized(offlineWakeSignal) { offlineWakeSignal.notifyAll() }
            else if (value.roles != 0) wakePlaybackPrefetch()
            scheduleDeletedCleanup()
        }
    }

    private inline fun replaceCacheFile(file: File, write: (File) -> Unit) {
        val parent = file.parentFile ?: offlineDirectory
        parent.mkdirs()
        val temporary = File(parent, file.name + ".tmp")
        try {
            write(temporary)
            if (!temporary.renameTo(file)) throw IOException("Unable to replace cache file")
        } finally {
            temporary.delete()
        }
    }

    private fun saveInfo(value: Entry) = synchronized(value.signal) {
        if (!value.initialized || !value.file.exists()) return
        value.savedAt = System.currentTimeMillis()
        Properties().apply {
            setProperty("length", value.length.toString())
            setProperty("mime", value.mime)
            setProperty("complete", value.complete.toString())
            setProperty("manifest", (value.manifest != null).toString())
            setProperty("resolvedBase", value.resolvedBase)
            value.validator?.let { setProperty("validator", it) }
            // 原始地址仅作为回源元数据保存，不参与缓存键。
            setProperty("sourceUrl", value.url)
            setProperty("sourcePath", ContentCacheKey.sourcePath(value.url))
            if (value.hasRequestContext) setProperty("requestFingerprint", value.request.fingerprint)
            setProperty("savedAt", value.savedAt.toString())
            setProperty("pinned", value.pinned.toString())
            value.offlineVariantId?.let { setProperty("offlineVariantId", it) }
            value.offlineAudioId?.let { setProperty("offlineAudioId", it) }
        }.let { properties ->
            replaceCacheFile(value.info) { file -> file.outputStream().use { properties.store(it, null) } }
        }
    }

    private fun parseManifest(value: Entry, text: String, base: String): Manifest {
        val manifestHeaders = checkNotNull(value.requestHeaders)
        // Relative and absolute children inherit the headers actually permitted on this playlist.
        val childHeaders = if (manifestHeaders.isEmpty()) manifestHeaders
            else MediaRequestHeaders.forRedirect(manifestHeaders, URL(value.url), URL(base))
        val segments = mutableListOf<Segment>()
        val variants = mutableListOf<Entry>()
        val resources = mutableListOf<Entry>()
        val result = StringBuilder()
        var pendingDuration = 0L
        var elapsed = 0L
        var variant = false
        var pendingRangeLength: Long? = null
        var pendingRangeOffset: Long? = null
        var previousRangeEnd = 0L
        var currentKey: Entry? = null
        var currentMap: Entry? = null
        var firstAudio: Entry? = null
        var defaultAudio: Entry? = null
        fun resolve(raw: String): Entry? {
            val resolved = runCatching { URI(base).resolve(raw).toString() }.getOrNull() ?: return null
            if (!resolved.startsWith("http://", true) && !resolved.startsWith("https://", true)) return null
            return childEntry(value, resolved, childHeaders).also { it.roles = it.roles or value.roles }
        }
        for (raw in text.lineSequence()) {
            var line = raw.trim()
            when {
                line.startsWith("#EXTINF:") -> pendingDuration = ((line.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0) * 1000.0).toLong().coerceAtLeast(0L)
                line.startsWith("#EXT-X-STREAM-INF:") -> variant = true
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val range = line.substringAfter(':').split('@')
                    pendingRangeLength = range[0].toLongOrNull()
                    pendingRangeOffset = range.getOrNull(1)?.toLongOrNull()
                }
            }
            if (line.startsWith("#EXT-X-KEY:") && line.contains("METHOD=NONE")) currentKey = null
            if (line.startsWith("#") && line.contains("URI=\"")) {
                line = Regex("URI=\"([^\"]+)\"").replace(line) { match ->
                    val child = resolve(match.groupValues[1])
                    if (child == null) match.value else {
                        resources += child
                        if (raw.startsWith("#EXT-X-KEY:")) currentKey = child
                        if (raw.startsWith("#EXT-X-MAP:")) currentMap = child
                        if (raw.startsWith("#EXT-X-KEY:") || raw.startsWith("#EXT-X-MAP:")) child.auxiliary = true
                        if (raw.startsWith("#EXT-X-MEDIA:") && raw.contains("TYPE=AUDIO")) {
                            if (firstAudio == null) firstAudio = child
                            if (raw.contains("DEFAULT=YES")) defaultAudio = child
                            child.parentAudioMasters += value
                        }
                        "URI=\"${localUrl(child)}\""
                    }
                }
                if (raw.startsWith("#EXT-X-KEY:") && raw.contains("METHOD=NONE")) currentKey = null
            } else if (line.isNotBlank() && !line.startsWith("#")) {
                val child = resolve(line)
                if (child != null) {
                    line = localUrl(child)
                    if (variant || pendingDuration == 0L) {
                        variants += child
                        child.parentMasters += value
                        variant = false
                    } else {
                        val rangeEnd = pendingRangeLength?.let { (pendingRangeOffset ?: previousRangeEnd) + it }
                        if (rangeEnd != null) previousRangeEnd = rangeEnd
                        child.isPlaylistSegment = true
                        val segment = Segment(child, elapsed, pendingDuration, rangeEnd, listOfNotNull(currentKey, currentMap))
                        segments += segment
                        child.timelineStart = min(child.timelineStart, elapsed)
                        child.timelineEnd = if (child.timelineEnd == Long.MAX_VALUE) elapsed + pendingDuration else maxOf(child.timelineEnd, elapsed + pendingDuration)
                        elapsed += pendingDuration
                        pendingDuration = 0L
                        pendingRangeLength = null
                        pendingRangeOffset = null
                    }
                }
            }
            result.append(line).append('\n')
        }
        return Manifest(result.toString(), segments, variants, resources.distinct(), !text.contains("#EXT-X-ENDLIST") && variants.isEmpty(), defaultAudio ?: firstAudio)
    }

    private fun segmentReady(segment: Segment): Boolean = segment.dependencies.all { it.complete } &&
        (segment.neededEnd?.let { segment.entry.available >= it } ?: segment.entry.complete)

    private fun stats(value: Entry, start: Long, depth: Int = 0): StreamCacheStats {
        if (depth > 4) return StreamCacheStats()
        val manifest = value.manifest
        if (manifest == null) return StreamCacheStats(durationMillis = if (value.complete) value.mediaDurationMillis else 0L, totalDurationMillis = value.mediaDurationMillis, bytes = value.available + value.ranges.values.sumOf { it.available }, complete = value.complete)
        if (manifest.variants.isNotEmpty()) {
            // 播放器尚未选择变体时只报告清单就绪，不计入任何未选中变体的分片。
            val video = value.selectedVariant?.let { stats(it, start, depth + 1) } ?: return StreamCacheStats()
            val audioEntry = value.selectedAudio ?: return video
            val audio = stats(audioEntry, start, depth + 1)
            val duration = if (audio.totalDurationMillis > 0 && video.totalDurationMillis > 0) min(audio.totalDurationMillis, video.totalDurationMillis) else maxOf(audio.totalDurationMillis, video.totalDurationMillis)
            return StreamCacheStats(min(video.durationMillis, audio.durationMillis), duration, video.bytes + audio.bytes, video.complete && audio.complete)
        }
        var duration = 0L
        var continuous = true
        for (segment in manifest.segments) {
            if (segment.start + segment.duration <= start) continue
            if (continuous && segmentReady(segment)) duration += segment.duration - (start - segment.start).coerceAtLeast(0L)
            else continuous = false
        }
        val bytes = (manifest.segments.map { it.entry } + manifest.resources).distinct().sumOf { it.available }
        return StreamCacheStats(duration, manifest.duration, bytes, !manifest.live && manifest.segments.isNotEmpty() && manifest.segments.all(::segmentReady))
    }

    /**
     * 输入：回源地址、内容身份键、进度回调与取消判断；
     * 输出：完整下载整棵播放树（清单 + 已选变体/音轨 + 全部分片 + 密钥/init map），供断网起播。
     * 该函数在离线队列工作线程阻塞执行，内部只做调度，实际网络任务仍由下载池并发完成。
     */
    fun downloadOffline(
        url: String,
        contentKey: String,
        onProgress: (OfflineDownloadProgress) -> Unit = {},
        cancelled: () -> Boolean = { false },
        networkAllowed: () -> Boolean = ::offlineAllowed,
        headers: Map<String, String> = emptyMap(),
    ): OfflineDownloadResult {
        initialized.await()
        val root = synchronized(playbackSelection) {
            offlineEntry(url, contentKey, headers).also { value ->
                offlineRoots[contentKey] = value
                collectTree(value).forEach { it.deleteWhenUnused = false }
                markOffline(value)
            }
        }
        var lastBytes = -1L
        var idleSince = SystemClock.elapsedRealtime()
        offlineSpeedMeter.reset()
        try {
            initialize(root)
            while (!closed) {
                if (cancelled()) return OfflineDownloadResult(root.id, false, true)
                if (!networkAllowed() || !offlineAllowed()) {
                    return OfflineDownloadResult(root.id, waitingForNetwork = true)
                }
                val failure = driveOffline(root)
                val progress = offlineProgress(root)
                if (progress.fraction == 1f && driveOffline(root) == null && offlineTreeComplete(root)) {
                    root.fetchedAt = System.currentTimeMillis()
                    saveInfo(root)
                    onProgress(progress)
                    return OfflineDownloadResult(root.id, true, false)
                }
                onProgress(progress)
                if (failure != null) return offlineFailure(root, failure)
                if (!online()) return OfflineDownloadResult(root.id, waitingForNetwork = true)
                val now = SystemClock.elapsedRealtime()
                if (progress.bytes != lastBytes) {
                    lastBytes = progress.bytes
                    idleSince = now
                }
                if (now - idleSince > StreamCacheTuning.OfflineIdleMillis) {
                    val issue = collectTree(root).firstNotNullOfOrNull { value ->
                        if (value.offlineRun && !value.complete) value.offlineIssue else null
                    }
                    return offlineFailure(root, issue?.message ?: "下载超时，请重试或换线路")
                }
                synchronized(offlineWakeSignal) {
                    offlineWakeSignal.wait(StreamCacheTuning.WaitMillis)
                }
            }
            return OfflineDownloadResult(root.id, false, true)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            return OfflineDownloadResult(root.id, false, true)
        } catch (_: IOException) {
            return offlineFailure(root, "无法读写缓存文件，请检查设备存储后重试")
        } finally {
            offlineSpeedMeter.reset()
            stopOfflineTree(root)
            saveInfoSafely(root)
        }
    }

    /** 输入：根条目；输出：暂停时立即停止所有分支的下载任务，已落盘前缀保留供续传。 */
    fun pauseOffline(url: String, contentKey: String, headers: Map<String, String> = emptyMap()) {
        offlinePolicyCheckedAt = 0L
        val root = findEntry(url, contentKey, headers) ?: return
        stopOfflineTree(root)
        saveInfoSafely(root)
    }

    /** Restore logical ownership from the existing queue file, including older URL-shared downloads. */
    fun restoreOfflineOwners(owners: List<Pair<String, String>>) =
        restoreOfflineOwnersWithHeaders(owners.map { (url, key) -> OfflineCacheOwner(url, key) })

    fun restoreOfflineOwnersWithHeaders(owners: List<OfflineCacheOwner>) {
        initialized.await()
        owners.forEach { (url, key, headers) ->
            val root = offlineEntry(url, key, headers)
            offlineRoots[key] = root
            restoreTree(root).forEach { value ->
                synchronized(value.signal) {
                    setPinned(value, true)
                    value.deleteWhenUnused = false
                }
            }
        }
    }

    /**
     * 启动对账清扫：以 offline-cache.json 为唯一事实来源，恢复所有有效离线归属，
     * 并立即清理 filesDir/video-stream-cache 中所有不再属于任何离线记录的孤儿文件（含历史漏删的 pinned=true 幽灵文件）。
     */
    fun reconcileOfflineOwners(owners: List<OfflineCacheOwner>): Long {
        restoreOfflineOwnersWithHeaders(owners)
        var freed = 0L
        synchronized(playbackSelection) {
            val playing = listOfNotNull(current, next).flatMap { collectTree(it) }.toSet()
            val ownedRoots = offlineRoots.values.distinct()
            val ownedTree = ownedRoots.flatMap { collectTree(it) }.toSet()
            val activeEntries = byId.values.filter { it.offlineRun || it.downloading || it.requests > 0 || it.roles != 0 }.toSet()
            val retainedEntries = playing + ownedTree + activeEntries
            val retainedIds = retainedEntries.map { it.id }.toSet()
            val retainedPrefixes = (ownedRoots.map { it.id } + playing.map { it.id } + activeEntries.map { it.id }).toSet()
            fun isRetained(baseId: String): Boolean {
                if (baseId in retainedIds) return true
                return retainedPrefixes.any { prefix -> baseId == prefix || baseId.startsWith("$prefix-") }
            }
            offlineDirectory.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                val baseId = file.nameWithoutExtension.substringBefore("-range-")
                if (isRetained(baseId)) return@forEach
                synchronized(registration) {
                    val existing = byId[baseId]
                    if (existing != null && (existing.downloading || existing.requests > 0 || existing.roles != 0 || existing.offlineRun)) {
                        return@synchronized
                    }
                    if (existing != null && existing.storageDir == offlineDirectory) {
                        existing.pinned = false
                        entries.remove(existing.request, existing)
                        byId.remove(existing.id, existing)
                    }
                    val size = file.length()
                    if (file.delete()) freed += size
                }
            }
        }
        return freed
    }

    private fun restoreTree(root: Entry): List<Entry> {
        val seen = mutableSetOf<Entry>()
        fun visit(value: Entry, depth: Int) {
            if (depth > 8 || !seen.add(value)) return
            initialize(value)
            value.manifest?.let { manifest ->
                (manifest.resources + manifest.variants + manifest.segments.map { it.entry } +
                    manifest.segments.flatMap { it.dependencies }).forEach { visit(it, depth + 1) }
            }
        }
        visit(root, 0)
        return seen.toList()
    }

    /** 校验某条已标记完成的离线缓存是否在磁盘上完整可读（含 HLS 变体与音轨依赖树）。 */
    fun verifyOfflineIntegrity(url: String, contentKey: String, headers: Map<String, String> = emptyMap()): Boolean {
        initialized.await()
        if (url.isBlank()) return false
        val root = offlineEntry(url, contentKey, headers)
        val tree = restoreTree(root)
        if (!offlineTreeComplete(root)) return false
        fun diskOk(value: Entry, depth: Int): Boolean {
            if (depth > 6 || !value.file.isFile || value.partsFile.exists()) return false
            if (value.length >= 0L && value.file.length() < value.length) return false
            val manifest = value.manifest ?: return value.file.length() > 0L
            if (manifest.variants.isNotEmpty()) {
                val video = offlineVariant(value, manifest) ?: return false
                val audio = offlineAudio(value, manifest)
                return diskOk(video, depth + 1) && (audio == null || diskOk(audio, depth + 1))
            }
            return manifest.segments.isNotEmpty() && manifest.segments.all { seg ->
                diskOk(seg.entry, depth + 1) && seg.dependencies.all { dep -> diskOk(dep, depth + 1) }
            }
        }
        return tree.isNotEmpty() && diskOk(root, 0)
    }

    /** Release one record; shared HLS resources and active playback remain available. */
    fun deleteOffline(url: String, contentKey: String, headers: Map<String, String> = emptyMap()): Long {
        val root = offlineEntry(url, contentKey, headers)
        offlineRoots.remove(contentKey, root)
        val candidates = restoreTree(root)
        val retained = offlineRoots.values.distinct().flatMap { restoreTree(it) }.toSet()
        candidates.filter { it !in retained }.forEach { value ->
            synchronized(value.signal) {
                setPinned(value, false)
                value.offlineRun = false
                value.deleteWhenUnused = true
                if (value.requests == 0) {
                    value.epoch++
                    runCatching { value.activeCall?.cancel() }
                    value.segmentedCalls.forEach { runCatching { it.cancel() } }
                    value.segmentedCalls.clear()
                }
            }
            saveInfoSafely(value)
        }
        var freed = cleanupDeletedEntries()
        // 兜底扫除未完成 HLS 清单或换址遗留的子分片文件（仅删除归属该 root 前缀且无其他离线/播放引用的孤儿文件）。
        freed += synchronized(playbackSelection) {
            var orphanFreed = 0L
            val playing = listOfNotNull(current, next).flatMap { collectTree(it) }.toSet()
            val stillOwned = offlineRoots.values.distinct()
            val protectedIds = (retained + playing + stillOwned.flatMap { collectTree(it) }).map { it.id }.toSet()
            val protectedPrefixes = (stillOwned.map { it.id } + playing.map { it.id }).toSet()
            if (root !in playing && root !in retained && root.requests == 0 && !root.downloading && root.roles == 0) {
                val rootPrefix = "${root.id}-"
                offlineDirectory.listFiles()?.forEach { file ->
                    if (!file.isFile) return@forEach
                    val baseId = file.nameWithoutExtension.substringBefore("-range-")
                    if (baseId != root.id && !baseId.startsWith(rootPrefix)) return@forEach
                    if (baseId in protectedIds || protectedPrefixes.any { p -> baseId == p || baseId.startsWith("$p-") }) return@forEach
                    synchronized(registration) {
                        val existing = byId[baseId]
                        if (existing != null && (existing.downloading || existing.requests > 0 || existing.roles != 0 || existing.offlineRun)) {
                            return@synchronized
                        }
                        if (existing != null && existing.storageDir == offlineDirectory) {
                            existing.pinned = false
                            entries.remove(existing.request, existing)
                            byId.remove(existing.id, existing)
                        }
                        val size = file.length()
                        if (file.delete()) orphanFreed += size
                    }
                }
            }
            orphanFreed
        }
        scheduleDeletedCleanup()
        return freed
    }

    private fun scheduleDeletedCleanup() {
        if (closed || byId.values.none { it.deleteWhenUnused }) return
        runCatching { control.execute { cleanupDeletedEntries() } }
    }

    private fun cleanupDeletedEntries(): Long = synchronized(playbackSelection) {
        var freed = 0L
        val playing = listOfNotNull(current, next).flatMap { collectTree(it) }.toSet()
        val owned = offlineRoots.values.distinct().flatMap { collectTree(it) }.toSet()
        byId.values.toList().distinct().forEach { value ->
            if (value in playing || value in owned || !value.deleteWhenUnused) return@forEach
            synchronized(value.signal) {
                synchronized(registration) reclaim@{
                    if (byId[value.id] !== value || !value.deleteWhenUnused || value.pinned || value.downloading ||
                        value.requests > 0 || value.roles != 0) return@reclaim
                    val storageFiles = value.storageDir.listFiles()?.filter { it.isFile && it.nameWithoutExtension.substringBefore("-range-") == value.id }.orEmpty()
                    val rangeDirFiles = if (value.storageDir == playbackDirectory) emptyList()
                    else playbackDirectory.listFiles()?.filter { it.isFile && it.nameWithoutExtension.substringBefore("-range-") == value.id }.orEmpty()
                    val files = storageFiles + rangeDirFiles
                    if (files.any { (activeRangeFiles[it.absolutePath]?.get() ?: 0L) > 0L }) return@reclaim
                    value.partsFile.delete()
                    var removedAll = true
                    files.forEach { file ->
                        val size = if (file.extension == "bin") file.length() else 0L
                        val inPlayback = file.parentFile == playbackDirectory
                        if (file.delete()) {
                            freed += size
                            if (inPlayback) adjustPlaybackBytes(-size)
                            rangeFiles.remove(file.absolutePath)
                        } else if (file.exists()) removedAll = false
                    }
                    if (!removedAll) return@reclaim
                    entries.remove(value.request, value)
                    byId.remove(value.id, value)
                }
            }
        }
        freed
    }

    /** 输入：根条目；输出：已完成主动缓存在磁盘上的实际占用。 */
    fun offlineBytes(url: String, contentKey: String, headers: Map<String, String> = emptyMap()): Long {
        val root = findEntry(url, contentKey, headers) ?: return 0L
        return offlineDirectory.listFiles()?.filter { file ->
            file.isFile && file.extension == "bin" && file.nameWithoutExtension.substringBefore("-range-").let { base ->
                base == root.id || base.startsWith("${root.id}-")
            }
        }?.sumOf { it.length() } ?: 0L
    }

    /** 实时统计在线播放临时缓存占用（cacheDir/video-playback-cache）。 */
    fun playbackCacheBytes(): Long =
        playbackDirectory.listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() }

    /** 实时统计离线缓存目录实际磁盘占用（filesDir/video-stream-cache）。 */
    fun offlineDirectoryBytes(): Long =
        offlineDirectory.listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() }

    /** 一键清理所有非活跃在线播放临时缓存与稀疏分块，绝不影响已下载的离线视频或当前暂停/播放中的续播。 */
    fun clearPlaybackCache(): Long {
        initialized.await()
        var freed = 0L
        synchronized(playbackSelection) {
            val activeCurrentTree = current?.let { collectTree(it) }.orEmpty().toSet()
            val protectedIds = HashSet<String>()
            activeCurrentTree.forEach { item ->
                // 保留当前集的清单、活跃读流及未看分片，仅清理已看完的过往分片，避免清缓存后切回播放页续播报错。
                val canDropPastSegment = item.manifest == null && !item.downloading && item.requests == 0 &&
                    item.timelineEnd < positionMillis - StreamCacheTuning.PastKeepMillis
                if (!canDropPastSegment) protectedIds += item.id
            }
            entries.values.filter {
                isPlaybackEntry(it) && !it.pinned && !it.downloading && it.requests == 0 && it.id !in protectedIds
            }.forEach { candidate ->
                synchronized(candidate.signal) {
                    if (isPlaybackEntry(candidate) && !candidate.pinned && !candidate.downloading &&
                        candidate.requests == 0 && candidate.id !in protectedIds) {
                        val size = candidate.file.length()
                        if (candidate.file.delete()) freed += size
                        val infoSize = candidate.info.length()
                        if (candidate.info.delete()) freed += infoSize
                        candidate.partsFile.delete()
                        candidate.available = 0L
                        candidate.complete = false
                        candidate.initialized = false
                        candidate.limited = false
                        candidate.manifest = null
                        candidate.segmentedMode = false
                        candidate.segmentedDownloadedBytes = 0L
                        synchronized(candidate.ranges) {
                            candidate.ranges.entries.removeIf { (_, span) ->
                                val idle = (activeRangeFiles[span.file.absolutePath]?.get() ?: 0L) == 0L
                                if (idle) {
                                    val spanBytes = span.file.length()
                                    if (span.file.delete()) freed += spanBytes
                                    val spanInfoBytes = span.info.length()
                                    if (span.info.delete()) freed += spanInfoBytes
                                    rangeFiles.remove(span.file.absolutePath, span)
                                }
                                idle
                            }
                            if (candidate.ranges.isEmpty()) candidate.rangesInitialized = false
                        }
                    }
                }
            }
            playbackDirectory.listFiles().orEmpty().filter { it.isFile }.forEach { file ->
                if ((activeRangeFiles[file.absolutePath]?.get() ?: 0L) > 0L) return@forEach
                val stem = file.nameWithoutExtension
                val isRangeFile = stem.contains("-range-")
                val baseId = stem.substringBefore("-range-")
                if (!isRangeFile && baseId in protectedIds) return@forEach
                val entry = byId[baseId]
                if (entry != null && !isRangeFile && (entry.downloading || entry.requests > 0)) return@forEach
                activeRangeFiles.compute(file.absolutePath) { _, active ->
                    if ((active?.get() ?: 0L) == 0L) {
                        val size = file.length()
                        if (file.delete()) {
                            freed += size
                            rangeFiles[file.absolutePath]?.available = 0L
                        }
                    }
                    active
                }
            }
            playbackBytes.set(playbackDirectory.listFiles().orEmpty().filter { it.isFile && it.extension == "bin" }.sumOf { it.length() })
        }
        return freed
    }

    /** 输入：根条目；输出：主动缓存是否完整可离线播放。 */
    fun offlineReady(url: String, contentKey: String, headers: Map<String, String> = emptyMap()): Boolean {
        val root = findEntry(url, contentKey, headers) ?: return false
        initialize(root)
        return offlineTreeComplete(root)
    }

    private fun offlineFailure(root: Entry, message: String): OfflineDownloadResult {
        saveInfoSafely(root)
        return OfflineDownloadResult(root.id, false, false, message)
    }

    private fun saveInfoSafely(value: Entry) {
        runCatching { if (value.initialized) saveInfo(value) }
    }

    private fun markOffline(value: Entry) {
        synchronized(value.signal) {
            if (!value.offlineRun) {
                value.offlineIssue = null
                value.limited = false
                value.fullRestartHighWater = 0L
                value.stalledFullRestarts = 0
                value.lastAttempt = 0L
            }
            val newlyPinned = !value.pinned
            setPinned(value, true)
            value.deleteWhenUnused = false
            value.offlineRun = true
            if (newlyPinned && (value.complete || value.available > 0L)) saveInfoSafely(value)
        }
    }

    /** 调度已选清单与分片，跨视音频轨道共享同一 Host 并发预算。 */
    private fun driveOffline(
        value: Entry,
        depth: Int = 0,
        hostInFlight: MutableMap<String, Int> = HashMap(),
    ): String? {
        if (depth > 6) return "片源的播放列表嵌套过深，请换线路"
        markOffline(value)
        if (value.manifest?.live == true) return "直播内容不支持离线缓存"
        if (value.limited) return "存储空间不足，释放空间后可重试"
        ensure(value)
        val issue = value.offlineIssue
        if (issue?.terminal == true) return issue.message
        val manifest = value.manifest ?: return null
        // 只下载解密/init 资源；字幕等未选中的 MEDIA 清单不进入离线产物。
        manifest.resources.filter { it.auxiliary }.forEach { child ->
            driveOffline(child, depth + 1, hostInFlight)?.let { return it }
        }
        if (manifest.variants.isNotEmpty()) {
            val video = offlineVariant(value, manifest) ?: return null
            val audio = offlineAudio(value, manifest)
            // 固定离线轨道，播放中切换清晰度时也沿用同一份清单。
            if (value.offlineVariantId != video.id || value.offlineAudioId != audio?.id) {
                value.offlineAudioId = audio?.id
                value.offlineVariantId = video.id
                saveInfoSafely(value)
            }
            listOfNotNull(video, audio).distinct().forEach { track ->
                driveOffline(track, depth + 1, hostInFlight)?.let { return it }
            }
            return null
        }
        if (manifest.segments.isEmpty()) return "片源的播放列表没有可下载的分片，请换线路"
        // 按实际分片 Host（而非播放列表 Host）核算并发配额，彻底修复索尼/百度/闪电等跨域名片源 AIMD 错配。
        val sampleSegment = manifest.segments.firstOrNull { !segmentReady(it) }?.entry
            ?: manifest.segments.first().entry
        val segmentHost = hostLimiter.hostOf(sampleSegment.resolvedBase.ifBlank { sampleSegment.url })
        val parallelSegments = hostLimiter.allowedConcurrency(
            host = segmentHost,
            mode = currentConcurrencyMode(),
            foregroundBusy = isForegroundPlaybackBusy(),
        ).coerceIn(1, 16)
        val trackInFlight = manifest.segments.count { seg -> !segmentReady(seg) && seg.entry.downloading }
        var inFlight = (hostInFlight[segmentHost] ?: 0) + trackInFlight
        hostInFlight[segmentHost] = inFlight
        for (segment in manifest.segments) {
            if (segmentReady(segment)) {
                segment.dependencies.forEach(::retainReadyOfflineEntry)
                retainReadyOfflineEntry(segment.entry)
                continue
            }
            segment.entry.isPlaylistSegment = true
            if (segment.entry.downloading) continue
            if (inFlight >= parallelSegments) break
            segment.dependencies.forEach { dependency ->
                dependency.isPlaylistSegment = true
                driveOffline(dependency, depth + 1, hostInFlight)?.let { return it }
            }
            driveOffline(segment.entry, depth + 1, hostInFlight)?.let { return it }
            if (segment.entry.downloading) {
                inFlight++
                hostInFlight[segmentHost] = inFlight
            }
        }
        return null
    }

    private fun retainReadyOfflineEntry(value: Entry) {
        if (value.pinned) return
        synchronized(value.signal) {
            if (!value.pinned) {
                setPinned(value, true)
                value.deleteWhenUnused = false
                saveInfoSafely(value)
            }
        }
    }

    private fun offlineVariant(value: Entry, manifest: Manifest): Entry? =
        manifest.variants.firstOrNull { it.id == value.offlineVariantId }
            ?: value.selectedVariant?.takeIf { value.offlineVariantId == null && it in manifest.variants }
            ?: manifest.variants.firstOrNull()

    private fun offlineAudio(value: Entry, manifest: Manifest): Entry? =
        manifest.resources.firstOrNull { it.id == value.offlineAudioId }
            ?: value.selectedAudio?.takeIf { value.offlineVariantId == null && it in manifest.resources }
            ?: manifest.defaultAudio

    private fun offlineTreeComplete(value: Entry, depth: Int = 0): Boolean {
        if (depth > 6 || !value.initialized || !value.complete) return false
        val manifest = value.manifest ?: return value.length >= 0L
        if (manifest.live || manifest.resources.any { it.auxiliary && !it.complete }) return false
        if (manifest.variants.isNotEmpty()) {
            val video = offlineVariant(value, manifest) ?: return false
            val audio = offlineAudio(value, manifest)
            return offlineTreeComplete(video, depth + 1) &&
                (audio == null || offlineTreeComplete(audio, depth + 1))
        }
        return manifest.segments.isNotEmpty() && manifest.segments.all(::segmentReady)
    }

    private fun offlineProgress(root: Entry): OfflineDownloadProgress {
        val length = root.length
        val complete = offlineTreeComplete(root)
        val speed = if (complete) 0L else offlineSpeedMeter.sampleBytesPerSecond()
        val mode = currentConcurrencyMode()
        if (root.manifest == null) {
            val bytes = if (root.segmentedMode) maxOf(root.available, root.segmentedDownloadedBytes) else root.available
            val activeConns = if (complete) 0 else if (root.segmentedMode) root.segmentedActiveWorkers else if (root.downloading) 1 else 0
            val host = root.segmentedHost.ifBlank { hostLimiter.hostOf(root.resolvedBase.ifBlank { root.url }) }
            val throttled = !complete && hostLimiter.isThrottled(host, mode)
            val fraction = when {
                complete -> 1f
                length > 0L -> (bytes.toFloat() / length).coerceIn(0f, 0.99f)
                else -> null
            }
            return OfflineDownloadProgress(fraction, bytes, speed, activeConns, segmented = root.segmentedMode, throttled = throttled)
        }

        val entries = mutableSetOf<Entry>()
        val tracks = mutableSetOf<Entry>()
        var inventoryKnown = true
        var total = 0
        var ready = 0
        var sampleSegmentUrl: String? = null
        fun visit(value: Entry, depth: Int) {
            if (depth > 6) {
                inventoryKnown = false
                return
            }
            if (!tracks.add(value)) return
            entries += value
            val manifest = value.manifest
            when {
                manifest == null -> {
                    // A master may reference a single-file rendition instead of a media playlist.
                    if (value.complete) {
                        total++
                        ready++
                    } else {
                        inventoryKnown = false
                    }
                }
                manifest.live -> inventoryKnown = false
                manifest.variants.isNotEmpty() -> {
                    offlineVariant(value, manifest)?.let { visit(it, depth + 1) }
                    offlineAudio(value, manifest)?.let { visit(it, depth + 1) }
                }
                else -> {
                    total += manifest.segments.size
                    for (segment in manifest.segments) {
                        entries += segment.entry
                        entries.addAll(segment.dependencies)
                        if (segmentReady(segment)) ready++
                        else if (sampleSegmentUrl == null) {
                            sampleSegmentUrl = segment.entry.resolvedBase.ifBlank { segment.entry.url }
                        }
                    }
                }
            }
            manifest?.resources?.filterTo(entries) { it.auxiliary }
        }
        visit(root, 0)
        // Wait for every selected media playlist before showing a fixed segment denominator.
        val fraction = when {
            complete -> 1f
            inventoryKnown && total > 0 -> (ready.toFloat() / total).coerceAtMost(0.99f)
            else -> null
        }
        val activeConns = if (complete) 0 else entries.count { it.downloading }
        val segHost = sampleSegmentUrl?.let(hostLimiter::hostOf).orEmpty()
        val throttled = !complete && segHost.isNotBlank() && hostLimiter.isThrottled(segHost, mode)
        return OfflineDownloadProgress(fraction, entries.sumOf { it.available }, speed, activeConns, segmented = false, throttled = throttled)
    }

    private fun collectTree(root: Entry): List<Entry> {
        val seen = mutableSetOf<Entry>()
        fun visit(value: Entry) {
            if (!seen.add(value)) return
            value.manifest?.let { manifest ->
                manifest.resources.forEach(::visit)
                manifest.variants.forEach(::visit)
                manifest.segments.forEach { segment ->
                    segment.dependencies.forEach(::visit)
                    visit(segment.entry)
                }
            }
        }
        visit(root)
        return seen.toList()
    }

    /** 输入：根条目；输出：立即停止离线运行标志并中断进行中的连接，暂停/取消后不会继续写盘。 */
    private fun stopOfflineTree(root: Entry) {
        collectTree(root).forEach { value ->
            value.offlineRun = false
            if (value.downloading && value.requests == 0) {
                value.epoch++
                runCatching { value.activeCall?.cancel() }
            }
            value.segmentedCalls.forEach { call -> runCatching { call.cancel() } }
            value.segmentedCalls.clear()
            value.segmentedActiveWorkers = 0
            synchronized(value.signal) { value.signal.notifyAll() }
        }
        synchronized(offlineWakeSignal) { offlineWakeSignal.notifyAll() }
    }

    /** 输入：主动缓存的 master 清单；输出：只含已下载变体与音轨的本地清单，断网也能被播放器解析。 */
    private fun offlineMasterText(value: Entry, manifest: Manifest): String {
        val video = offlineVariant(value, manifest) ?: return manifest.text
        val audio = offlineAudio(value, manifest)
        val audioUrl = audio?.let(::localUrl)
        val output = StringBuilder()
        var pendingStream: String? = null
        for (raw in manifest.text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-MEDIA:") -> {
                    if (line.contains("TYPE=AUDIO") && audioUrl != null &&
                        line.contains("URI=\"$audioUrl\"")) output.append(line).append('\n')
                }
                line.startsWith("#EXT-X-STREAM-INF:") -> pendingStream = line
                line.startsWith("#EXT-X-I-FRAME-STREAM-INF") -> pendingStream = null
                line.startsWith("#") -> output.append(line).append('\n')
                line.isNotBlank() -> {
                    // 只有与已下载变体匹配的那条 URI 才连同前面的 STREAM-INF 一起输出。
                    if (pendingStream != null) {
                        if (line == localUrl(video)) output.append(pendingStream).append('\n').append(line).append('\n')
                        pendingStream = null
                    } else {
                        output.append(line).append('\n')
                    }
                }
            }
        }
        return output.toString()
    }

    /** 200 表示本地已就绪，0 沿用直连回退。明确的上游错误不再等待整个缓存窗口。 */
    private fun awaitReady(value: Entry): Int {
        val deadline = System.currentTimeMillis() + StreamCacheTuning.RequestWaitMillis
        while (!closed && !Thread.currentThread().isInterrupted && System.currentTimeMillis() < deadline) {
            if (value.bypass && !value.pinned) return 0
            if (value.initialized && (value.manifest != null || value.available > 0L || value.length >= 0L)) return 200
            ensure(value)
            synchronized(value.signal) {
                value.startFailure?.let { (epoch, status) ->
                    if (epoch == value.epoch && !value.pinned) return status
                }
                value.signal.wait(StreamCacheTuning.WaitMillis)
            }
        }
        return 0
    }

    /** 输入：回环客户端请求；输出：Range 或重写列表，未缓存的远端 seek 直接转发不等待整集。 */
    private fun serve(socket: Socket) {
        try {
            socket.soTimeout = StreamCacheTuning.ReadMillis
            val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val request = reader.readLine()?.split(' ') ?: return
            if (request.size < 2) return
            val id = request[1].substringBefore('?').split('/').getOrNull(1) ?: return
            val value = byId[id] ?: return
            val headers = mutableMapOf<String, String>()
            var line = reader.readLine()
            while (!line.isNullOrEmpty()) {
                headers[line.substringBefore(':').lowercase()] = line.substringAfter(':', "").trim()
                line = reader.readLine()
            }
            synchronized(value.signal) {
                if (byId[id] !== value) return
                value.requestCount.incrementAndGet()
                value.sockets += socket
            }
            value.lastAccess = System.currentTimeMillis()
            value.parentMasters.forEach { it.selectedVariant = value }
            value.parentAudioMasters.forEach { it.selectedAudio = value }
            if (value.parentMasters.isNotEmpty() || value.parentAudioMasters.isNotEmpty()) {
                wakePlaybackPrefetch()
            }
            try {
                val output = socket.getOutputStream()
                // next 的原生预准备请求也必须让路，不能凭 requests>0 绕过门槛。
                if (value.roles == 2 && !value.pinned && !allowedNext()) {
                    respond(output, 503, mapOf("Retry-After" to "1", "Content-Length" to "0")); return
                }
                if (closed || (value.roles == 0 && !value.pinned) || value.requestHeaders == null) return
                if (value.bypass && !value.pinned && !value.hasRequestContext) {
                    upstreamFailure(value, output)
                    return
                }
                initialize(value)
                val earlyRange = Regex("bytes=(\\d+)-(\\d*)").matchEntire(headers["range"].orEmpty())
                val earlyStart = earlyRange?.groupValues?.get(1)?.toLongOrNull()
                val earlyEnd = earlyRange?.groupValues?.get(2)?.toLongOrNull()
                if (earlyStart != null && earlyEnd != null && earlyEnd < earlyStart) {
                    respond(output, 416, mapOf("Content-Length" to "0")); return
                }
                if (earlyStart != null && earlyStart > value.available && value.manifest == null &&
                    request[0] != "HEAD") {
                    // 区分小体积尾置 moov 元数据探测与真正的用户远跳 Seek：小探测不抑制首段前缀下载，加快起播。
                    val isSmallMetadataProbe = earlyEnd != null && (earlyEnd - earlyStart) in 0L..(512L * 1024L)
                    if (!isSmallMetadataProbe) {
                        value.prefixSuppressed = true
                        requestPriorityUpdate()
                    }
                    relay(value, output, earlyStart, earlyRange.groupValues[2].toLongOrNull(), false, true)
                    return
                }
                if (value.prefixSuppressed && (earlyStart == null || earlyStart <= value.available)) value.prefixSuppressed = false
                ensure(value)
                val readiness = awaitReady(value)
                if (readiness >= 400) {
                    respond(output, readiness, mapOf("Content-Length" to "0"))
                    return
                }
                val uncached = value.bypass && !value.pinned && value.hasRequestContext
                if (readiness == 0 && !uncached) {
                    upstreamFailure(value, output)
                    return
                }
                val manifest = value.manifest
                if (manifest != null) {
                    // 主动缓存的 master 清单只保留已下载的变体和音轨，断网时播放器不会去取未缓存的分片。
                    val text = if (value.pinned && manifest.variants.isNotEmpty()) offlineMasterText(value, manifest) else manifest.text
                    val bytes = text.toByteArray()
                    respond(output, 200, mapOf("Content-Type" to value.mime, "Content-Length" to bytes.size.toString()))
                    if (request[0] != "HEAD") output.write(bytes)
                    return
                }
                val range = Regex("bytes=(\\d*)-(\\d*)").matchEntire(headers["range"].orEmpty())
                val suffix = range?.groupValues?.get(1).orEmpty()
                val endText = range?.groupValues?.get(2).orEmpty()
                val start = if (range != null && suffix.isEmpty() && value.length > 0) (value.length - (endText.toLongOrNull() ?: 0L)).coerceAtLeast(0L) else suffix.toLongOrNull() ?: 0L
                val end = if (range != null && suffix.isNotEmpty()) endText.toLongOrNull() else null
                if ((end != null && end < start) ||
                    (range != null && suffix.isEmpty() && ((endText.toLongOrNull() ?: 0L) <= 0L || uncached && value.length <= 0L))) {
                    val invalidRange = mutableMapOf("Content-Length" to "0")
                    if (value.length >= 0L) invalidRange["Content-Range"] = "bytes */${value.length}"
                    respond(output, 416, invalidRange)
                    return
                }
                if (uncached) {
                    relayDirect(value, output, start, end, request[0] == "HEAD", true)
                    return
                }
                if (start > value.available || (value.limited && start >= value.available)) {
                    value.prefixSuppressed = true; requestPriorityUpdate()
                    relay(value, output, start, end, request[0] == "HEAD", true); return
                }
                val last = end?.let { if (value.length >= 0) min(it, value.length - 1) else it } ?: (value.length - 1)
                val responseHeaders = mutableMapOf("Content-Type" to value.mime, "Accept-Ranges" to "bytes")
                if (value.length >= 0) {
                    if (start >= value.length) { respond(output, 416, mapOf("Content-Range" to "bytes */${value.length}", "Content-Length" to "0")); return }
                    responseHeaders["Content-Length"] = (last - start + 1).toString()
                    if (range != null) responseHeaders["Content-Range"] = "bytes $start-$last/${value.length}"
                }
                respond(output, if (range != null && value.length >= 0) 206 else 200, responseHeaders)
                if (request[0] == "HEAD") return
                var position = start
                RandomAccessFile(value.file, "r").use { input ->
                    input.seek(start)
                    val buffer = ByteArray(StreamCacheTuning.ReadBytes)
                    var lastProgress = System.currentTimeMillis()
                    while (!closed && (last < 0L || position <= last)) {
                        val available = value.available - position
                        if (available > 0L) {
                            val remaining = if (last >= 0) min(available, last - position + 1) else available
                            val count = input.read(buffer, 0, min(buffer.size.toLong(), remaining).toInt())
                            if (count > 0) { output.write(buffer, 0, count); position += count; value.readPosition = position; lastProgress = System.currentTimeMillis(); continue }
                        }
                        if (value.complete) break
                        if (value.limited || value.bypass ||
                            (value.roles == 2 && value.timelineStart == Long.MAX_VALUE && value.available >= StreamCacheTuning.NextAheadBytes) ||
                            System.currentTimeMillis() - lastProgress > StreamCacheTuning.RequestWaitMillis) {
                            if (value.roles == 2 && value.timelineStart == Long.MAX_VALUE && value.available >= StreamCacheTuning.NextAheadBytes) {
                                value.prefixSuppressed = true
                                requestPriorityUpdate()
                            }
                            relay(value, output, position, end, false, false)
                            break
                        }
                        ensure(value)
                        synchronized(value.signal) { value.signal.wait(StreamCacheTuning.WaitMillis) }
                    }
                }
            } finally {
                synchronized(value.signal) { value.requestCount.decrementAndGet(); value.sockets -= socket }
                scheduleDeletedCleanup()
            }
        } catch (_: Exception) { /* 客户端切集/拖动关闭连接属于正常取消。 */ }
    }

    private fun respond(output: OutputStream, status: Int, headers: Map<String, String>) {
        val reason = when (status) { 206 -> "Partial Content"; 302 -> "Found"; 416 -> "Range Not Satisfiable"; 502 -> "Bad Gateway"; 503 -> "Service Unavailable"; in 400..599 -> "Upstream Error"; else -> "OK" }
        val text = buildString {
            append("HTTP/1.1 $status $reason\r\nConnection: close\r\n")
            headers.forEach { (name, value) -> append("$name: $value\r\n") }
            append("\r\n")
        }
        output.write(text.toByteArray(Charsets.ISO_8859_1))
        output.flush()
    }

    private fun upstreamFailure(value: Entry, output: OutputStream, status: Int = 502) {
        if (value.hasRequestContext) respond(output, status, mapOf("Content-Length" to "0"))
        else respond(output, 302, mapOf("Location" to value.url, "Content-Length" to "0"))
    }

    /** 仅保留强 ETag 或 Last-Modified；统一过滤空白、弱 ETag（W/）与历史占位符（len:/unverified），防止发出非法 If-Range。 */
    private fun sanitizeStrongValidator(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.equals("unverified", ignoreCase = true) || trimmed.startsWith("len:")) return null
        if (trimmed.startsWith("W/", ignoreCase = true)) return null
        return trimmed
    }

    private fun open(
        value: Entry,
        start: Long?,
        end: Long?,
        validator: String?,
        onCallStart: (Call) -> Unit,
        onCallEnd: (Call) -> Unit,
    ): HttpMediaResponse {
        val requestHeaders = checkNotNull(value.requestHeaders)
        val safeValidator = sanitizeStrongValidator(validator)
        val origin = URL(value.url)
        var target = origin
        for (hop in 0..StreamCacheTuning.MaxRedirects) {
            if (target.protocol !in setOf("http", "https") ||
                (value.hasRequestContext && (target.userInfo != null || target.host.isBlank()))) {
                throw IOException("Invalid media address")
            }
            val requestBuilder = Request.Builder()
                .url(target)
                .header("Accept-Encoding", "identity")
                .header("User-Agent", "Mozilla/5.0 (Android) Moying/1.4")
            MediaRequestHeaders.forRedirect(requestHeaders, origin, target).forEach { (name, header) ->
                requestBuilder.header(name, header)
            }
            if (start != null) requestBuilder.header("Range", "bytes=$start-${end ?: ""}")
            if (start != null && safeValidator != null) requestBuilder.header("If-Range", safeValidator)
            val call = httpClient.newCall(requestBuilder.build())
            var keep = false
            var response: Response? = null
            try {
                onCallStart(call)
                response = call.execute()
                val location = if (response.code in StreamCacheTuning.Redirects) response.header("Location") else null
                if (location == null) {
                    keep = true
                    return HttpMediaResponse(call, response)
                }
                if (hop == StreamCacheTuning.MaxRedirects) throw IOException("Too many media redirects")
                target = URL(target, location)
            } finally {
                if (!keep) {
                    runCatching { response?.close() }
                    onCallEnd(call)
                }
            }
        }
        throw IOException("Too many media redirects")
    }

    private fun openRelay(value: Entry, start: Long, end: Long?, validator: String? = null): HttpMediaResponse =
        open(value, start, end, validator, { value.relayCalls.add(it) }, { value.relayCalls.remove(it) })

    private fun initializeRanges(value: Entry) = synchronized(value.ranges) {
        if (value.rangesInitialized) return
        initialized.await()
        playbackDirectory.mkdirs()
        val prefix = "${value.id}-range-"
        playbackDirectory.listFiles()?.filter { it.isFile && it.name.startsWith(prefix) && it.extension == "bin" }?.forEach { file ->
            val start = file.nameWithoutExtension.removePrefix(prefix).toLongOrNull() ?: return@forEach
            val span = RangeSpan(start, file)
            runCatching {
                val saved = Properties().apply { span.info.inputStream().use { load(it) } }
                span.available = min(file.length(), saved.getProperty("bytes", "0").toLong())
                span.total = saved.getProperty("total", "-1").toLong()
                span.validator = sanitizeStrongValidator(saved.getProperty("validator"))
                if (value.validator != null && span.validator != value.validator) span.available = 0L
                if (value.length < 0 && span.total >= 0) value.length = span.total
            }
            value.ranges[start] = span
            rangeFiles[file.absolutePath] = span
        }
        value.rangesInitialized = true
    }

    /** 稀疏区间按实际请求位置落盘，边读边输出；相同区间的并发读取复用同一份数据。 */
    private fun rangeRelay(value: Entry, output: OutputStream, start: Long, end: Long?, withHeaders: Boolean): Boolean {
        initializeRanges(value)
        if (value.length >= 0 && start >= value.length) {
            if (withHeaders) respond(output, 416, mapOf("Content-Range" to "bytes */${value.length}", "Content-Length" to "0"))
            return true
        }
        var position = start
        var headersSent = !withHeaders
        val buffer = ByteArray(StreamCacheTuning.ReadBytes)
        while (!closed && value.roles != 0 && (end == null || position <= end) && (value.length < 0 || position < value.length)) {
            val existing = value.ranges.floorEntry(position)?.value?.takeIf { position < it.start + it.available }
            val span = existing ?: value.ranges.computeIfAbsent(position) { offset ->
                playbackDirectory.mkdirs()
                RangeSpan(offset, File(playbackDirectory, "${value.id}-range-$offset.bin")).also { rangeFiles[it.file.absolutePath] = it }
            }
            activeRangeFiles.compute(span.file.absolutePath) { _, count -> (count ?: AtomicLong()).also { it.incrementAndGet() } }
            try { synchronized(span) {
                if (!span.file.exists()) span.available = 0L
                if (value.validator != null && span.validator != value.validator) span.available = 0L
                fun sendHeaders() {
                    if (headersSent) return
                    val last = end?.let { if (value.length >= 0) min(it, value.length - 1) else it } ?: value.length - 1
                    val fields = mutableMapOf("Content-Type" to value.mime, "Accept-Ranges" to "bytes")
                    if (value.length >= 0) {
                        if (start >= value.length) { respond(output, 416, mapOf("Content-Range" to "bytes */${value.length}", "Content-Length" to "0")); headersSent = true; return }
                        fields["Content-Length"] = (last - start + 1).toString()
                        fields["Content-Range"] = "bytes $start-$last/${value.length}"
                    }
                    respond(output, if (value.length >= 0) 206 else 200, fields)
                    headersSent = true
                }
                val cachedEnd = min(span.start + span.available, end?.plus(1) ?: Long.MAX_VALUE)
                if (position < cachedEnd) {
                    sendHeaders()
                    RandomAccessFile(span.file, "r").use { file ->
                        file.seek(position - span.start)
                        while (position < cachedEnd) {
                            val count = file.read(buffer, 0, min(buffer.size.toLong(), cachedEnd - position).toInt())
                            if (count < 0) break
                            output.write(buffer, 0, count); position += count
                        }
                    }
                    value.readPosition = position
                    if (end == null && value.roles == 1 && !value.bypass && multiStreamBufferActive()) {
                        scheduleRangeLookahead(value, span.start + StreamCacheTuning.RangeChunkBytes)
                    }
                    if ((end != null && position > end) || (value.length >= 0 && position >= value.length)) return true
                }
                if (position >= span.start + StreamCacheTuning.RangeChunkBytes ||
                    value.ranges[position]?.let { it !== span } == true) return@synchronized
                if (position != span.start + span.available) {
                    if (headersSent) { relayDirect(value, output, position, end, false, false); return true }
                    return false
                }
                val chunkEnd = min(span.start + StreamCacheTuning.RangeChunkBytes - 1, end ?: Long.MAX_VALUE)
                if (end == null && value.roles == 1 && !value.bypass && multiStreamBufferActive()) {
                    scheduleRangeLookahead(value, span.start + StreamCacheTuning.RangeChunkBytes)
                }
                val stream = openRelay(value, position, chunkEnd, value.validator)
                var sink: FileOutputStream? = null
                var keepSocketAlive = false
                try {
                    val status = stream.code
                    val contentRange = Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)").matchEntire(stream.header("Content-Range").orEmpty())
                    val actualStart = contentRange?.groupValues?.get(1)?.toLongOrNull()
                    val actualEnd = contentRange?.groupValues?.get(2)?.toLongOrNull()
                    if (status != 206 || actualStart != position || actualEnd == null || actualEnd < position || actualEnd > chunkEnd) {
                        if (headersSent) { stream.cancelAndClose(); relayDirect(value, output, position, end, false, false); return true }
                        return false
                    }
                    val validator = stream.header("ETag")?.takeUnless { it.startsWith("W/") } ?: stream.header("Last-Modified")
                    if (value.validator != null && validator != null && value.validator != validator) {
                        value.bypass = true
                        if (headersSent) throw java.io.IOException("Media changed during range playback")
                        return false
                    }
                    value.validator = validator ?: value.validator
                    span.validator = value.validator
                    val total = contentRange?.groupValues?.get(3)?.toLongOrNull()
                    if (total != null) { value.length = total; span.total = total }
                    value.mime = stream.contentType.substringBefore(';').ifBlank { value.mime }
                    sendHeaders()
                    val oldBytes = span.file.length()
                    if (span.available == 0L && oldBytes > 0L) { span.file.writeBytes(byteArrayOf()); adjustPlaybackBytes(-oldBytes) }
                    sink = FileOutputStream(span.file, span.available > 0)
                    val source = stream.bodySource() ?: throw IOException("Empty range relay body")
                    var left = actualEnd + 1 - position
                    while (!closed && value.roles != 0 && left > 0L) {
                        val count = source.read(buffer, 0, min(buffer.size.toLong(), left).toInt())
                        if (count < 0) break
                        if (sink != null) {
                            if (!writeHasSpace(false, count.toLong())) trim(null, bytes = count.toLong())
                            if (diskHasSpace(count.toLong()) &&
                                writeWithinPlaybackBudget(count.toLong()) { sink?.write(buffer, 0, count) }) {
                                span.available += count
                                recordDiskWrite(count.toLong())
                            } else {
                                sink?.close()
                                sink = null
                            }
                        }
                        output.write(buffer, 0, count); position += count; left -= count
                        playbackSpeedMeter.recordBytes(count.toLong())
                        value.readPosition = position
                    }
                    if (left > 0L) throw java.io.EOFException("Incomplete range response")
                    keepSocketAlive = true
                    span.file.setLastModified(System.currentTimeMillis())
                } finally {
                    try {
                        runCatching { sink?.close() }
                        if (span.file.exists()) {
                            runCatching {
                                Properties().apply {
                                    setProperty("bytes", span.available.toString())
                                    setProperty("total", span.total.toString())
                                    span.validator?.let { setProperty("validator", it) }
                                }.also { props -> span.info.outputStream().use { props.store(it, null) } }
                            }
                        }
                    } finally {
                        value.relayCalls -= stream.call
                        if (keepSocketAlive) stream.close() else stream.cancelAndClose()
                    }
                }
            } } finally { activeRangeFiles.computeIfPresent(span.file.absolutePath) { _, count -> if (count.decrementAndGet() == 0L) null else count } }
        }
        return true
    }

    /**
     * 直链 MP4 开放式流式播放（end == null）的多路滑动分块预取：
     * 仅提前拉取后续 3 个严格对齐的 1 MiB 区间，绝不与已有或有界 Range 请求重叠，
     * 切集或再次拖动时由 value.epoch 与 relayCalls 立即取消旧预取。
     */
    private fun scheduleRangeLookahead(value: Entry, firstOffset: Long) {
        if (closed || value.roles != 1 || value.bypass || !online() || !multiStreamBufferActive()) return
        val epoch = value.epoch
        val host = hostLimiter.hostOf(value.resolvedBase.ifBlank { value.url })
        val allowed = hostLimiter.allowedConcurrency(host, DownloadConcurrencyMode.STANDARD, foregroundBusy = false)
            .coerceIn(1, StreamCacheTuning.MultiStreamRangeLookahead)
        for (index in 0 until allowed) {
            val offset = firstOffset + index.toLong() * StreamCacheTuning.RangeChunkBytes
            if (value.length > 0L && offset >= value.length) break
            if (roleAheadBytes(1) >= currentAheadBytes()) break
            if (!writeHasSpace(false, StreamCacheTuning.RangeChunkBytes)) break
            val prev = value.ranges.floorEntry(offset)?.value
            if (prev != null && prev.start != offset && offset < prev.start + StreamCacheTuning.RangeChunkBytes) continue
            val next = value.ranges.ceilingEntry(offset)?.value
            if (next != null && next.start != offset && next.start < offset + StreamCacheTuning.RangeChunkBytes) continue
            val span = value.ranges.computeIfAbsent(offset) { startOffset ->
                playbackDirectory.mkdirs()
                RangeSpan(startOffset, File(playbackDirectory, "${value.id}-range-$startOffset.bin")).also { rangeFiles[it.file.absolutePath] = it }
            }
            val expectedLen = if (value.length > 0L) min(StreamCacheTuning.RangeChunkBytes, value.length - offset) else StreamCacheTuning.RangeChunkBytes
            if (span.available >= expectedLen) continue
            if (!span.prefetching.compareAndSet(false, true)) continue
            runCatching {
                playbackRangePool.execute { prefetchRangeSpan(value, span, epoch) }
            }.onFailure { span.prefetching.set(false) }
        }
    }

    private fun prefetchRangeSpan(value: Entry, span: RangeSpan, epoch: Long) {
        activeRangeFiles.compute(span.file.absolutePath) { _, count -> (count ?: AtomicLong()).also { it.incrementAndGet() } }
        try {
            if (closed || value.epoch != epoch || value.roles != 1 || value.bypass || !online()) return
            synchronized(span) {
                if (closed || value.epoch != epoch || value.roles != 1 || value.bypass) return
                if (!span.file.exists()) span.available = 0L
                if (value.validator != null && span.validator != value.validator) span.available = 0L
                val maxEnd = if (value.length > 0L) min(span.start + StreamCacheTuning.RangeChunkBytes - 1L, value.length - 1L)
                else span.start + StreamCacheTuning.RangeChunkBytes - 1L
                val fetchStart = span.start + span.available
                if (fetchStart > maxEnd) return
                val stream = openRelay(value, fetchStart, maxEnd, value.validator)
                var sink: FileOutputStream? = null
                var keepSocketAlive = false
                try {
                    val status = stream.code
                    val respHost = hostLimiter.hostOf(stream.finalUrl)
                    if (status == 429 || status == 503) {
                        hostLimiter.onThrottled(respHost, stream.header("Retry-After")?.toLongOrNull())
                        keepSocketAlive = true
                        return
                    }
                    val contentRange = Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)").matchEntire(stream.header("Content-Range").orEmpty())
                    val actualStart = contentRange?.groupValues?.get(1)?.toLongOrNull()
                    val actualEnd = contentRange?.groupValues?.get(2)?.toLongOrNull()
                    if (status != 206 || actualStart != fetchStart || actualEnd == null || actualEnd < fetchStart || actualEnd > maxEnd) {
                        return
                    }
                    val validator = stream.header("ETag")?.takeUnless { it.startsWith("W/") } ?: stream.header("Last-Modified")
                    if (value.validator != null && validator != null && value.validator != validator) {
                        value.bypass = true
                        return
                    }
                    value.validator = validator ?: value.validator
                    span.validator = value.validator
                    val total = contentRange?.groupValues?.get(3)?.toLongOrNull()
                    if (total != null) { value.length = total; span.total = total }
                    val oldBytes = span.file.length()
                    if (span.available == 0L && oldBytes > 0L) { span.file.writeBytes(byteArrayOf()); adjustPlaybackBytes(-oldBytes) }
                    sink = FileOutputStream(span.file, span.available > 0L)
                    val source = stream.bodySource() ?: return
                    val buffer = ByteArray(StreamCacheTuning.ReadBytes)
                    var left = actualEnd + 1L - fetchStart
                    while (!closed && value.epoch == epoch && value.roles == 1 && !value.bypass && left > 0L) {
                        val count = source.read(buffer, 0, min(buffer.size.toLong(), left).toInt())
                        if (count < 0) break
                        if (!writeHasSpace(false, count.toLong())) trim(null, bytes = count.toLong())
                        if (diskHasSpace(count.toLong()) &&
                            writeWithinPlaybackBudget(count.toLong()) { sink.write(buffer, 0, count) }) {
                            span.available += count
                            recordDiskWrite(count.toLong())
                            playbackSpeedMeter.recordBytes(count.toLong())
                        } else {
                            break
                        }
                        left -= count
                    }
                    if (left == 0L) {
                        keepSocketAlive = true
                        hostLimiter.onSuccess(respHost, DownloadConcurrencyMode.STANDARD)
                        span.file.setLastModified(System.currentTimeMillis())
                    }
                } finally {
                    try {
                        runCatching { sink?.close() }
                        if (span.file.exists()) {
                            runCatching {
                                Properties().apply {
                                    setProperty("bytes", span.available.toString())
                                    setProperty("total", span.total.toString())
                                    span.validator?.let { setProperty("validator", it) }
                                }.also { props -> span.info.outputStream().use { props.store(it, null) } }
                            }
                        }
                    } finally {
                        value.relayCalls -= stream.call
                        if (keepSocketAlive) stream.close() else stream.cancelAndClose()
                    }
                }
            }
        } catch (_: Exception) { /* 预取失败不影响前台主读流。 */ }
        finally {
            span.prefetching.set(false)
            activeRangeFiles.computeIfPresent(span.file.absolutePath) { _, count -> if (count.decrementAndGet() == 0L) null else count }
        }
    }

    private fun relay(value: Entry, output: OutputStream, start: Long, end: Long?, head: Boolean, withHeaders: Boolean) {
        if (!head && !value.bypass && rangeRelay(value, output, start, end, withHeaders)) return
        relayDirect(value, output, start, end, head, withHeaders)
    }

    private fun relayDirect(value: Entry, output: OutputStream, start: Long, end: Long?, head: Boolean, withHeaders: Boolean) {
        val stream = openRelay(value, start, end)
        var keepSocketAlive = false
        try {
            val status = stream.code
            if (status !in 200..299) {
                keepSocketAlive = true
                if (withHeaders) upstreamFailure(value, output)
                return
            }
            val partial = status == 206
            if (partial) {
                val returnedStart = Regex("bytes (\\d+)-").find(stream.header("Content-Range").orEmpty())?.groupValues?.get(1)?.toLongOrNull()
                if (returnedStart != start) {
                    value.bypass = true
                    if (withHeaders) { upstreamFailure(value, output); return }
                    throw java.io.IOException("Mismatched direct range")
                }
            } else if (start > 0L) {
                // 源忽略 Range 返回整段 200：放弃缓存并让播放器重新直连，不把前面字节再走一遍网络。
                value.bypass = true
                if (withHeaders) { upstreamFailure(value, output); return }
                throw java.io.IOException("Range not supported")
            }
            val totalLength = stream.header("Content-Range").orEmpty().substringAfterLast('/', "").toLongOrNull() ?: stream.contentLength.takeIf { it >= 0L }
            val receivedLength = if (partial) stream.contentLength else stream.contentLength.takeIf { it >= 0 }?.minus(start) ?: -1L
            val length = end?.let { if (receivedLength >= 0L) min(receivedLength, it - start + 1L) else it - start + 1L } ?: receivedLength
            if (withHeaders) {
                val headers = mutableMapOf("Content-Type" to stream.contentType.ifBlank { value.mime }, "Accept-Ranges" to "bytes")
                if (length >= 0) headers["Content-Length"] = length.toString()
                stream.header("Content-Range")?.let { headers["Content-Range"] = it }
                if (!partial && start > 0L && totalLength != null && length >= 0L) headers["Content-Range"] = "bytes $start-${start + length - 1}/$totalLength"
                respond(output, if (partial || (start > 0L && totalLength != null)) 206 else 200, headers)
            }
            if (head) return
            val source = stream.bodySource() ?: return
            val buffer = ByteArray(StreamCacheTuning.ReadBytes)
            var remaining = end?.let { it - start + 1 } ?: Long.MAX_VALUE
            while (!closed && remaining > 0) {
                val count = source.read(buffer, 0, min(buffer.size.toLong(), remaining).toInt())
                if (count < 0) {
                    keepSocketAlive = true
                    break
                }
                output.write(buffer, 0, count)
                playbackSpeedMeter.recordBytes(count.toLong())
                remaining -= count
            }
            if (remaining == 0L) keepSocketAlive = true
        } finally {
            value.relayCalls -= stream.call
            if (keepSocketAlive) stream.close() else stream.cancelAndClose()
        }
    }

    /** 输入：缓存预算；输出：仅逐出未使用/已看过分片，活动文件不边下载边逐出重下。 */
    @Synchronized private fun trim(
        writing: Entry?,
        offline: Boolean = false,
        bytes: Long = 0L,
        diskBytes: Long = bytes,
    ) {
        val target = (playbackBudgetBytes - min(StreamCacheTuning.CurrentAheadBytes, playbackBudgetBytes / 4))
            .coerceAtLeast(0L)
        fun needsSpace() = !diskHasSpace(diskBytes) || (!offline && playbackBytes.get() + bytes > target)
        if (!needsSpace()) return
        val candidates = entries.values.filter {
            !it.pinned && isPlaybackEntry(it) && it !== writing && !it.downloading && it.requests == 0 &&
                (it.roles == 0 || it.roles == 2 || (it.roles == 1 && it.timelineEnd < positionMillis - StreamCacheTuning.PastKeepMillis))
        }.sortedWith(compareBy<Entry> { if (it.roles == 0) 0 else if (it.roles == 2) 1 else 2 }.thenBy { it.lastAccess })
        for (candidate in candidates) {
            if (!needsSpace()) break
            synchronized(candidate.signal) {
                if (!candidate.pinned && isPlaybackEntry(candidate) && !candidate.downloading && candidate.requests == 0) {
                    val bytes = candidate.file.length()
                    if (candidate.file.delete()) {
                        candidate.available = 0L; candidate.initialized = false
                        candidate.complete = false; candidate.limited = false
                        candidate.info.delete()
                        adjustPlaybackBytes(-bytes)
                    }
                }
            }
        }
        if (!needsSpace()) return
        val known = byId.keys
        playbackDirectory.listFiles()?.filter {
            it.isFile && it.extension == "bin" && it.nameWithoutExtension !in known &&
                (activeRangeFiles[it.absolutePath]?.get() ?: 0L) == 0L
        }?.sortedBy { it.lastModified() }?.forEach {
            if (needsSpace()) {
                activeRangeFiles.compute(it.absolutePath) { _, active ->
                    if ((active?.get() ?: 0L) == 0L) {
                        synchronized(registration) {
                            if (it.nameWithoutExtension !in known) {
                                val size = it.length()
                                if (it.delete()) {
                                    adjustPlaybackBytes(-size)
                                    rangeFiles[it.absolutePath]?.available = 0L
                                    File(playbackDirectory, it.nameWithoutExtension + ".properties").delete()
                                }
                            }
                        }
                    }
                    active
                }
            }
        }
    }

    /** 运行时动态调整在线播放缓存上限，并在超出新上限时立即按最旧优先逐出，返回释放字节数。 */
    fun updatePlaybackBudget(budgetBytes: Long): Long {
        val safe = budgetBytes.coerceAtLeast(1L)
        playbackBudgetBytes = safe
        val before = playbackBytes.get()
        if (before > safe) {
            trim(null)
        }
        return (before - playbackBytes.get()).coerceAtLeast(0L)
    }

    override fun close() {
        closed = true
        currentJob?.cancel(true)
        nextJob?.cancel(true)
        runCatching { server.close() }
        entries.values.forEach { entry -> synchronized(entry.signal) { entry.signal.notifyAll() } }
        downloads.shutdownNow()
        playbackRangePool.shutdownNow()
        offlineDownloads.shutdownNow()
        offlineRangePool.shutdownNow()
        jobs.shutdownNow()
        acceptor.shutdownNow()
        clients.shutdownNow()
        control.shutdownNow()
        // cancel 与连接池回收另在后台线程清理，不阻塞 Compose 主线程。
        Thread({
            runCatching { httpClient.dispatcher.cancelAll() }
            acceptedSockets.forEach { runCatching { it.close() } }
            acceptedSockets.clear()
            entries.values.forEach { entry ->
                runCatching { entry.activeCall?.cancel() }
                entry.segmentedCalls.forEach { runCatching { it.cancel() } }
                entry.relayCalls.forEach { runCatching { it.cancel() } }
                entry.sockets.forEach { runCatching { it.close() } }
            }
            runCatching { httpClient.connectionPool.evictAll() }
        }, "Moying-CacheClose").apply { isDaemon = true; start() }
    }

    companion object {
        @Volatile private var shared: StreamingCacheProxy? = null

        /** 输入：应用上下文；输出：进程级单例，播放缓存与主动离线缓存共用同一份条目和端口。 */
        fun get(context: Context): StreamingCacheProxy = shared ?: synchronized(this) {
            shared ?: StreamingCacheProxy(context.applicationContext).also { shared = it }
        }
    }
}

/** 统一缓存占用汇总（在线播放、海报缩略图、片头识别残留均在 cacheDir，离线下载独立存于 filesDir）。 */
internal data class AppCacheUsage(
    val playbackBytes: Long = 0L,
    val posterBytes: Long = 0L,
    val tempBytes: Long = 0L,
    val offlineBytes: Long = 0L,
) {
    val clearableBytes: Long get() = playbackBytes + posterBytes + tempBytes
}

/** 面向设置页与离线管理页的统一临时缓存测量与一键清理入口。 */
internal object AppStorageCleaner {
    fun measure(context: Context): AppCacheUsage {
        val app = context.applicationContext
        val proxy = StreamingCacheProxy.get(app)
        return AppCacheUsage(
            playbackBytes = proxy.playbackCacheBytes(),
            posterBytes = PosterLoader.diskCacheBytes(app),
            tempBytes = IntroAudioExtractor.orphanTempBytes(app),
            offlineBytes = proxy.offlineDirectoryBytes(),
        )
    }

    fun clearTemporaryCaches(context: Context): Long {
        val app = context.applicationContext
        val proxy = StreamingCacheProxy.get(app)
        var freed = 0L
        freed += runCatching { proxy.clearPlaybackCache() }.getOrDefault(0L)
        freed += runCatching { PosterLoader.clearDiskCache(app) }.getOrDefault(0L)
        freed += runCatching { IntroAudioExtractor.purgeOrphanTempFiles(app) }.getOrDefault(0L)
        return freed
    }

    /** 持久化新的临时缓存上限并立即按最旧优先裁剪超额缓存，返回当次自动释放的字节数。 */
    fun applyCacheLimit(context: Context, limitMb: Int): Long {
        val app = context.applicationContext
        val safeMb = CacheLimitTuning.normalizeLimitMb(limitMb)
        PlaybackNetworkPreferences.writeCacheLimitMb(app, safeMb)
        val allocation = CacheLimitTuning.allocateCacheBudget(safeMb)
        var freed = 0L
        freed += runCatching { StreamingCacheProxy.get(app).updatePlaybackBudget(allocation.playbackBudgetBytes) }.getOrDefault(0L)
        freed += runCatching {
            PosterLoader.updateDiskBudget(app, allocation.posterBudgetBytes, allocation.posterTrimTargetBytes)
        }.getOrDefault(0L)
        return freed
    }
}

