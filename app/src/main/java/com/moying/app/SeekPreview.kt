package com.moying.app

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

internal data class PreviewAsset(
    val file: File, val available: Long, val length: Long,
    val url: String, val headers: Map<String, String>, val offsetMs: Long,
)

internal fun previewTime(at: Long, duration: Long): Long =
    at.coerceIn(0L, (duration - 1).coerceAtLeast(0L))

private val decoder = Mutex()
private val previewHttp by lazy {
    OkHttpClient.Builder().dns(MoyingHostsDns).followRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(1300, TimeUnit.MILLISECONDS).build()
}

private const val blockSize = 128 * 1024

// 解码器的跳读不能触发整片下载。优先读取连续缓存，未命中时只接受正确偏移的 Range。
private class PreviewReader(
    private val context: Context, private val asset: PreviewAsset, private val job: Job,
) : MediaDataSource() {
    private val local = if (asset.available > 0) runCatching { RandomAccessFile(asset.file, "r") }.getOrNull() else null
    private val deadline = SystemClock.elapsedRealtime() + 2400
    private var length = asset.length.takeIf { it > 0L } ?: -1L
    private val blocks = mutableMapOf<Long, ByteArray>()
    private var attempts = 0

    override fun getSize() = length
    override fun close() { local?.close() }

    private fun fetch(start: Long): ByteArray? {
        if (attempts++ >= 8 || !context.hasUnmeteredConnection() || !job.isActive) return null
        val end = minOf(start + blockSize - 1, if (length > 0) length - 1 else Long.MAX_VALUE)
        val request = Request.Builder().url(asset.url)
        MediaRequestHeaders.normalize(asset.headers).forEach { (key, value) -> request.header(key, value) }
        request.header("Range", "bytes=$start-$end").header("Accept-Encoding", "identity")
        previewHttp.newCall(request.build()).execute().use { response ->
            val range = response.header("Content-Range") ?: return null
            if (response.code != 206 || !range.startsWith("bytes $start-")) return null
            val total = range.substringAfterLast('/').toLongOrNull() ?: return null
            if (total <= start || (length > 0 && length != total)) return null
            length = total
            val count = minOf(total - start, blockSize.toLong()).toInt()
            return response.body?.source()?.readByteArray(count.toLong())
        }
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0L || (length >= 0 && position >= length) ||
            !job.isActive || SystemClock.elapsedRealtime() > deadline) return -1
        if (local != null && position < asset.available) {
            local.seek(position)
            return local.read(buffer, offset, minOf(size.toLong(), asset.available - position).toInt())
        }
        val start = position - position % blockSize
        val data = blocks[start] ?: fetch(start)?.also { blocks[start] = it } ?: return -1
        val index = (position - start).toInt()
        val count = minOf(size, data.size - index)
        if (count <= 0) return -1
        data.copyInto(buffer, offset, index, index + count)
        return count
    }
}

