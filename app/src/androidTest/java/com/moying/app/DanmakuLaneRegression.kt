package com.moying.app

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Compare the same green glyphs on both sides of the red row's exit at 8500 ms. */
object DanmakuLaneRegression {
    fun run(instrumentation: Instrumentation): Bundle {
        val host = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, DebugGlassActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as DebugGlassActivity
        try {
            check(host.sceneReady.await(5, TimeUnit.SECONDS))
            val position = mutableLongStateOf(8_100)
            val glyphs = "H".repeat(24)
            val track = DanmakuTrack("test", "local", listOf(
                DanmakuItem(0, DanmakuMode.SCROLL, 0xFFFF0000.toInt(), glyphs),
                DanmakuItem(2_192, DanmakuMode.SCROLL, 0xFF00FF00.toInt(), glyphs),
            ))
            instrumentation.runOnMainSync {
                host.setContent {
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        Box(Modifier.requiredSize(320.dp, 200.dp)) {
                            DanmakuOverlay(track, DanmakuConfig(opacity = 1f, displayAreaFraction = 0.94f),
                                position.longValue, isPlaying = false, active = true)
                        }
                    }
                }
            }
            val view = host.window.decorView
            val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val row = IntArray(frame.width)
            fun greenTop(expectRed: Boolean): Int {
                repeat(40) {
                    val ready = CountDownLatch(1)
                    var status = PixelCopy.ERROR_UNKNOWN
                    PixelCopy.request(host.window, frame, { status = it; ready.countDown() }, Handler(Looper.getMainLooper()))
                    check(ready.await(3, TimeUnit.SECONDS) && status == PixelCopy.SUCCESS)
                    var red = false
                    var green = -1
                    for (y in 0 until frame.height) {
                        frame.getPixels(row, 0, row.size, 0, y, row.size, 1)
                        for (pixel in row) {
                            val rgb = pixel and 0xFFFFFF
                            if (rgb == 0xFF0000) red = true
                            if (rgb == 0x00FF00 && green < 0) green = y
                        }
                    }
                    if (green >= 0 && red == expectRed) return green
                    Thread.sleep(40)
                }
                error("Missing rendered danmaku at ${position.longValue} ms")
            }
            val before = greenTop(expectRed = true)
            instrumentation.runOnMainSync { position.longValue = 8_900 }
            val after = greenTop(expectRed = false)
            check(before == after) { "Green danmaku changed row: $before -> $after px" }
            return Bundle().apply { putString("greenTopPx", "$before -> $after") }
        } finally {
            instrumentation.runOnMainSync { host.finish() }
        }
    }
}
