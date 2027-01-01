package com.moying.app

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal const val WALK_FRAMES = 8
private const val SIDE = MOMO_SHEET_CELL_PX
private const val STRIDE = WALK_FRAMES * SIDE

@Volatile private var walkingSheet: ImageBitmap? = null
private val walkLock = Any()

/** 复用待机首帧的衣饰和五官。第一次用到时在后台合成，之后按普通横排精灵表绘制。 */
internal suspend fun momoWalkingSheet(idle: ImageBitmap): ImageBitmap? {
    walkingSheet?.let { return it }
    if (idle.width < SIDE || idle.height != SIDE) return null
    return withContext(Dispatchers.Default) {
        synchronized(walkLock) {
            walkingSheet ?: try {
                val source = IntArray(SIDE * SIDE)
                idle.asAndroidBitmap().getPixels(source, 0, SIDE, 0, 0, SIDE, SIDE)
                val pixels = IntArray(STRIDE * SIDE)
                for (frame in 0 until WALK_FRAMES) {
                    WalkFrame(source, pixels, frame).draw()
                }
                Bitmap.createBitmap(pixels, STRIDE, SIDE, Bitmap.Config.ARGB_8888)
                    .asImageBitmap().also { walkingSheet = it }
            } catch (_: RuntimeException) {
                null
            }
        }
    }
}

// 向右走。前四拍脚跟落地、承重、支撑、蹬地，后四拍屈膝、抬脚、向前迈。
// 坐标以待机首帧的像素为单位，远侧腿与近侧腿错开半个周期。
private val ankle = intArrayOf(8, 4, 0, -4, -8, -9, -3, 5)
private val knee = intArrayOf(4, 2, 0, -2, -4, -1, 4, 6)
private val lift = intArrayOf(0, 0, 0, 0, 1, 4, 6, 3)
private val swing = intArrayOf(-5, -4, -1, 3, 6, 4, 1, -3)
private val rise = intArrayOf(1, 0, 1, 2, 1, 0, 1, 2)
private val trail = intArrayOf(-2, -4, -3, -1, -2, -5, -4, -1)
private val hem = intArrayOf(-1, -2, -1, 0, 1, 1, 0, -1)

private class WalkFrame(
    private val source: IntArray,
    private val target: IntArray,
    private val frame: Int,
) {
    private val up = rise[frame]
    private val offset = frame * SIDE

    fun draw() {
        // 先画远侧的腿，交叠时始终由近侧遮住，裙摆再压住大腿根部。
        leg(near = false, phase = (frame + WALK_FRAMES / 2) % WALK_FRAMES)
        leg(near = true, phase = frame)
        for (y in up..101) {
            val row = (y - up) * STRIDE + offset
            val input = y * SIDE
            if (y <= 66) {
                source.copyInto(target, row, input, input + SIDE)
            } else {
                drawCostume(y, input, row)
            }
        }
    }

    private fun leg(near: Boolean, phase: Int) {
        val top = 102 - up
        val sole = if (near) 121 else 120
        val floor = sole - lift[phase]
        val range = if (near) 54..66 else 69..78
        val kneeX = knee[phase] + if (near) 4 else -2
        val shoeX = ankle[phase] + if (near) 6 else -4
        var prevLeft = 0
        var prevRight = 0
        for (y in top..floor) {
            // 保留鞋子原有高度，抬脚时只让大腿和小腿因弯曲而缩短。
            val sy = if (floor - y <= 5) sole - (floor - y)
            else 102 + ((y - top) * (sole - 107f) / (floor - top - 5)).roundToInt()
            val shift = when {
                sy <= 109 -> kneeX * ((sy - 102) / 7f)
                sy < 116 -> kneeX + (shoeX - kneeX) * ((sy - 109) / 7f)
                else -> shoeX.toFloat()
            }.roundToInt()
            val row = y * STRIDE + offset
            val input = sy * SIDE
            val left = range.first { source[input + it] ushr 24 != 0 }
            val right = range.last { source[input + it] ushr 24 != 0 }
            source.copyInto(target, row + left + shift, input + left, input + right + 1)
            // 斜向屈膝时，用原画两端的深色像素接上袜子轮廓，保持鞋口连续。
            if (y > top) {
                for (x in minOf(left + shift, prevLeft) + 1 until maxOf(left + shift, prevLeft)) {
                    target[row + x - (if (left + shift < prevLeft) STRIDE else 0)] = source[input + left]
                }
                for (x in minOf(right + shift, prevRight) + 1 until maxOf(right + shift, prevRight)) {
                    target[row + x - (if (right + shift > prevRight) STRIDE else 0)] = source[input + right]
                }
            }
            prevLeft = left + shift
            prevRight = right + shift
        }
    }

    private fun drawCostume(y: Int, input: Int, row: Int) {
        // 袖口、手指与裙褶的分界沿待机原画逐行取点，摆臂时保留手掌的轮廓。
        val left = when {
            y < 88 -> 60 - (y - 67) / 4
            y <= 94 -> 55 - (y - 88)
            else -> 46
        }
        val right = when {
            y < 84 -> 76
            y <= 92 -> 76 + y - 84
            else -> 86
        }
        val arms = (swing[frame] * ((y - 67) / 22f).coerceAtMost(1f)).roundToInt()
        val skirt = (hem[frame] * ((y - 81) / 12f).coerceIn(0f, 1f)).roundToInt()
        val hair = (trail[frame] * ((y - 67) / 18f).coerceAtMost(1f)).roundToInt()
        val sleeveStart = 55 - (y - 67) / 2
        val sleeveEnd = 79 + (y - 67) / 2

        // 从后向前依次为发梢、上衣与裙摆、两袖，衣服被手臂遮住的部分沿接缝补齐。
        for (x in 27..99) {
            if (y < 89 && (x < sleeveStart || x > sleeveEnd)) {
                val color = source[input + x]
                if (color ushr 24 != 0) target[row + x + hair] = color
            }
        }
        val padding = if (y < 86) 5 else if (y < 90) 2 else 0
        for (x in left - padding..right + padding) {
            val color = source[input + x.coerceIn(left, right)]
            if (color ushr 24 != 0) target[row + x + skirt] = color
        }
        if (y > 94) return
        for (x in 39..94) {
            if (x in left..right) continue
            if (y < 89 && (x < sleeveStart || x > sleeveEnd)) continue
            val color = source[input + x]
            if (color ushr 24 != 0) {
                target[row + x + if (x < left) arms else -arms] = color
            }
        }
    }
}