internal suspend fun extractPreview(
    context: Context, key: String, url: String, headers: Map<String, String>, at: Long,
): Bitmap? = withContext(Dispatchers.IO) {
    decoder.withLock {
        try {
            val asset = StreamingCacheProxy.get(context).previewAsset(url, key, headers, at) ?: return@withLock null
            val job = currentCoroutineContext().job
            PreviewReader(context, asset, job).use { reader ->
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(reader)
                    job.ensureActive()
                    val time = asset.offsetMs * 1000
                    val mode = MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    if (Build.VERSION.SDK_INT >= 27) retriever.getScaledFrameAtTime(time, mode, 320, 180)
                    else retriever.getFrameAtTime(time, mode)?.let { original ->
                        val factor = minOf(320f / original.width, 180f / original.height, 1f)
                        Bitmap.createScaledBitmap(original, (original.width * factor).toInt().coerceAtLeast(1),
                            (original.height * factor).toInt().coerceAtLeast(1), true)
                    }
                } finally { retriever.release() }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
    }
}

@Composable
internal fun SeekPreview(
    target: State<Long?>, key: String, url: String?, headers: Map<String, String>,
    duration: Long, modifier: Modifier,
    currentPositionMillis: Long? = null,
    precision: ScrubPrecision = ScrubPrecision.NORMAL,
    trackMarkers: SeekTrackMarkers = SeekTrackMarkers(),
) {
    val frames = remember(key, url) { android.util.LruCache<Long, Bitmap>(12) }
    val at = previewTime(target.value ?: return, duration)
    val context = LocalContext.current.applicationContext
    val bucket = at / 1000L
    // 只在同一秒短暂停留后取帧，松手或换集就取消，旧结果不会覆盖新位置。
    var bitmap by remember(key, url, bucket) { mutableStateOf(frames.get(bucket)) }
    LaunchedEffect(key, url, bucket) {
        if (url == null || bitmap != null) return@LaunchedEffect
        delay(145)
        extractPreview(context, key, url, headers, at)?.let {
            frames.put(bucket, it)
            bitmap = it
        }
    }
    val deltaMillis = currentPositionMillis?.let { at - it } ?: 0L
    val hasDelta = currentPositionMillis != null && kotlin.math.abs(deltaMillis) >= 1_000L
    val deltaText = if (hasDelta) {
        val sign = if (deltaMillis >= 0L) "+" else "−"
        "$sign${formatTime(kotlin.math.abs(deltaMillis))}"
    } else null
    val deltaColor = if (deltaMillis >= 0L) VideoOverlayTokens.CompactPillSeekForward else VideoOverlayTokens.CompactPillSeekBackward
    val pillNumericStyle = Theme.Type.NumericMicro.copy(shadow = VideoOverlayTokens.CompactPillTextShadow)
    val pillMicroStyle = Theme.Type.Micro.copy(shadow = VideoOverlayTokens.CompactPillTextShadow)
    val fraction = if (duration > Playback.Start) (at.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 0f
    val markerHint = trackMarkers.labelNear(fraction)
    val hasFrame = bitmap != null
    val shape = RoundedCornerShape(if (hasFrame) 14.dp else Theme.Radius.Pill)
    GlassSurface(
        modifier = modifier,
        shape = shape,
        tint = VideoOverlayTokens.CompactPillTint,
        lightResponse = false,
        style = CatalogGlassStyle.OSHIN_CONTROL,
        shadow = { null },
        suppressHighlight = true,
        surfaceOverlay = { outline -> drawOutline(outline, VideoOverlayTokens.CompactPillScrim) },
    ) {
        Column(
            Modifier.padding(
                horizontal = if (hasFrame) 5.dp else 10.dp,
                vertical = if (hasFrame) 5.dp else 5.dp,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            bitmap?.let { frame ->
                Image(
                    frame.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.size(144.dp, 81.dp).clip(RoundedCornerShape(10.dp)),
                    contentScale = ContentScale.Crop,
                )
            }
            Row(
                modifier = Modifier.padding(horizontal = if (hasFrame) 4.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                AppText(
                    formatTime(at),
                    style = pillNumericStyle,
                    color = Theme.Colors.OnMedia,
                    maxLines = 1,
                )
                if (deltaText != null) {
                    AppText(
                        deltaText,
                        style = pillNumericStyle,
                        color = deltaColor,
                        maxLines = 1,
                    )
                }
                val statusPill = precision.label ?: markerHint
                if (statusPill != null && !hasFrame) {
                    val pillColor = if (precision != ScrubPrecision.NORMAL) Theme.Colors.Accent else VideoOverlayTokens.CompactPillBoostAccent
                    AppText("·", style = pillMicroStyle, color = Theme.Colors.MediaSecondary, maxLines = 1)
                    AppText(statusPill, style = pillMicroStyle, color = pillColor, maxLines = 1)
                }
            }
            val statusPill = precision.label ?: markerHint
            if (statusPill != null && hasFrame) {
                val pillColor = if (precision != ScrubPrecision.NORMAL) Theme.Colors.Accent else VideoOverlayTokens.CompactPillBoostAccent
                AppText(
                    statusPill,
                    style = pillMicroStyle,
                    color = pillColor,
                    maxLines = 1,
                )
            }
        }
    }
}
