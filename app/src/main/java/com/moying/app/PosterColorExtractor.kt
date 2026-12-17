package com.moying.app

import android.content.Context
import android.graphics.Color as AndroidColor
import android.util.LruCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * 从海报缩略图提取低开销的影院氛围主色。
 * 采用 12 色相桶加权直方图聚类，避免单颗角落高亮杂点或台标劫持全局影院氛围色，
 * 并通过有界 LruCache 响应系统内存回收。
 */
internal object PosterColorExtractor {
    private const val HUE_BINS = 12
    private val cache = object : LruCache<String, Color>(96) {}

    fun peek(source: String): Color? = synchronized(cache) { cache.get(source) }

    fun trimMemory() {
        synchronized(cache) { cache.evictAll() }
    }

    /** 纯函数 12 色相桶聚类提取（便于 JVM 单元测试验证），输入为 ARGB 像素数组。 */
    internal fun extractDominantColorFromArgb(pixels: IntArray): Color? {
        if (pixels.isEmpty()) return null
        val binWeight = FloatArray(HUE_BINS)
        val binR = FloatArray(HUE_BINS)
        val binG = FloatArray(HUE_BINS)
        val binB = FloatArray(HUE_BINS)
        var totalWeight = 0f
        var sumR = 0f
        var sumG = 0f
        var sumB = 0f

        for (pixel in pixels) {
            val r = (pixel ushr 16) and 0xFF
            val g = (pixel ushr 8) and 0xFF
            val b = pixel and 0xFF
            val rf = r / 255f
            val gf = g / 255f
            val bf = b / 255f
            val maxC = maxOf(rf, gf, bf)
            val minC = minOf(rf, gf, bf)
            val delta = maxC - minC
            val value = maxC
            val sat = if (maxC > 0f) delta / maxC else 0f
            val hue = when {
                delta <= 1e-5f -> 0f
                maxC == rf -> (((gf - bf) / delta) % 6f + 6f) % 6f * 60f
                maxC == gf -> (((bf - rf) / delta) + 2f) * 60f
                else -> (((rf - gf) / delta) + 4f) * 60f
            }

            val lumaScore = (1f - abs(value - 0.56f) * 1.35f).coerceAtLeast(0.06f)
            val baseWeight = (sat * 1.6f + 0.14f) * lumaScore
            sumR += r * baseWeight
            sumG += g * baseWeight
            sumB += b * baseWeight
            totalWeight += baseWeight

            if (sat >= 0.24f && value in 0.20f..0.92f) {
                val bin = ((hue / 30f).toInt()).coerceIn(0, HUE_BINS - 1)
                val chromaWeight = (sat * sat * 2.4f + sat * 0.8f) * lumaScore
                binWeight[bin] += chromaWeight
                binR[bin] += r * chromaWeight
                binG[bin] += g * chromaWeight
                binB[bin] += b * chromaWeight
            }
        }

        var bestBin = -1
        var bestWeight = 0f
        for (i in 0 until HUE_BINS) {
            if (binWeight[i] > bestWeight) {
                bestWeight = binWeight[i]
                bestBin = i
            }
        }
        return when {
            bestBin >= 0 && bestWeight > 0f -> Color(
                (binR[bestBin] / bestWeight / 255f).coerceIn(0f, 1f),
                (binG[bestBin] / bestWeight / 255f).coerceIn(0f, 1f),
                (binB[bestBin] / bestWeight / 255f).coerceIn(0f, 1f),
            )
            totalWeight > 0f -> Color(
                (sumR / totalWeight / 255f).coerceIn(0f, 1f),
                (sumG / totalWeight / 255f).coerceIn(0f, 1f),
                (sumB / totalWeight / 255f).coerceIn(0f, 1f),
            )
            else -> null
        }
    }

    suspend fun extract(context: Context, source: String): Color? {
        if (source.isBlank()) return null
        peek(source)?.let { return it }
        val image = PosterLoader.load(context, source, 96, 128, loadingDeferred = false) ?: return null
        val extracted = withContext(Dispatchers.Default) {
            val bitmap = runCatching { image.asAndroidBitmap() }.getOrNull() ?: return@withContext null
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return@withContext null
            val stepX = (bitmap.width / 12).coerceAtLeast(1)
            val stepY = (bitmap.height / 16).coerceAtLeast(1)
            val samples = IntArray(12 * 16)
            var count = 0
            var y = stepY / 2
            while (y < bitmap.height && count < samples.size) {
                var x = stepX / 2
                while (x < bitmap.width && count < samples.size) {
                    samples[count++] = bitmap.getPixel(x, y)
                    x += stepX
                }
                y += stepY
            }
            extractDominantColorFromArgb(if (count == samples.size) samples else samples.copyOf(count))
        }
        if (extracted != null) synchronized(cache) { cache.put(source, extracted) }
        return extracted
    }
}
