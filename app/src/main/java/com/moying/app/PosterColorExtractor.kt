package com.moying.app

import android.content.Context
import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** 从海报缩略图提取低开销的影院氛围主色，优先高饱和且不过暗/过曝的像素。 */
internal object PosterColorExtractor {
    private val cache = ConcurrentHashMap<String, Color>()

    fun peek(source: String): Color? = cache[source]

    suspend fun extract(context: Context, source: String): Color? {
        if (source.isBlank()) return null
        cache[source]?.let { return it }
        val image = PosterLoader.load(context, source, 96, 128, loadingDeferred = false) ?: return null
        val extracted = withContext(Dispatchers.Default) {
            val bitmap = runCatching { image.asAndroidBitmap() }.getOrNull() ?: return@withContext null
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return@withContext null
            val stepX = (bitmap.width / 12).coerceAtLeast(1)
            val stepY = (bitmap.height / 16).coerceAtLeast(1)
            val hsv = FloatArray(3)
            var bestScore = -1f
            var bestR = 0f
            var bestG = 0f
            var bestB = 0f
            var totalWeight = 0f
            var sumR = 0f
            var sumG = 0f
            var sumB = 0f
            var y = stepY / 2
            while (y < bitmap.height) {
                var x = stepX / 2
                while (x < bitmap.width) {
                    val pixel = bitmap.getPixel(x, y)
                    val r = AndroidColor.red(pixel)
                    val g = AndroidColor.green(pixel)
                    val b = AndroidColor.blue(pixel)
                    AndroidColor.RGBToHSV(r, g, b, hsv)
                    val sat = hsv[1]
                    val value = hsv[2]
                    val lumaScore = 1f - kotlin.math.abs(value - 0.56f) * 1.4f
                    val weight = (sat * 1.8f + 0.15f) * lumaScore.coerceAtLeast(0.05f)
                    sumR += r * weight
                    sumG += g * weight
                    sumB += b * weight
                    totalWeight += weight
                    val accentScore = sat * 2.2f + lumaScore
                    if (sat >= 0.28f && value in 0.22f..0.90f && accentScore > bestScore) {
                        bestScore = accentScore
                        bestR = r.toFloat()
                        bestG = g.toFloat()
                        bestB = b.toFloat()
                    }
                    x += stepX
                }
                y += stepY
            }
            when {
                bestScore > 0f -> Color(bestR / 255f, bestG / 255f, bestB / 255f)
                totalWeight > 0f -> Color(
                    (sumR / totalWeight / 255f).coerceIn(0f, 1f),
                    (sumG / totalWeight / 255f).coerceIn(0f, 1f),
                    (sumB / totalWeight / 255f).coerceIn(0f, 1f),
                )
                else -> null
            }
        }
        if (extracted != null) cache[source] = extracted
        return extracted
    }
}
