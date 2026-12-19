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
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Measure rendered rows, including the actual subtitle and bottom dock footprint, after a text scale change. */
object CaptionStageRegression {
    fun run(instrumentation: Instrumentation): Bundle {
        val host = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, DebugGlassActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as DebugGlassActivity
        try {
            check(host.sceneReady.await(6, TimeUnit.SECONDS))
            val large = mutableStateOf(false)
            val track = DanmakuTrack("rows", "local", List(45) { i ->
                DanmakuItem(0, DanmakuMode.entries[i % 3], 0xFF00FF00.toInt(), "Comment")
            })
            instrumentation.runOnMainSync {
                host.setContent {
                    val density = LocalDensity.current.density
                    CompositionLocalProvider(LocalDensity provides Density(density, if (large.value) 1.3f else 1f)) {
                        var height by remember { mutableIntStateOf(0) }
                        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                            Box(Modifier.requiredSize(320.dp, 362.dp)) {
                                val dock = if (large.value) 94.dp else 0.dp
                                DanmakuOverlay(track, DanmakuConfig(opacity = 1f, displayAreaFraction = .94f),
                                    2000, isPlaying = false, active = true, modifier = Modifier.matchParentSize(),
                                    reservedBottomPx = height + 12f)
                                SubtitleOverlay("一条占用两行的主字幕\n测试字幕安全区域", "A second subtitle\nwith a second line",
                                    SubtitleStyleConfig(textColorArgb = 0xFFFF0000L, secondaryColorArgb = 0xFF00FFFFL),
                                    dock, Modifier.align(Alignment.BottomCenter).onSizeChanged { height = it.height })
                                Box(Modifier.fillMaxWidth().height(dock).background(Color.Blue).align(Alignment.BottomCenter))
                            }
                        }
                    }
                }
            }
            val view = host.window.decorView
            val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(frame.width * frame.height)
            fun capture(withDock: Boolean): String {
                repeat(25) {
                    Thread.sleep(80)
                    val ready = CountDownLatch(1)
                    var status = PixelCopy.ERROR_UNKNOWN
                    PixelCopy.request(host.window, frame, { status = it; ready.countDown() }, Handler(Looper.getMainLooper()))
                    check(ready.await(4, TimeUnit.SECONDS) && status == PixelCopy.SUCCESS)
                    frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
                    fun first(rgb: Int) = pixels.indexOfFirst { (it and 0xFFFFFF) == rgb }
                    fun last(rgb: Int) = pixels.indexOfLast { (it and 0xFFFFFF) == rgb }
                    val comments = last(0x00FF00)
                    val main = first(0xFF0000)
                    val translation = first(0x00FFFF)
                    val bottom = first(0x0000FF)
                    if (main < 0 || translation < 0 || comments < 0 || (bottom >= 0) != withDock) return@repeat
                    val w = frame.width
                    if (comments / w >= main / w) return@repeat
                    check(last(0xFF0000) / w < translation / w)
                    if (withDock) check(last(0x00FFFF) / w < bottom / w)
                    return "commentsEnd=${comments / w} mainStart=${main / w} translationEnd=${last(0x00FFFF) / w} dockStart=${if (withDock) bottom / w else -1}"
                }
                error("Missing or overlapping media text (dock=$withDock)")
            }
            val compact = capture(false)
            instrumentation.runOnMainSync { large.value = true }
            val expanded = capture(true)
            frame.recycle()
            return Bundle().apply {
                putString("compact", compact)
                putString("large", expanded)
            }
        } finally {
            instrumentation.runOnMainSync { host.finish() }
        }
    }
}
